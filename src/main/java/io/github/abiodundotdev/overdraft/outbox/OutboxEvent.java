package io.github.abiodundotdev.overdraft.outbox;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/** An event waiting to be published to Kafka. Written in the same transaction as the change it describes. */
@Entity
@Table(name = "outbox_events")
public class OutboxEvent {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private UUID eventId;
    private String aggregateId;
    private String type;
    @Column(columnDefinition = "text")
    private String payload;
    private Instant createdAt;
    private Instant publishedAt;
    private int attempts;
    private String lastError;

    protected OutboxEvent() {}

    public OutboxEvent(String aggregateId, String type, String payload, Instant createdAt) {
        this.eventId = UUID.randomUUID();
        this.aggregateId = aggregateId;
        this.type = type;
        this.payload = payload;
        this.createdAt = createdAt;
    }

    void published(Instant at) { publishedAt = at; }
    void failed(String error) { attempts++; lastError = error; }

    public Long getId() { return id; }
    public UUID getEventId() { return eventId; }
    public String getAggregateId() { return aggregateId; }
    public String getType() { return type; }
    public String getPayload() { return payload; }
    public Instant getPublishedAt() { return publishedAt; }
    public int getAttempts() { return attempts; }
}
