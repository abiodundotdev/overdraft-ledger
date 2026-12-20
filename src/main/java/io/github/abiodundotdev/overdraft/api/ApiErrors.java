package io.github.abiodundotdev.overdraft.api;

import io.github.abiodundotdev.overdraft.ledger.JournalEntry;
import io.github.abiodundotdev.overdraft.line.LineRuleException;
import io.github.abiodundotdev.overdraft.line.LineService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiErrors {
    @ExceptionHandler(LineRuleException.class)
    ProblemDetail rule(LineRuleException e) { return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage()); }

    @ExceptionHandler(LineService.LineNotFoundException.class)
    ProblemDetail notFound(LineService.LineNotFoundException e) { return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage()); }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    ProblemDetail conflict(ObjectOptimisticLockingFailureException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "The line changed while this request was processed; retry.");
    }

    @ExceptionHandler(JournalEntry.UnbalancedEntryException.class)
    ProblemDetail unbalanced(JournalEntry.UnbalancedEntryException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "Ledger invariant violated; nothing was posted.");
    }
}
