package dev.squadup.wallet.api;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import dev.squadup.wallet.ledger.InsufficientFundsException;
import dev.squadup.wallet.gateway.PaymentGateway.GatewayUnavailableException;
import dev.squadup.wallet.wallet.TopupService.TopupCapExceeded;
import dev.squadup.wallet.wallet.WalletExceptions.Conflict;
import dev.squadup.wallet.wallet.WalletExceptions.Forbidden;
import dev.squadup.wallet.wallet.WalletExceptions.NotFound;

@RestControllerAdvice
public class ApiExceptionHandler {

    /** 422 with one line per member who must top up first, e.g. "needs Rs 2,000 more". */
    @ExceptionHandler(InsufficientFundsException.class)
    public ProblemDetail insufficientFunds(InsufficientFundsException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
        problem.setTitle("Members need to top up first");
        List<Map<String, Object>> shortfalls = e.shortfalls().stream()
                .map(s -> Map.<String, Object>of("memberId", s.memberId(), "neededCents", s.neededCents(),
                        "message", s.describe()))
                .toList();
        problem.setProperty("shortfalls", shortfalls);
        return problem;
    }

    @ExceptionHandler(NotFound.class)
    public ProblemDetail notFound(NotFound e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(Conflict.class)
    public ProblemDetail conflict(Conflict e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    @ExceptionHandler(Forbidden.class)
    public ProblemDetail forbidden(Forbidden e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, e.getMessage());
    }

    @ExceptionHandler(TopupCapExceeded.class)
    public ProblemDetail topupCap(TopupCapExceeded e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
    }

    @ExceptionHandler(GatewayUnavailableException.class)
    public ProblemDetail gatewayDown(GatewayUnavailableException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, "The payment gateway is unavailable; try again shortly");
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail badRequest(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }
}
