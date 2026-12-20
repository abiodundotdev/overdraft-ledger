package io.github.abiodundotdev.overdraft.outbox;

import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Publishes outbox rows to Kafka in insertion order. The record key is the credit line id, so all events of one credit line land
 * on one partition and consumers see them in order. Delivery is at-least-once: the event id travels in a header
 * for consumers to de-duplicate on. A failed send stops the batch so later events of the same line are not
 * published ahead of it.
 */
@Component
public class OutboxRelay {
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    static final int MAX_ATTEMPTS = 10;

    private final OutboxRepository repository;
    private final KafkaTemplate<String, String> kafka;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final String topic;

    public OutboxRelay(OutboxRepository repository, KafkaTemplate<String, String> kafka, Clock clock, MeterRegistry metrics,
                       @Value("${ledger.entries-topic:ledger.entries-posted}") String topic) {
        this.repository = repository;
        this.kafka = kafka;
        this.clock = clock;
        this.metrics = metrics;
        this.topic = topic;
    }

    @Scheduled(fixedDelayString = "${ledger.outbox-poll-ms:1000}")
    @Transactional
    public int publishPending() {
        var sent = 0;
        for (var e : repository.findTop100ByPublishedAtIsNullAndAttemptsLessThanOrderByIdAsc(MAX_ATTEMPTS)) {
            try {
                var record = new ProducerRecord<>(topic, e.getAggregateId(), e.getPayload());
                record.headers().add("event-id", e.getEventId().toString().getBytes(StandardCharsets.UTF_8));
                record.headers().add("event-type", e.getType().getBytes(StandardCharsets.UTF_8));
                kafka.send(record).get(5, TimeUnit.SECONDS);
                e.published(clock.instant());
                sent++;
            } catch (Exception ex) {
                e.failed(ex.getMessage());
                metrics.counter("ledger.outbox.failures").increment();
                log.warn("Outbox event {} failed (attempt {})", e.getEventId(), e.getAttempts(), ex);
                break;
            }
        }
        if (sent > 0) metrics.counter("ledger.outbox.published").increment(sent);
        return sent;
    }
}
