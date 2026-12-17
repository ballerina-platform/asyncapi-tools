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
package io.ballerina.asyncapi.generator.http.node;

import com.fasterxml.jackson.databind.JsonNode;
import io.ballerina.asyncapi.generator.GeneratorException;
import io.ballerina.asyncapi.generator.http.extractor.EventIdentifierExtractor;
import io.ballerina.asyncapi.generator.http.model.EventIdentifierConfig;
import io.ballerina.asyncapi.generator.http.model.HandshakeConfig;
import io.ballerina.asyncapi.generator.http.model.HttpRemoteFunction;
import io.ballerina.asyncapi.generator.http.model.HttpServiceType;
import io.ballerina.asyncapi.generator.http.model.WebhookAuthConfig;
import io.ballerina.asyncapi.generator.http.utils.ObservabilityCode;
import io.ballerina.compiler.syntax.tree.FunctionBodyBlockNode;
import io.ballerina.compiler.syntax.tree.FunctionDefinitionNode;
import io.ballerina.compiler.syntax.tree.FunctionSignatureNode;
import io.ballerina.compiler.syntax.tree.Node;
import io.ballerina.compiler.syntax.tree.NodeList;
import io.ballerina.compiler.syntax.tree.NodeParser;
import io.ballerina.compiler.syntax.tree.StatementNode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static io.ballerina.asyncapi.generator.http.node.GenerateAddServiceRefFuncNode.buildErrorReturnType;
import static io.ballerina.compiler.syntax.tree.AbstractNodeFactory.createEmptyNodeList;
import static io.ballerina.compiler.syntax.tree.AbstractNodeFactory.createIdentifierToken;
import static io.ballerina.compiler.syntax.tree.AbstractNodeFactory.createNodeList;
import static io.ballerina.compiler.syntax.tree.AbstractNodeFactory.createSeparatedNodeList;
import static io.ballerina.compiler.syntax.tree.AbstractNodeFactory.createToken;
import static io.ballerina.compiler.syntax.tree.NodeFactory.createFunctionBodyBlockNode;
import static io.ballerina.compiler.syntax.tree.NodeFactory.createFunctionDefinitionNode;
import static io.ballerina.compiler.syntax.tree.NodeFactory.createFunctionSignatureNode;
import static io.ballerina.compiler.syntax.tree.NodeFactory.createQualifiedNameReferenceNode;
import static io.ballerina.compiler.syntax.tree.NodeFactory.createRequiredParameterNode;
import static io.ballerina.compiler.syntax.tree.SyntaxKind.CLOSE_BRACE_TOKEN;
import static io.ballerina.compiler.syntax.tree.SyntaxKind.CLOSE_PAREN_TOKEN;
import static io.ballerina.compiler.syntax.tree.SyntaxKind.COLON_TOKEN;
import static io.ballerina.compiler.syntax.tree.SyntaxKind.COMMA_TOKEN;
import static io.ballerina.compiler.syntax.tree.SyntaxKind.DOT_TOKEN;
import static io.ballerina.compiler.syntax.tree.SyntaxKind.FUNCTION_KEYWORD;
import static io.ballerina.compiler.syntax.tree.SyntaxKind.OPEN_BRACE_TOKEN;
import static io.ballerina.compiler.syntax.tree.SyntaxKind.OPEN_PAREN_TOKEN;
import static io.ballerina.compiler.syntax.tree.SyntaxKind.RESOURCE_ACCESSOR_DEFINITION;
import static io.ballerina.compiler.syntax.tree.SyntaxKind.RESOURCE_KEYWORD;

/**
 * Generates the {@code resource function post .(http:Caller caller, http:Request request) returns error?}
 * method node for the {@code DispatcherService} class in {@code dispatcher_service.bal}.
 *
 * <p>For {@code "header"}, {@code eventType} comes from the named request header and is forwarded
 * as the second argument of {@code matchRemoteFunc}. For {@code "body"}, {@code eventType} is
 * extracted from the payload at the configured dot-notation path and forwarded as the second
 * argument. For {@code "composite"}, {@code eventType} comes from the header and {@code action}
 * from the body path; these are combined into a compound {@code eventIdentifier} and forwarded
 * as the second and third arguments of {@code matchRemoteFunc}.
 *
 * <p>When {@code batched} is set (detected from an array-typed message payload schema), the POST
 * body is instead treated as a JSON array of events (some providers, e.g. HubSpot, batch multiple
 * events into one delivery): the response is acknowledged once for the whole batch, then each
 * array element is identified, converted, and dispatched independently, with per-element failures
 * logged and skipped rather than aborting the rest of the batch.
 */
