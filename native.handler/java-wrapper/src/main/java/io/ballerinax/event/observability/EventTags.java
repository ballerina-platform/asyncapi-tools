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

package io.ballerinax.event.observability;

import io.ballerina.runtime.api.utils.StringUtils;
import io.ballerina.runtime.api.utils.TypeUtils;
import io.ballerina.runtime.api.values.BDecimal;
import io.ballerina.runtime.api.values.BError;
import io.ballerina.runtime.api.values.BMap;
import io.ballerina.runtime.api.values.BString;
import io.ballerina.runtime.observability.metrics.Tag;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.ballerina.runtime.api.utils.StringUtils.fromString;

/**
 * The tag keys and values of the event-integration observability design, and the tag sets of each metric.
 */
public final class EventTags {

    public static final String NONE = "none";
    public static final String OTHER_ERROR = "_OTHER";

    public static final String TAG_MODULE = "module";
    public static final String TAG_PROTOCOL = "protocol";
    public static final String TAG_TYPE = "type";
    public static final String TAG_HOST = "host";
    public static final String TAG_SERVER_ADDRESS = "server.address";
    public static final String TAG_SERVER_PORT = "server.port";
    public static final String TAG_DESTINATION_TEMPLATE = "destination.template";
    public static final String TAG_DESTINATION_KIND = "destination.kind";
    public static final String TAG_DESTINATION_NAME = "destination.name";
    public static final String TAG_CONSUMER_GROUP = "consumer.group";
    public static final String TAG_DESTINATION_PARTITION = "destination.partition";
    public static final String TAG_EVENT_STAGE = "event.stage";
    public static final String TAG_EVENT_OUTCOME = "event.outcome";
    public static final String TAG_EVENT_OUTCOME_REASON = "event.outcome_reason";
    public static final String TAG_HANDLER_NAME = "handler.name";
    public static final String TAG_EVENT_TYPE = "event.type";
    public static final String TAG_EVENT_BACKFILL = "event.backfill";
    public static final String TAG_DIRECTION = "direction";
    public static final String TAG_ERROR_TYPE = "error.type";
    public static final String TAG_INPROGRESS_KIND = "inprogress.kind";

    // Span only
    public static final String TAG_EVENT_ID = "event.id";
    public static final String TAG_EVENT_CREATED = "event.created";
    public static final String TAG_EVENT_SIZE = "event.size";
    public static final String TAG_EVENT_BATCH_SIZE = "event.batch_size";

    public static final String PROTOCOL_HTTP_WEBHOOK = "http_webhook";
    public static final String TYPE_LISTENER = "listener";
    public static final String DESTINATION_KIND_ENDPOINT = "endpoint";
    public static final String EVENT_TYPE_NOTIFICATION = "notification";
    public static final String DIRECTION_INBOUND = "inbound";
    public static final String INPROGRESS_INFLIGHT = "inflight";

    public static final String STAGE_RECEIVED = "received";
    public static final String STAGE_SETTLED = "settled";
    public static final String STAGE_CONFIRMED = "confirmed";

    public static final String OUTCOME_SUCCESS = "success";
    public static final String OUTCOME_SKIPPED = "skipped";
    public static final String OUTCOME_ACCEPTED = "accepted";
    public static final String OUTCOME_REJECTED = "rejected";
    public static final String OUTCOME_RELEASED = "released";

    public static final String REASON_VALIDATION_FAILED = "validation_failed";
    public static final String REASON_ACK_FAILED = "ack_failed";

    public static final String FORMAT_EPOCH_MILLIS = "epoch_millis";
    public static final String FORMAT_EPOCH_SECONDS = "epoch_seconds";
    public static final String FORMAT_RFC3339 = "rfc3339";
    public static final String FORMAT_RFC5322 = "rfc5322";

    private static final int STATUS_SUCCESS_MIN = 200;
    private static final int STATUS_SUCCESS_MAX = 299;
    private static final int STATUS_SERVER_ERROR_MIN = 500;
    private static final long MILLIS_PER_SECOND = 1000L;

    private EventTags() {
    }

    /**
     * The {@code destination.template} of a channel: {@code /} and the non-empty parts of the base path and channel.
     *
     * @param basePath the attach path
     * @param channel  the served channel path
     * @return the template
     */
    public static String template(String basePath, String channel) {
        List<String> parts = new ArrayList<>();
        for (String value : new String[]{basePath, channel}) {
            if (value == null) {
                continue;
            }
            for (String segment : value.split("/")) {
                if (!segment.isEmpty()) {
                    parts.add(segment);
                }
            }
        }
        return "/" + String.join("/", parts);
    }

