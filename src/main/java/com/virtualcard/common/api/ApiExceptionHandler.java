package com.virtualcard.common.api;

import com.virtualcard.card.domain.CardNotFoundException;
import com.virtualcard.card.domain.InvalidStatusTransitionException;
import com.virtualcard.idempotency.domain.IdempotencyConflictException;
import java.util.List;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindingResult;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Maps exceptions to {@link ProblemDetail}. The base class covers Spring's own exceptions, such as a missing header
 * or malformed JSON. Declined payments are results, so the controller maps those.
 */
@RestControllerAdvice
class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    record InvalidField(String field, String message) {}

    @ExceptionHandler
    ProblemDetail handle(CardNotFoundException e) {
        return Problems.of(HttpStatus.NOT_FOUND, "card-not-found", "Card not found", e.getMessage());
    }

    @ExceptionHandler
    ProblemDetail handle(IdempotencyConflictException e) {
        return Problems.of(
                HttpStatus.CONFLICT, "idempotency-key-conflict", "Idempotency key conflict", e.getMessage());
    }

    @ExceptionHandler
    ProblemDetail handle(InvalidStatusTransitionException e) {
        return Problems.of(
                HttpStatus.CONFLICT, "invalid-status-transition", "Invalid status transition", e.getMessage());
    }

    /** Hides the cause from the client, since it may reveal internals. */
    @ExceptionHandler
    ProblemDetail handleUnexpected(Exception e) {
        log.error("Unexpected error", e);
        return Problems.of(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "internal-error",
                "Internal server error",
                "An unexpected error occurred");
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException e, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        ProblemDetail problem = invalidRequest(invalidFields(e.getBindingResult()).toList());
        return handleExceptionInternal(e, problem, headers, status, request);
    }

    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(
            HandlerMethodValidationException e, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        ProblemDetail problem = invalidRequest(e.getParameterValidationResults().stream()
                .flatMap(ApiExceptionHandler::invalidFields)
                .toList());
        return handleExceptionInternal(e, problem, headers, status, request);
    }

    /** Jackson wraps the exception from {@link RequestSizeLimitFilter}, which would make it look like invalid JSON. */
    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(
            HttpMessageNotReadableException e, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        if (NestedExceptionUtils.getMostSpecificCause(e) instanceof ErrorResponseException cause) {
            return handleErrorResponseException(cause, cause.getHeaders(), cause.getStatusCode(), request);
        }
        return super.handleHttpMessageNotReadable(e, headers, status, request);
    }

    private static ProblemDetail invalidRequest(List<InvalidField> errors) {
        ProblemDetail problem = Problems.of(
                HttpStatus.BAD_REQUEST, "invalid-request", "Invalid request", "One or more values are invalid");
        problem.setProperty("errors", errors);
        return problem;
    }

    private static Stream<InvalidField> invalidFields(BindingResult result) {
        return result.getFieldErrors().stream()
                .map(error -> new InvalidField(error.getField(), error.getDefaultMessage()));
    }

    private static Stream<InvalidField> invalidFields(ParameterValidationResult result) {
        if (result instanceof ParameterErrors body) {
            return body.getFieldErrors().stream()
                    .map(error -> new InvalidField(error.getField(), error.getDefaultMessage()));
        }
        String name = parameterName(result);
        return result.getResolvableErrors().stream()
                .map(MessageSourceResolvable::getDefaultMessage)
                .map(message -> new InvalidField(name, message));
    }

    /** Clients know a header by its own name, not by the name of our Java parameter. */
    private static String parameterName(ParameterValidationResult result) {
        RequestHeader header = result.getMethodParameter().getParameterAnnotation(RequestHeader.class);
        return header == null ? result.getMethodParameter().getParameterName() : header.value();
    }
}
