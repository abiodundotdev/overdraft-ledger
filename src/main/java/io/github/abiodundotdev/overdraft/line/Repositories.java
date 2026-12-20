package io.github.abiodundotdev.overdraft.line;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public final class Repositories {
    private Repositories() {}

    public interface Lines extends JpaRepository<CreditLine, UUID> {
        /** SELECT ... FOR UPDATE: every money movement on a line runs one at a time. */
        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select l from CreditLine l where l.id = :id")
        Optional<CreditLine> lockById(UUID id);

        @Query("select l.id from CreditLine l where l.status = 'ACTIVE' and l.principal > 0")
        List<UUID> idsAccruingInterest();
    }

    public interface Holds extends JpaRepository<Hold, UUID> {
        Optional<Hold> findByLineIdAndReference(UUID lineId, String reference);

        List<Hold> findByStatusAndExpiresAtBefore(Hold.Status status, Instant now);
    }

    public interface AccrualRuns extends JpaRepository<AccrualRun, Long> {
        boolean existsByLineIdAndAccrualDate(UUID lineId, java.time.LocalDate date);
    }
}