    /**
     * The tags the handler adds to the runtime's observer context, which also label the runtime's own metrics.
     *
     * @param config   the handler's settings
     * @param template the destination template
     * @param host     the local host name, or {@code null} when it could not be resolved
     * @return the tags
     */
    public static Map<String, String> runtimeTags(HandlerConfig config, String template, String host) {
        Map<String, String> tags = new LinkedHashMap<>();
        tags.put(TAG_MODULE, config.module());
        tags.put(TAG_PROTOCOL, PROTOCOL_HTTP_WEBHOOK);
        tags.put(TAG_TYPE, TYPE_LISTENER);
        tags.put(TAG_DESTINATION_TEMPLATE, template);
        if (host != null && !host.isEmpty()) {
            tags.put(TAG_HOST, host);
        }
        return tags;
    }

    /**
     * The tags of the handler span that are not on its observer context.
     *
     * @param config      the handler's settings
     * @param template    the destination template
     * @param handlerName the remote function
     * @param eventType   the event type
     * @return the tags
     */
    public static Map<String, String> handlerSpanTags(HandlerConfig config, String template, String handlerName,
                                                      String eventType) {
        Map<String, String> tags = new LinkedHashMap<>();
        tags.put(TAG_HANDLER_NAME, handlerName);
        tags.put(TAG_EVENT_TYPE, eventType);
        tags.put(TAG_DESTINATION_KIND, DESTINATION_KIND_ENDPOINT);
        tags.put(TAG_DESTINATION_NAME, template);
        tags.put(TAG_SERVER_ADDRESS, config.serverAddress());
        tags.put(TAG_SERVER_PORT, config.serverPort());
        return tags;
    }

    /**
     * The tags every {@code event_*} metric carries.
     *
     * @param config   the handler's settings
     * @param template the destination template
     * @return the tags
     */
    public static Set<Tag> identity(HandlerConfig config, String template) {
        Set<Tag> tags = new HashSet<>();
        tags.add(Tag.of(TAG_MODULE, config.module()));
        tags.add(Tag.of(TAG_PROTOCOL, PROTOCOL_HTTP_WEBHOOK));
        tags.add(Tag.of(TAG_TYPE, TYPE_LISTENER));
        tags.add(Tag.of(TAG_SERVER_ADDRESS, config.serverAddress()));
        tags.add(Tag.of(TAG_SERVER_PORT, config.serverPort()));
        tags.add(Tag.of(TAG_DESTINATION_TEMPLATE, template));
        tags.add(Tag.of(TAG_DESTINATION_KIND, DESTINATION_KIND_ENDPOINT));
        return tags;
    }

    /**
     * The tags of one {@code event_total} series.
     *
     * @param config      the handler's settings
     * @param template    the destination template
     * @param stage       the stage
     * @param outcome     the outcome
     * @param reason      the outcome reason, or {@code none}
     * @param handlerName the remote function, or {@code none} before one is chosen
     * @param eventType   the event type
     * @return the tags
     */
    public static Set<Tag> eventTotal(HandlerConfig config, String template, String stage, String outcome,
                                      String reason, String handlerName, String eventType) {
        Set<Tag> tags = identity(config, template);
        tags.add(Tag.of(TAG_CONSUMER_GROUP, NONE));
        tags.add(Tag.of(TAG_DESTINATION_PARTITION, NONE));
        tags.add(Tag.of(TAG_EVENT_STAGE, stage));
        tags.add(Tag.of(TAG_EVENT_OUTCOME, outcome));
        tags.add(Tag.of(TAG_EVENT_OUTCOME_REASON, reason));
        tags.add(Tag.of(TAG_HANDLER_NAME, handlerName));
        tags.add(Tag.of(TAG_EVENT_TYPE, eventType));
        tags.add(Tag.of(TAG_EVENT_BACKFILL, NONE));
        return tags;
    }

    /**
     * The tags of {@code event_bytes_transferred_total} for inbound bytes.
     *
     * @param config   the handler's settings
     * @param template the destination template
     * @return the tags
     */
    public static Set<Tag> bytesInbound(HandlerConfig config, String template) {
        Set<Tag> tags = identity(config, template);
        tags.add(Tag.of(TAG_DIRECTION, DIRECTION_INBOUND));
        return tags;
    }

    /**
     * The tags of {@code event_databinding_duration_seconds}.
     *
     * @param config      the handler's settings
     * @param template    the destination template
     * @param handlerName the remote function
     * @param errorType   the error type, or {@code none}
     * @return the tags
     */
    public static Set<Tag> databinding(HandlerConfig config, String template, String handlerName,
                                       String errorType) {
        Set<Tag> tags = identity(config, template);
        tags.add(Tag.of(TAG_HANDLER_NAME, handlerName));
        tags.add(Tag.of(TAG_ERROR_TYPE, errorType));
        return tags;
    }

