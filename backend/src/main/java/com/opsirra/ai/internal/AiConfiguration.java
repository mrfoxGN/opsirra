package com.opsirra.ai.internal;

import java.net.URI;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AiConfiguration.Settings.class)
class AiConfiguration {
    @ConfigurationProperties("opsirra.ai")
    record Settings(boolean enabled, @DefaultValue("ollama") String provider, String model,
                    @DefaultValue("http://127.0.0.1:11434") String url,
                    @DefaultValue("1000") int connectMs, @DefaultValue("30000") int deadlineMs,
                    @DefaultValue("4096") int inputChars, @DefaultValue("2048") int outputChars,
                    @DefaultValue("1") int concurrency, @DefaultValue("0") int retries,
                    @DefaultValue("http") String transport) {
        boolean valid() {
            if (!"ollama".equals(provider) || model == null ||
                    !model.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}:[a-zA-Z0-9._-]{1,48}") ||
                    model.contains("cloud") || connectMs < 1 || connectMs > 5000 ||
                    deadlineMs < connectMs || deadlineMs > 60000 || inputChars < 1 ||
                    inputChars > 8192 || outputChars < 1 || outputChars > 8192 ||
                    concurrency < 1 || concurrency > 4 || retries != 0) return false;
            if ("unix".equals(transport))
                return "http://127.0.0.1:11434".equals(url) && "qwen2.5:0.5b".equals(model);
            if (!"http".equals(transport)) return false;
            try {
                URI uri = URI.create(url);
                return url.matches("http://127[.]0[.]0[.]1:[0-9]{1,5}") &&
                        uri.getPort() > 0 && uri.getPort() <= 65535;
            } catch (IllegalArgumentException e) {
                return false;
            }
        }
    }

    @Bean
    Execution execution(Settings settings) {
        boolean ready = settings.enabled() && settings.valid();
        if (settings.enabled() && !ready)
            org.slf4j.LoggerFactory.getLogger(getClass()).warn("AI MISCONFIGURED, local inference disabled");
        return new Execution(settings, ready ? new LocalChat(settings) : null);
    }

    // Explicit, synthetic, once per application startup. Never block readiness on Ollama.
    @Bean
    @ConditionalOnProperty(prefix = "opsirra.ai", name = {"enabled", "probe"}, havingValue = "true")
    ApplicationListener<ApplicationReadyEvent> startupProbe(Execution execution, Settings settings) {
        return event -> Thread.startVirtualThread(() -> {
            var result = new FoundationProbe(execution).run();
            boolean passed = result.status() == com.opsirra.ai.Agent.Status.SUCCESS &&
                    settings.model().equals(result.model()) &&
                    result.value().signalType() == FoundationProbe.Kind.HEALTHY;
            org.slf4j.LoggerFactory.getLogger(AiConfiguration.class).info(
                    "FOUNDATION_PROBE passed={} status={} transport={} elapsedMs={}",
                    passed, result.status(), settings.transport(), result.elapsedMillis());
        });
    }
}
