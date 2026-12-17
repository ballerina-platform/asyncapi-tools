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
package io.ballerina.asyncapi.generator.http.extractor;

import com.fasterxml.jackson.databind.JsonNode;
import io.ballerina.asyncapi.core.api.AsyncApiSpec;
import io.ballerina.asyncapi.core.model.channel.AsyncApiChannel;
import io.ballerina.asyncapi.core.model.message.AsyncApiMessage;
import io.ballerina.asyncapi.core.model.operation.AsyncApiOperation;
import io.ballerina.asyncapi.generator.GeneratorException;
import io.ballerina.asyncapi.generator.http.model.ChannelObservability;
import io.ballerina.asyncapi.generator.http.model.ObservabilityConfig;
import io.ballerina.asyncapi.generator.http.utils.ChannelRoutes;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts the observability settings of a trigger from the {@code x-ballerina-observability} extension.
 *
 * <p>The extension may appear on the document ({@code module}, {@code eventType}, {@code eventId},
 * {@code created}), on a channel ({@code eventType}, {@code eventId}, {@code created}) and on a message
 * ({@code eventType}, {@code confirmed}). A channel's values override the document's, and a message's
 * {@code eventType} overrides its channel's. Channels served by one resource are merged; they must agree on
 * {@code eventId} and {@code created}, and an identifier they share must have the same values on each.
 */
public final class ObservabilityExtractor {

    public static final String X_BALLERINA_OBSERVABILITY = "x-ballerina-observability";

    static final Set<String> EVENT_TYPES = Set.of("message", "create", "update", "delete", "read", "truncate",
            "notification", "schema_change", "transaction");
    static final Set<String> CONFIRMED_OUTCOMES = Set.of("delivered", "read", "undelivered", "failed");
    static final Set<String> CREATED_FORMATS = Set.of("epoch_millis", "epoch_seconds", "rfc3339", "rfc5322");

    private static final String MODULE = "module";
    private static final String EVENT_TYPE = "eventType";
    private static final String EVENT_ID = "eventId";
    private static final String CREATED = "created";
    private static final String CREATED_FIELD = "field";
    private static final String CREATED_FORMAT = "format";
    private static final String CONFIRMED = "confirmed";
    private static final String DEFAULT_EVENT_TYPE = "notification";
    private static final String DEFAULT_CREATED_FORMAT = "epoch_millis";
    private static final Pattern TABLE_HEADER = Pattern.compile("^\\s*\\[\\s*([^\\]]+?)\\s*]\\s*(#.*)?$");
    // The name as a TOML string in double quotes (basic) or single quotes (literal)
    private static final Pattern NAME_ENTRY =
            Pattern.compile("^\\s*name\\s*=\\s*(?:\"([^\"]+)\"|'([^']+)')\\s*(#.*)?$");

    private final AsyncApiSpec asyncApiSpec;

    public ObservabilityExtractor(AsyncApiSpec asyncApiSpec) {
        this.asyncApiSpec = asyncApiSpec;
    }

