package uk.gegc.quizmaker.shared.testing;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MySqlWorkerMetricsTest {
    @Test void reportsOnlyDeltasAndSubtractsTheSamplingQuery() {
        long[] initial = {14, 5, 1, 2, 0, 0, 405};
        assertThat(MySqlWorkerMetrics.delta(initial, new long[]{20, 6, 1, 4, 2, 5_000_000_000L, 410}))
                .isEqualTo("5 1 0 2 2 5000000000 5");
        assertThat(MySqlWorkerMetrics.delta(initial, null)).isEqualTo("unavailable");
        assertThat(MySqlWorkerMetrics.delta(initial, new long[]{20, 6, 0, 4, 2, 10, 410})).isEqualTo("unavailable");
        assertThat(MySqlWorkerMetrics.delta(initial, initial)).isEqualTo("unavailable");
    }
}
