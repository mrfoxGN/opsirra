package com.opsirra.monitoring;

import java.time.Clock;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.*;
import org.springframework.stereotype.Component;

@Configuration(proxyBeanMethods=false)
@EnableScheduling
class Monitoring {
    @Bean Clock monitoringClock() { return Clock.systemUTC(); }
}

@Component
class Evaluator {
    private final Rules rules;
    private final Detector detector;
    private final Clock clock;
    private final int seconds;

    Evaluator(Rules rules, Detector detector, Clock clock, @Value("${opsirra.period:30}") int seconds) {
        if (seconds < 5 || seconds > 300) throw new IllegalArgumentException("Invalid monitoring period");
        this.rules = rules;
        this.detector = detector;
        this.clock = clock;
        this.seconds = seconds;
    }

    @Scheduled(fixedDelay=1000, initialDelay=1000)
    synchronized void tick() {
        for (var rule : rules.due(clock.instant().minusSeconds(seconds))) {
            try {
                var mapping = rules.mapping(rule.serviceId());
                var at = clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
                var reading = detector.read(rule.config(), mapping, at);
                if (reading.outcome() != Rule.Outcome.UNKNOWN && clock.instant().isAfter(at.plusSeconds(seconds)))
                    reading = Rule.Reading.unknown("EXPIRED");
                rules.apply(rule, mapping, at, reading, seconds);
            } catch (RuntimeException failure) {
                LoggerFactory.getLogger(Evaluator.class).warn("Monitoring failed for rule {}", rule.id());
            }
        }
    }
}
