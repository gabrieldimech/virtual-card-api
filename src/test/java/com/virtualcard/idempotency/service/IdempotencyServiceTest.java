package com.virtualcard.idempotency.service;

import static com.virtualcard.idempotency.domain.IdempotentOperation.SPEND;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.virtualcard.idempotency.domain.IdempotencyConflictException;
import com.virtualcard.idempotency.domain.IdempotencyRecord;
import com.virtualcard.idempotency.persistence.IdempotencyRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(MockitoExtension.class)
class IdempotencyServiceTest {

    record Result(String value) {}

    private static final String KEY = "key-1";
    private static final String HASH = "hash-1";
    private static final Instant NOW = Instant.parse("2026-01-01T10:00:00Z");
    private static final UUID RESOURCE_ID = UUID.randomUUID();
    private static final IdempotencyRecord STORED =
            new IdempotencyRecord(KEY, SPEND, HASH, 201, "{\"value\":\"stored\"}", RESOURCE_ID, NOW);

    @Mock
    private IdempotencyRepository repository;

    @Mock
    private PlatformTransactionManager transactionManager;

    @Mock
    private Supplier<IdempotentOutcome<Result>> action;

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    private IdempotencyService service;

    @BeforeEach
    void setUp() {
        service = new IdempotencyService(
                repository,
                new TransactionTemplate(transactionManager),
                JsonMapper.builder().build(),
                meters,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void runsActionAndStoresOutcomeForNewKey() {
        when(repository.find(KEY, SPEND)).thenReturn(Optional.empty());
        when(action.get()).thenReturn(new IdempotentOutcome<>(new Result("stored"), 201, RESOURCE_ID));

        assertThat(execute(HASH)).isEqualTo(new Result("stored"));

        InOrder order = inOrder(repository, transactionManager);
        order.verify(repository).insert(STORED);
        order.verify(transactionManager).commit(any());
        assertThat(replays()).isZero();
    }

    @Test
    void replaysStoredResultWithoutRunningAction() {
        when(repository.find(KEY, SPEND)).thenReturn(Optional.of(STORED));

        assertThat(execute(HASH)).isEqualTo(new Result("stored"));

        verify(action, never()).get();
        verify(repository, never()).insert(any());
        assertThat(replays()).isEqualTo(1);
    }

    @Test
    void rejectsKeyUsedForDifferentRequest() {
        when(repository.find(KEY, SPEND)).thenReturn(Optional.of(STORED));

        assertThatExceptionOfType(IdempotencyConflictException.class).isThrownBy(() -> execute("other-hash"));

        verify(action, never()).get();
        assertThat(replays()).isZero();
    }

    @Test
    void returnsWinnersResultAfterLosingRace() {
        loseRaceTo(Optional.of(STORED));

        assertThat(execute(HASH)).isEqualTo(new Result("stored"));

        InOrder order = inOrder(repository, transactionManager);
        order.verify(transactionManager).rollback(any());
        order.verify(repository).find(KEY, SPEND);
        verify(transactionManager, never()).commit(any());
        assertThat(replays()).isEqualTo(1);
    }

    @Test
    void rejectsDifferentRequestAfterLosingRace() {
        loseRaceTo(Optional.of(STORED));

        assertThatExceptionOfType(IdempotencyConflictException.class).isThrownBy(() -> execute("other-hash"));
    }

    @Test
    void rethrowsDuplicateKeyThatDidNotComeFromTheIdempotencyKey() {
        DuplicateKeyException duplicate = loseRaceTo(Optional.empty());

        assertThatThrownBy(() -> execute(HASH)).isSameAs(duplicate);
    }

    @Test
    void rollsBackAndStoresNothingWhenActionFails() {
        when(repository.find(KEY, SPEND)).thenReturn(Optional.empty());
        IllegalStateException failure = new IllegalStateException("boom");
        when(action.get()).thenThrow(failure);

        assertThatThrownBy(() -> execute(HASH)).isSameAs(failure);

        verify(repository, never()).insert(any());
        verify(transactionManager).rollback(any());
    }

    private DuplicateKeyException loseRaceTo(Optional<IdempotencyRecord> winner) {
        DuplicateKeyException duplicate = new DuplicateKeyException("duplicate");
        when(repository.find(KEY, SPEND)).thenReturn(Optional.empty(), winner);
        when(action.get()).thenReturn(new IdempotentOutcome<>(new Result("loser"), 201, UUID.randomUUID()));
        doThrow(duplicate).when(repository).insert(any());
        return duplicate;
    }

    private double replays() {
        Counter counter =
                meters.find("idempotent.replays").tag("operation", "SPEND").counter();
        return counter == null ? 0 : counter.count();
    }

    private Result execute(String requestHash) {
        return service.execute(KEY, SPEND, requestHash, Result.class, action);
    }
}