public class GeneratePostResourceFunctionNode implements Generator {

    private static final int HTTP_OK = 200;
    // The single post resource is reported as the root channel
    static final String ROOT_CHANNEL = "";

    private final EventIdentifierConfig identifierConfig;
    private final Optional<WebhookAuthConfig> webhookAuthConfig;
    private final boolean batched;
    private Map<String, String> formFieldConversions;
    private List<HttpServiceType> serviceTypes = List.of();

    /**
     * Creates a generator for the post resource function.
     *
     * @param identifierConfig  the resolved event identifier type and path
     * @param webhookAuthConfig the optional webhook authentication configuration
     * @param batched           whether message payloads deliver a JSON array of events per request
     */
    public GeneratePostResourceFunctionNode(EventIdentifierConfig identifierConfig,
            Optional<WebhookAuthConfig> webhookAuthConfig, boolean batched) {
        this.identifierConfig = identifierConfig;
        this.webhookAuthConfig = webhookAuthConfig;
        this.batched = batched;
    }

    /**
     * Reads form-encoded bodies instead of JSON.
     *
     * @param formFieldConversions the fields to convert from strings, with their Ballerina types, or {@code null}
     *                             for JSON bodies
     * @return this generator
     */
    public GeneratePostResourceFunctionNode withFormBodies(Map<String, String> formFieldConversions) {
        this.formFieldConversions = formFieldConversions;
        return this;
    }

    /**
     * Sets the service types the dispatcher matches events against, so a composite event whose action field is
     * free-form is acknowledged under the bare event type it is dispatched and reported under.
     *
     * @param serviceTypes the service types, in dispatch order
     * @return this generator
     */
    public GeneratePostResourceFunctionNode withServiceTypes(List<HttpServiceType> serviceTypes) {
        this.serviceTypes = serviceTypes == null ? List.of() : serviceTypes;
        return this;
    }

    /**
     * The identifier a composite event is reported under at acknowledgement: the one {@code matchRemoteFunc}
     * dispatches it with, and the definition keys its event type and confirmation by. That is the bare event type
     * for an event whose action field is free-form (matched on the event type alone), unless a composite identifier
     * that is tried first matches; otherwise the composite identifier.
     *
     * <p>{@code matchRemoteFunc} tries the service types in order and stops at the first clause that matches; within
     * a service type, its composite identifiers are tried before its bare event types. So the bare event type is
     * used when some service type matches it and no composite identifier of that or an earlier service type
     * matched first; a bare event type of an earlier service type is tried before a later composite identifier.
     *
     * @param identifierExpr the expression of the composite identifier
     * @return the expression
     */
    String compositeAckIdentifier(String identifierExpr) {
        List<String> conditions = new ArrayList<>();
        Set<String> earlierBareTypes = new HashSet<>();
        List<String> compositesSoFar = new ArrayList<>();
        for (HttpServiceType serviceType : serviceTypes) {
            for (HttpRemoteFunction fn : serviceType.remoteFunctions()) {
                if (!fn.matchOnEventType()) {
                    compositesSoFar.add(fn.functionName());
                }
            }
            // A bare event type an earlier service type has is matched there first, so it adds no case
            Set<String> bareTypes = new LinkedHashSet<>();
            Set<String> precedingComposites = new LinkedHashSet<>();
            for (HttpRemoteFunction fn : serviceType.remoteFunctions()) {
                if (fn.matchOnEventType() && earlierBareTypes.add(fn.functionName())) {
                    bareTypes.add(fn.functionName());
                    String prefix = fn.functionName() + "_";
                    compositesSoFar.stream().filter(name -> name.startsWith(prefix))
                            .forEach(precedingComposites::add);
                }
            }
            if (bareTypes.isEmpty()) {
                continue;
            }
            String condition = "eventType is " + singletonUnion(bareTypes);
            if (!precedingComposites.isEmpty()) {
                condition += " && " + identifierExpr + " !is " + singletonUnion(precedingComposites);
            }
            conditions.add(condition);
        }
        if (conditions.isEmpty()) {
            return identifierExpr;
        }
        String condition = conditions.size() == 1 ? conditions.get(0)
                : String.join(" || ", conditions.stream().map(clause -> "(" + clause + ")").toList());
        return String.format("(%s) ? eventType : %s", condition, identifierExpr);
    }

