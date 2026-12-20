package io.github.abiodundotdev.overdraft.line;

import static io.github.abiodundotdev.overdraft.ledger.Posting.credit;
import static io.github.abiodundotdev.overdraft.ledger.Posting.debit;

import io.github.abiodundotdev.overdraft.ledger.Accounts;
import io.github.abiodundotdev.overdraft.ledger.JournalEntry;
import io.github.abiodundotdev.overdraft.ledger.JournalRepository;
import io.github.abiodundotdev.overdraft.ledger.Posting;
import io.github.abiodundotdev.overdraft.outbox.OutboxWriter;
import java.util.Map;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every money movement is one transaction that (1) checks the business rule on the line, (2) writes a balanced
 * journal entry with a unique reference, (3) updates the line's cached balances and (4) writes an outbox event for
 * Kafka. A repeated reference returns without posting again.
 *
 * Mutual exclusion: every mutating method loads the line with a row lock (SELECT ... FOR UPDATE), so two holds,
 * captures or repayments on one line are serialised and can never both spend the same available credit. The line's
 * @Version is a second guard for any write path that does not take the lock.
 */
@Service
public class LineService {
    private final Repositories.Lines lines;
    private final Repositories.Holds holds;
    private final Repositories.AccrualRuns accruals;
    private final JournalRepository journal;
    private final Clock clock;
    private final OutboxWriter outbox;

    public LineService(Repositories.Lines lines, Repositories.Holds holds, Repositories.AccrualRuns accruals, JournalRepository journal,
                       Clock clock, OutboxWriter outbox) {
        this.outbox = outbox;
        this.lines = lines;
        this.holds = holds;
        this.accruals = accruals;
        this.journal = journal;
        this.clock = clock;
    }

    @Transactional
    public CreditLine open(String customerId, String currency, BigDecimal limit, BigDecimal annualRate) {
        return lines.save(CreditLine.open(customerId, currency, limit, annualRate, clock.instant()));
    }

    @Transactional(readOnly = true)
    public CreditLine get(UUID id) { return load(id); }

    @Transactional
    public Hold placeHold(UUID lineId, String reference, BigDecimal amount, Duration ttl) {
        var line = lock(lineId);
        var existing = holds.findByLineIdAndReference(lineId, reference);
        if (existing.isPresent()) return existing.get();
        line.reserve(money(amount));
        return holds.save(new Hold(lineId, reference, money(amount), clock.instant().plus(ttl)));
    }

    /** Settles a hold. The captured amount may be lower than the hold (e.g. a tip-adjusted or partial capture), never higher. */
    @Transactional
    public CreditLine capture(UUID lineId, String reference, BigDecimal amount) {
        var line = lock(lineId);
        var hold = holds.findByLineIdAndReference(lineId, reference).orElseThrow(() -> new LineRuleException("Unknown hold " + reference + "."));
        if (hold.getStatus() == Hold.Status.CAPTURED) return line;
        var value = amount == null ? hold.getAmount() : money(amount);
        if (value.compareTo(hold.getAmount()) > 0) throw new LineRuleException("Capture is above the held amount.");
        hold.close(Hold.Status.CAPTURED, value);
        line.unreserve(hold.getAmount());
        line.drawn(value);
        post("hold:" + lineId + ":" + reference + ":capture", "DRAWDOWN", lineId,
                List.of(debit(Accounts.principal(lineId), value), credit(Accounts.SETTLEMENT, value)));
        return line;
    }

    @Transactional
    public CreditLine release(UUID lineId, String reference) {
        var line = lock(lineId);
        var hold = holds.findByLineIdAndReference(lineId, reference).orElseThrow(() -> new LineRuleException("Unknown hold " + reference + "."));
        hold.close(Hold.Status.RELEASED, null);
        line.unreserve(hold.getAmount());
        return line;
    }

    @Transactional
    public CreditLine chargeFee(UUID lineId, String reference, BigDecimal amount) {
        var line = lock(lineId);
        if (journal.findByReference(reference).isPresent()) return line;
        line.feeCharged(money(amount));
        post(reference, "FEE", lineId, List.of(debit(Accounts.fees(lineId), money(amount)), credit(Accounts.FEE_INCOME, money(amount))));
        return line;
    }

    @Transactional
    public CreditLine repay(UUID lineId, String reference, BigDecimal amount) {
        var line = lock(lineId);
        if (journal.findByReference(reference).isPresent()) return line;
        var value = money(amount);
        var split = line.repay(value);
        var postings = new ArrayList<Posting>();
        postings.add(debit(Accounts.SETTLEMENT, value));
        if (split[0].signum() > 0) postings.add(credit(Accounts.interest(lineId), split[0]));
        if (split[1].signum() > 0) postings.add(credit(Accounts.fees(lineId), split[1]));
        if (split[2].signum() > 0) postings.add(credit(Accounts.principal(lineId), split[2]));
        post(reference, "REPAYMENT", lineId, postings);
        return line;
    }

    /** Accrues one day of interest on one line. Returns empty when the line was already accrued for that date. */
    @Transactional
    public Optional<BigDecimal> accrue(UUID lineId, LocalDate date) {
        var line = lock(lineId);
        if (accruals.existsByLineIdAndAccrualDate(lineId, date)) return Optional.empty();
        var posted = line.accrueDay();
        if (posted.signum() > 0)
            post("interest:" + lineId + ":" + date, "INTEREST", lineId,
                    List.of(debit(Accounts.interest(lineId), posted), credit(Accounts.INTEREST_INCOME, posted)));
        accruals.save(new AccrualRun(lineId, date, posted));
        return Optional.of(posted);
    }

    @Transactional
    public int expireHolds() {
        var expired = holds.findByStatusAndExpiresAtBefore(Hold.Status.ACTIVE, clock.instant());
        for (var h : expired) {
            h.close(Hold.Status.EXPIRED, null);
            lock(h.getLineId()).unreserve(h.getAmount());
        }
        return expired.size();
    }

    /** Recomputes the line's balances from the ledger: proves the cache and the journal agree. */
    @Transactional(readOnly = true)
    public boolean reconciles(UUID lineId) {
        var l = load(lineId);
        return journal.balanceOf(Accounts.principal(lineId)).compareTo(l.getPrincipal()) == 0
                && journal.balanceOf(Accounts.interest(lineId)).compareTo(l.getInterest()) == 0
                && journal.balanceOf(Accounts.fees(lineId)).compareTo(l.getFees()) == 0;
    }

    private void post(String reference, String type, UUID lineId, List<Posting> postings) {
        var entry = journal.save(new JournalEntry(reference, type, lineId, clock.instant(), postings));
        outbox.write(lineId.toString(), "EntryPosted", Map.of(
                "entryId", entry.getId(), "reference", reference, "type", type, "lineId", lineId, "postedAt", entry.getPostedAt(),
                "postings", postings.stream().map(p -> Map.of("account", p.getAccount(), "direction", p.getDirection(), "amount", p.getAmount())).toList()));
    }

    private CreditLine lock(UUID id) {
        return lines.lockById(id).orElseThrow(() -> new LineNotFoundException(id));
    }

    private CreditLine load(UUID id) {
        return lines.findById(id).orElseThrow(() -> new LineNotFoundException(id));
    }

    private static BigDecimal money(BigDecimal v) {
        if (v == null || v.signum() <= 0) throw new LineRuleException("Amount must be positive.");
        return v.setScale(2, RoundingMode.HALF_EVEN);
    }

    public static class LineNotFoundException extends RuntimeException {
        public LineNotFoundException(UUID id) { super("Credit line " + id + " not found."); }
    }
}
