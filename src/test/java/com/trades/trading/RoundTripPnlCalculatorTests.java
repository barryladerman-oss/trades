package com.trades.trading;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RoundTripPnlCalculatorTests {
    private static final String CONTRACT = "SPY261218C00600000";

    @Test
    void matchesPartialLongClosesToOpeningLotsInFifoOrder() {
        Map<String, RoundTripPnlCalculator.OrderMatches> matches = RoundTripPnlCalculator.calculate(List.of(
                fill("open-1", "BTO", "1", "1.00", "2026-10-01 09:00:00"),
                fill("open-2", "BTO", "2", "1.50", "2026-10-02 09:00:00"),
                fill("close-1", "STC", "2", "2.00", "2026-10-03 09:00:00"),
                fill("close-2", "STC", "1", "1.00", "2026-10-04 09:00:00")));

        assertThat(matches.get("close-1").realizedPnl()).isEqualByComparingTo("150.00");
        assertThat(matches.get("close-2").realizedPnl()).isEqualByComparingTo("-50.00");
        assertThat(matches.get("open-1").realizedPnl()).isEqualByComparingTo("100.00");
        assertThat(matches.get("open-2").realizedPnl()).isEqualByComparingTo("0.00");
        assertThat(matches.get("open-1").linkedOrderIds()).containsExactly("close-1");
        assertThat(matches.get("open-2").linkedOrderIds()).containsExactly("close-1", "close-2");
        assertThat(matches.get("close-1").linkedOrderIds()).containsExactly("open-1", "open-2");
        assertThat(matches.get("open-1").linkedPnl()).containsEntry("close-1", new BigDecimal("100.00"));
        assertThat(matches.get("open-2").linkedPnl()).containsEntry("close-1", new BigDecimal("50.00"))
                .containsEntry("close-2", new BigDecimal("-50.00"));
    }

    @Test
    void calculatesShortRoundTripAndIgnoresUnmatchedClosingQuantity() {
        Map<String, RoundTripPnlCalculator.OrderMatches> matches = RoundTripPnlCalculator.calculate(List.of(
                fill("short-open", "STO", "1", "3.00", "2026-10-01 09:00:00"),
                fill("short-close", "BTC", "2", "1.00", "2026-10-02 09:00:00")));

        assertThat(matches.get("short-close").realizedPnl()).isEqualByComparingTo("200.00");
        assertThat(matches.get("short-open").realizedPnl()).isEqualByComparingTo("200.00");
        assertThat(matches.get("short-open").linkedOrderIds()).containsExactly("short-close");
        assertThat(matches.get("short-open").linkedPnl()).containsEntry("short-close", new BigDecimal("200.00"));
    }

    @Test
    void processesOpeningFillsBeforeClosingFillsWithTheSameTimestamp() {
        Map<String, RoundTripPnlCalculator.OrderMatches> matches = RoundTripPnlCalculator.calculate(List.of(
                fill("a-close", "STC", "1", "2.00", "2026-10-01 09:00:00"),
                fill("z-open", "BTO", "1", "1.00", "2026-10-01 09:00:00")));

        assertThat(matches.get("a-close").realizedPnl()).isEqualByComparingTo("100.00");
        assertThat(matches.get("z-open").realizedPnl()).isEqualByComparingTo("100.00");
        assertThat(matches.get("z-open").linkedOrderIds()).containsExactly("a-close");
    }

    @Test
    void identifiesPartiallyOpenAndFullyClosedOpeningOrders() {
        Map<String, RoundTripPnlCalculator.OrderMatches> partiallyOpen = RoundTripPnlCalculator.calculate(List.of(
                fill("open", "BTO", "2", "1.00", "2026-10-01 09:00:00"),
                fill("close", "STC", "1", "2.00", "2026-10-02 09:00:00")));
        assertThat(partiallyOpen.get("open").hasOpenQuantity()).isTrue();
        assertThat(partiallyOpen.get("open").openQuantity()).isEqualByComparingTo("1");
        assertThat(partiallyOpen.get("close").hasOpenQuantity()).isFalse();

        Map<String, RoundTripPnlCalculator.OrderMatches> fullyClosed = RoundTripPnlCalculator.calculate(List.of(
                fill("open", "BTO", "2", "1.00", "2026-10-01 09:00:00"),
                fill("close", "STC", "2", "2.00", "2026-10-02 09:00:00")));
        assertThat(fullyClosed.get("open").hasOpenQuantity()).isFalse();
        assertThat(fullyClosed.get("open").openQuantity()).isEqualByComparingTo("0");
    }

    private static RoundTripPnlCalculator.Fill fill(String orderId, String side, String quantity,
                                                     String price, String timestamp) {
        return new RoundTripPnlCalculator.Fill(orderId, 0, CONTRACT, side,
                new BigDecimal(quantity), new BigDecimal(price), timestamp);
    }
}
