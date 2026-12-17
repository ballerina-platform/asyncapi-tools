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

import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import io.ballerina.asyncapi.core.AsyncApiParser;
import io.ballerina.asyncapi.generator.GeneratorException;
import io.ballerina.asyncapi.generator.http.model.ChannelObservability;
import io.ballerina.asyncapi.generator.http.model.ObservabilityConfig;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Tests reading {@code x-ballerina-observability}.
 */
public class ObservabilityExtractorTest {

    // Two channels; the document's, the channels' and the messages' extensions are filled in per test
    private static final String SPEC = """
            asyncapi: 3.0.0
            info: {title: T, version: '1'}
            %s
            channels:
              callStatus:
                address: callStatus
                %s
                messages:
                  completed:
                    x-ballerina-event-type: completed
                    %s
                    payload: {type: object, properties: {CallStatus: {type: string}}}
                  ringing:
                    x-ballerina-event-type: ringing
                    payload: {type: object, properties: {CallStatus: {type: string}}}
              smsStatus:
                address: smsStatus
                %s
                messages:
                  delivered:
                    x-ballerina-event-type: delivered
                    %s
                    payload: {type: object, properties: {MessageStatus: {type: string}}}
            operations:
              onCallStatus:
                action: receive
                channel: {$ref: '#/channels/callStatus'}
                messages:
                  - {$ref: '#/channels/callStatus/messages/completed'}
                  - {$ref: '#/channels/callStatus/messages/ringing'}
              onSmsStatus:
                action: receive
                channel: {$ref: '#/channels/smsStatus'}
                messages: [{$ref: '#/channels/smsStatus/messages/delivered'}]
            """;

    private static ObservabilityConfig extract(String document, String call, String completed, String sms,
                                               String delivered, boolean perChannel, String packageName)
            throws Exception {
        String yaml = String.format(SPEC, document, call, completed, sms, delivered);
        String json = new YAMLMapper().readTree(yaml).toString();
        return new ObservabilityExtractor(AsyncApiParser.parseFromJsonString(json)).extract(perChannel, packageName);
    }

    private static void assertRejected(String document, String call, String completed, String expected)
            throws Exception {
        try {
            extract(document, call, completed, "", "", true, "x.trigger");
            Assert.fail("Expected the extension to be rejected");
        } catch (GeneratorException e) {
            Assert.assertTrue(e.getMessage().contains(expected), e.getMessage());
        }
    }

    @Test
    public void testDefaultsWithoutTheExtension() throws Exception {
        ObservabilityConfig config = extract("", "", "", "", "", true, "twilio.trigger");
        Assert.assertEquals(config.module(), "twilio.trigger");
        Assert.assertEquals(config.defaults(),
                new ChannelObservability("notification", Map.of(), Map.of(), null, null, "epoch_millis"));
        Assert.assertEquals(config.channels().keySet().stream().toList(), java.util.List.of("callStatus",
                "smsStatus"));
        Assert.assertEquals(config.channels().get("callStatus").eventType(), "notification");
        Assert.assertTrue(config.channels().get("callStatus").eventTypes().isEmpty());
    }

    @Test
    public void testChannelAndMessageValuesOverrideTheDocument() throws Exception {
        ObservabilityConfig config = extract(
                "x-ballerina-observability: {module: twilio.trigger, eventType: message, eventId: Sid}",
                "x-ballerina-observability: {eventId: CallSid, created: {field: Timestamp, format: rfc5322}}",
                "x-ballerina-observability: {eventType: update, confirmed: delivered}",
                "x-ballerina-observability: {eventType: notification}",
                "x-ballerina-observability: {confirmed: delivered}",
                true, "ignored.package");
        Assert.assertEquals(config.module(), "twilio.trigger", "the document's module wins over the package");
        Assert.assertEquals(config.channels().get("callStatus"), new ChannelObservability("message",
                Map.of("completed", "update"), Map.of("completed", "delivered"), "CallSid", "Timestamp", "rfc5322"));
        Assert.assertEquals(config.channels().get("smsStatus"), new ChannelObservability("notification",
                Map.of(), Map.of("delivered", "delivered"), "Sid", null, "epoch_millis"));
        Assert.assertEquals(config.defaults().eventType(), "message");
    }

