package io.github.abiodundotdev.overdraft.line;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.UUID;

/**
 * A revolving credit line (overdraft). Balances here are a cached view of the ledger, updated in the same
 * transaction as each journal entry, so reads are cheap while the ledger stays the source of truth.
 */
@Entity
@Table(name = "credit_lines")
public class CreditLine {
    public enum Status { ACTIVE, FROZEN, CLOSED }

    @Id
    private UUID id;
    private String customerId;
    private String currency;
    private BigDecimal creditLimit;
    /** Annual interest rate as a fraction, e.g. 0.30 for 30%. */
    private BigDecimal annualRate;
    private BigDecimal principal = zero();
    private BigDecimal interest = zero();
    private BigDecimal fees = zero();
    private BigDecimal held = zero();
    /** Interest accrued but below one cent, carried to the next day so no fraction is lost. */
    @Column(precision = 18, scale = 6)
    private BigDecimal accruedUnposted = BigDecimal.ZERO.setScale(6);
    @Enumerated(EnumType.STRING)
    private Status status = Status.ACTIVE;
    private Instant openedAt;

    @Version
    private long version;

    protected CreditLine() {}

    public static CreditLine open(String customerId, String currency, BigDecimal limit, BigDecimal annualRate, Instant now) {
        if (limit == null || limit.signum() <= 0) throw new LineRuleException("Limit must be positive.");
        if (annualRate == null || annualRate.signum() < 0 || annualRate.compareTo(BigDecimal.ONE) > 0) throw new LineRuleException("Annual rate must be 0 to 100%.");
        var l = new CreditLine();
        l.id = UUID.randomUUID();
        l.customerId = customerId;
        l.currency = currency.toUpperCase();
        l.creditLimit = limit.setScale(2, RoundingMode.HALF_EVEN);
        l.annualRate = annualRate;
        l.openedAt = now;
        return l;
    }

    private static BigDecimal zero() { return BigDecimal.ZERO.setScale(2); }

    /** What the customer can still spend: limit less everything owed and everything reserved by holds. */
    public BigDecimal available() { return creditLimit.subtract(principal).subtract(interest).subtract(fees).subtract(held); }

    public BigDecimal totalOwed() { return principal.add(interest).add(fees); }

    void requireActive() {
        if (status != Status.ACTIVE) throw new LineRuleException("Line is " + status + ".");
    }

    void reserve(BigDecimal amount) {
        requireActive();
        if (amount.compareTo(available()) > 0) throw new LineRuleException("Insufficient available credit.");
        held = held.add(amount);
    }

    void unreserve(BigDecimal amount) { held = held.subtract(amount); }

    void drawn(BigDecimal amount) { principal = principal.add(amount); }

    void feeCharged(BigDecimal amount) { fees = fees.add(amount); }

    /** Splits a repayment: interest first, then fees, then principal. Returns {interest, fees, principal}. */
    BigDecimal[] repay(BigDecimal amount) {
        if (amount.compareTo(totalOwed()) > 0) throw new LineRuleException("Repayment is more than the amount owed (" + totalOwed() + ").");
        var toInterest = amount.min(interest);
        var toFees = amount.subtract(toInterest).min(fees);
        var toPrincipal = amount.subtract(toInterest).subtract(toFees);
        interest = interest.subtract(toInterest);
        fees = fees.subtract(toFees);
        principal = principal.subtract(toPrincipal);
        return new BigDecimal[] {toInterest, toFees, toPrincipal};
    }

    /**
     * Daily accrual on the drawn principal (actual/365). Returns the whole cents to post today; the remainder below a
     * cent is carried forward.
     */
    BigDecimal accrueDay() {
        var daily = principal.multiply(annualRate).divide(BigDecimal.valueOf(365), 6, RoundingMode.HALF_EVEN);
        var total = accruedUnposted.add(daily);
        var post = total.setScale(2, RoundingMode.DOWN);
        accruedUnposted = total.subtract(post);
        interest = interest.add(post);
        return post;
    }

    public void freeze() { status = Status.FROZEN; }

    public UUID getId() { return id; }
    public String getCustomerId() { return customerId; }
    public String getCurrency() { return currency; }
    public BigDecimal getCreditLimit() { return creditLimit; }
    public BigDecimal getAnnualRate() { return annualRate; }
    public BigDecimal getPrincipal() { return principal; }
    public BigDecimal getInterest() { return interest; }
    public BigDecimal getFees() { return fees; }
    public BigDecimal getHeld() { return held; }
    public BigDecimal getAccruedUnposted() { return accruedUnposted; }
    public Status getStatus() { return status; }
}
