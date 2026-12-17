# Changelog

All notable changes to this module are documented in this file. The format is based on
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [1.1.0]

### Added

- Event-integration observability for generated webhook triggers: `NativeHandler.init` takes an optional
  `ObservabilityConfig`, and `handleEvent`, `requestReceived`, `requestRejected`, `requestAcknowledged` and
  `eventSkipped` record the `event_total`, `event_bytes_transferred_total`, `event_databinding_duration_seconds` and
  `event_inprogress` metrics and tag the remote function's span.
- A dependency on `ballerina/http`, to read the request's `Content-Length`. A request without one records no inbound
  bytes or `event.size`.

### Changed

- The module needs Ballerina 2201.14.2 and Java 25.
- With an `ObservabilityConfig`, the runtime's `requests_total` and `response_time_*` series of the remote function
  carry the remote function as `entrypoint.function.name` (for example `onEvent`) instead of the HTTP resource, and
  the HTTP request's span and metrics carry `protocol` `http_webhook`.
- `new ()`, `invokeRemoteFunction` and `bindEventPayload` are unchanged, and a handler created with `new ()` records
  nothing.

## [1.0.0]

### Changed

- The module is now generally available as 1.0.0. There are no API changes from 0.6.0.

## [0.6.0]

### Added

- `NativeHandler.bindEventPayload`, which binds a raw JSON payload to the record type declared on a named remote
  function of the attached service, discovered by reflection. It binds through `jsondata:parseAsType`, so
  `@jsondata:Name` renames are honoured and explicit JSON `null` values for optional fields are tolerated.
- A dependency on `ballerina/data.jsondata`, so the module is always available to the binding call even when a
  connector has no renamed fields of its own.

### Changed

- The packaged Java library reference now points at the current `java-wrapper` build output (it was pinned to an
  older, no longer built version).

## [0.5.0]

- Last release before this changelog was introduced. Provides `invokeRemoteFunction`.