    /**
     * The tags of {@code event_inprogress} for events given to a remote function.
     *
     * @param config   the handler's settings
     * @param template the destination template
     * @return the tags
     */
    public static Set<Tag> inflight(HandlerConfig config, String template) {
        Set<Tag> tags = identity(config, template);
        tags.add(Tag.of(TAG_INPROGRESS_KIND, INPROGRESS_INFLIGHT));
        tags.add(Tag.of(TAG_CONSUMER_GROUP, NONE));
        tags.add(Tag.of(TAG_DESTINATION_PARTITION, NONE));
        return tags;
    }

    /**
     * The {@code settled} outcome of a response status: 2xx accepted, 5xx released, anything else rejected.
     *
     * @param statusCode the status code
     * @return the outcome
     */
    public static String settledOutcome(long statusCode) {
        if (statusCode >= STATUS_SUCCESS_MIN && statusCode <= STATUS_SUCCESS_MAX) {
            return OUTCOME_ACCEPTED;
        }
        return statusCode >= STATUS_SERVER_ERROR_MIN ? OUTCOME_RELEASED : OUTCOME_REJECTED;
    }

    /**
     * The {@code error.type} of an error: its Ballerina type name, or the Java class name.
     *
     * @param error the error, or {@code null}
     * @return the error type, {@code none} without an error
     */
    public static String errorType(Object error) {
        if (error == null) {
            return NONE;
        }
        String name;
        if (error instanceof BError bError) {
            name = TypeUtils.getType(bError).getName();
        } else {
            name = error.getClass().getSimpleName();
        }
        return name == null || name.isEmpty() ? OTHER_ERROR : name;
    }

    /**
     * The value at a dot-separated path of a JSON payload, as text.
     *
     * @param payload the payload
     * @param path    the path, or {@code null}
     * @return the value, or {@code null} when the path is missing or the value is empty
     */
    public static String field(Object payload, String path) {
        Object current = rawField(payload, path);
        if (current == null) {
            return null;
        }
        String text = current instanceof BString string ? string.getValue() : StringUtils.getStringValue(current);
        return text.isEmpty() ? null : text;
    }

    /**
     * The value at a dot-separated path of a JSON payload.
     *
     * @param payload the payload
     * @param path    the path, or {@code null}
     * @return the value, or {@code null} when the path is missing
     */
    public static Object rawField(Object payload, String path) {
        if (path == null || path.isEmpty()) {
            return null;
        }
        Object current = payload;
        for (String segment : path.split("\\.")) {
            if (!(current instanceof BMap<?, ?> map)) {
                return null;
            }
            current = map.get(fromString(segment));
        }
        return current;
    }

    /**
     * The {@code event.created} value, in milliseconds since the epoch, of a creation time.
     *
     * @param value  the creation time as read from the payload
     * @param format how it is written
     * @return the milliseconds, or {@code null} when the value does not parse
     */
    public static String createdMillis(Object value, String format) {
        if (value == null) {
            return null;
        }
        try {
            String text = value instanceof BString string ? string.getValue().trim() : null;
            long millis;
            switch (format) {
                case FORMAT_EPOCH_SECONDS -> millis = epochNumber(value, text).multiply(
                        BigDecimal.valueOf(MILLIS_PER_SECOND)).longValue();
                case FORMAT_RFC3339 -> millis = OffsetDateTime.parse(text).toInstant().toEpochMilli();
                case FORMAT_RFC5322 -> millis = ZonedDateTime.parse(withoutComments(text),
                        DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();
                default -> millis = epochNumber(value, text).longValue();
            }
            return Long.toString(millis);
        } catch (RuntimeException e) {
            return null;
        }
    }

    // RFC 5322 allows comments, in parentheses and possibly nested, where whitespace may go, such as the
    // "(UTC)" in "Tue, 14 Nov 2023 22:13:20 +0000 (UTC)"; each becomes a space, as the date-time parser does not
    // accept them. A backslash quotes the next character of a comment.
    static String withoutComments(String text) {
        if (text.indexOf('(') < 0) {
            return text;
        }
        StringBuilder result = new StringBuilder(text.length());
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (depth > 0 && c == '\\') {
                i++;
            } else if (c == '(') {
                depth++;
            } else if (c == ')' && depth > 0) {
                depth--;
                if (depth == 0) {
                    result.append(' ');
                }
            } else if (depth == 0) {
                result.append(c);
            }
        }
        // An unclosed comment is left in, so the value does not parse
        return depth > 0 ? text : result.toString().trim().replaceAll("\\s+", " ");
    }

    private static BigDecimal epochNumber(Object value, String text) {
        if (text != null) {
            return new BigDecimal(text);
        }
        if (value instanceof Long number) {
            return BigDecimal.valueOf(number);
        }
        if (value instanceof Double number) {
            return BigDecimal.valueOf(number);
        }
        if (value instanceof BDecimal number) {
            return number.decimalValue();
        }
        throw new IllegalArgumentException("not a number");
    }
}
