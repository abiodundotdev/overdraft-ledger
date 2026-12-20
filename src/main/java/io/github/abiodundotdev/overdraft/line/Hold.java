package io.github.abiodundotdev.overdraft.line;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * An authorisation: money reserved against the line when a card payment or transfer is approved, before it settles.
 * It is captured (becomes a drawdown), released, or expires.
 */
@Entity
@Table(name = "holds", uniqueConstraints = @UniqueConstraint(columnNames = {"line_id", "reference"}))
public class Hold {
    public enum Status { ACTIVE, CAPTURED, RELEASED, EXPIRED }

    @Id
    private UUID id;
    @Column(name = "line_id")
    private UUID lineId;
    private String reference;
    private BigDecimal amount;
    private Instant expiresAt;
    @Enumerated(EnumType.STRING)
    private Status status = Status.ACTIVE;
    private BigDecimal capturedAmount;

    protected Hold() {}

    Hold(UUID lineId, String reference, BigDecimal amount, Instant expiresAt) {
        this.id = UUID.randomUUID();
        this.lineId = lineId;
        this.reference = reference;
        this.amount = amount;
        this.expiresAt = expiresAt;
    }

    void close(Status to, BigDecimal captured) {
        if (status != Status.ACTIVE) throw new LineRuleException("Hold " + reference + " is already " + status + ".");
        status = to;
        capturedAmount = captured;
    }

    public UUID getLineId() { return lineId; }
    public String getReference() { return reference; }
    public BigDecimal getAmount() { return amount; }
    public Instant getExpiresAt() { return expiresAt; }
    public Status getStatus() { return status; }
    public BigDecimal getCapturedAmount() { return capturedAmount; }
}
