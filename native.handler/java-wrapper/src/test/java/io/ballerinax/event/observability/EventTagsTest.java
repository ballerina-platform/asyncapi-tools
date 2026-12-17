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

import io.ballerina.runtime.observability.ObserverContext;
import io.ballerina.runtime.observability.metrics.Tag;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static io.ballerina.runtime.api.utils.StringUtils.fromString;

/**
 * Tests the tag sets against the event-integration observability design, and the value helpers.
 */
public class EventTagsTest {

    private static final Set<String> IDENTITY = Set.of("module", "protocol", "type", "server.address",
            "server.port", "destination.template", "destination.kind");
    // Event-scoped values go on spans only
    private static final Set<String> SPAN_ONLY = Set.of("event.id", "event.created", "event.size",
            "event.batch_size", "event.correlation_id", "event.position", "event.key", "event.redelivery_count");

    private static final HandlerConfig CONFIG = new HandlerConfig("twilio.trigger", "localhost", "8090", "hooks",
            HandlerConfig.ChannelConfig.DEFAULT, Map.of("callStatus", new HandlerConfig.ChannelConfig(
                    "notification", Map.of("created", "create"), Map.of("completed", "delivered"), "CallSid",
                    "Timestamp", "rfc5322")));

    @Test
    public void eventTotalCarriesTheDesignTags() {
        Set<Tag> tags = EventTags.eventTotal(CONFIG, "/hooks/callStatus", "received", "success", "none",
                "onCompleted", "notification");
        Assert.assertEquals(keys(tags), union(IDENTITY, Set.of("consumer.group", "destination.partition",
                "event.stage", "event.outcome", "event.outcome_reason", "handler.name", "event.type",
                "event.backfill")));
        Assert.assertTrue(tags.contains(Tag.of("protocol", "http_webhook")));
        Assert.assertTrue(tags.contains(Tag.of("type", "listener")));
        Assert.assertTrue(tags.contains(Tag.of("destination.kind", "endpoint")));
        Assert.assertTrue(tags.contains(Tag.of("consumer.group", "none")));
        Assert.assertTrue(tags.contains(Tag.of("destination.partition", "none")));
        Assert.assertTrue(tags.contains(Tag.of("event.backfill", "none")));
    }

    @Test
    public void otherMetricsCarryTheDesignTags() {
        Assert.assertEquals(keys(EventTags.bytesInbound(CONFIG, "/t")), union(IDENTITY, Set.of("direction")));
        Assert.assertEquals(keys(EventTags.databinding(CONFIG, "/t", "onEvent", "none")),
                union(IDENTITY, Set.of("handler.name", "error.type")));
        Assert.assertEquals(keys(EventTags.inflight(CONFIG, "/t")),
                union(IDENTITY, Set.of("inprogress.kind", "consumer.group", "destination.partition")));
        Assert.assertTrue(EventTags.inflight(CONFIG, "/t").contains(Tag.of("inprogress.kind", "inflight")));
        for (Set<Tag> tags : java.util.List.of(EventTags.bytesInbound(CONFIG, "/t"),
                EventTags.databinding(CONFIG, "/t", "onEvent", "none"), EventTags.inflight(CONFIG, "/t"),
                EventTags.eventTotal(CONFIG, "/t", "settled", "accepted", "none", "none", "notification"))) {
            Assert.assertTrue(keys(tags).stream().noneMatch(SPAN_ONLY::contains), keys(tags).toString());
        }
    }

    @Test
    public void runtimeTagsAreLimitedToTheFiveRuntimeKeys() {
        Assert.assertEquals(EventTags.runtimeTags(CONFIG, "/t", "myhost").keySet(),
                Set.of("module", "protocol", "type", "destination.template", "host"));
        // A host that cannot be resolved is left out
        Assert.assertEquals(EventTags.runtimeTags(CONFIG, "/t", null).keySet(),
                Set.of("module", "protocol", "type", "destination.template"));
    }

    @Test
    public void handlerSpanTags() {
        Map<String, String> tags = EventTags.handlerSpanTags(CONFIG, "/hooks/callStatus", "onCompleted",
                "notification");
        Assert.assertEquals(tags, Map.of("handler.name", "onCompleted", "event.type", "notification",
                "destination.kind", "endpoint", "destination.name", "/hooks/callStatus",
                "server.address", "localhost", "server.port", "8090"));
    }

    @Test
    public void templateJoinsTheNonEmptyParts() {
        Assert.assertEquals(EventTags.template("", ""), "/");
        Assert.assertEquals(EventTags.template("", "callStatus"), "/callStatus");
        Assert.assertEquals(EventTags.template("twilio", "callStatus"), "/twilio/callStatus");
        Assert.assertEquals(EventTags.template("/a/b/", ""), "/a/b");
        Assert.assertEquals(EventTags.template(null, "x/y"), "/x/y");
    }

