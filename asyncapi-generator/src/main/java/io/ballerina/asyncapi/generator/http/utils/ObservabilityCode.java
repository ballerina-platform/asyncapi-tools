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
package io.ballerina.asyncapi.generator.http.utils;

import io.ballerina.asyncapi.generator.http.model.ChannelObservability;
import io.ballerina.asyncapi.generator.http.model.ObservabilityConfig;
import io.ballerina.asyncapi.generator.http.node.GenerateNativeHandlerImportNode;
import io.ballerina.compiler.syntax.tree.ModuleMemberDeclarationNode;
import io.ballerina.compiler.syntax.tree.NodeParser;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The code the generated dispatcher uses to report events to the native handler's observability API.
 */
public final class ObservabilityCode {

    public static final String MODULE_CONST = "OBSERVABILITY_MODULE";
    public static final String DEFAULTS_VAR = "EVENT_DEFAULTS";
    public static final String CHANNELS_VAR = "EVENT_CHANNELS";
    public static final String CONFIG_TYPE = GenerateNativeHandlerImportNode.NATIVE_HANDLER_MODULE_ALIAS
            + ":ObservabilityConfig";
    public static final String SIGNATURE_PREFIX = "Unauthorized:";
    // Reasons the signature check gives when the trigger itself is misconfigured, not when the sender is wrong
    public static final String SECRET_NOT_CONFIGURED = "Unauthorized: Webhook Secret Not Configured";
    public static final String INVALID_PUBLIC_KEY = "Unauthorized: Invalid Webhook Public Key";

    private static final String CHANNEL_TYPE = GenerateNativeHandlerImportNode.NATIVE_HANDLER_MODULE_ALIAS
            + ":ChannelObservability";
    private static final String DEFAULT_EVENT_TYPE = "notification";
    private static final String DEFAULT_CREATED_FORMAT = "epoch_millis";

    private ObservabilityCode() {
    }

    /**
     * The module-level declarations of the module name and the event metadata.
     *
     * @param config the settings
     * @return the declarations
     */
    public static List<ModuleMemberDeclarationNode> moduleMembers(ObservabilityConfig config) {
        List<ModuleMemberDeclarationNode> members = new ArrayList<>();
        members.add(NodeParser.parseModuleMemberDeclaration(String.format("const %s = %s;", MODULE_CONST,
                literal(config.module()))));
        members.add(NodeParser.parseModuleMemberDeclaration(String.format("final readonly & %s %s = %s;",
                CHANNEL_TYPE, DEFAULTS_VAR, channel(config.defaults()))));
        List<String> channels = new ArrayList<>();
        for (Map.Entry<String, ChannelObservability> entry : config.channels().entrySet()) {
            channels.add(literal(entry.getKey()) + ": " + channel(entry.getValue()));
        }
        members.add(NodeParser.parseModuleMemberDeclaration(String.format("final readonly & map<%s> %s = {%s};",
                CHANNEL_TYPE, CHANNELS_VAR, String.join(", ", channels))));
        return members;
    }

    /**
     * The {@code ObservabilityConfig} the listener passes to a dispatcher it creates.
     *
     * @param hostExpr     the expression of the bind address
     * @param portExpr     the expression of the port
     * @param basePathExpr the expression of the attach path
     * @return the expression
     */
    public static String configExpression(String hostExpr, String portExpr, String basePathExpr) {
        return String.format("{module: %s, host: %s, port: %s, basePath: %s, defaults: %s, channels: %s}",
                MODULE_CONST, hostExpr, portExpr, basePathExpr, DEFAULTS_VAR, CHANNELS_VAR);
    }

    /**
     * The skip reason of a request whose signature check failed: {@code signature_invalid} for a wrong signature,
     * {@code validation_failed} for a request that could not be read or a trigger whose secret or public key is not
     * configured or does not parse.
     *
     * @param verifyResultVar the variable holding the check's error
     * @return the expression
     */
    public static String rejectionReason(String verifyResultVar) {
        return String.format("%1$s.message() is %2$s|%3$s ? \"validation_failed\""
                        + " : %1$s.message().startsWith(%4$s) ? \"signature_invalid\" : \"validation_failed\"",
                verifyResultVar, literal(SECRET_NOT_CONFIGURED), literal(INVALID_PUBLIC_KEY),
                literal(SIGNATURE_PREFIX));
    }

    /**
     * A Ballerina string literal.
     *
     * @param value the text
     * @return the literal
     */
    public static String literal(String value) {
        StringBuilder sb = new StringBuilder("\"");
        for (char c : value.toCharArray()) {
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        return sb.append('"').toString();
    }

    private static String channel(ChannelObservability channel) {
        List<String> fields = new ArrayList<>();
        if (!DEFAULT_EVENT_TYPE.equals(channel.eventType())) {
            fields.add("eventType: " + literal(channel.eventType()));
        }
        if (!channel.eventTypes().isEmpty()) {
            fields.add("eventTypes: " + stringMap(channel.eventTypes()));
        }
        if (!channel.confirmations().isEmpty()) {
            fields.add("confirmations: " + stringMap(channel.confirmations()));
        }
        if (channel.eventIdField() != null) {
            fields.add("eventIdField: " + literal(channel.eventIdField()));
        }
        if (channel.createdField() != null) {
            fields.add("createdField: " + literal(channel.createdField()));
            if (!DEFAULT_CREATED_FORMAT.equals(channel.createdFormat())) {
                fields.add("createdFormat: " + literal(channel.createdFormat()));
            }
        }
        return "{" + String.join(", ", fields) + "}";
    }

    private static String stringMap(Map<String, String> values) {
        List<String> entries = new ArrayList<>();
        values.forEach((key, value) -> entries.add(literal(key) + ": " + literal(value)));
        return "{" + String.join(", ", entries) + "}";
    }
}