    private static String singletonUnion(Set<String> values) {
        return String.join("|", values.stream().map(ObservabilityCode::literal).toList());
    }

    /**
     * Builds the statements that read the body into {@code json payload}: the JSON body, or the form parameters as
     * a JSON object whose typed fields are converted from strings. A value that does not convert is a malformed
     * delivery and gets {@code 400 Bad Request}.
     *
     * @param formFieldConversions the fields to convert, or {@code null} for a JSON body
     * @param channel              the served channel path the events are reported under
     * @return the statements, ending with {@code payload} bound
     */
    static List<StatementNode> buildPayloadStatements(Map<String, String> formFieldConversions, String channel) {
        return buildPayloadStatements(formFieldConversions, channel, false);
    }

    /**
     * Builds the statements that read the body into {@code json payload}, as
     * {@link #buildPayloadStatements(Map, String)} does.
     *
     * @param formFieldConversions the fields to convert, or {@code null} for a JSON body
     * @param channel              the served channel path the events are reported under
     * @param reportArrival        whether a rejection first reports the request as arrived, because
     *                             {@code requestReceived} has not run yet (a body handshake is only known once read)
     * @return the statements, ending with {@code payload} bound
     */
    static List<StatementNode> buildPayloadStatements(Map<String, String> formFieldConversions, String channel,
                                                      boolean reportArrival) {
        List<StatementNode> statements = new ArrayList<>();
        String arrival = arrival(channel, reportArrival);
        // An unreadable body is answered with 500 by the HTTP module when the error is returned
        if (formFieldConversions == null) {
            statements.add(NodeParser.parseStatement("json|error payload = request.getJsonPayload();"));
            statements.add(NodeParser.parseStatement(String.format("if payload is error { %s%s return payload; }",
                    arrival, requestRejected(channel, "\"validation_failed\"", "http:STATUS_INTERNAL_SERVER_ERROR",
                            null))));
            return statements;
        }
        statements.add(NodeParser.parseStatement("map<string>|error formParams = request.getFormParams();"));
        statements.add(NodeParser.parseStatement(String.format("if formParams is error { %s%s return formParams; }",
                arrival, requestRejected(channel, "\"validation_failed\"", "http:STATUS_INTERNAL_SERVER_ERROR",
                        null))));
        statements.add(NodeParser.parseStatement("map<json> formPayload = {};"));
        statements.add(NodeParser.parseStatement(
                "foreach var [name, value] in formParams.entries() { formPayload[name] = value; }"));
        for (Map.Entry<String, String> field : formFieldConversions.entrySet()) {
            String key = "\"" + field.getKey().replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
            statements.add(NodeParser.parseStatement(String.format(
                    "if formParams.hasKey(%1$s) { %2$s|error converted = %2$s:fromString(formParams.get(%1$s));"
                            + " if converted is error { %3$s%4$s } formPayload[%1$s] = converted; }", key,
                    field.getValue(), arrival, rejectBadRequest(channel))));
        }
        statements.add(NodeParser.parseStatement("json payload = formPayload;"));
        return statements;
    }

