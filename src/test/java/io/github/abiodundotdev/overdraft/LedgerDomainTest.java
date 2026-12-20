package io.github.abiodundotdev.overdraft;

import static io.github.abiodundotdev.overdraft.ledger.Posting.credit;
import static io.github.abiodundotdev.overdraft.ledger.Posting.debit;
import static org.assertj.core.api.Assertions.*;

import io.github.abiodundotdev.overdraft.ledger.JournalEntry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class LedgerDomainTest {
    @Test
    void balanced_entry_is_accepted() {
        var e = new JournalEntry("r1", "DRAWDOWN", null, Instant.EPOCH,
                List.of(debit("A", new BigDecimal("100.00")), credit("B", new BigDecimal("60.00")), credit("C", new BigDecimal("40.00"))));
        assertThat(e.getPostings()).hasSize(3);
    }

    @Test
    void unbalanced_or_one_sided_entries_are_refused() {
        assertThatThrownBy(() -> new JournalEntry("r2", "X", null, Instant.EPOCH,
                List.of(debit("A", new BigDecimal("100.00")), credit("B", new BigDecimal("99.99")))))
                .isInstanceOf(JournalEntry.UnbalancedEntryException.class);
        assertThatThrownBy(() -> new JournalEntry("r3", "X", null, Instant.EPOCH, List.of(debit("A", BigDecimal.TEN))))
                .isInstanceOf(JournalEntry.UnbalancedEntryException.class);
        assertThatThrownBy(() -> debit("A", BigDecimal.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> debit("A", new BigDecimal("1.005"))).isInstanceOf(ArithmeticException.class);
    }
}
