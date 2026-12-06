package com.trades.trading;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
public class TradingJournalPairingStore {
    private final JdbcTemplate jdbcTemplate;

    public TradingJournalPairingStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Map<String, RoundTripPnlCalculator.OrderMatches> readIfAvailable(String environment) {
        Integer snapshots = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM tradingJournalPairingSnapshots
                WHERE tradeEnvironmentsFk = (SELECT pk FROM tradeEnvironments WHERE code = ?)
                """, Integer.class, environment);
        if (snapshots == null || snapshots == 0) {
            return null;
        }

        Map<String, Accumulator> accumulated = new LinkedHashMap<>();
        List<Map<String, Object>> pairings = jdbcTemplate.queryForList("""
                SELECT openingOrderId, closingOrderId, matchedQuantity, grossPnl
                FROM tradingJournalPairings
                WHERE tradeEnvironmentsFk = (SELECT pk FROM tradeEnvironments WHERE code = ?)
                ORDER BY openingOrderId, closingOrderId
                """, environment);
        pairings.forEach(row -> {
            String openingId = String.valueOf(row.get("openingOrderId"));
            String closingId = String.valueOf(row.get("closingOrderId"));
            BigDecimal quantity = decimal(row.get("matchedQuantity"));
            BigDecimal gross = decimal(row.get("grossPnl"));
            accumulated.computeIfAbsent(openingId, ignored -> new Accumulator()).add(closingId, quantity, gross);
            accumulated.computeIfAbsent(closingId, ignored -> new Accumulator()).add(openingId, quantity, gross);
        });

        Map<String, RoundTripPnlCalculator.OrderMatches> result = new LinkedHashMap<>();
        accumulated.forEach((orderId, matches) -> result.put(orderId, matches.toOrderMatches()));
        return result;
    }

    @Transactional
    public void save(String environment, List<Map<String, Object>> rows,
                     Map<String, RoundTripPnlCalculator.OrderMatches> matches) {
        Integer environmentId = jdbcTemplate.queryForObject(
                "SELECT pk FROM tradeEnvironments WHERE code = ?", Integer.class, environment);
        if (environmentId == null) {
            throw new IllegalStateException("Unknown trading environment: " + environment);
        }
        jdbcTemplate.update("DELETE FROM tradingJournalPairings WHERE tradeEnvironmentsFk = ?", environmentId);

        Set<String> openingOrders = new LinkedHashSet<>();
        Set<String> closingOrders = new LinkedHashSet<>();
        rows.forEach(row -> {
            String orderId = String.valueOf(row.get("tradierOrderId"));
            String side = String.valueOf(row.get("side"));
            if ("BTO".equals(side) || "STO".equals(side)) {
                openingOrders.add(orderId);
            } else if ("BTC".equals(side) || "STC".equals(side)) {
                closingOrders.add(orderId);
            }
        });

        matches.forEach((openingId, openingMatches) -> {
            if (!openingOrders.contains(openingId)) {
                return;
            }
            for (String closingId : openingMatches.linkedOrderIds()) {
                if (!closingOrders.contains(closingId)) {
                    continue;
                }
                BigDecimal gross = openingMatches.linkedPnl().get(closingId);
                BigDecimal quantity = openingMatches.linkedQuantity().get(closingId);
                if (gross == null || quantity == null) {
                    continue;
                }
                jdbcTemplate.update("""
                        INSERT INTO tradingJournalPairings (
                            tradeEnvironmentsFk, openingOrderId, closingOrderId, matchedQuantity,
                            grossPnl)
                        VALUES (?, ?, ?, ?, ?)
                        ON DUPLICATE KEY UPDATE
                            matchedQuantity = VALUES(matchedQuantity),
                            grossPnl = VALUES(grossPnl)
                        """, environmentId, openingId, closingId, quantity, gross);
            }
        });

        jdbcTemplate.update("""
                INSERT INTO tradingJournalPairingSnapshots (tradeEnvironmentsFk, calculatedAt)
                VALUES (?, CURRENT_TIMESTAMP)
                ON DUPLICATE KEY UPDATE calculatedAt = CURRENT_TIMESTAMP
                """, environmentId);
    }

    private static BigDecimal decimal(Object value) {
        if (value == null) {
            return null;
        }
        return value instanceof BigDecimal decimal ? decimal : new BigDecimal(value.toString());
    }

    private static final class Accumulator {
        private final Set<String> linkedOrderIds = new LinkedHashSet<>();
        private final Map<String, BigDecimal> linkedPnl = new LinkedHashMap<>();
        private final Map<String, BigDecimal> linkedQuantity = new LinkedHashMap<>();
        private BigDecimal grossPnl = BigDecimal.ZERO;

        private void add(String linkedId, BigDecimal quantity, BigDecimal gross) {
            linkedOrderIds.add(linkedId);
            linkedPnl.put(linkedId, gross);
            linkedQuantity.put(linkedId, quantity);
            grossPnl = grossPnl.add(gross);
        }

        private RoundTripPnlCalculator.OrderMatches toOrderMatches() {
            return new RoundTripPnlCalculator.OrderMatches(grossPnl, List.copyOf(linkedOrderIds),
                    Map.copyOf(linkedPnl), Map.copyOf(linkedQuantity), BigDecimal.ZERO);
        }
    }
}
