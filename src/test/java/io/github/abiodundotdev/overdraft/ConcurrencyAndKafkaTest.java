package io.github.abiodundotdev.overdraft;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.github.abiodundotdev.overdraft.cards.AuthorisationsConsumer;
import io.github.abiodundotdev.overdraft.line.LineRuleException;
import io.github.abiodundotdev.overdraft.line.LineService;
import io.github.abiodundotdev.overdraft.outbox.OutboxRelay;
import io.github.abiodundotdev.overdraft.outbox.OutboxRepository;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest
@ActiveProfiles("test")
class ConcurrencyAndKafkaTest {
    @Autowired LineService service;
    @Autowired AuthorisationsConsumer consumer;
    @Autowired OutboxRelay relay;
    @Autowired OutboxRepository outbox;
    @MockitoBean KafkaTemplate<String, String> kafka;

    @Test
    void parallel_holds_never_spend_more_than_the_limit() throws Exception {
        var line = service.open("cus-race", "NGN", new BigDecimal("100000"), new BigDecimal("0.30"));
        var pool = Executors.newFixedThreadPool(10);
        var start = new CountDownLatch(1);
        var ok = new AtomicInteger();
        var futures = new ArrayList<Future<?>>();
        for (int i = 0; i < 10; i++) {
            var ref = "auth-" + i;
            futures.add(pool.submit(() -> {
                start.await();
                try { service.placeHold(line.getId(), ref, new BigDecimal("15000"), Duration.ofHours(1)); ok.incrementAndGet(); }
                catch (LineRuleException declined) { /* expected for the last ones */ }
                return null;
            }));
        }
        start.countDown();
        for (var f : futures) f.get(30, TimeUnit.SECONDS);
        pool.shutdown();
        assertThat(ok.get()).isEqualTo(6);                       // 6 x 15,000 = 90,000 <= 100,000
        assertThat(service.get(line.getId()).available()).isEqualByComparingTo("10000");
    }

    @Test
    void card_events_drive_holds_and_captures_and_declines_are_outcomes() throws Exception {
        var line = service.open("cus-card", "NGN", new BigDecimal("50000"), new BigDecimal("0.30"));
        String auth = "{\"eventId\":\"e1\",\"lineId\":\"%s\",\"reference\":\"c-1\",\"action\":\"AUTHORISE\",\"amount\":20000}".formatted(line.getId());
        String capture = "{\"eventId\":\"e2\",\"lineId\":\"%s\",\"reference\":\"c-1\",\"action\":\"CAPTURE\",\"amount\":18000}".formatted(line.getId());
        String tooBig = "{\"eventId\":\"e3\",\"lineId\":\"%s\",\"reference\":\"c-2\",\"action\":\"AUTHORISE\",\"amount\":40000}".formatted(line.getId());
        assertThat(consumer.onMessage(auth)).isEqualTo(AuthorisationsConsumer.Outcome.APPLIED);
        assertThat(consumer.onMessage(auth)).isEqualTo(AuthorisationsConsumer.Outcome.APPLIED); // redelivery: same hold
        assertThat(consumer.onMessage(capture)).isEqualTo(AuthorisationsConsumer.Outcome.APPLIED);
        assertThat(consumer.onMessage(capture)).isEqualTo(AuthorisationsConsumer.Outcome.APPLIED); // no second drawdown
        assertThat(consumer.onMessage(tooBig)).isEqualTo(AuthorisationsConsumer.Outcome.DECLINED);
        assertThat(service.get(line.getId()).getPrincipal()).isEqualByComparingTo("18000");
        assertThatThrownBy(() -> consumer.onMessage("{bad")).isInstanceOf(JsonProcessingException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void posted_entries_are_published_to_kafka_keyed_by_line() {
        var line = service.open("cus-pub", "NGN", new BigDecimal("50000"), new BigDecimal("0.30"));
        service.placeHold(line.getId(), "p-1", new BigDecimal("1000"), Duration.ofHours(1));
        service.capture(line.getId(), "p-1", null);
        when(kafka.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));
        assertThat(relay.publishPending()).isGreaterThanOrEqualTo(1);
        verify(kafka, atLeastOnce()).send(argThat((ProducerRecord<String, String> r) -> r.key().equals(line.getId().toString())));
        assertThat(outbox.findAll()).allMatch(e -> e.getPublishedAt() != null);
    }
}