    @Test
    public void createdParsesEachFormat() {
        Assert.assertEquals(EventTags.createdMillis(1700000000123L, "epoch_millis"), "1700000000123");
        Assert.assertEquals(EventTags.createdMillis(fromString("1700000000123"), "epoch_millis"), "1700000000123");
        Assert.assertEquals(EventTags.createdMillis(1700000000L, "epoch_seconds"), "1700000000000");
        Assert.assertEquals(EventTags.createdMillis(fromString("1700000000.5"), "epoch_seconds"), "1700000000500");
        Assert.assertEquals(EventTags.createdMillis(fromString("2023-11-14T22:13:20Z"), "rfc3339"), "1700000000000");
        Assert.assertEquals(EventTags.createdMillis(fromString("2023-11-14T23:13:20.250+01:00"), "rfc3339"),
                "1700000000250");
        Assert.assertEquals(EventTags.createdMillis(fromString("Tue, 14 Nov 2023 22:13:20 +0000"), "rfc5322"),
                "1700000000000");
        Assert.assertNull(EventTags.createdMillis(fromString("yesterday"), "rfc3339"));
        Assert.assertNull(EventTags.createdMillis(fromString("soon"), "epoch_millis"));
        Assert.assertNull(EventTags.createdMillis(null, "epoch_millis"));
    }

    @Test
    public void createdRfc5322IgnoresComments() {
        Assert.assertEquals(EventTags.createdMillis(fromString("Tue, 14 Nov 2023 22:13:20 +0000 (UTC)"), "rfc5322"),
                "1700000000000");
        Assert.assertEquals(EventTags.createdMillis(fromString("Tue, 14 Nov 2023 (a (nested) \\) comment) 22:13:20"
                + " +0000"), "rfc5322"), "1700000000000");
        Assert.assertNull(EventTags.createdMillis(fromString("Tue, 14 Nov 2023 22:13:20 +0000 (unclosed"),
                "rfc5322"));
        Assert.assertNull(EventTags.createdMillis(fromString("(UTC)"), "rfc5322"));
    }

    @Test
    public void errorTypeNamesTheError() {
        Assert.assertEquals(EventTags.errorType(null), "none");
        Assert.assertEquals(EventTags.errorType(new IllegalStateException("x")), "IllegalStateException");
        Assert.assertEquals(EventTags.errorType(new RuntimeException() { }), "_OTHER");
    }

    @Test
    public void settledOutcomeByStatus() {
        Assert.assertEquals(EventTags.settledOutcome(200), "accepted");
        Assert.assertEquals(EventTags.settledOutcome(204), "accepted");
        Assert.assertEquals(EventTags.settledOutcome(400), "rejected");
        Assert.assertEquals(EventTags.settledOutcome(401), "rejected");
        Assert.assertEquals(EventTags.settledOutcome(500), "released");
        Assert.assertEquals(EventTags.settledOutcome(503), "released");
    }

    @Test
    public void channelSettingsFallBackToTheDefaults() {
        Assert.assertEquals(CONFIG.channel("callStatus").eventTypeOf("created"), "create");
        Assert.assertEquals(CONFIG.channel("callStatus").eventTypeOf("ringing"), "notification");
        Assert.assertEquals(CONFIG.channel("other"), HandlerConfig.ChannelConfig.DEFAULT);
        Assert.assertEquals(HandlerConfig.serverAddress(" [::1] "), "::1");
        Assert.assertEquals(HandlerConfig.serverAddress("Example.COM"), "example.com");
        Assert.assertEquals(HandlerConfig.serverAddress(null), "none");
        Assert.assertEquals(HandlerConfig.serverPort(8090L), "8090");
        Assert.assertEquals(HandlerConfig.serverPort(0L), "none");
        Assert.assertEquals(HandlerConfig.serverPort(null), "none");
    }

    @Test
    public void handlerContextKeepsSpanTagsOffItsTags() {
        ObserverContext parent = new ObserverContext();
        HandlerObserverContext context = new HandlerObserverContext(parent,
                EventTags.runtimeTags(CONFIG, "/t", "myhost"),
                EventTags.handlerSpanTags(CONFIG, "/t", "onEvent", "notification"));
        Assert.assertSame(context.getParent(), parent);
        Assert.assertFalse(context.isStarted());
        Set<String> contextKeys = context.getAllTags().stream().map(Tag::getKey).collect(Collectors.toSet());
        Assert.assertEquals(contextKeys, Set.of("module", "protocol", "type", "destination.template", "host"));
        Assert.assertEquals(context.getSpanTags().get("handler.name"), "onEvent");
        Assert.assertNull(new HandlerObserverContext(null, Map.of(), Map.of()).getParent());
        // Without a span there is nothing to tag, and nothing fails
        context.setSpan(null);
        Assert.assertNull(context.getSpan());
    }

    private static Set<String> keys(Set<Tag> tags) {
        return tags.stream().map(Tag::getKey).collect(Collectors.toCollection(TreeSet::new));
    }

    private static Set<String> union(Set<String> first, Set<String> second) {
        Set<String> result = new TreeSet<>(first);
        result.addAll(second);
        return result;
    }
}
