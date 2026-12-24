package com.virtualcard.idempotency.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.virtualcard.idempotency.application.port.out.IdempotencyStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class IdempotencyCleanupTest {

    private static final Instant NOW = Instant.parse("2026-01-02T10:00:00Z");
    private static final Instant CUTOFF = Instant.parse("2026-01-01T10:00:00Z");
    private static final int BATCH = 10;

    private final IdempotencyStore store = mock(IdempotencyStore.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final IdempotencyCleanup cleanup = new IdempotencyCleanup(
            store,
            new TransactionTemplate(transactions),
            new IdempotencyProperties(Duration.ofDays(1), "-", BATCH),
            Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void deletesInBatchesUntilOneIsNotFullEachInItsOwnTransaction() {
        when(store.deleteCreatedBefore(CUTOFF, BATCH)).thenReturn(BATCH, BATCH, 3);

        cleanup.deleteOldKeys();

        verify(store, times(3)).deleteCreatedBefore(CUTOFF, BATCH);
        verify(transactions, times(3)).commit(null);
    }

    @Test
    void acceptsRetentionOfAnHour() {
        assertThat(new IdempotencyProperties(Duration.ofHours(1), "-", BATCH).retention())
                .isEqualTo(Duration.ofHours(1));
    }

    /** Otherwise keys would be deleted while clients still retry with them, and a payment could be made twice. */
    @ParameterizedTest
    @ValueSource(strings = {"PT-1H", "PT0S", "PT0.024S", "PT59M59S"})
    void rejectsRetentionUnderAnHour(Duration retention) {
        assertThatIllegalArgumentException().isThrownBy(() -> new IdempotencyProperties(retention, "-", BATCH));
    }
}
