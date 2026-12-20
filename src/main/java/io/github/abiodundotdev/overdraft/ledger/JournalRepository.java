package io.github.abiodundotdev.overdraft.ledger;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface JournalRepository extends JpaRepository<JournalEntry, UUID> {
    Optional<JournalEntry> findByReference(String reference);

    List<JournalEntry> findByLineIdOrderByPostedAtAsc(UUID lineId);

    /** Balance of one account straight from the postings: the source of truth the cached balances are checked against. */
    @Query("select coalesce(sum(case when p.direction = 'DEBIT' then p.amount else -p.amount end), 0) from JournalEntry e join e.postings p where p.account = :account")
    BigDecimal balanceOf(String account);

    interface AccountTotal {
        String getAccount();
        BigDecimal getDebits();
        BigDecimal getCredits();
    }

    @Query("""
        select p.account as account,
               coalesce(sum(case when p.direction = 'DEBIT' then p.amount else 0 end), 0) as debits,
               coalesce(sum(case when p.direction = 'CREDIT' then p.amount else 0 end), 0) as credits
        from JournalEntry e join e.postings p group by p.account order by p.account
        """)
    List<AccountTotal> trialBalance();
}
