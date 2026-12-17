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
package io.ballerina.asyncapi.generator.http;

import io.ballerina.asyncapi.generator.CodeGenOrchestrator;
import io.ballerina.asyncapi.generator.GeneratorException;
import io.ballerina.asyncapi.generator.Protocol;
import io.ballerina.asyncapi.generator.spi.SpecToCodeOptions;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Tests the observability calls a whole generated trigger makes, from definitions on disk.
 */
public class ObservabilityGenerationTest {

    private static Path spec(String name) throws Exception {
        return Path.of(Objects.requireNonNull(ObservabilityGenerationTest.class.getClassLoader()
                .getResource("specs/" + name)).toURI());
    }

    private static Path generate(String specName, String packageName) throws Exception {
        Path out = Files.createTempDirectory("observability-gen");
        CodeGenOrchestrator.specToCode(Protocol.HTTP, spec(specName), out,
                new SpecToCodeOptions.Builder().withPackageName(packageName).build());
        return out;
    }

    private static void delete(Path dir) throws IOException {
        try (Stream<Path> paths = Files.walk(dir)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    @Test
    public void testListenerPassesTheEndpointAndMetadataToEachDispatcher() throws Exception {
        Path out = generate("channel_identifiers.yaml", "twilio.trigger");
        try {
            String listener = Files.readString(out.resolve("listener.bal"));
            String dispatcher = Files.readString(out.resolve("dispatcher_service.bal"));

            Assert.assertTrue(listener.contains("string|error host = trap self.httpListener.getConfig().host;"),
                    listener);
            Assert.assertTrue(listener.contains("int|error port = trap self.httpListener.getPort();"), listener);
            Assert.assertTrue(listener.contains("{module: OBSERVABILITY_MODULE, host: self.observedHost, "
                    + "port: self.observedPort, basePath: path, defaults: EVENT_DEFAULTS, channels: EVENT_CHANNELS}"),
                    listener);
            Assert.assertTrue(dispatcher.contains("const OBSERVABILITY_MODULE = \"twilio.trigger\";"), dispatcher);
            Assert.assertTrue(dispatcher.contains("EVENT_CHANNELS = {\"callStatus\": {}, \"smsStatus\": {}"),
                    dispatcher);
        } finally {
            delete(out);
        }
    }

    @Test
    public void testFormBodiesReportUnreadableAndUnconvertibleForms() throws Exception {
        Path out = generate("form_bodies.yaml", "twilio.trigger");
        try {
            String dispatcher = Files.readString(out.resolve("dispatcher_service.bal"));

            Assert.assertTrue(dispatcher.contains("map<string>|error formParams = request.getFormParams();"),
                    dispatcher);
            Assert.assertTrue(dispatcher.contains("return formParams;"), dispatcher);
            Assert.assertTrue(dispatcher.contains("self.nativeHandler.requestRejected(\"\", \"validation_failed\", "
                    + "http:STATUS_BAD_REQUEST, ackResult);"), "an unconvertible field is a 400: " + dispatcher);
            Assert.assertTrue(dispatcher.contains("self.nativeHandler.requestRejected(\"\", verifyResult.message()"
                    + " is \"Unauthorized: Webhook Secret Not Configured\"|\"Unauthorized: Invalid Webhook Public Key\""
                    + " ? \"validation_failed\" : verifyResult.message().startsWith(\"Unauthorized:\")"
                    + " ? \"signature_invalid\" : \"validation_failed\", http:STATUS_UNAUTHORIZED, ackResult);"),
                    dispatcher);
        } finally {
            delete(out);
        }
    }

    @Test
    public void testHandshakeIsNotCounted() throws Exception {
        Path out = generate("handshake_post.yaml", "slack.trigger");
        try {
            String dispatcher = Files.readString(out.resolve("dispatcher_service.bal"));
            String received = "self.nativeHandler.requestReceived(\"\", request);";
            int payloadRead = dispatcher.indexOf("return payload;");
            int handshake = dispatcher.indexOf("check caller->respond(handshakeResponse);");

            Assert.assertTrue(payloadRead > 0 && handshake > payloadRead, dispatcher);
            Assert.assertFalse(dispatcher.substring(payloadRead, handshake).contains(received),
                    "a handshake is not reported: " + dispatcher);
            Assert.assertTrue(dispatcher.indexOf(received, handshake) > handshake,
                    "the request is reported once it is known not to be a handshake: " + dispatcher);
        } finally {
            delete(out);
        }
    }

    @Test
    public void testRejectionsBeforeABodyHandshakeAreReported() throws Exception {
        Path out = generate("handshake_post.yaml", "slack.trigger");
        try {
            String dispatcher = Files.readString(out.resolve("dispatcher_service.bal"));
            String received = "self.nativeHandler.requestReceived(\"\", request);";

            // A request whose signature does not verify is not a verified handshake: it is a rejected request
            int unauthorized = dispatcher.indexOf("if verifyResult is error {");
            int unauthorizedEnd = dispatcher.indexOf("return ackResult;", unauthorized);
            String unauthorizedBlock = dispatcher.substring(unauthorized, unauthorizedEnd);
            Assert.assertTrue(unauthorizedBlock.contains(received), dispatcher);
            Assert.assertTrue(unauthorizedBlock.indexOf(received)
                    < unauthorizedBlock.indexOf("self.nativeHandler.requestRejected("), dispatcher);
            Assert.assertTrue(unauthorizedBlock.contains("http:STATUS_UNAUTHORIZED, ackResult);"), dispatcher);

            int unreadable = dispatcher.indexOf("if payload is error {");
            String unreadableBlock = dispatcher.substring(unreadable, dispatcher.indexOf("return payload;"));
            Assert.assertTrue(unreadableBlock.contains(received), dispatcher);
            Assert.assertTrue(unreadableBlock.contains("self.nativeHandler.requestRejected(\"\", "
                    + "\"validation_failed\", http:STATUS_INTERNAL_SERVER_ERROR);"), dispatcher);
        } finally {
            delete(out);
        }
    }

    @Test
    public void testRejectionsWithoutAHandshakeAreNotReportedTwice() throws Exception {
        Path out = generate("form_bodies.yaml", "twilio.trigger");
        try {
            String dispatcher = Files.readString(out.resolve("dispatcher_service.bal"));
            String received = "requestReceived(";
            Assert.assertEquals(dispatcher.indexOf(received), dispatcher.lastIndexOf(received),
                    "the request is reported once, before the signature check: " + dispatcher);
        } finally {
            delete(out);
        }
    }

    @Test
    public void testFreeFormActionIsAcknowledgedUnderTheDispatchedIdentifier() throws Exception {
        Path out = generate("composite_free_form_action.yaml", "github.trigger");
        try {
            String dispatcher = Files.readString(out.resolve("dispatcher_service.bal"));
            // repository_dispatch is matched on its event type, and the composite repository_dispatch_custom is
            // tried before it, so the acknowledgement uses the identifier the event is dispatched and keyed under
            Assert.assertTrue(dispatcher.contains("self.nativeHandler.requestAcknowledged(\"\", [(eventType is "
                    + "\"repository_dispatch\" && eventIdentifier !is \"repository_dispatch_custom\") ? eventType"
                    + " : eventIdentifier], ackResult);"), dispatcher);
            Assert.assertTrue(dispatcher.contains("confirmations: {\"repository_dispatch\": \"delivered\"}"),
                    dispatcher);
            Assert.assertTrue(dispatcher.contains("match eventType {"), dispatcher);
        } finally {
            delete(out);
        }
    }

    @Test
    public void testFreeFormActionInABatchIsAcknowledgedUnderTheDispatchedIdentifier() throws Exception {
        Path out = generate("composite_free_form_action_batched.yaml", "github.trigger");
        try {
            String dispatcher = Files.readString(out.resolve("dispatcher_service.bal"));
            Assert.assertTrue(dispatcher.contains("select (eventType is \"repository_dispatch\" && eventIdentifier"
                    + " !is \"repository_dispatch_custom\") ? eventType : eventIdentifier;"), dispatcher);
        } finally {
            delete(out);
        }
    }

    @Test
    public void testCompositeWithoutFreeFormActionKeepsTheCompositeIdentifier() throws Exception {
        Path out = generate("github_webhook.json", "github.trigger");
        try {
            String dispatcher = Files.readString(out.resolve("dispatcher_service.bal"));
            Assert.assertTrue(dispatcher.contains("self.nativeHandler.requestAcknowledged(\"\", [eventIdentifier], "
                    + "ackResult);"), dispatcher);
        } finally {
            delete(out);
        }
    }

    @Test
    public void testObservabilityParameterDoesNotCollideWithAConfigField() throws Exception {
        Path out = generate("config_named_observability.yaml", "orders.trigger");
        try {
            String dispatcher = Files.readString(out.resolve("dispatcher_service.bal"));
            String listener = Files.readString(out.resolve("listener.bal"));
            // $config('observability') is a config field and an init parameter; the handler's settings get
            // another parameter name, so init has no duplicate parameter
            Assert.assertTrue(dispatcher.contains("string observability, handler:ObservabilityConfig _observability)"),
                    dispatcher);
            Assert.assertTrue(dispatcher.contains("self.observability = observability;"), dispatcher);
            Assert.assertTrue(dispatcher.contains("self.nativeHandler = new (_observability);"), dispatcher);
            Assert.assertTrue(listener.contains("self.listenerConfig.observability, {module: OBSERVABILITY_MODULE"),
                    listener);
        } finally {
            delete(out);
        }
    }

    @Test
    public void testModuleComesFromTheBallerinaTomlOfTheOutputDirectory() throws Exception {
        Path out = Files.createTempDirectory("observability-toml");
        try {
            Files.writeString(out.resolve("Ballerina.toml"),
                    "[package]\norg = \"ballerinax\"\nname = \"stripe.trigger\"\nversion = \"1.0.0\"\n");
            CodeGenOrchestrator.specToCode(Protocol.HTTP, spec("stripe.json"), out,
                    new SpecToCodeOptions.Builder().build());
            String dispatcher = Files.readString(out.resolve("dispatcher_service.bal"));
            Assert.assertTrue(dispatcher.contains("const OBSERVABILITY_MODULE = \"stripe.trigger\";"), dispatcher);
        } finally {
            delete(out);
        }
    }

    @Test
    public void testGenerationNeedsAModuleName() throws Exception {
        Path out = Files.createTempDirectory("observability-none");
        try {
            CodeGenOrchestrator.specToCode(Protocol.HTTP, spec("stripe.json"), out,
                    new SpecToCodeOptions.Builder().build());
            Assert.fail("Expected generation without a module name to fail");
        } catch (GeneratorException e) {
            Assert.assertTrue(e.getMessage().contains("x-ballerina-observability.module"), e.getMessage());
        } finally {
            delete(out);
        }
    }
}
