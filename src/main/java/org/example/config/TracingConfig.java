package org.example.config;

import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * AI Agent 全链路可观测性配置
 *
 * <p>基于 OpenTelemetry + Micrometer Tracing 实现，链路数据通过 OTLP 导出到 Langfuse。
 */
@Configuration
@ConditionalOnProperty(name = "management.tracing.enabled", havingValue = "true", matchIfMissing = true)
public class TracingConfig {

    private static final Logger log = LoggerFactory.getLogger(TracingConfig.class);

    @Bean
    @ConditionalOnBean(Tracer.class)
    public AgentTracingHelper agentTracingHelper(Tracer tracer, ObservationRegistry observationRegistry) {
        return new AgentTracingHelper(tracer, observationRegistry);
    }

    public static class AgentTracingHelper {

        private final Tracer tracer;
        private final ObservationRegistry observationRegistry;

        AgentTracingHelper(Tracer tracer, ObservationRegistry observationRegistry) {
            this.tracer = tracer;
            this.observationRegistry = observationRegistry;
        }

        public AgentSpan startAgentStep(String spanName, String agentName, String input) {
            Span span = tracer.spanBuilder()
                    .name(spanName)
                    .tag("agent.name", agentName)
                    .tag("agent.input", truncate(input, 500))
                    .start();

            log.debug("[Tracing] 开始: {} | agent={}", spanName, agentName);
            return new AgentSpan(span, spanName, System.currentTimeMillis());
        }

        public static class AgentSpan implements AutoCloseable {
            private final Span span;
            private final String spanName;
            private final long startMs;

            AgentSpan(Span span, String spanName, long startMs) {
                this.span = span;
                this.spanName = spanName;
                this.startMs = startMs;
            }

            public void tag(String key, String value) {
                span.tag(key, value);
            }

            public void error(String message) {
                span.error(new RuntimeException(message));
            }

            @Override
            public void close() {
                long duration = System.currentTimeMillis() - startMs;
                span.tag("agent.duration.ms", String.valueOf(duration));
                span.end();
                log.debug("[Tracing] 结束: {} | 耗时={}ms", spanName, duration);
            }
        }

        private static String truncate(String text, int maxLen) {
            if (text == null) return "";
            return text.length() <= maxLen ? text : text.substring(0, maxLen) + "...";
        }
    }
}
