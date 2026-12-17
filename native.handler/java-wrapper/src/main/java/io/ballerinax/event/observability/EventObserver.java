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

import io.ballerina.runtime.api.Environment;
import io.ballerina.runtime.api.values.BArray;
import io.ballerina.runtime.api.values.BError;
import io.ballerina.runtime.api.values.BObject;
import io.ballerina.runtime.api.values.BString;
import io.ballerina.runtime.observability.ObserveUtils;
import io.ballerina.runtime.observability.ObserverContext;
import io.ballerina.runtime.observability.tracer.BSpan;
import io.ballerinax.event.NativeHttpToEventAdaptor;

import java.net.InetAddress;
import java.util.Map;

/**
 * The entry points of {@code NativeHandler} that observe events. Only the observation is skipped when there is no
 * config or observability is off, and only the observation is guarded: binding and invoking in
 * {@link #handleEvent} always run and return their errors unchanged.
 */
public final class EventObserver {

    private static final System.Logger LOG = System.getLogger(EventObserver.class.getName());
    private static final String CONFIG_KEY = "observability";
    private static final double NANOS_PER_SECOND = 1_000_000_000.0;

    private EventObserver() {
    }

    // Resolved once, when the first handler with settings is created while observability is on (otherwise on first
    // use), so the lookup does not delay a request; safely published by class initialisation. A failed lookup
    // leaves the host tag out.
    private static final class HostHolder {
        static final String VALUE = resolve();

        private static String resolve() {
            try {
                return InetAddress.getLocalHost().getHostName();
            } catch (Throwable t) {
                return null;
            }
        }

        static void load() {
            // Calling this runs the class initialiser, which resolves the host
        }
    }

    /**
     * Stores the handler's observability settings.
     *
     * @param handler the handler
     * @param config  the {@code ObservabilityConfig} value, or {@code null}
     */
    public static void init(BObject handler, Object config) {
        try {
            if (config != null) {
                handler.addNativeData(CONFIG_KEY, HandlerConfig.from(HandlerConfig.map(config)));
                if (ObserveUtils.isObservabilityEnabled()) {
                    HostHolder.load();
                }
            }
        } catch (Throwable t) {
            LOG.log(System.Logger.Level.DEBUG, "Failed to read the event observability settings", t);
        }
    }

    /**
     * Whether the handler records anything now.
     *
     * @param handler the handler
     * @return {@code true} when it has settings and metrics or tracing is on
     */
    public static boolean isObserving(BObject handler) {
        return config(handler) != null && (ObserveUtils.isMetricsEnabled() || ObserveUtils.isTracingEnabled());
    }

    /**
     * Records a request that arrived.
     *
     * @param env     the environment of the request's strand
     * @param handler the handler
     * @param channel the served channel path
     * @param size    the body size in bytes, or {@code null} when unknown
     */
    public static void requestReceived(Environment env, BObject handler, BString channel, Object size) {
        HandlerConfig config = config(handler);
        if (config == null) {
            return;
        }
        try {
            String template = EventTags.template(config.basePath(), channel.getValue());
            ObserverContext context = ObserveUtils.getObserverContextOfCurrentFrame(env);
            if (context != null) {
                EventTags.runtimeTags(config, template, HostHolder.VALUE).forEach(context::addTag);
                if (size instanceof Long bytes) {
                    tagSpan(context, Map.of(EventTags.TAG_EVENT_SIZE, bytes.toString()));
                }
            }
            if (ObserveUtils.isMetricsEnabled() && size instanceof Long bytes && bytes > 0) {
                EventMetrics.countBytes(EventTags.bytesInbound(config, template), bytes);
            }
        } catch (Throwable t) {
            LOG.log(System.Logger.Level.DEBUG, "Failed to record an arrived request", t);
        }
    }

    /**
     * Records a request refused before any event in it was read.
     *
     * @param handler    the handler
     * @param channel    the served channel path
     * @param reason     why it was refused
     * @param statusCode the status code
     * @param ackResult  the result of sending the response
     */
    public static void requestRejected(BObject handler, BString channel, BString reason, long statusCode,
                                       Object ackResult) {
        HandlerConfig config = config(handler);
        if (config == null || !ObserveUtils.isMetricsEnabled()) {
            return;
        }
        try {
            String template = EventTags.template(config.basePath(), channel.getValue());
            String eventType = config.channel(channel.getValue()).eventType();
            EventMetrics.countEvent(EventTags.eventTotal(config, template, EventTags.STAGE_RECEIVED,
                    EventTags.OUTCOME_SKIPPED, reason.getValue(), EventTags.NONE, eventType));
            settled(config, template, eventType, statusCode, ackResult instanceof BError);
        } catch (Throwable t) {
            LOG.log(System.Logger.Level.DEBUG, "Failed to record a rejected request", t);
        }
    }

