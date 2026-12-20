package io.github.abiodundotdev.overdraft.api;

import io.github.abiodundotdev.overdraft.jobs.LedgerJobs;
import io.github.abiodundotdev.overdraft.ledger.JournalRepository;
import io.github.abiodundotdev.overdraft.line.CreditLine;
import io.github.abiodundotdev.overdraft.line.Hold;
import io.github.abiodundotdev.overdraft.line.LineService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class LineController {
    public record OpenLine(@NotBlank String customerId, @NotBlank @Size(min = 3, max = 3) String currency,
                           @NotNull @DecimalMin("1.00") BigDecimal limit, @NotNull @DecimalMin("0") @DecimalMax("1") BigDecimal annualRate) {}
    public record HoldRequest(@NotBlank String reference, @NotNull @DecimalMin("0.01") BigDecimal amount, @Min(1) @Max(43200) Integer ttlMinutes) {}
    public record CaptureRequest(@DecimalMin("0.01") BigDecimal amount) {}
    public record MoneyMovement(@NotBlank String reference, @NotNull @DecimalMin("0.01") BigDecimal amount) {}
    public record LineView(UUID id, String customerId, String currency, BigDecimal limit, BigDecimal annualRate, BigDecimal available,
                           BigDecimal principal, BigDecimal interest, BigDecimal fees, BigDecimal held, String status) {
        static LineView of(CreditLine l) {
            return new LineView(l.getId(), l.getCustomerId(), l.getCurrency(), l.getCreditLimit(), l.getAnnualRate(), l.available(),
                    l.getPrincipal(), l.getInterest(), l.getFees(), l.getHeld(), l.getStatus().name());
        }
    }
    public record HoldView(String reference, BigDecimal amount, Instant expiresAt, Hold.Status status) {}
    public record PostingView(String account, String direction, BigDecimal amount) {}
    public record EntryView(String reference, String type, Instant postedAt, List<PostingView> postings) {}
    public record TrialBalanceRow(String account, BigDecimal debits, BigDecimal credits) {}
    public record TrialBalance(List<TrialBalanceRow> accounts, BigDecimal totalDebits, BigDecimal totalCredits, boolean balanced) {}

    private final LineService service;
    private final JournalRepository journal;
    private final LedgerJobs jobs;

    public LineController(LineService service, JournalRepository journal, LedgerJobs jobs) {
        this.service = service;
        this.journal = journal;
        this.jobs = jobs;
    }

    @PostMapping("/lines")
    public ResponseEntity<LineView> open(@Valid @RequestBody OpenLine r) {
        var line = service.open(r.customerId(), r.currency(), r.limit(), r.annualRate());
        return ResponseEntity.created(URI.create("/lines/" + line.getId())).body(LineView.of(line));
    }

    @GetMapping("/lines/{id}")
    public LineView get(@PathVariable UUID id) { return LineView.of(service.get(id)); }

    @PostMapping("/lines/{id}/holds")
    public HoldView hold(@PathVariable UUID id, @Valid @RequestBody HoldRequest r) {
        var h = service.placeHold(id, r.reference(), r.amount(), Duration.ofMinutes(r.ttlMinutes() == null ? 10080 : r.ttlMinutes()));
        return new HoldView(h.getReference(), h.getAmount(), h.getExpiresAt(), h.getStatus());
    }

    @PostMapping("/lines/{id}/holds/{reference}/capture")
    public LineView capture(@PathVariable UUID id, @PathVariable String reference, @Valid @RequestBody(required = false) CaptureRequest r) {
        return LineView.of(service.capture(id, reference, r == null ? null : r.amount()));
    }

    @PostMapping("/lines/{id}/holds/{reference}/release")
    public LineView release(@PathVariable UUID id, @PathVariable String reference) { return LineView.of(service.release(id, reference)); }

    @PostMapping("/lines/{id}/fees")
    public LineView fee(@PathVariable UUID id, @Valid @RequestBody MoneyMovement r) { return LineView.of(service.chargeFee(id, r.reference(), r.amount())); }

    @PostMapping("/lines/{id}/repayments")
    public LineView repay(@PathVariable UUID id, @Valid @RequestBody MoneyMovement r) { return LineView.of(service.repay(id, r.reference(), r.amount())); }

    @GetMapping("/lines/{id}/statement")
    public List<EntryView> statement(@PathVariable UUID id) {
        service.get(id);
        return journal.findByLineIdOrderByPostedAtAsc(id).stream().map(e -> new EntryView(e.getReference(), e.getType(), e.getPostedAt(),
                e.getPostings().stream().map(p -> new PostingView(p.getAccount(), p.getDirection().name(), p.getAmount())).toList())).toList();
    }

    @GetMapping("/lines/{id}/reconciliation")
    public java.util.Map<String, Boolean> reconciliation(@PathVariable UUID id) { return java.util.Map.of("matchesLedger", service.reconciles(id)); }

    @GetMapping("/ledger/trial-balance")
    public TrialBalance trialBalance() {
        var rows = journal.trialBalance().stream().map(t -> new TrialBalanceRow(t.getAccount(), t.getDebits(), t.getCredits())).toList();
        var d = rows.stream().map(TrialBalanceRow::debits).reduce(BigDecimal.ZERO, BigDecimal::add);
        var c = rows.stream().map(TrialBalanceRow::credits).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new TrialBalance(rows, d, c, d.compareTo(c) == 0);
    }

    @PostMapping("/jobs/interest-accrual")
    public LedgerJobs.AccrualResult accrue(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return jobs.accrueInterest(date);
    }
}