    /**
     * Extracts the settings.
     *
     * @param perChannel  whether each channel is served at its own path; otherwise every channel is served by the
     *                    root resource
     * @param packageName the trigger's package name, used as the {@code module} when the document gives none, or
     *                    {@code null}
     * @return the settings
     * @throws GeneratorException if a value is not one the observability design allows, channels served by one
     *                            resource disagree, or no module name is known
     */
    public ObservabilityConfig extract(boolean perChannel, String packageName) throws GeneratorException {
        Map<String, JsonNode> documentExtensions = asyncApiSpec.getAsyncApiExtensions().orElse(Map.of());
        JsonNode document = objectNode(documentExtensions.get(X_BALLERINA_OBSERVABILITY), "the document");
        checkKeys(document, Set.of(MODULE, EVENT_TYPE, EVENT_ID, CREATED), "the document");

        String module = text(document, MODULE, "the document");
        if (module == null) {
            module = packageName;
        }
        if (module == null || module.isBlank()) {
            throw new GeneratorException(String.format("Set %s.module on the document to the trigger's package "
                    + "name (for example twilio.trigger), or generate into a package whose Ballerina.toml "
                    + "names it", X_BALLERINA_OBSERVABILITY));
        }
        Level defaults = Level.of(document, "the document", null);

        Map<String, PathBuilder> paths = new LinkedHashMap<>();
        Map<String, AsyncApiOperation> operations = asyncApiSpec.getAsyncApiOperations().orElse(Map.of());
        for (AsyncApiOperation operation : operations.values()) {
            if (operation.action() != AsyncApiOperation.Action.RECEIVE || HandshakeExtractor.isHandshake(operation)) {
                continue;
            }
            AsyncApiChannel channel = operation.channel();
            String where = String.format("channel '%s'", channel.address());
            Map<String, JsonNode> channelExtensions = channel.extensions() == null ? Map.of() : channel.extensions();
            JsonNode channelNode = objectNode(channelExtensions.get(X_BALLERINA_OBSERVABILITY), where);
            checkKeys(channelNode, Set.of(EVENT_TYPE, EVENT_ID, CREATED), where);
            Level level = Level.of(channelNode, where, defaults);

            String servedPath = perChannel ? ChannelRoutes.servedPath(channel.address()) : "";
            PathBuilder path = paths.computeIfAbsent(servedPath, key -> new PathBuilder(key, defaults));
            path.addChannel(level, where);

            Map<String, AsyncApiMessage> messages = operation.messages() == null ? Map.of() : operation.messages();
            for (Map.Entry<String, AsyncApiMessage> entry : messages.entrySet()) {
                Map<String, JsonNode> messageExtensions = entry.getValue().extensions();
                if (messageExtensions == null || !messageExtensions.containsKey(
                        ServiceTypeExtractor.X_BALLERINA_EVENT_TYPE)) {
                    continue;
                }
                String identifier = messageExtensions.get(ServiceTypeExtractor.X_BALLERINA_EVENT_TYPE).asText();
                String messageWhere = String.format("message '%s'", entry.getKey());
                JsonNode messageNode = objectNode(messageExtensions.get(X_BALLERINA_OBSERVABILITY), messageWhere);
                checkKeys(messageNode, Set.of(EVENT_TYPE, CONFIRMED), messageWhere);
                String eventType = oneOf(messageNode, EVENT_TYPE, EVENT_TYPES, messageWhere);
                String confirmed = oneOf(messageNode, CONFIRMED, CONFIRMED_OUTCOMES, messageWhere);
                path.addEvent(identifier, eventType != null ? eventType : level.eventType, confirmed);
            }
        }

        Map<String, ChannelObservability> channels = new LinkedHashMap<>();
        for (Map.Entry<String, PathBuilder> entry : paths.entrySet()) {
            channels.put(entry.getKey(), entry.getValue().build());
        }
        return new ObservabilityConfig(module, defaults.toChannel(), channels);
    }

    /**
     * Reads the package name from the {@code Ballerina.toml} in a directory.
     *
     * @param directory the directory, or {@code null}
     * @return the name, or {@code null} when there is no readable {@code Ballerina.toml} with one
     */
    public static String packageName(Path directory) {
        if (directory == null) {
            return null;
        }
        Path toml = directory.resolve("Ballerina.toml");
        if (!Files.isRegularFile(toml)) {
            return null;
        }
        try {
            boolean inPackage = false;
            for (String line : Files.readAllLines(toml, StandardCharsets.UTF_8)) {
                Matcher header = TABLE_HEADER.matcher(line);
                if (header.matches()) {
                    inPackage = "package".equals(header.group(1));
                    continue;
                }
                Matcher name = NAME_ENTRY.matcher(line);
                if (inPackage && name.matches()) {
                    return name.group(1) != null ? name.group(1) : name.group(2);
                }
            }
        } catch (IOException e) {
            return null;
        }
        return null;
    }

    private static JsonNode objectNode(JsonNode node, String where) throws GeneratorException {
        if (node == null) {
            return null;
        }
        if (!node.isObject()) {
            throw new GeneratorException(String.format("%s on %s must be an object", X_BALLERINA_OBSERVABILITY,
                    where));
        }
        return node;
    }

    private static void checkKeys(JsonNode node, Set<String> allowed, String where) throws GeneratorException {
        if (node == null) {
            return;
        }
        for (Map.Entry<String, JsonNode> entry : node.properties()) {
            if (!allowed.contains(entry.getKey())) {
                throw new GeneratorException(String.format("%s on %s has an unknown key '%s'; the allowed keys "
                        + "are %s", X_BALLERINA_OBSERVABILITY, where, entry.getKey(),
                        allowed.stream().sorted().toList()));
            }
        }
    }

    private static String text(JsonNode node, String key, String where) throws GeneratorException {
        if (node == null || !node.has(key)) {
            return null;
        }
        JsonNode value = node.get(key);
        if (!value.isTextual() || value.asText().isBlank()) {
            throw new GeneratorException(String.format("%s.%s on %s must be a non-empty string",
                    X_BALLERINA_OBSERVABILITY, key, where));
        }
        return value.asText().trim();
    }

    private static String oneOf(JsonNode node, String key, Set<String> allowed, String where)
            throws GeneratorException {
        String value = text(node, key, where);
        if (value != null && !allowed.contains(value)) {
            throw new GeneratorException(String.format("%s.%s on %s is '%s'; it must be one of %s",
                    X_BALLERINA_OBSERVABILITY, key, where, value, allowed.stream().sorted().toList()));
        }
        return value;
    }

