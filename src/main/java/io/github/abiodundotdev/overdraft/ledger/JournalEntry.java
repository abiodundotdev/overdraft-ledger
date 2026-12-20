package io.github.abiodundotdev.overdraft.ledger;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * An immutable, balanced journal entry. Debits must equal credits or it cannot be created, so the ledger as a whole
 * always balances. Entries are never edited or deleted; a mistake is corrected with a reversing entry.
 */
@Entity
@Table(name = "journal_entries")
public class JournalEntry {
    @Id
    private UUID id;
    /** Unique business reference (payment id, hold id + "capture", line id + date for interest): makes posting idempotent. */
    @Column(unique = true, nullable = false)
    private String reference;
    private String type;
    private UUID lineId;
    private Instant postedAt;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "postings", joinColumns = @JoinColumn(name = "entry_id"))
    @OrderColumn(name = "seq")
    private List<Posting> postings = new ArrayList<>();

    protected JournalEntry() {}

    public JournalEntry(String reference, String type, UUID lineId, Instant postedAt, List<Posting> postings) {
        var debits = sum(postings, Posting.Direction.DEBIT);
        var credits = sum(postings, Posting.Direction.CREDIT);
        if (postings.size() < 2 || debits.compareTo(credits) != 0)
            throw new UnbalancedEntryException("Entry " + reference + " does not balance: debits " + debits + ", credits " + credits);
        this.id = UUID.randomUUID();
        this.reference = reference;
        this.type = type;
        this.lineId = lineId;
        this.postedAt = postedAt;
        this.postings = new ArrayList<>(postings);
    }

    private static BigDecimal sum(List<Posting> ps, Posting.Direction d) {
        return ps.stream().filter(p -> p.getDirection() == d).map(Posting::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public UUID getId() { return id; }
    public String getReference() { return reference; }
    public String getType() { return type; }
    public UUID getLineId() { return lineId; }
    public Instant getPostedAt() { return postedAt; }
    public List<Posting> getPostings() { return postings; }

    public static class UnbalancedEntryException extends RuntimeException {
        public UnbalancedEntryException(String m) { super(m); }
    }
}
