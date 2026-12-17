Native support for the dispatch step of the AsyncAPI trigger connectors.

A generated trigger's HTTP resource function cannot call a user's remote function directly, and it also
cannot discover what type that function expects. Both need Java interop, so this module wraps them for the
generated dispatcher to call.

## Functions

- `invokeRemoteFunction`: calls a named remote function on the service attached to the listener, passing it an
  already-bound event.
- `bindEventPayload`: binds a raw JSON payload to the record type declared on the first parameter of a named
  remote function of the attached service. The type is discovered from the service object at runtime, so the
  generator no longer needs to emit an event-to-type table. Binding is delegated to `ballerina/data.jsondata`'s
  `parseAsType` with data projection enabled, so `@jsondata:Name` field renames are honoured and an explicit JSON
  `null` for an optional field is tolerated. Returns an error if the function is not found on the service, if it
  declares no parameter, or if the payload does not fit the declared type.

- `handleEvent`: binds the payload and calls the remote function, as `bindEventPayload` followed by
  `invokeRemoteFunction` do, and observes both steps. Its errors are the same as theirs.
- `requestReceived`, `requestRejected`, `requestAcknowledged` and `eventSkipped`: report what the generated dispatcher
  did with a request and its events.

## Observability

A handler created with an `ObservabilityConfig` records the `event_total`, `event_bytes_transferred_total`,
`event_databinding_duration_seconds` and `event_inprogress` (`inflight`) metrics, with `protocol` `http_webhook`, `type`
`listener` and `destination.kind` `endpoint`. It adds `module`, `protocol`, `type`, `destination.template` and `host`
to the observer context of the request and of the remote function call, so they also label the runtime's
`requests_total` and `response_time_*` metrics. The remote function's span is a child of the HTTP request's span and
carries `handler.name`, `event.type`, `destination.kind`, `destination.name`, `server.address`, `server.port` and,
when the payload has them, `event.id` and `event.created`. The request's span carries `event.size` and, when
the request carries more than one event, `event.batch_size`. The inbound bytes and `event.size` are the request's
`Content-Length`; a request without one, such as a chunked HTTP/1.1 body, or an HTTP/2 request without the header,
records neither, as measuring it would mean reading the body.

Nothing is recorded unless observability is enabled in `Config.toml`. The remote function's span exists only when the
program is built with `observabilityIncluded = true`. A handler created with `new ()` records nothing, as in 1.0.0.

## Requirements

Triggers generated with a version of `asyncapi-tools` that includes dynamic payload binding depend on version 0.6.0 or later of this module.

Version 1.1.0 needs Ballerina Swan Lake Update 14.2 (2201.14.2) or later and Java 25. Triggers on older distributions
keep using 1.0.0, without observability.
