// Copyright (c) 2026, WSO2 LLC. (http://www.wso2.com).
//
// WSO2 LLC. licenses this file to you under the Apache License,
// Version 2.0 (the "License"); you may not use this file except
// in compliance with the License.
// You may obtain a copy of the License at
//
// http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing,
// software distributed under the License is distributed on an
// "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
// KIND, either express or implied.  See the License for the
// specific language governing permissions and limitations
// under the License.

import ballerina/http;
import ballerina/lang.runtime;
import ballerina/observe;
import ballerina/observe.mockextension;
import ballerina/test;

const string TEMPLATE = "/hooks/orders";

final http:Client dispatcherClient = check new (string `http://localhost:${DISPATCHER_PORT}/hooks`);
// HTTP/1.1 clients: one that always sends a chunked body, and one that always sends a Content-Length
final http:Client chunkedClient = check new (string `http://localhost:${DISPATCHER_PORT}/hooks`,
    httpVersion = http:HTTP_1_1, http1Settings = {chunking: http:CHUNKING_ALWAYS});
final http:Client contentLengthClient = check new (string `http://localhost:${DISPATCHER_PORT}/hooks`,
    httpVersion = http:HTTP_1_1, http1Settings = {chunking: http:CHUNKING_NEVER});

// The tag keys each metric may carry, from the event-integration observability design
final readonly & map<string[]> ALLOWED_TAG_KEYS = {
    "event_total": ["module", "protocol", "type", "server.address", "server.port", "destination.template",
        "destination.kind", "consumer.group", "destination.partition", "event.stage", "event.outcome",
        "event.outcome_reason", "handler.name", "event.type", "event.backfill"],
    "event_bytes_transferred_total": ["module", "protocol", "type", "server.address", "server.port",
        "destination.template", "destination.kind", "direction"],
    "event_databinding_duration_seconds": ["module", "protocol", "type", "server.address", "server.port",
        "destination.template", "destination.kind", "handler.name", "error.type"],
    "event_inprogress": ["module", "protocol", "type", "server.address", "server.port", "destination.template",
        "destination.kind", "inprogress.kind", "consumer.group", "destination.partition"]
};

function eventCount(map<string> tags) returns int => metricValue("event_total", tags);

function metricValue(string name, map<string> tags) returns int {
    int total = 0;
    foreach observe:Metric metric in observe:getAllMetrics() {
        if metric.name != name || !hasTags(metric, tags) {
            continue;
        }
        int|float value = metric.value;
        total += value is int ? value : <int>value;
    }
    return total;
}

function hasTags(observe:Metric metric, map<string> tags) returns boolean {
    foreach [string, string] [key, value] in tags.entries() {
        if metric.tags[key] != value {
            return false;
        }
    }
    return true;
}

function eventTotalTags(string stage, string outcome, string reason, string handlerName, string eventType)
        returns map<string> => {
    "module": "test.trigger",
    "protocol": "http_webhook",
    "type": "listener",
    "server.address": "localhost",
    "server.port": DISPATCHER_PORT.toString(),
    "destination.template": TEMPLATE,
    "destination.kind": "endpoint",
    "consumer.group": "none",
    "destination.partition": "none",
    "event.backfill": "none",
    "event.stage": stage,
    "event.outcome": outcome,
    "event.outcome_reason": reason,
    "handler.name": handlerName,
    "event.type": eventType
};

function post(json payload, map<string> headers = {}) returns int|error {
    http:Response response = check dispatcherClient->post("/orders", payload, headers);
    return response.statusCode;
}

// The dispatcher reports after it responds, so a count can lag the response; wait for it before comparing.
function assertCountDelta(map<string> tags, int before, int expected) {
    foreach int i in 0 ..< 50 {
        if eventCount(tags) - before >= expected {
            break;
        }
        runtime:sleep(0.1);
    }
    test:assertEquals(eventCount(tags) - before, expected);
}

function inflight() returns int => metricValue("event_inprogress", {
    "destination.template": TEMPLATE,
    "inprogress.kind": "inflight"
});

// Dispatch runs after the response is sent, so wait until the handler has finished.
function waitForInflight() {
    runtime:sleep(0.3);
    foreach int i in 0 ..< 50 {
        if inflight() == 0 {
            return;
        }
        runtime:sleep(0.1);
    }
}

// Dispatch runs after the response is sent, so wait until a handler has set the order identifier.
function waitForLastOrderId() {
    foreach int i in 0 ..< 50 {
        if lastOrderId != "" {
            return;
        }
        runtime:sleep(0.1);
    }
}