    @Override
    public FunctionDefinitionNode generate() throws GeneratorException {
        String type = identifierConfig.type();

        HandshakeConfig handshake = identifierConfig.handshake();
        boolean bodyHandshake = handshake != null && !handshake.isQuery();
        List<StatementNode> statements = new ArrayList<>();
        // A handshake is not an event, so its bytes are not counted: a body handshake is only known once read, so
        // the request is reported once it is known not to be one, or when it is rejected before that (a request
        // whose signature does not verify is not a verified handshake, so it counts as a rejected request)
        if (!bodyHandshake) {
            statements.add(requestReceived(ROOT_CHANNEL));
        }
        statements.addAll(buildVerifyStatements(webhookAuthConfig, ROOT_CHANNEL, bodyHandshake));
        statements.addAll(buildPayloadStatements(formFieldConversions, ROOT_CHANNEL, bodyHandshake));
        if (bodyHandshake) {
            statements.addAll(buildHandshakeStatements(handshake));
            statements.add(requestReceived(ROOT_CHANNEL));
        }
        if (batched) {
            statements.addAll(buildBatchedDispatchStatements(type));
        } else {
            statements.addAll(buildSingleEventDispatchStatements(type));
        }
        return buildPostResource(createNodeList(createToken(DOT_TOKEN)), statements);
    }

    /**
     * Builds {@code resource function post <path>(http:Caller caller, http:Request request) returns error?}.
     *
     * @param path       the resource path nodes, e.g. {@code .} or {@code callStatus}
     * @param statements the function body
     * @return the resource function definition
     */
    static FunctionDefinitionNode buildPostResource(NodeList<Node> path, List<StatementNode> statements) {
        FunctionSignatureNode signature = createFunctionSignatureNode(
                createToken(OPEN_PAREN_TOKEN),
                createSeparatedNodeList(
                        createRequiredParameterNode(
                                createEmptyNodeList(),
                                createQualifiedNameReferenceNode(
                                        createIdentifierToken(GenerateHttpImportNode.HTTP_MODULE),
                                        createToken(COLON_TOKEN),
                                        createIdentifierToken("Caller")),
                                createIdentifierToken("caller")),
                        createToken(COMMA_TOKEN),
                        createRequiredParameterNode(
                                createEmptyNodeList(),
                                createQualifiedNameReferenceNode(
                                        createIdentifierToken(GenerateHttpImportNode.HTTP_MODULE),
                                        createToken(COLON_TOKEN),
                                        createIdentifierToken("Request")),
                                createIdentifierToken("request"))),
                createToken(CLOSE_PAREN_TOKEN),
                buildErrorReturnType());

        FunctionBodyBlockNode body = createFunctionBodyBlockNode(
                createToken(OPEN_BRACE_TOKEN), null, createNodeList(statements),
                createToken(CLOSE_BRACE_TOKEN), null);

        return createFunctionDefinitionNode(
                RESOURCE_ACCESSOR_DEFINITION, null,
                createNodeList(createToken(RESOURCE_KEYWORD)),
                createToken(FUNCTION_KEYWORD),
                createIdentifierToken("post"),
                path,
                signature, body);
    }

    /**
     * Builds the statements that reject a request whose signature does not verify with {@code 401 Unauthorized}.
     *
     * @param webhookAuthConfig the optional webhook authentication configuration
     * @param channel           the served channel path the events are reported under
     * @return the statements, empty when no signature is configured
     */
    static List<StatementNode> buildVerifyStatements(Optional<WebhookAuthConfig> webhookAuthConfig,
                                                     String channel) {
        return buildVerifyStatements(webhookAuthConfig, channel, false);
    }

