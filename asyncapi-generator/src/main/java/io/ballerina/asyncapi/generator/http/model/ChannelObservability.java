/*
 *  Copyright (c) 2026, WSO2 LLC. (http://www.wso2.com)
 *
 *  WSO2 LLC. licenses this file to you under the Apache License,
 *  Version 2.0 (the "License"); you may not use this file except
 *  in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing,
 *  software distributed under the License is distributed on an
 *  "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 *  KIND, either express or implied.  See the License for the
 *  specific language governing permissions and limitations
 *  under the License.
 */
package io.ballerina.asyncapi.generator.http.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The event metadata of one served channel path, from {@code x-ballerina-observability}. It becomes a
 * {@code handler:ChannelObservability} value in the generated dispatcher.
 *
 * @param eventType     the {@code event.type} of an identifier without its own
 * @param eventTypes    the {@code event.type} of each identifier that differs from {@code eventType}
 * @param confirmations the confirmed outcome of each identifier that reports one
 * @param eventIdField  the payload path of the event ID, or {@code null}
 * @param createdField  the payload path of the creation time, or {@code null}
 * @param createdFormat how the creation time is written
 */
public record ChannelObservability(String eventType, Map<String, String> eventTypes,
                                   Map<String, String> confirmations, String eventIdField, String createdField,
                                   String createdFormat) {

    public ChannelObservability {
        eventTypes = Collections.unmodifiableMap(new LinkedHashMap<>(eventTypes));
        confirmations = Collections.unmodifiableMap(new LinkedHashMap<>(confirmations));
    }
}
