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
import io.ballerina.runtime.observability.tracer.BSpan;

import java.util.Map;

/**
 * The observer context of one remote function call. It is put on the strand unstarted, so the runtime starts the
 * remote function's observation with it: its tags label the span and the runtime's metrics, and its parent's span
 * becomes the span's parent. Tags that must not label metrics are added to the span only.
 */
public class HandlerObserverContext extends ObserverContext {

    private static final System.Logger LOG = System.getLogger(HandlerObserverContext.class.getName());

    private final Map<String, String> spanTags;

    /**
     * Creates the context.
     *
     * @param parent      the current context, or {@code null} for a root span
     * @param runtimeTags tags for the span and the runtime's metrics
     * @param spanTags    tags for the span only
     */
    public HandlerObserverContext(ObserverContext parent, Map<String, String> runtimeTags,
                                  Map<String, String> spanTags) {
        setParent(parent);
        runtimeTags.forEach(this::addTag);
        this.spanTags = Map.copyOf(spanTags);
    }

    /**
     * The tags put on the span only.
     *
     * @return the tags
     */
    public Map<String, String> getSpanTags() {
        return spanTags;
    }

    @Override
    public void setSpan(BSpan span) {
        super.setSpan(span);
        try {
            if (span != null) {
                span.addTags(spanTags);
            }
        } catch (Throwable t) {
            LOG.log(System.Logger.Level.DEBUG, "Failed to tag an event handler span", t);
        }
    }
}