    /**
     * Builds the statements that reject a request whose signature does not verify, as
     * {@link #buildVerifyStatements(Optional, String)} does.
     *
     * @param webhookAuthConfig the optional webhook authentication configuration
     * @param channel           the served channel path the events are reported under
     * @param reportArrival     whether the rejection first reports the request as arrived, because
     *                          {@code requestReceived} has not run yet
     * @return the statements, empty when no signature is configured
     */
    static List<StatementNode> buildVerifyStatements(Optional<WebhookAuthConfig> webhookAuthConfig,
                                                     String channel, boolean reportArrival) {
        List<StatementNode> statements = new ArrayList<>();
        if (webhookAuthConfig.isPresent()) {
            statements.add(NodeParser.parseStatement(String.format(
                    "error? verifyResult = self.%s(request, self.%s);",
                    GenerateVerifyWebhookSignatureFuncNode.VERIFY_WEBHOOK_SIGNATURE_FUNC,
                    GenerateDispatcherServiceNode.WEBHOOK_SECRET_FIELD)));
            // Log why, so a wrong secret or URL isn't just silently missing events. Only the fixed "Unauthorized:"
            // reasons are logged; other errors come from parsing the request and could echo what it carried.
            statements.add(NodeParser.parseStatement(
                    "if verifyResult is error { "
                            + arrival(channel, reportArrival)
                            + "string reason = verifyResult.message().startsWith(\"Unauthorized:\")"
                            + " ? verifyResult.message() : \"Unauthorized: Malformed Request\";"
                            + " log:printWarn(\"WEBHOOK_SIGNATURE_REJECTED\", reason = reason, path = request.rawPath);"
                            + " http:Response r = new; r.statusCode = http:STATUS_UNAUTHORIZED;"
                            + " error? ackResult = caller->respond(r); "
                            + requestRejected(channel, ObservabilityCode.rejectionReason("verifyResult"),
                                    "http:STATUS_UNAUTHORIZED", "ackResult")
                            + " return ackResult; }"));
        }
        return statements;
    }

    /**
     * Builds the single-event dispatch statements: extract one {@code eventType} (and, for
     * {@code composite}, one compound {@code eventIdentifier}), convert the whole body with one
     * {@code cloneWithType}, acknowledge, and dispatch once.
     *
     * @param type the event identifier type ({@code header}, {@code body}, or {@code composite})
     * @return the statements to append to the resource function body
     */
    private List<StatementNode> buildSingleEventDispatchStatements(String type) {
        List<StatementNode> statements = new ArrayList<>();
        if (EventIdentifierExtractor.X_BALLERINA_EVENT_TYPE_HEADER.equals(type)) {
            statements.addAll(buildEventTypeFromHeaderStatements(identifierConfig.name(), ROOT_CHANNEL));
        } else if (EventIdentifierExtractor.X_BALLERINA_EVENT_TYPE_BODY.equals(type)) {
            statements.addAll(buildEventTypeFromBodyStatements(identifierConfig.path(), ROOT_CHANNEL));
        } else if (EventIdentifierExtractor.X_BALLERINA_EVENT_TYPE_BODY_KEY.equals(type)) {
            statements.addAll(buildEventTypeFromBodyKeyStatements(identifierConfig.path()));
        } else {
            statements.addAll(buildEventTypeFromHeaderStatements(identifierConfig.name(), ROOT_CHANNEL));
            statements.add(NodeParser.parseStatement(String.format(
                    "json|error actionField = payload.%s;",
                    identifierConfig.path())));
            statements.add(NodeParser.parseStatement("string eventIdentifier = eventType;"));
            statements.add(NodeParser.parseStatement(
                    "if actionField is json && actionField != () {"
                    + " eventIdentifier = eventType + \"_\" + actionField.toString(); }"));
        }
        boolean composite = EventIdentifierExtractor.X_BALLERINA_EVENT_TYPE_COMPOSITE.equals(type);
        statements.addAll(buildAckStatements(ROOT_CHANNEL,
                "[" + (composite ? compositeAckIdentifier("eventIdentifier") : "eventType") + "]"));
        if (composite) {
            statements.add(NodeParser.parseStatement(String.format(
                    "boolean|error dispatchResult = self.%s(%s, eventIdentifier, eventType);",
                    GenerateMatchRemoteFuncNode.DISPATCHER_MATCH_REMOTE_FUNC,
                    GenerateDispatcherServiceNode.PAYLOAD_VAR_NAME)));
        } else {
            statements.add(NodeParser.parseStatement(String.format(
                    "boolean|error dispatchResult = self.%s(%s, eventType);",
                    GenerateMatchRemoteFuncNode.DISPATCHER_MATCH_REMOTE_FUNC,
                    GenerateDispatcherServiceNode.PAYLOAD_VAR_NAME)));
        }
        statements.add(NodeParser.parseStatement(
                unhandledAwareLog(composite ? "eventIdentifier" : "eventType", ROOT_CHANNEL)));
        return statements;
    }

