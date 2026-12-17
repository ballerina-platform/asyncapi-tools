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

// A small dispatcher that calls the handler the way a generated trigger does.

import ballerina/http;
import ballerina/observe;

const int DISPATCHER_PORT = 9590;
const string CHANNEL = "orders";

type OrderEvent record {
    string 'type;
    string id;
    int amount;
};

final NativeHandler observedHandler = new ({
    module: "test.trigger",
    host: "LocalHost",
    port: DISPATCHER_PORT,
    basePath: "hooks",
    defaults: {eventType: "notification"},
    channels: {
        [CHANNEL]: {
            eventType: "message",
            eventTypes: {"order.created": "create", "order.updated": "update"},
            confirmations: {"order.delivered": "delivered"},
            eventIdField: "id",
            createdField: "meta.created",
            createdFormat: "epoch_seconds"
        }
    }
});

final NativeHandler legacyHandler = new ();

// The user's service, attached the way a trigger's listener attaches it
type UserService service object {};

UserService? userService = ();

class EventListener {
    public function attach(service object {} serviceRef, string[]|string? name = ()) returns error? {
        userService = serviceRef;
    }

    public function detach(service object {} serviceRef) returns error? {
    }

    public function 'start() returns error? {
    }

    public function gracefulStop() returns error? {
    }

    public function immediateStop() returns error? {
    }
}

listener EventListener eventListener = new;

// Span contexts seen by the last handler call and the last request
map<string> handlerSpan = {};
map<string> requestSpan = {};
// The ID of the last event bound to the remote function
string lastOrderId = "";

service on eventListener {
    remote function onOrder(OrderEvent event) returns error? {
        handlerSpan = observe:getSpanContext();
        lastOrderId = event.id;
        if event.id == "fail" {
            return error("handler failed");
        }
        if event.id == "panic" {
            panic error("handler panicked");
        }
    }
}

function attachedService() returns service object {} {
    UserService? serviceRef = userService;
    if serviceRef is () {
        panic error("no service attached");
    }
    return serviceRef;
}

service /hooks on new http:Listener(DISPATCHER_PORT) {

    resource function post orders(http:Caller caller, http:Request request) returns error? {
        observedHandler.requestReceived(CHANNEL, request);
        requestSpan = observe:getSpanContext();
        if request.hasHeader("X-Bad-Signature") {
            http:Response unauthorized = new;
            unauthorized.statusCode = http:STATUS_UNAUTHORIZED;
            error? ackResult = caller->respond(unauthorized);
            observedHandler.requestRejected(CHANNEL, "signature_invalid", http:STATUS_UNAUTHORIZED, ackResult);
            return ackResult;
        }
        json|error payload = request.getJsonPayload();
        if payload is error {
            observedHandler.requestRejected(CHANNEL, "validation_failed", http:STATUS_INTERNAL_SERVER_ERROR);
            return payload;
        }
        if payload is json[] {
            string[] identifiers = from json event in payload
                let json|error identifier = event.'type
                select identifier is string ? identifier : "";
            error? ackResult = caller->respond(new http:Response());
            observedHandler.requestAcknowledged(CHANNEL, identifiers, ackResult);
            check ackResult;
            foreach json event in payload {
                json|error identifier = event.'type;
                if identifier !is string {
                    observedHandler.eventSkipped(CHANNEL, "", "validation_failed");
                    continue;
                }
                error? result = self.dispatch(identifier, event);
                if result is error {
                    continue;
                }
            }
            return;
        }
        string identifier = check payload.'type;
        error? ackResult = caller->respond(new http:Response());
        observedHandler.requestAcknowledged(CHANNEL, [identifier], ackResult);
        check ackResult;
        return self.dispatch(identifier, payload);
    }

    // The response could not be sent
    resource function post ackFailure(http:Caller caller, http:Request request) returns error? {
        observedHandler.requestReceived(CHANNEL, request);
        observedHandler.requestAcknowledged(CHANNEL, ["order.created"], error("connection closed"));
        check caller->respond(new http:Response());
    }

    resource function post legacy(http:Caller caller, http:Request request) returns error? {
        legacyHandler.requestReceived(CHANNEL, request);
        json payload = check request.getJsonPayload();
        string identifier = check payload.'type;
        error? ackResult = caller->respond(new http:Response());
        legacyHandler.requestAcknowledged(CHANNEL, [identifier], ackResult);
        check ackResult;
        check legacyHandler.handleEvent(CHANNEL, identifier, attachedService(), "onOrder", payload);
    }

    function dispatch(string identifier, json payload) returns error? {
        if identifier == "unknown" {
            observedHandler.eventSkipped(CHANNEL, identifier, "no_handler_matched");
            return;
        }
        return observedHandler.handleEvent(CHANNEL, identifier, attachedService(), "onOrder", payload);
    }
}
