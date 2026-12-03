package com.cloudnativeairlines.operations.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class GreatCircleTest {

    @Test
    void knownDistancesAreClose() {
        // RST-MSP ~66 nm, MSP-SXM ~2206 nm, RST-DEN ~595 nm.
        assertThat(GreatCircle.distanceNm(43.9083, -92.5, 44.8848, -93.2223)).isBetween(60.0, 72.0);
        assertThat(GreatCircle.distanceNm(44.8848, -93.2223, 18.0410, -63.1089)).isBetween(2190.0, 2225.0);
        assertThat(GreatCircle.distanceNm(43.9083, -92.5, 39.8561, -104.6737)).isBetween(585.0, 605.0);
    }

    @Test
    void zeroForTheSamePoint() {
        assertThat(GreatCircle.distanceNm(10, 20, 10, 20)).isZero();
    }
}