    /**
     * Builds the statements that answer the verification handshake: when every {@code const} field of the
     * handshake's payload has its value, echo the challenge as plain text and return before anything is
     * dispatched. A missing challenge is a malformed handshake and gets {@code 400 Bad Request}.
     *
     * @param handshake the handshake read from the definition's reply operation
     * @return the statements to run right after the body is parsed
     */
    private List<StatementNode> buildHandshakeStatements(HandshakeConfig handshake) {
        List<StatementNode> statements = new ArrayList<>();
        List<String> conditions = new ArrayList<>();
        int index = 0;
        for (Map.Entry<String, JsonNode> marker : handshake.when().entrySet()) {
            String variable = "handshakeMarker" + (handshake.when().size() > 1 ? index++ : "");
            statements.add(NodeParser.parseStatement(String.format("json|error %s = payload.%s;", variable,
                    EventIdentifierExtractor.escapeBodyPath(marker.getKey()))));
            conditions.add(String.format("%1$s is json && %1$s == %2$s", variable, balLiteral(marker.getValue())));
        }
        String status = handshake.statusCode() == HTTP_OK ? ""
                : String.format(" handshakeResponse.statusCode = %d;", handshake.statusCode());
        statements.add(NodeParser.parseStatement(String.format(
                "if %s {"
                        + " json|error challenge = payload.%s;"
                        + " http:Response handshakeResponse = new;"
                        + " if challenge is json && challenge != () {"
                        + " handshakeResponse.setTextPayload(challenge.toString());%s }"
                        + " else { handshakeResponse.statusCode = http:STATUS_BAD_REQUEST; }"
                        + " check caller->respond(handshakeResponse); return; }",
                String.join(" && ", conditions),
                EventIdentifierExtractor.escapeBodyPath(handshake.challengePath()), status)));
        return statements;
    }

    // A Ballerina literal for a const from the definition: a string literal, or the JSON text otherwise.
    private static String balLiteral(JsonNode value) {
        return value.isTextual()
                ? "\"" + value.asText().replace("\\", "\\\\").replace("\"", "\\\"") + "\""
                : value.toString();
    }

    /**
     * Builds the statements that take {@code eventType} from the key of the object at {@code path}, for providers
     * that name the event by a key (for example WSO2 Identity Server's {@code events: {"<event URI>": {...}}}).
     * Anything but an object with exactly one key is a malformed delivery and gets {@code 400 Bad Request}.
     *
     * @param path the escaped dot-notation path of the object whose key names the event
     * @return the statements, ending with {@code eventType} bound to that key
     */
    private List<StatementNode> buildEventTypeFromBodyKeyStatements(String path) {
        List<StatementNode> statements = new ArrayList<>();
        statements.add(NodeParser.parseStatement(String.format("json|error keyedEvents = payload.%s;", path)));
        statements.add(NodeParser.parseStatement(
                "if keyedEvents !is map<json> || keyedEvents.length() != 1 { "
                        + rejectBadRequest(ROOT_CHANNEL) + " }"));
        statements.add(NodeParser.parseStatement("string eventType = keyedEvents.keys()[0];"));
        return statements;
    }

    // An identifier no attached service handles is not an error to the provider, but must not vanish silently.
    static String unhandledAwareLog(String identifierVar, String channel) {
        return "if dispatchResult is error { log:printError(\"DISPATCH_FAILED\", dispatchResult); }"
                + " else if !dispatchResult { " + eventSkipped(channel, identifierVar, "no_handler_matched")
                + " log:printWarn(\"NO_HANDLER_FOR_EVENT\", eventIdentifier = " + identifierVar + "); }";
    }

    /**
     * Builds {@code self.nativeHandler.requestReceived(...)}, which records the request's arrival and its
     * Content-Length.
     *
     * @param channel the served channel path
     * @return the statement
     */
    static StatementNode requestReceived(String channel) {
        return NodeParser.parseStatement(String.format("self.%s.requestReceived(%s, request);",
                GenerateDispatcherServiceNode.DISPATCHER_NATIVE_HANDLER_FIELD, ObservabilityCode.literal(channel)));
    }