    /**
     * Records the acknowledgement of a request.
     *
     * @param env         the environment of the request's strand
     * @param handler     the handler
     * @param channel     the served channel path
     * @param identifiers the identifier of each event in the request
     * @param ackResult   the result of sending the response
     */
    public static void requestAcknowledged(Environment env, BObject handler, BString channel, BArray identifiers,
                                           Object ackResult) {
        HandlerConfig config = config(handler);
        if (config == null) {
            return;
        }
        try {
            ObserverContext context = ObserveUtils.getObserverContextOfCurrentFrame(env);
            // Only a request that carries more than one event is a batch, as in the Kafka connector
            if (context != null && identifiers.size() > 1) {
                tagSpan(context, Map.of(EventTags.TAG_EVENT_BATCH_SIZE, Long.toString(identifiers.size())));
            }
            if (!ObserveUtils.isMetricsEnabled()) {
                return;
            }
            String template = EventTags.template(config.basePath(), channel.getValue());
            HandlerConfig.ChannelConfig channelConfig = config.channel(channel.getValue());
            boolean ackFailed = ackResult instanceof BError;
            for (int i = 0; i < identifiers.size(); i++) {
                String identifier = identifiers.getBString(i).getValue();
                String eventType = channelConfig.eventTypeOf(identifier);
                settled(config, template, eventType, 200, ackFailed);
                if (ackFailed) {
                    // The response failed, so the dispatcher returns before the event reaches a handler
                    EventMetrics.countEvent(EventTags.eventTotal(config, template, EventTags.STAGE_RECEIVED,
                            EventTags.OUTCOME_SKIPPED, EventTags.REASON_ACK_FAILED, EventTags.NONE, eventType));
                    continue;
                }
                String confirmed = channelConfig.confirmations().get(identifier);
                if (confirmed != null) {
                    EventMetrics.countEvent(EventTags.eventTotal(config, template, EventTags.STAGE_CONFIRMED,
                            confirmed, EventTags.NONE, EventTags.NONE, eventType));
                }
            }
        } catch (Throwable t) {
            LOG.log(System.Logger.Level.DEBUG, "Failed to record an acknowledged request", t);
        }
    }

    /**
     * Records an event that does not reach a handler.
     *
     * @param handler    the handler
     * @param channel    the served channel path
     * @param identifier the event identifier
     * @param reason     why it was skipped
     */
    public static void eventSkipped(BObject handler, BString channel, BString identifier, BString reason) {
        HandlerConfig config = config(handler);
        if (config == null || !ObserveUtils.isMetricsEnabled()) {
            return;
        }
        try {
            String template = EventTags.template(config.basePath(), channel.getValue());
            String eventType = config.channel(channel.getValue()).eventTypeOf(identifier.getValue());
            EventMetrics.countEvent(EventTags.eventTotal(config, template, EventTags.STAGE_RECEIVED,
                    EventTags.OUTCOME_SKIPPED, reason.getValue(), EventTags.NONE, eventType));
        } catch (Throwable t) {
            LOG.log(System.Logger.Level.DEBUG, "Failed to record a skipped event", t);
        }
    }

    /**
     * Binds the payload and calls the remote function, observing both.
     *
     * @param env           the environment of the calling strand
     * @param handler       the handler
     * @param channel       the served channel path
     * @param identifier    the event identifier
     * @param serviceObj    the attached service
     * @param eventFunction the remote function
     * @param payload       the event payload
     * @return the binding error, or the remote function's result
     */
    public static Object handleEvent(Environment env, BObject handler, BString channel, BString identifier,
                                     BObject serviceObj, BString eventFunction, Object payload) {
        Dispatch dispatch = Dispatch.of(config(handler), channel, identifier, eventFunction);
        long startNanos = System.nanoTime();
        Object bound = NativeHttpToEventAdaptor.bindEventPayload(env, serviceObj, eventFunction, payload);
        if (dispatch != null) {
            dispatch.bound(bound instanceof BError error ? error : null, startNanos);
        }
        if (bound instanceof BError) {
            return bound;
        }
        if (dispatch != null) {
            dispatch.beforeInvoke(env, payload);
        }
        try {
            return NativeHttpToEventAdaptor.invoke(env, bound, eventFunction, serviceObj);
        } finally {
            if (dispatch != null) {
                dispatch.afterInvoke(env);
            }
        }
    }

