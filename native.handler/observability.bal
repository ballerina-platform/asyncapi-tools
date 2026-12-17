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
import ballerina/jballerina.java;

# The `event.type` tag values of the event-integration observability design.
public type EventType "message"|"create"|"update"|"delete"|"read"|"truncate"|"notification"|"schema_change"
    |"transaction";

# The `confirmed` outcomes: the provider reports what finally happened to an event it sent before.
public type ConfirmedOutcome "delivered"|"read"|"undelivered"|"failed";

# Why an event was skipped before it reached a handler.
public type SkipReason "no_handler_matched"|"validation_failed"|"signature_invalid";

# How the `event.created` field of a payload is written.
public type CreatedFormat "epoch_millis"|"epoch_seconds"|"rfc3339"|"rfc5322";

# Event metadata of one channel, generated from the AsyncAPI definition.
#
# + eventType - The `event.type` of an event whose identifier is not in `eventTypes`
# + eventTypes - The `event.type` of each event identifier
# + confirmations - The confirmed outcome that an event identifier reports, for providers that send delivery receipts
# + eventIdField - The dot-separated payload path of the event ID, put on the handler span only
# + createdField - The dot-separated payload path of the event's creation time, put on the handler span only
# + createdFormat - How the creation time is written
public type ChannelObservability record {|
    EventType eventType = "notification";
    map<EventType> eventTypes = {};
    map<ConfirmedOutcome> confirmations = {};
    string? eventIdField = ();
    string? createdField = ();
    CreatedFormat createdFormat = "epoch_millis";
|};

# Observability settings of one dispatcher, generated into the trigger.
#
# + module - The `module` tag, the trigger's package name (for example `twilio.trigger`)
# + host - The listener's bind address, the `server.address` tag
# + port - The listener's port, the `server.port` tag
# + basePath - The path the service is attached on; joined with the channel into `destination.template`
# + defaults - The settings of a channel that has no entry in `channels`
# + channels - The settings of each served channel path (`""` for the root resource); each entry is complete,
# so it is used as is, not merged with `defaults`
public type ObservabilityConfig record {|
    string module;
    string? host = ();
    int? port = ();
    string basePath = "";
    ChannelObservability defaults = {};
    map<ChannelObservability> channels = {};
|};

// The body size, taken only while metrics or tracing is on: the Content-Length. No size is recorded for a request
// without one, such as a chunked HTTP/1.1 body, or an HTTP/2 request without the header, because measuring it would
// mean reading the body.
isolated function observedBodySize(http:Request request) returns int? {
    int?|error size = trap bodySize(request);
    return size is int ? size : ();
}

isolated function bodySize(http:Request request) returns int? {
    string|error contentLength = request.getHeader("Content-Length");
    if contentLength is string {
        int|error length = int:fromString(contentLength.trim());
        if length is int && length >= 0 {
            return length;
        }
    }
    return ();
}

isolated function initObservability(NativeHandler handler, ObservabilityConfig? config) = @java:Method {
    'class: "io.ballerinax.event.observability.EventObserver",
    name: "init"
} external;

isolated function isObserving(NativeHandler handler) returns boolean = @java:Method {
    'class: "io.ballerinax.event.observability.EventObserver"
} external;

isolated function observeRequestReceived(NativeHandler handler, string channel, int? size) = @java:Method {
    'class: "io.ballerinax.event.observability.EventObserver",
    name: "requestReceived"
} external;