    // The requestReceived call that precedes a rejection when the request has not been reported yet, or nothing
    private static String arrival(String channel, boolean reportArrival) {
        return reportArrival ? requestReceived(channel).toSourceCode().strip() + " " : "";
    }

    /**
     * Builds the {@code self.nativeHandler.requestRejected(...)} call for a refused request.
     *
     * @param channel       the served channel path
     * @param reasonExpr    the skip reason expression
     * @param statusExpr    the status code expression
     * @param ackResultExpr the result of sending the response, or {@code null} when the HTTP module sends it
     * @return the statement text
     */
    static String requestRejected(String channel, String reasonExpr, String statusExpr, String ackResultExpr) {
        return String.format("self.%s.requestRejected(%s, %s, %s%s);",
                GenerateDispatcherServiceNode.DISPATCHER_NATIVE_HANDLER_FIELD, ObservabilityCode.literal(channel),
                reasonExpr, statusExpr, ackResultExpr == null ? "" : ", " + ackResultExpr);
    }

    /**
     * Builds the {@code self.nativeHandler.eventSkipped(...)} call for an event that reaches no handler.
     *
     * @param channel        the served channel path
     * @param identifierExpr the event identifier expression
     * @param reason         the skip reason
     * @return the statement text
     */
    static String eventSkipped(String channel, String identifierExpr, String reason) {
        return String.format("self.%s.eventSkipped(%s, %s, \"%s\");",
                GenerateDispatcherServiceNode.DISPATCHER_NATIVE_HANDLER_FIELD, ObservabilityCode.literal(channel),
                identifierExpr, reason);
    }

    /**
     * Builds the statements that answer a malformed delivery with {@code 400 Bad Request} and return.
     *
     * @param channel the served channel path
     * @return the statements' text
     */
    static String rejectBadRequest(String channel) {
        return "http:Response badRequest = new; badRequest.statusCode = http:STATUS_BAD_REQUEST;"
                + " error? ackResult = caller->respond(badRequest); "
                + requestRejected(channel, "\"validation_failed\"", "http:STATUS_BAD_REQUEST", "ackResult")
                + " return ackResult;";
    }

    /**
     * Builds the statements that acknowledge the request with {@code 200 OK} and report it, returning the error
     * when the response could not be sent.
     *
     * @param channel         the served channel path
     * @param identifiersExpr the expression of the identifiers of the request's events
     * @return the statements
     */
    static List<StatementNode> buildAckStatements(String channel, String identifiersExpr) {
        return List.of(
                NodeParser.parseStatement("http:Response ackResponse = new;"),
                NodeParser.parseStatement("ackResponse.statusCode = http:STATUS_OK;"),
                NodeParser.parseStatement("error? ackResult = caller->respond(ackResponse);"),
                NodeParser.parseStatement(String.format("self.%s.requestAcknowledged(%s, %s, ackResult);",
                        GenerateDispatcherServiceNode.DISPATCHER_NATIVE_HANDLER_FIELD,
                        ObservabilityCode.literal(channel), identifiersExpr)),
                NodeParser.parseStatement("check ackResult;"));
    }

    /**
     * Builds the statements that read {@code eventType} from the body at {@code path}. A body without it cannot be
     * dispatched; the error is returned, so the HTTP module answers {@code 500}.
     *
     * @param path    the escaped dot-notation path of the identifier
     * @param channel the served channel path
     * @return the statements, ending with {@code eventType} bound
     */
    static List<StatementNode> buildEventTypeFromBodyStatements(String path, String channel) {
        return List.of(
                NodeParser.parseStatement(String.format("json|error eventTypeField = payload.%s;", path)),
                NodeParser.parseStatement(String.format("if eventTypeField is error { %s return eventTypeField; }",
                        requestRejected(channel, "\"validation_failed\"", "http:STATUS_INTERNAL_SERVER_ERROR",
                                null))),
                NodeParser.parseStatement("string eventType = eventTypeField.toString();"));
    }

