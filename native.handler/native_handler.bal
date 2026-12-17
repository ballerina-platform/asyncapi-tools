import ballerina/data.jsondata as _;
import ballerina/http;
import ballerina/jballerina.java;

# Dispatches the events a generated trigger receives to the attached service, and observes them.
public class NativeHandler {

    # Creates a handler. Without `observability`, it behaves as version 1.0.0 and emits no event metrics or tags.
    #
    # + observability - The observability settings the generated dispatcher passes
    public isolated function init(ObservabilityConfig? observability = ()) {
        initObservability(self, observability);
    }

    public isolated function invokeRemoteFunction(any event, string eventName, string eventFunction, service object {} serviceObj) returns error? = @java:Method {
        'class: "io.ballerinax.event.NativeHttpToEventAdaptor"
    } external;

    public isolated function bindEventPayload(service object {} serviceObj, string eventFunction, json payload) returns any|error = @java:Method {
        'class: "io.ballerinax.event.NativeHttpToEventAdaptor"
    } external;

    # Records a request that arrived: inbound bytes, the runtime tags of the request, and `event.size` on its span.
    # The size is the Content-Length header, recorded only when the request has one (not, for example, for a chunked
    # HTTP/1.1 body, or an HTTP/2 request without the header); as it is a header, this can be called before or after
    # the body is read.
    #
    # + channel - The served channel path (`""` for the root resource)
    # + request - The request
    public isolated function requestReceived(string channel, http:Request request) {
        if !isObserving(self) {
            return;
        }
        observeRequestReceived(self, channel, observedBodySize(request));
    }

    # Records a request refused before any event in it was read: the event is received and skipped, and settled by
    # the status sent (or released when the response could not be sent).
    #
    # + channel - The served channel path
    # + reason - Why the request was refused
    # + statusCode - The status code sent, or the one the HTTP module sends for the returned error
    # + ackResult - The result of sending the response, when the dispatcher sent it
    public isolated function requestRejected(string channel, SkipReason reason, int statusCode,
            error? ackResult = ()) = @java:Method {
        'class: "io.ballerinax.event.observability.EventObserver"
    } external;

    # Records the acknowledgement of a request: each event is settled, confirmed when its identifier reports a
    # delivery outcome, or released when the response could not be sent.
    #
    # + channel - The served channel path
    # + identifiers - The identifier of each event in the request
    # + ackResult - The result of sending the response
    public isolated function requestAcknowledged(string channel, string[] identifiers, error? ackResult)
            = @java:Method {
        'class: "io.ballerinax.event.observability.EventObserver"
    } external;

    # Records an event that does not reach a handler.
    #
    # + channel - The served channel path
    # + identifier - The event identifier
    # + reason - Why the event was skipped
    public isolated function eventSkipped(string channel, string identifier, SkipReason reason) = @java:Method {
        'class: "io.ballerinax.event.observability.EventObserver"
    } external;

    # Binds the payload to the remote function's parameter type and calls the function, as `bindEventPayload`
    # followed by `invokeRemoteFunction` do, and observes both steps. Errors are returned as those functions return
    # them, whether observability is on or not.
    #
    # + channel - The served channel path
    # + identifier - The event identifier
    # + serviceObj - The attached service
    # + eventFunction - The name of the remote function
    # + payload - The event payload
    # + return - An error if binding or the remote function fails
    public isolated function handleEvent(string channel, string identifier, service object {} serviceObj,
            string eventFunction, json payload) returns error? = @java:Method {
        'class: "io.ballerinax.event.observability.EventObserver"
    } external;
}
