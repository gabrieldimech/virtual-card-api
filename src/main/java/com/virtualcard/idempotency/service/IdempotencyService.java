package com.virtualcard.idempotency.service;

import com.virtualcard.idempotency.domain.IdempotencyConflictException;
import com.virtualcard.idempotency.domain.IdempotencyRecord;
import com.virtualcard.idempotency.domain.IdempotentOperation;
import com.virtualcard.idempotency.persistence.IdempotencyRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Runs an action at most once per idempotency key and returns the stored result on every replay. */
@Service
public class IdempotencyService {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyService.class);

    private final IdempotencyRepository repository;
    private final TransactionTemplate transaction;
    private final JsonMapper jsonMapper;
    private final MeterRegistry meters;
    private final Clock clock;

    public IdempotencyService(
            IdempotencyRepository repository,
            TransactionTemplate transaction,
            JsonMapper jsonMapper,
            MeterRegistry meters,
            Clock clock) {
        this.repository = repository;
        this.transaction = transaction;
        this.jsonMapper = jsonMapper;
        this.meters = meters;
        this.clock = clock;
    }

    /**
     * Runs the action and stores its result in one database transaction, so both are kept or neither is.
     *
     * <p>The transaction is managed here rather than with {@code @Transactional} because losing a race on the same
     * key aborts it, and the winner's result has to be read after the rollback. For the same reason, do not call
     * this inside another transaction.
     *
     * @throws IdempotencyConflictException if the key was already used for a different request
     */
    public <T> T execute(
            String key,
            IdempotentOperation operation,
            String requestHash,
            Class<T> resultType,
            Supplier<IdempotentOutcome<T>> action) {
        try {
            return transaction.execute(status -> repository
                    .find(key, operation)
                    .map(stored -> replay(stored, requestHash, resultType))
                    .orElseGet(() -> runAndStore(key, operation, requestHash, action)));
        } catch (DuplicateKeyException e) {
            // A concurrent request with the same key committed first. If there is no record, the duplicate came
            // from the action itself.
            IdempotencyRecord winner = repository.find(key, operation).orElseThrow(() -> e);
            return replay(winner, requestHash, resultType);
        }
    }

    private <T> T runAndStore(
            String key, IdempotentOperation operation, String requestHash, Supplier<IdempotentOutcome<T>> action) {
        IdempotentOutcome<T> outcome = action.get();
        repository.insert(new IdempotencyRecord(
                key,
                operation,
                requestHash,
                outcome.responseStatus(),
                jsonMapper.writeValueAsString(outcome.result()),
                outcome.resourceId(),
                clock.instant()));
        return outcome.result();
    }

    /** Logs the stored resource rather than the key, which is free text chosen by the client. */
    private <T> T replay(IdempotencyRecord stored, String requestHash, Class<T> resultType) {
        if (!stored.requestHash().equals(requestHash)) {
            log.warn(
                    "Idempotency key conflict: operation={} originalResourceId={}",
                    stored.operation(),
                    stored.resourceId());
            throw new IdempotencyConflictException(stored.key());
        }
        T result = jsonMapper.readValue(stored.responseBody(), resultType);
        Counter.builder("idempotent.replays")
                .description("Requests answered with the stored result of an earlier one")
                .tag("operation", stored.operation().name())
                .register(meters)
                .increment();
        log.info("Idempotent replay: operation={} resourceId={}", stored.operation(), stored.resourceId());
        return result;
    }
}