    /**
     * Builds the batched dispatch statements: the body is a JSON array of events. A
     * {@code header}/{@code composite} identifier header is read once (it applies to the whole
     * batch); a {@code body} identifier path is read per element (each event carries its own). The
     * batch is acknowledged once, then each element is converted and dispatched independently --
     * an element that fails to identify or convert is logged and skipped via {@code continue}
     * rather than aborting the rest of the batch.
     *
     * @param type the event identifier type ({@code header}, {@code body}, or {@code composite})
     * @return the statements to append to the resource function body
     */
    private List<StatementNode> buildBatchedDispatchStatements(String type) {
        List<StatementNode> statements = new ArrayList<>();
        statements.add(NodeParser.parseStatement("json[]|error eventsArray = payload.ensureType();"));
        statements.add(NodeParser.parseStatement(String.format("if eventsArray is error { %s return eventsArray; }",
                requestRejected(ROOT_CHANNEL, "\"validation_failed\"", "http:STATUS_INTERNAL_SERVER_ERROR", null))));

        if (EventIdentifierExtractor.X_BALLERINA_EVENT_TYPE_HEADER.equals(type)
                || EventIdentifierExtractor.X_BALLERINA_EVENT_TYPE_COMPOSITE.equals(type)) {
            statements.addAll(buildEventTypeFromHeaderStatements(identifierConfig.name(), ROOT_CHANNEL));
        }

        // One identifier per event, as the dispatch loop reads it; an event without one is reported as ""
        String identifierQuery;
        if (EventIdentifierExtractor.X_BALLERINA_EVENT_TYPE_BODY.equals(type)) {
            identifierQuery = String.format("from json event in eventsArray let json|error identifier = event.%s"
                    + " select identifier is json ? identifier.toString() : \"\"", identifierConfig.path());
        } else if (EventIdentifierExtractor.X_BALLERINA_EVENT_TYPE_COMPOSITE.equals(type)) {
            identifierQuery = String.format("from json event in eventsArray let json|error action = event.%s,"
                    + " string eventIdentifier = action is json && action != ()"
                    + " ? eventType + \"_\" + action.toString() : eventType select %s",
                    identifierConfig.path(), compositeAckIdentifier("eventIdentifier"));
        } else {
            identifierQuery = "from json _ in eventsArray select eventType";
        }
        statements.add(NodeParser.parseStatement("string[] eventIdentifiers = " + identifierQuery + ";"));
        statements.addAll(buildAckStatements(ROOT_CHANNEL, "eventIdentifiers"));

        // The batch is acknowledged above; the actual per-element dispatch loop runs on a separate
        // strand so it doesn't hold this HTTP worker thread for the loop's duration. For a "body"
        // identifier there's no outer eventType (each element carries its own), so pass a placeholder
        // the callee simply won't use.
        boolean hasOuterEventType = EventIdentifierExtractor.X_BALLERINA_EVENT_TYPE_HEADER.equals(type)
                || EventIdentifierExtractor.X_BALLERINA_EVENT_TYPE_COMPOSITE.equals(type);
        statements.add(NodeParser.parseStatement(String.format(
                "_ = start self.%s(eventsArray, %s);",
                GenerateDispatchBatchFuncNode.DISPATCH_BATCH_FUNC, hasOuterEventType ? "eventType" : "\"\"")));
        return statements;
    }

    /**
     * Builds the statements that read {@code eventType} from a required request header, responding
     * {@code 400 Bad Request} and returning early if it's absent - a missing header is a malformed
     * request (client error), not a server fault, so it must not surface as a plain {@code check}
     * failure (which the framework reports as a 500).
     *
     * @param headerName the request header to read (e.g. {@code "X-GitHub-Event"})
     * @param channel    the served channel path the events are reported under
     * @return the statements, ending with {@code eventType} bound to the header's value
     */
    static List<StatementNode> buildEventTypeFromHeaderStatements(String headerName, String channel) {
        List<StatementNode> statements = new ArrayList<>();
        statements.add(NodeParser.parseStatement(String.format(
                "string|error eventTypeResult = request.getHeader(\"%s\");", headerName)));
        statements.add(NodeParser.parseStatement(
                "if eventTypeResult is error { " + rejectBadRequest(channel) + " }"));
        statements.add(NodeParser.parseStatement("string eventType = eventTypeResult;"));
        return statements;
    }
}
