package io.github.abiodundotdev.overdraft.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
public class OutboxWriter {
    private final OutboxRepository repository;
    private final ObjectMapper json;
    private final Clock clock;

    public OutboxWriter(OutboxRepository repository, ObjectMapper json, Clock clock) {
        this.repository = repository;
        this.json = json;
        this.clock = clock;
    }

    /** Must join the caller's transaction: the event exists only if the business change commits. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void write(String aggregateId, String type, Object payload) {
        try {
            repository.save(new OutboxEvent(aggregateId, type, json.writeValueAsString(payload), clock.instant()));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Event could not be serialised", e);
        }
    }
}
