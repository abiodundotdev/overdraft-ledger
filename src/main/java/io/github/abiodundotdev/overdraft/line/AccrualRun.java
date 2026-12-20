package io.github.abiodundotdev.overdraft.line;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/** Marks a line as accrued for a date. The unique (line, date) constraint makes the daily job safe to rerun. */
@Entity
@Table(name = "accrual_runs", uniqueConstraints = @UniqueConstraint(columnNames = {"line_id", "accrual_date"}))
public class AccrualRun {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "line_id")
    private UUID lineId;
    @Column(name = "accrual_date")
    private LocalDate accrualDate;
    private BigDecimal posted;

    protected AccrualRun() {}

    public AccrualRun(UUID lineId, LocalDate accrualDate, BigDecimal posted) {
        this.lineId = lineId;
        this.accrualDate = accrualDate;
        this.posted = posted;
    }
}