    /**
     * The values of the document or of a channel, with the document's filled in for a channel.
     *
     * @param eventType     the default {@code event.type}
     * @param eventIdField  the payload path of the event ID, or {@code null}
     * @param createdField  the payload path of the creation time, or {@code null}
     * @param createdFormat how the creation time is written
     */
    private record Level(String eventType, String eventIdField, String createdField, String createdFormat) {

        static Level of(JsonNode node, String where, Level parent) throws GeneratorException {
            String eventType = oneOf(node, EVENT_TYPE, EVENT_TYPES, where);
            String eventId = text(node, EVENT_ID, where);
            String createdField = null;
            String createdFormat = null;
            if (node != null && node.has(CREATED)) {
                JsonNode created = node.get(CREATED);
                String createdWhere = where + " (created)";
                if (!created.isObject()) {
                    throw new GeneratorException(String.format("%s.created on %s must be an object with a field "
                            + "and a format", X_BALLERINA_OBSERVABILITY, where));
                }
                checkKeys(created, Set.of(CREATED_FIELD, CREATED_FORMAT), createdWhere);
                createdField = text(created, CREATED_FIELD, createdWhere);
                if (createdField == null) {
                    throw new GeneratorException(String.format("%s.created on %s needs a field",
                            X_BALLERINA_OBSERVABILITY, where));
                }
                createdFormat = oneOf(created, CREATED_FORMAT, CREATED_FORMATS, createdWhere);
                if (createdFormat == null) {
                    createdFormat = DEFAULT_CREATED_FORMAT;
                }
            }
            if (parent == null) {
                return new Level(eventType != null ? eventType : DEFAULT_EVENT_TYPE, eventId, createdField,
                        createdFormat != null ? createdFormat : DEFAULT_CREATED_FORMAT);
            }
            boolean ownCreated = createdField != null;
            return new Level(eventType != null ? eventType : parent.eventType,
                    eventId != null ? eventId : parent.eventIdField,
                    ownCreated ? createdField : parent.createdField,
                    ownCreated ? createdFormat : parent.createdFormat);
        }

        ChannelObservability toChannel() {
            return new ChannelObservability(eventType, Map.of(), Map.of(), eventIdField, createdField,
                    createdFormat);
        }
    }

    /**
     * Collects the channels served at one path.
     */
    private static final class PathBuilder {

        private final String path;
        private final Level defaults;
        private Level level;
        private final Map<String, String> eventTypes = new LinkedHashMap<>();
        private final Map<String, String> confirmations = new LinkedHashMap<>();
        private final Map<String, Boolean> confirmationSeen = new LinkedHashMap<>();
        private String eventTypeOfPath;
        private boolean eventTypeAgreed = true;

        PathBuilder(String path, Level defaults) {
            this.path = path;
            this.defaults = defaults;
        }

        void addChannel(Level channel, String where) throws GeneratorException {
            if (level == null) {
                level = channel;
                eventTypeOfPath = channel.eventType;
                return;
            }
            if (!Objects.equals(level.eventIdField, channel.eventIdField)
                    || !Objects.equals(level.createdField, channel.createdField)
                    || !Objects.equals(level.createdFormat, channel.createdFormat)) {
                throw new GeneratorException(String.format("%s on %s gives eventId or created values that differ "
                        + "from another channel served at the same path '/%s'; channels served by one resource "
                        + "must agree on them", X_BALLERINA_OBSERVABILITY, where, path));
            }
            if (!level.eventType.equals(channel.eventType)) {
                eventTypeAgreed = false;
            }
        }

        void addEvent(String identifier, String eventType, String confirmed) throws GeneratorException {
            String previousType = eventTypes.putIfAbsent(identifier, eventType);
            Boolean seen = confirmationSeen.putIfAbsent(identifier, Boolean.TRUE);
            String previousConfirmed = confirmations.get(identifier);
            if (previousType != null && !previousType.equals(eventType)
                    || seen != null && !Objects.equals(previousConfirmed, confirmed)) {
                throw new GeneratorException(String.format("The event '%s' has different %s values on channels "
                        + "served at the same path '/%s'", identifier, X_BALLERINA_OBSERVABILITY, path));
            }
            if (confirmed != null) {
                confirmations.put(identifier, confirmed);
            }
        }

        ChannelObservability build() {
            // Channels that share a path but not a default event type fall back to the document's for unknown events
            String pathType = eventTypeAgreed ? eventTypeOfPath : defaults.eventType;
            Map<String, String> differing = new LinkedHashMap<>();
            eventTypes.forEach((identifier, type) -> {
                if (!type.equals(pathType)) {
                    differing.put(identifier, type);
                }
            });
            return new ChannelObservability(pathType, differing, confirmations, level.eventIdField,
                    level.createdField, level.createdFormat);
        }
    }
}
