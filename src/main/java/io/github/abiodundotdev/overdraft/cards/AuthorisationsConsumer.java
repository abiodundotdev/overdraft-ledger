package io.github.abiodundotdev.overdraft.cards;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.abiodundotdev.overdraft.line.LineRuleException;
import io.github.abiodundotdev.overdraft.line.LineService;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Consumes card events keyed by credit line id, so one line's events arrive in order on one partition. Every
 * operation is idempotent on the hold reference, so redelivery is safe without an extra inbox table. A business
 * decline (not enough credit, hold already released) is an outcome, not an error: it is counted and logged, and the
 * message is committed.
 */
@Component
public class AuthorisationsConsumer {
    public enum Outcome { APPLIED, DECLINED }

    private static final Logger log = LoggerFactory.getLogger(AuthorisationsConsumer.class);
    private final ObjectMapper json;
    private final LineService lines;
    private final MeterRegistry metrics;

    public AuthorisationsConsumer(ObjectMapper json, LineService lines, MeterRegistry metrics) {
        this.json = json;
        this.lines = lines;
        this.metrics = metrics;
    }

    @KafkaListener(topics = "${ledger.authorisations-topic:card.authorisations}", concurrency = "3")
    public Outcome onMessage(String payload) throws JsonProcessingException {
        var m = json.readValue(payload, CardAuthorisation.class);
        if (m.lineId() == null || m.reference() == null || m.action() == null) throw new InvalidCardEventException(payload);
        try {
            switch (m.action()) {
                case AUTHORISE -> lines.placeHold(m.lineId(), m.reference(), m.amount(), Duration.ofMinutes(m.ttlMinutes() == null ? 10080 : m.ttlMinutes()));
                case CAPTURE -> lines.capture(m.lineId(), m.reference(), m.amount());
                case RELEASE -> lines.release(m.lineId(), m.reference());
            }
            metrics.counter("ledger.card_events", "action", m.action().name(), "outcome", "applied").increment();
            return Outcome.APPLIED;
        } catch (LineRuleException declined) {
            metrics.counter("ledger.card_events", "action", m.action().name(), "outcome", "declined").increment();
            log.info("Card event {} {} on line {} declined: {}", m.action(), m.reference(), m.lineId(), declined.getMessage());
            return Outcome.DECLINED;
        }
    }

    public static class InvalidCardEventException extends RuntimeException {
        public InvalidCardEventException(String payload) { super("Card event is missing required fields: " + payload); }
    }
}