    private static void settled(HandlerConfig config, String template, String eventType, long statusCode,
                                boolean ackFailed) {
        // A response that could not be sent leaves the event with the provider, which sends it again
        String outcome = ackFailed ? EventTags.OUTCOME_RELEASED : EventTags.settledOutcome(statusCode);
        String reason = ackFailed ? EventTags.REASON_ACK_FAILED : EventTags.NONE;
        EventMetrics.countEvent(EventTags.eventTotal(config, template, EventTags.STAGE_SETTLED, outcome, reason,
                EventTags.NONE, eventType));
    }

    private static void tagSpan(ObserverContext context, Map<String, String> tags) {
        if (!ObserveUtils.isTracingEnabled()) {
            return;
        }
        BSpan span = context.getSpan();
        if (span != null) {
            span.addTags(tags);
        }
    }

    private static HandlerConfig config(BObject handler) {
        if (!ObserveUtils.isObservabilityEnabled()) {
            return null;
        }
        Object config = handler.getNativeData(CONFIG_KEY);
        return config instanceof HandlerConfig handlerConfig ? handlerConfig : null;
    }

    /**
     * The observation of one {@code handleEvent} call.
     */
    private static final class Dispatch {

        private final HandlerConfig config;
        private final String template;
        private final String handlerName;
        private final String eventType;
        private final HandlerConfig.ChannelConfig channelConfig;
        private boolean inflight;
        private boolean installed;
        private ObserverContext previous;

        private Dispatch(HandlerConfig config, String channel, String identifier, String handlerName) {
            this.config = config;
            this.template = EventTags.template(config.basePath(), channel);
            this.handlerName = handlerName;
            this.channelConfig = config.channel(channel);
            this.eventType = channelConfig.eventTypeOf(identifier);
        }

        static Dispatch of(HandlerConfig config, BString channel, BString identifier, BString eventFunction) {
            if (config == null) {
                return null;
            }
            try {
                return new Dispatch(config, channel.getValue(), identifier.getValue(), eventFunction.getValue());
            } catch (Throwable t) {
                LOG.log(System.Logger.Level.DEBUG, "Failed to start observing an event", t);
                return null;
            }
        }

        void bound(BError error, long startNanos) {
            if (!ObserveUtils.isMetricsEnabled()) {
                return;
            }
            try {
                double seconds = (System.nanoTime() - startNanos) / NANOS_PER_SECOND;
                EventMetrics.recordDatabinding(
                        EventTags.databinding(config, template, handlerName, EventTags.errorType(error)), seconds);
                EventMetrics.countEvent(EventTags.eventTotal(config, template, EventTags.STAGE_RECEIVED,
                        error == null ? EventTags.OUTCOME_SUCCESS : EventTags.OUTCOME_SKIPPED,
                        error == null ? EventTags.NONE : EventTags.REASON_VALIDATION_FAILED, handlerName,
                        eventType));
            } catch (Throwable t) {
                LOG.log(System.Logger.Level.DEBUG, "Failed to record an event binding", t);
            }
        }

        void beforeInvoke(Environment env, Object payload) {
            try {
                if (ObserveUtils.isMetricsEnabled()) {
                    EventMetrics.changeInflight(EventTags.inflight(config, template), true);
                    inflight = true;
                }
            } catch (Throwable t) {
                LOG.log(System.Logger.Level.DEBUG, "Failed to record an event in flight", t);
            }
            try {
                Map<String, String> spanTags = EventTags.handlerSpanTags(config, template, handlerName, eventType);
                String eventId = EventTags.field(payload, channelConfig.eventIdField());
                if (eventId != null) {
                    spanTags.put(EventTags.TAG_EVENT_ID, eventId);
                }
                String created = channelConfig.createdField() == null ? null : EventTags.createdMillis(
                        EventTags.rawField(payload, channelConfig.createdField()), channelConfig.createdFormat());
                if (created != null) {
                    spanTags.put(EventTags.TAG_EVENT_CREATED, created);
                }
                previous = ObserveUtils.getObserverContextOfCurrentFrame(env);
                HandlerObserverContext context = new HandlerObserverContext(previous,
                        EventTags.runtimeTags(config, template, HostHolder.VALUE), spanTags);
                ObserveUtils.setObserverContextToCurrentFrame(env, context);
                installed = true;
            } catch (Throwable t) {
                LOG.log(System.Logger.Level.DEBUG, "Failed to start tracing an event", t);
            }
        }

        void afterInvoke(Environment env) {
            try {
                if (installed) {
                    ObserveUtils.setObserverContextToCurrentFrame(env, previous);
                }
            } catch (Throwable t) {
                LOG.log(System.Logger.Level.DEBUG, "Failed to restore the observer context", t);
            }
            try {
                if (inflight) {
                    EventMetrics.changeInflight(EventTags.inflight(config, template), false);
                }
            } catch (Throwable t) {
                LOG.log(System.Logger.Level.DEBUG, "Failed to record an event no longer in flight", t);
            }
        }
    }
}
