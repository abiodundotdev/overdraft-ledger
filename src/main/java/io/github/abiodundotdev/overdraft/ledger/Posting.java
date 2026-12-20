package io.github.abiodundotdev.overdraft.ledger;

import jakarta.persistence.*;
import java.math.BigDecimal;

/** One side of a journal entry: an amount debited or credited to one account. */
@Embeddable
public class Posting {
    public enum Direction { DEBIT, CREDIT }

    private String account;
    @Enumerated(EnumType.STRING)
    private Direction direction;
    private BigDecimal amount;

    protected Posting() {}

    public Posting(String account, Direction direction, BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) throw new IllegalArgumentException("Posting amount must be positive.");
        this.account = account;
        this.direction = direction;
        this.amount = amount.setScale(2, java.math.RoundingMode.UNNECESSARY);
    }

    public static Posting debit(String account, BigDecimal amount) { return new Posting(account, Direction.DEBIT, amount); }
    public static Posting credit(String account, BigDecimal amount) { return new Posting(account, Direction.CREDIT, amount); }

    /** Signed from the point of view of an asset account: debits increase, credits decrease. */
    public BigDecimal signed() { return direction == Direction.DEBIT ? amount : amount.negate(); }

    public String getAccount() { return account; }
    public Direction getDirection() { return direction; }
    public BigDecimal getAmount() { return amount; }
}
