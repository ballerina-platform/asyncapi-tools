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

import io.ballerina.runtime.observability.metrics.DefaultMetricRegistry;
import io.ballerina.runtime.observability.metrics.MetricId;
import io.ballerina.runtime.observability.metrics.StatisticConfig;
import io.ballerina.runtime.observability.metrics.Tag;

import java.time.Duration;
import java.util.Set;

/**
 * The {@code event_*} metrics. Instruments are looked up on every call: the registry only gets its real provider when
 * the observe module starts, so an instrument kept from before then would stay a no-op.
 */
public final class EventMetrics {

    public static final String EVENT_TOTAL = "event_total";
    public static final String EVENT_BYTES_TRANSFERRED = "event_bytes_transferred_total";
    public static final String EVENT_DATABINDING_DURATION = "event_databinding_duration_seconds";
    public static final String EVENT_INPROGRESS = "event_inprogress";

    private static final String EVENT_TOTAL_DESC = "Events finishing each stage of their lifecycle";
    private static final String EVENT_BYTES_TRANSFERRED_DESC = "Total payload bytes moved";
    private static final String EVENT_DATABINDING_DURATION_DESC =
            "Time taken to bind received payloads to the handler's type";
    private static final String EVENT_INPROGRESS_DESC = "Events taken from the source but not yet finished";

    private static final StatisticConfig DURATION_STATISTIC_CONFIG = StatisticConfig.builder()
            .percentiles(0.5, 0.75, 0.9, 0.95, 0.99)
            .expiry(Duration.ofMinutes(5))
            .buckets(10)
            .build();
    // A gauge built with no statistic config is emitted as one series; the default config emits twelve
    private static final StatisticConfig[] NO_STATISTICS = new StatisticConfig[0];

    private EventMetrics() {
    }

    static void countEvent(Set<Tag> tags) {
        DefaultMetricRegistry.getInstance().counter(new MetricId(EVENT_TOTAL, EVENT_TOTAL_DESC, tags)).increment(1);
    }

    static void countBytes(Set<Tag> tags, long bytes) {
        DefaultMetricRegistry.getInstance()
                .counter(new MetricId(EVENT_BYTES_TRANSFERRED, EVENT_BYTES_TRANSFERRED_DESC, tags)).increment(bytes);
    }

    static void recordDatabinding(Set<Tag> tags, double seconds) {
        DefaultMetricRegistry.getInstance().gauge(new MetricId(EVENT_DATABINDING_DURATION,
                EVENT_DATABINDING_DURATION_DESC, tags), DURATION_STATISTIC_CONFIG).setValue(seconds);
    }

    static void changeInflight(Set<Tag> tags, boolean increment) {
        var gauge = DefaultMetricRegistry.getInstance()
                .gauge(new MetricId(EVENT_INPROGRESS, EVENT_INPROGRESS_DESC, tags), NO_STATISTICS);
        if (increment) {
            gauge.increment();
        } else {
            gauge.decrement();
        }
    }
}
