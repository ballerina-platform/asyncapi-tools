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

import io.ballerina.asyncapi.generator.http.extractor.EventIdentifierExtractor;
import io.ballerina.asyncapi.generator.http.model.EventIdentifierConfig;
import io.ballerina.asyncapi.generator.http.model.HttpRemoteFunction;
import io.ballerina.asyncapi.generator.http.model.HttpServiceType;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.List;
import java.util.Optional;

/**
 * Tests that a composite event is acknowledged under the identifier {@code matchRemoteFunc} dispatches it with:
 * the service types are tried in order, and the first clause that matches wins.
 */
public class GeneratePostResourceFunctionNodeTest {

    private static final EventIdentifierConfig COMPOSITE = new EventIdentifierConfig(
            EventIdentifierExtractor.X_BALLERINA_EVENT_TYPE_COMPOSITE, "X-Event", "action");

    private static HttpRemoteFunction bare(String name) {
        return new HttpRemoteFunction(name, "GenericEvent", true, null);
    }

    private static HttpRemoteFunction composite(String name) {
        return new HttpRemoteFunction(name, "GenericEvent", false, null);
    }

    // Group 1 has the bare a_b; group 2 the composite a_b_c and the bare a. Event type a_b with action c is
    // dispatched to group 1's a_b, which is tried before group 2's a_b_c.
    private static final List<HttpServiceType> GROUPS = List.of(
            new HttpServiceType("FirstService", List.of(bare("a_b"))),
            new HttpServiceType("SecondService", List.of(composite("a_b_c"), bare("a"))));

    private static final String GROUPS_ACK = "((eventType is \"a_b\") || (eventType is \"a\" && eventIdentifier"
            + " !is \"a_b_c\")) ? eventType : eventIdentifier";

    private static GeneratePostResourceFunctionNode node(List<HttpServiceType> serviceTypes, boolean batched) {
        return new GeneratePostResourceFunctionNode(COMPOSITE, Optional.empty(), batched)
                .withServiceTypes(serviceTypes);
    }

    @Test
    public void testAnEarlierBareEventTypeIsNotOverriddenByALaterComposite() {
        Assert.assertEquals(node(GROUPS, false).compositeAckIdentifier("eventIdentifier"), GROUPS_ACK);
    }

    @Test
    public void testACompositeOfTheSameOrAnEarlierGroupIsTriedFirst() {
        // The composite a_b_c is tried before the bare a_b of the same group and of a later group
        List<HttpServiceType> groups = List.of(
                new HttpServiceType("FirstService", List.of(composite("a_b_c"), bare("a_b"))),
                new HttpServiceType("SecondService", List.of(bare("a"), bare("a_b"))));
        Assert.assertEquals(node(groups, false).compositeAckIdentifier("eventIdentifier"),
                "((eventType is \"a_b\" && eventIdentifier !is \"a_b_c\") || (eventType is \"a\" && eventIdentifier"
                        + " !is \"a_b_c\")) ? eventType : eventIdentifier");
    }

    @Test
    public void testOneGroupKeepsASingleCondition() {
        List<HttpServiceType> groups = List.of(
                new HttpServiceType("Service", List.of(composite("a_x"), bare("a"), composite("b_y"))));
        Assert.assertEquals(node(groups, false).compositeAckIdentifier("eventIdentifier"),
                "(eventType is \"a\" && eventIdentifier !is \"a_x\") ? eventType : eventIdentifier");
    }

    @Test
    public void testOnlyCompositesUseTheCompositeIdentifier() {
        List<HttpServiceType> groups = List.of(new HttpServiceType("Service", List.of(composite("a_x"))));
        Assert.assertEquals(node(groups, false).compositeAckIdentifier("eventIdentifier"), "eventIdentifier");
    }

    @Test
    public void testSingleAndBatchedRequestsAreAcknowledgedInDispatchOrder() throws Exception {
        String single = node(GROUPS, false).generate().toString();
        Assert.assertTrue(single.contains("self.nativeHandler.requestAcknowledged(\"\", [" + GROUPS_ACK
                + "], ackResult);"), single);

        String batched = node(GROUPS, true).generate().toString();
        Assert.assertTrue(batched.contains("select " + GROUPS_ACK + ";"), batched);
    }
}
