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

import io.ballerina.runtime.api.values.BMap;
import io.ballerina.runtime.api.values.BString;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import static io.ballerina.runtime.api.utils.StringUtils.fromString;

/**
 * The observability settings of one handler, copied out of the Ballerina {@code ObservabilityConfig} once.
 *
 * @param module        the {@code module} tag
 * @param serverAddress the {@code server.address} tag
 * @param serverPort    the {@code server.port} tag
 * @param basePath      the attach path
 * @param defaults      the settings of a channel without its own entry
 * @param channels      the settings of each served channel path
 */
public record HandlerConfig(String module, String serverAddress, String serverPort, String basePath,
                            ChannelConfig defaults, Map<String, ChannelConfig> channels) {

    private static final int MAX_PORT = 65535;

    public HandlerConfig {
        channels = Map.copyOf(channels);
    }

    /**
     * The settings of a served channel path, or the defaults when it has none.
     *
     * @param channel the served channel path
     * @return the channel's settings
     */
    public ChannelConfig channel(String channel) {
        return channels.getOrDefault(channel, defaults);
    }

    /**
     * Copies a Ballerina {@code ObservabilityConfig} value.
     *
     * @param config the record value
     * @return the settings
     */
    public static HandlerConfig from(BMap<BString, Object> config) {
        Map<String, ChannelConfig> channels = new HashMap<>();
        BMap<BString, Object> channelValues = map(config.get(fromString("channels")));
        if (channelValues != null) {
            for (Map.Entry<BString, Object> entry : channelValues.entrySet()) {
                channels.put(entry.getKey().getValue(), ChannelConfig.from(map(entry.getValue())));
            }
        }
        return new HandlerConfig(text(config.get(fromString("module")), EventTags.NONE),
                serverAddress(text(config.get(fromString("host")), null)),
                serverPort(config.get(fromString("port"))),
                text(config.get(fromString("basePath")), ""),
                ChannelConfig.from(map(config.get(fromString("defaults")))), channels);
    }

    static String serverAddress(String host) {
        if (host == null || host.isBlank()) {
            return EventTags.NONE;
        }
        String address = host.trim().toLowerCase(Locale.ROOT);
        if (address.startsWith("[") && address.endsWith("]")) {
            address = address.substring(1, address.length() - 1);
        }
        return address;
    }

    static String serverPort(Object port) {
        if (port instanceof Long value && value > 0 && value <= MAX_PORT) {
            return value.toString();
        }
        return EventTags.NONE;
    }

    @SuppressWarnings("unchecked")
    static BMap<BString, Object> map(Object value) {
        return value instanceof BMap<?, ?> map ? (BMap<BString, Object>) map : null;
    }

    static String text(Object value, String fallback) {
        return value instanceof BString string ? string.getValue() : fallback;
    }

    /**
     * The event metadata of one channel.
     *
     * @param eventType     the {@code event.type} of an identifier without its own
     * @param eventTypes    the {@code event.type} of each identifier
     * @param confirmations the confirmed outcome of each identifier that reports one
     * @param eventIdField  the payload path of the event ID, or {@code null}
     * @param createdField  the payload path of the creation time, or {@code null}
     * @param createdFormat how the creation time is written
     */
    public record ChannelConfig(String eventType, Map<String, String> eventTypes,
                                Map<String, String> confirmations, String eventIdField, String createdField,
                                String createdFormat) {

        static final ChannelConfig DEFAULT = new ChannelConfig(EventTags.EVENT_TYPE_NOTIFICATION, Map.of(),
                Map.of(), null, null, EventTags.FORMAT_EPOCH_MILLIS);

        public ChannelConfig {
            eventTypes = Map.copyOf(eventTypes);
            confirmations = Map.copyOf(confirmations);
        }

        /**
         * The {@code event.type} of an event identifier.
         *
         * @param identifier the event identifier
         * @return the event type
         */
        public String eventTypeOf(String identifier) {
            return identifier == null ? eventType : eventTypes.getOrDefault(identifier, eventType);
        }

        static ChannelConfig from(BMap<BString, Object> value) {
            if (value == null) {
                return DEFAULT;
            }
            return new ChannelConfig(text(value.get(fromString("eventType")), EventTags.EVENT_TYPE_NOTIFICATION),
                    strings(map(value.get(fromString("eventTypes")))),
                    strings(map(value.get(fromString("confirmations")))),
                    text(value.get(fromString("eventIdField")), null),
                    text(value.get(fromString("createdField")), null),
                    text(value.get(fromString("createdFormat")), EventTags.FORMAT_EPOCH_MILLIS));
        }

        private static Map<String, String> strings(BMap<BString, Object> value) {
            Map<String, String> result = new HashMap<>();
            if (value != null) {
                for (Map.Entry<BString, Object> entry : value.entrySet()) {
                    String text = text(entry.getValue(), null);
                    if (text != null) {
                        result.put(entry.getKey().getValue(), text);
                    }
                }
            }
            return result;
        }
    }
}
