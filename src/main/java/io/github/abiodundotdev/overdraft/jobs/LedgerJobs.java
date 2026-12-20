package io.github.abiodundotdev.overdraft.jobs;

import io.github.abiodundotdev.overdraft.line.LineService;
import io.github.abiodundotdev.overdraft.line.Repositories;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Daily interest accrual and hold expiry. Each line is accrued in its own transaction, so a line that is being repaid
 * at that moment (optimistic lock conflict) is retried on the next run instead of failing the batch.
 */
@Component
public class LedgerJobs {
    private static final Logger log = LoggerFactory.getLogger(LedgerJobs.class);
    private final LineService service;
    private final Repositories.Lines lines;
    private final Clock clock;
    private final MeterRegistry metrics;

    public LedgerJobs(LineService service, Repositories.Lines lines, Clock clock, MeterRegistry metrics) {
        this.service = service;
        this.lines = lines;
        this.clock = clock;
        this.metrics = metrics;
    }

    public record AccrualResult(int accrued, int skipped, int conflicts) {}

    public AccrualResult accrueInterest(LocalDate date) {
        int accrued = 0, skipped = 0, conflicts = 0;
        for (var id : lines.idsAccruingInterest()) {
            try {
                if (service.accrue(id, date).isPresent()) accrued++; else skipped++;
            } catch (ObjectOptimisticLockingFailureException e) {
                conflicts++;
                log.info("Line {} changed during accrual; it will be picked up on the next run", id);
            }
        }
        metrics.counter("ledger.interest.lines_accrued").increment(accrued);
        return new AccrualResult(accrued, skipped, conflicts);
    }

    @Scheduled(cron = "${ledger.accrual-cron:0 5 0 * * *}", zone = "UTC")
    public void nightlyAccrual() {
        var r = accrueInterest(LocalDate.now(clock.withZone(ZoneOffset.UTC)).minusDays(1));
        log.info("Interest accrual: {}", r);
    }

    @Scheduled(fixedDelayString = "${ledger.hold-expiry-ms:60000}")
    public void expireHolds() {
        var n = service.expireHolds();
        if (n > 0) metrics.counter("ledger.holds.expired").increment(n);
    }
}