@test:Config {}
function testAcceptedEvent() returns error? {
    map<string> received = eventTotalTags("received", "success", "none", "onOrder", "create");
    map<string> settled = eventTotalTags("settled", "accepted", "none", "none", "create");
    int receivedBefore = eventCount(received);
    int settledBefore = eventCount(settled);
    int bytesBefore = metricValue("event_bytes_transferred_total", {"destination.template": TEMPLATE,
        "direction": "inbound"});

    // Sent with a Content-Length, so the inbound bytes are recorded
    http:Response response = check contentLengthClient->post("/orders", {'type: "order.created", id: "o-1", amount: 5});
    test:assertEquals(response.statusCode, 200);
    waitForInflight();

    assertCountDelta(received, receivedBefore, 1);
    assertCountDelta(settled, settledBefore, 1);
    test:assertTrue(metricValue("event_bytes_transferred_total", {"destination.template": TEMPLATE,
        "direction": "inbound"}) > bytesBefore);
    test:assertTrue(metricValue("event_databinding_duration_seconds", {"handler.name": "onOrder",
        "error.type": "none"}) >= 0);
    test:assertEquals(inflight(), 0);
}

@test:Config {}
function testSignatureInvalid() returns error? {
    map<string> received = eventTotalTags("received", "skipped", "signature_invalid", "none", "message");
    map<string> settled = eventTotalTags("settled", "rejected", "none", "none", "message");
    int receivedBefore = eventCount(received);
    int settledBefore = eventCount(settled);

    test:assertEquals(check post({'type: "order.created", id: "o-2", amount: 5}, {"X-Bad-Signature": "yes"}), 401);

    assertCountDelta(received, receivedBefore, 1);
    assertCountDelta(settled, settledBefore, 1);
}

@test:Config {}
function testUnreadableBodyIsReleased() returns error? {
    map<string> received = eventTotalTags("received", "skipped", "validation_failed", "none", "message");
    map<string> settled = eventTotalTags("settled", "released", "none", "none", "message");
    int receivedBefore = eventCount(received);
    int settledBefore = eventCount(settled);

    http:Response response = check dispatcherClient->post("/orders", "not json", {"Content-Type": "application/json"});
    test:assertEquals(response.statusCode, 500);

    assertCountDelta(received, receivedBefore, 1);
    assertCountDelta(settled, settledBefore, 1);
}

@test:Config {}
function testAckFailure() returns error? {
    map<string> settled = eventTotalTags("settled", "released", "ack_failed", "none", "create");
    map<string> received = eventTotalTags("received", "skipped", "ack_failed", "none", "create");
    int settledBefore = eventCount(settled);
    int receivedBefore = eventCount(received);

    http:Response response = check dispatcherClient->post("/ackFailure", {});
    test:assertEquals(response.statusCode, 200);

    assertCountDelta(settled, settledBefore, 1);
    assertCountDelta(received, receivedBefore, 1);
}

@test:Config {}
function testNoHandlerMatched() returns error? {
    map<string> skipped = eventTotalTags("received", "skipped", "no_handler_matched", "none", "message");
    int before = eventCount(skipped);

    test:assertEquals(check post({'type: "unknown", id: "o-3", amount: 5}), 200);

    assertCountDelta(skipped, before, 1);
}

@test:Config {}
function testBindingFailure() returns error? {
    map<string> skipped = eventTotalTags("received", "skipped", "validation_failed", "onOrder", "update");
    int before = eventCount(skipped);

    test:assertEquals(check post({'type: "order.updated", id: "o-4", amount: "not a number"}), 200);
    waitForInflight();

    assertCountDelta(skipped, before, 1);
    boolean sampled = false;
    foreach observe:Metric metric in observe:getAllMetrics() {
        if metric.name == "event_databinding_duration_seconds" && metric.tags["handler.name"] == "onOrder"
                && metric.tags["error.type"] != "none" {
            sampled = true;
        }
    }
    test:assertTrue(sampled, "no databinding sample with an error type");
    test:assertEquals(inflight(), 0);
}

@test:Config {}
function testBatchCountsPerEventType() returns error? {
    map<string> created = eventTotalTags("received", "success", "none", "onOrder", "create");
    map<string> updated = eventTotalTags("received", "success", "none", "onOrder", "update");
    map<string> settledCreated = eventTotalTags("settled", "accepted", "none", "none", "create");
    map<string> settledOther = eventTotalTags("settled", "accepted", "none", "none", "message");
    map<string> skipped = eventTotalTags("received", "skipped", "validation_failed", "none", "message");
    int createdBefore = eventCount(created);
    int updatedBefore = eventCount(updated);
    int settledCreatedBefore = eventCount(settledCreated);
    int settledOtherBefore = eventCount(settledOther);
    int skippedBefore = eventCount(skipped);

    json[] batch = [
        {'type: "order.created", id: "b-1", amount: 1},
        {'type: "order.created", id: "b-2", amount: 2},
        {'type: "order.updated", id: "b-3", amount: 3},
        {id: "b-4", amount: 4}
    ];
    test:assertEquals(check post(batch), 200);
    waitForInflight();

    assertCountDelta(created, createdBefore, 2);
    assertCountDelta(updated, updatedBefore, 1);
    assertCountDelta(settledCreated, settledCreatedBefore, 2);
    // The element without an identifier is settled with the channel's event type
    assertCountDelta(settledOther, settledOtherBefore, 1);
    assertCountDelta(skipped, skippedBefore, 1);
}

@test:Config {}
function testConfirmedOutcome() returns error? {
    map<string> confirmed = eventTotalTags("confirmed", "delivered", "none", "none", "message");
    int before = eventCount(confirmed);

    test:assertEquals(check post({'type: "order.delivered", id: "o-5", amount: 5}), 200);
    test:assertEquals(check post({'type: "order.created", id: "o-6", amount: 5}), 200);
    waitForInflight();

    assertCountDelta(confirmed, before, 1);
}

@test:Config {}
function testContentLengthIsTheSize() returns error? {
    map<string> tags = {"destination.template": TEMPLATE, "direction": "inbound"};
    int before = metricValue("event_bytes_transferred_total", tags);

    byte[] body = "{\"type\":\"order.created\",\"id\":\"n-1\",\"amount\":7}".toBytes();
    http:Request request = new;
    request.setBinaryPayload(body, "application/json");
    http:Response response = check contentLengthClient->post("/orders", request);
    test:assertEquals(response.statusCode, 200);
    waitForInflight();
    runtime:sleep(0.5);

    test:assertEquals(metricValue("event_bytes_transferred_total", tags) - before, body.length());
    mockextension:Span? span = findSpan(requestSpan["spanId"] ?: "");
    if span is () {
        test:assertFail("request span not found");
    }
    test:assertEquals(span.tags["event.size"], body.length().toString());
}

@test:Config {}
function testChunkedBodyRecordsNoSize() returns error? {
    map<string> tags = {"destination.template": TEMPLATE, "direction": "inbound"};
    map<string> received = eventTotalTags("received", "success", "none", "onOrder", "create");
    map<string> settled = eventTotalTags("settled", "accepted", "none", "none", "create");
    int receivedBefore = eventCount(received);
    int settledBefore = eventCount(settled);
    int before = metricValue("event_bytes_transferred_total", tags);
    lastOrderId = "";

    // Without a Content-Length the size is not known without reading the body, so none is recorded
    string body = "{\"type\":\"order.created\",\"id\":\"c-1\",\"amount\":7}";
    http:Response response = check chunkedClient->post("/orders", body, {"Content-Type": "application/json"});
    test:assertEquals(response.statusCode, 200);
    waitForInflight();
    runtime:sleep(0.5);

    // The body is delivered to the handler and the other metrics are still recorded
    test:assertEquals(lastOrderId, "c-1");
    assertCountDelta(received, receivedBefore, 1);
    assertCountDelta(settled, settledBefore, 1);
    test:assertEquals(metricValue("event_bytes_transferred_total", tags) - before, 0);
    mockextension:Span? request = findSpan(requestSpan["spanId"] ?: "");
    if request is () {
        test:assertFail("request span not found");
    }
    test:assertFalse(request.tags.hasKey("event.size"));
}

@test:Config {}
function testChunkedBodyIsDecodedAsWithoutObservation() returns error? {
    map<string> tags = {"destination.template": TEMPLATE, "direction": "inbound"};

    // {"type":"order.created","id":"caf\u{E9}","amount":7} in ISO-8859-1, where U+00E9 is the single byte 0xE9
    byte[] body = "{\"type\":\"order.created\",\"id\":\"caf".toBytes();
    body.push(0xE9);
    body.push(..."\",\"amount\":7}".toBytes());
    string contentType = "application/json; charset=ISO-8859-1";

    // The legacy handler records nothing
    http:Request unobserved = new;
    unobserved.setBinaryPayload(body, contentType);
    lastOrderId = "";
    http:Response response = check chunkedClient->post("/legacy", unobserved);
    test:assertEquals(response.statusCode, 200);
    // The legacy route records no inflight count, so wait for the handler to set the identifier
    waitForLastOrderId();
    string unobservedId = lastOrderId;
    // Binding succeeded: the HTTP module decodes this body as UTF-8 whatever the charset, so the last character is
    // U+FFFD rather than U+00E9, on both routes
    test:assertTrue(unobservedId.startsWith("caf"), "the legacy route did not bind the event");
    lastOrderId = "";

    int before = metricValue("event_bytes_transferred_total", tags);
    http:Request observed = new;
    observed.setBinaryPayload(body, contentType);
    response = check chunkedClient->post("/orders", observed);
    test:assertEquals(response.statusCode, 200);
    waitForLastOrderId();
    waitForInflight();

    // Observing a chunked body does not change how the dispatcher reads and binds it, and records no size
    test:assertEquals(lastOrderId, unobservedId);
    test:assertEquals(metricValue("event_bytes_transferred_total", tags) - before, 0);
}

@test:Config {}
function testInflightReturnsToZero() returns error? {
    test:assertEquals(check post({'type: "order.created", id: "ok", amount: 1}), 200);
    waitForInflight();
    test:assertEquals(inflight(), 0);
    test:assertEquals(check post({'type: "order.created", id: "fail", amount: 1}), 200);
    waitForInflight();
    test:assertEquals(inflight(), 0);
    test:assertEquals(check post({'type: "order.created", id: "panic", amount: 1}), 200);
    waitForInflight();
    test:assertEquals(inflight(), 0);
}

@test:Config {
    dependsOn: [testAcceptedEvent, testBindingFailure, testBatchCountsPerEventType, testAckFailure,
        testSignatureInvalid, testUnreadableBodyIsReleased, testNoHandlerMatched, testConfirmedOutcome,
        testContentLengthIsTheSize, testChunkedBodyRecordsNoSize, testChunkedBodyIsDecodedAsWithoutObservation,
        testInflightReturnsToZero]
}
function testMetricsCarryOnlyDesignTags() {
    int checked = 0;
    foreach observe:Metric metric in observe:getAllMetrics() {
        string[]? allowed = ALLOWED_TAG_KEYS[metric.name];
        if metric.name.startsWith("event_") {
            test:assertTrue(allowed is string[], "unexpected metric " + metric.name);
        }
        if allowed is () {
            continue;
        }
        checked += 1;
        test:assertEquals(metric.tags.keys().sort(), allowed.clone().sort(), "tags of " + metric.name);
    }
    test:assertTrue(checked > 0);
    // handler.name and the span-only tags never label the runtime's metrics
    foreach observe:Metric metric in observe:getAllMetrics() {
        if metric.tags["module"] == "test.trigger" && !metric.name.startsWith("event_") {
            foreach string key in ["handler.name", "event.type", "event.id", "event.created", "event.size",
                    "event.batch_size", "destination.kind", "destination.name"] {
                test:assertFalse(metric.tags.hasKey(key), key + " on " + metric.name);
            }
        }
    }
}

@test:Config {
    dependsOn: [testMetricsCarryOnlyDesignTags]
}
function testRuntimeMetricsCarryHandlerTags() {
    boolean found = false;
    foreach observe:Metric metric in observe:getAllMetrics() {
        // The legacy handler's calls have a series of their own, without these tags
        if metric.name == "requests_total" && metric.tags["src.function.name"] == "onOrder"
                && metric.tags["module"] == "test.trigger" {
            test:assertEquals(metric.tags["protocol"], "http_webhook");
            test:assertEquals(metric.tags["type"], "listener");
            test:assertEquals(metric.tags["destination.template"], TEMPLATE);
            test:assertTrue(metric.tags.hasKey("host"));
            found = true;
        }
    }
    test:assertTrue(found, "no requests_total series for the remote function");
}

@test:Config {
    dependsOn: [testMetricsCarryOnlyDesignTags]
}
function testLegacyHandlerEmitsNothing() returns error? {
    int before = totalEventSeries();
    int countBefore = totalEventCount();

    http:Response response = check dispatcherClient->post("/legacy", {'type: "order.created", id: "l-1", amount: 1});
    test:assertEquals(response.statusCode, 200);
    runtime:sleep(0.5);

    test:assertEquals(totalEventSeries(), before);
    test:assertEquals(totalEventCount(), countBefore);
}

function totalEventSeries() returns int =>
    (from observe:Metric metric in observe:getAllMetrics() where metric.name.startsWith("event_") select 1).length();

function totalEventCount() returns int => metricValue("event_total", {});

@test:Config {}
function testSameErrorsAsLegacyApi() returns error? {
    service object {} serviceRef = attachedService();
    json badPayload = {'type: "order.created", id: "e-1", amount: "x"};
    any|error legacyBound = legacyHandler.bindEventPayload(serviceRef, "onOrder", badPayload);
    error? observedResult = observedHandler.handleEvent(CHANNEL, "order.created", serviceRef, "onOrder", badPayload);
    test:assertTrue(legacyBound is error);
    test:assertTrue(observedResult is error);
    test:assertEquals((<error>observedResult).message(), (<error>legacyBound).message());

    json failing = {'type: "order.created", id: "fail", amount: 1};
    any legacyEvent = check legacyHandler.bindEventPayload(serviceRef, "onOrder", failing);
    error? legacyResult = legacyHandler.invokeRemoteFunction(legacyEvent, "order.created", "onOrder", serviceRef);
    observedResult = observedHandler.handleEvent(CHANNEL, "order.created", serviceRef, "onOrder", failing);
    test:assertTrue(legacyResult is error);
    test:assertEquals((<error>observedResult).message(), (<error>legacyResult).message());

    error? legacyMissing = legacyHandler.handleEvent(CHANNEL, "order.created", serviceRef, "onMissing", failing);
    error? observedMissing = observedHandler.handleEvent(CHANNEL, "order.created", serviceRef, "onMissing", failing);
    test:assertEquals((<error>observedMissing).message(), (<error>legacyMissing).message());
}

@test:Config {
    dependsOn: [testLegacyHandlerEmitsNothing]
}
function testHandlerSpanIsChildOfRequestSpan() returns error? {
    // Sent with a Content-Length, so the request span carries event.size
    http:Response response = check contentLengthClient->post("/orders",
        {'type: "order.created", id: "t-1", amount: 1, meta: {created: 1700000000}});
    test:assertEquals(response.statusCode, 200);
    waitForInflight();
    runtime:sleep(0.5);

    string handlerSpanId = handlerSpan["spanId"] ?: "";
    string requestSpanId = requestSpan["spanId"] ?: "";
    test:assertNotEquals(handlerSpanId, "");
    test:assertNotEquals(requestSpanId, "");
    test:assertEquals(handlerSpan["traceId"], requestSpan["traceId"]);

    mockextension:Span? span = findSpan(handlerSpanId);
    if span is () {
        test:assertFail("handler span not found");
    }
    test:assertEquals(span.parentId, requestSpanId);
    test:assertEquals(span.tags["handler.name"], "onOrder");
    test:assertEquals(span.tags["event.type"], "create");
    test:assertEquals(span.tags["event.id"], "t-1");
    test:assertEquals(span.tags["event.created"], "1700000000000");
    test:assertEquals(span.tags["destination.kind"], "endpoint");
    test:assertEquals(span.tags["destination.template"], TEMPLATE);
    test:assertEquals(span.tags["module"], "test.trigger");
    test:assertEquals(span.tags["server.address"], "localhost");

    mockextension:Span? request = findSpan(requestSpanId);
    if request is () {
        test:assertFail("request span not found");
    }
    // A request with one event is not a batch, so it has no batch size, as in the Kafka connector
    test:assertFalse(request.tags.hasKey("event.batch_size"));
    test:assertTrue(request.tags.hasKey("event.size"));
    test:assertFalse(request.tags.hasKey("event.id"));
}

@test:Config {
    dependsOn: [testHandlerSpanIsChildOfRequestSpan]
}
function testBatchSizeOnBatchRequestSpan() returns error? {
    json[] batch = [
        {'type: "order.created", id: "s-1", amount: 1},
        {'type: "order.updated", id: "s-2", amount: 2},
        {'type: "order.created", id: "s-3", amount: 3}
    ];
    test:assertEquals(check post(batch), 200);
    waitForInflight();
    runtime:sleep(0.5);

    mockextension:Span? request = findSpan(requestSpan["spanId"] ?: "");
    if request is () {
        test:assertFail("request span not found");
    }
    test:assertEquals(request.tags["event.batch_size"], "3");
}

function findSpan(string spanId) returns mockextension:Span? {
    foreach string serviceName in serviceNames() {
        foreach mockextension:Span span in mockextension:getFinishedSpans(serviceName) {
            if span.spanId == spanId {
                return span;
            }
        }
    }
    return ();
}

// The mock tracer keeps spans per service: the dispatcher, and the user's service
function serviceNames() returns string[] => ["/hooks", "ballerinax_asyncapi.native.handler_svc_0"];