    @Test
    public void testChannelsServedByTheRootResourceAreMerged() throws Exception {
        // HubSpot: every channel is served by `post .`, so they share the "" entry
        ObservabilityConfig config = extract(
                "x-ballerina-observability: {eventId: eventId, created: {field: occurredAt}}",
                "x-ballerina-observability: {eventType: create}", "", "x-ballerina-observability: {eventType: update}",
                "", false, "hubspot.trigger");
        Assert.assertEquals(config.channels().keySet().stream().toList(), java.util.List.of(""));
        ChannelObservability root = config.channels().get("");
        // The channels disagree on the default, so unknown events get the document's
        Assert.assertEquals(root.eventType(), "notification");
        Assert.assertEquals(root.eventTypes(), Map.of("completed", "create", "ringing", "create",
                "delivered", "update"));
        Assert.assertEquals(root.eventIdField(), "eventId");
        Assert.assertEquals(root.createdField(), "occurredAt");
        Assert.assertEquals(root.createdFormat(), "epoch_millis");
    }

    @Test
    public void testConflictingChannelsOnOnePathAreRejected() throws Exception {
        try {
            extract("", "x-ballerina-observability: {eventId: CallSid}", "",
                    "x-ballerina-observability: {eventId: MessageSid}", "", false, "x.trigger");
            Assert.fail("Expected the conflict to be rejected");
        } catch (GeneratorException e) {
            Assert.assertTrue(e.getMessage().contains("must agree"), e.getMessage());
        }
    }

    @Test
    public void testValuesOutsideTheDesignAreRejected() throws Exception {
        assertRejected("", "", "x-ballerina-observability: {eventType: none}", "eventType on message 'completed'");
        assertRejected("", "", "x-ballerina-observability: {confirmed: sent}", "it must be one of");
        assertRejected("", "x-ballerina-observability: {created: {field: Timestamp, format: iso}}", "",
                "format");
        assertRejected("", "x-ballerina-observability: {created: Timestamp}", "", "must be an object");
        assertRejected("", "x-ballerina-observability: {created: {format: rfc3339}}", "", "needs a field");
        assertRejected("", "x-ballerina-observability: {module: x}", "", "unknown key 'module'");
        assertRejected("x-ballerina-observability: {handlerName: x}", "", "", "unknown key 'handlerName'");
        assertRejected("x-ballerina-observability: {module: ''}", "", "", "non-empty string");
        assertRejected("x-ballerina-observability: [module]", "", "", "must be an object");
    }

    @Test
    public void testModuleIsRequiredWithoutAPackage() throws Exception {
        try {
            extract("", "", "", "", "", true, null);
            Assert.fail("Expected a missing module to be rejected");
        } catch (GeneratorException e) {
            Assert.assertTrue(e.getMessage().contains("x-ballerina-observability.module"), e.getMessage());
        }
    }

    @Test
    public void testPackageNameIsReadFromBallerinaToml() throws Exception {
        Path dir = Files.createTempDirectory("observability-toml");
        try {
            Assert.assertNull(ObservabilityExtractor.packageName(dir));
            Files.writeString(dir.resolve("Ballerina.toml"), """
                    [build-options]
                    name = "not-this"

                    [package] # the package
                    org = "ballerinax"
                    name = "twilio.trigger"
                    version = "1.1.0"
                    """);
            Assert.assertEquals(ObservabilityExtractor.packageName(dir), "twilio.trigger");
            Assert.assertNull(ObservabilityExtractor.packageName(null));

            // A TOML literal string, in single quotes, names the package too
            Files.writeString(dir.resolve("Ballerina.toml"), """
                    [package]
                    org = 'ballerinax'
                    name = 'stripe.trigger' # the package
                    """);
            Assert.assertEquals(ObservabilityExtractor.packageName(dir), "stripe.trigger");
        } finally {
            Files.deleteIfExists(dir.resolve("Ballerina.toml"));
            Files.deleteIfExists(dir);
        }
    }
}
