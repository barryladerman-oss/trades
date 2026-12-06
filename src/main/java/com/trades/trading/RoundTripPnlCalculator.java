package com.trades.trading;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class RoundTripPnlCalculator {
    private static final BigDecimal OPTION_MULTIPLIER = BigDecimal.valueOf(100);

    private RoundTripPnlCalculator() {
    }

    public static Map<String, OrderMatches> calculate(List<Fill> fills) {
        Map<String, Deque<Lot>> longLots = new LinkedHashMap<>();
        Map<String, Deque<Lot>> shortLots = new LinkedHashMap<>();
        Map<String, BigDecimal> realizedPnl = new LinkedHashMap<>();
        Map<String, Set<String>> linkedOrders = new LinkedHashMap<>();
        Map<String, Map<String, BigDecimal>> linkedPnl = new LinkedHashMap<>();
        Map<String, Map<String, BigDecimal>> linkedQuantity = new LinkedHashMap<>();
        Set<String> openingOrders = new LinkedHashSet<>();
        Map<String, BigDecimal> openQuantities = new LinkedHashMap<>();

        List<Fill> validFills = fills.stream()
                .filter(fill -> fill.optionSymbol() != null && fill.side() != null
                        && fill.quantity() != null && fill.price() != null)
                .toList();
        validFills.stream().filter(fill -> "BTO".equals(fill.side()) || "STO".equals(fill.side()))
                .map(Fill::orderId).forEach(openingOrders::add);
        validFills.stream()
                .sorted(Comparator.comparing(Fill::timestamp, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparingInt(fill -> isClosing(fill.side()) ? 1 : 0)
                        .thenComparing(Fill::orderId).thenComparingInt(Fill::legIndex))
                .forEach(fill -> {
                    switch (fill.side()) {
                        case "BTO" -> addLot(longLots, fill);
                        case "STO" -> addLot(shortLots, fill);
                        case "STC" -> closeLots(longLots, fill, true, realizedPnl, linkedOrders, linkedPnl,
                                linkedQuantity);
                        case "BTC" -> closeLots(shortLots, fill, false, realizedPnl, linkedOrders, linkedPnl,
                                linkedQuantity);
                        default -> {
                        }
                    }
                });

        longLots.values().forEach(lots -> lots.stream().filter(lot -> lot.remaining().signum() > 0)
                .forEach(lot -> openQuantities.merge(lot.orderId(), lot.remaining(), BigDecimal::max)));
        shortLots.values().forEach(lots -> lots.stream().filter(lot -> lot.remaining().signum() > 0)
                .forEach(lot -> openQuantities.merge(lot.orderId(), lot.remaining(), BigDecimal::max)));

        Set<String> resultOrderIds = new LinkedHashSet<>(openingOrders);
        resultOrderIds.addAll(linkedOrders.keySet());
        Map<String, OrderMatches> result = new LinkedHashMap<>();
        resultOrderIds.forEach(orderId -> {
            BigDecimal gross = realizedPnl.get(orderId);
            result.put(orderId, new OrderMatches(gross,
                    List.copyOf(linkedOrders.getOrDefault(orderId, Set.of())),
                    Map.copyOf(linkedPnl.getOrDefault(orderId, Map.of())),
                    Map.copyOf(linkedQuantity.getOrDefault(orderId, Map.of())),
                    openQuantities.getOrDefault(orderId, BigDecimal.ZERO)));
        });
        return result;
    }

    private static boolean isClosing(String side) {
        return "STC".equals(side) || "BTC".equals(side);
    }

    private static void addLot(Map<String, Deque<Lot>> lotsBySymbol, Fill fill) {
        BigDecimal quantity = fill.quantity().abs();
        if (quantity.signum() > 0) {
            lotsBySymbol.computeIfAbsent(fill.optionSymbol(), ignored -> new ArrayDeque<>())
                    .addLast(new Lot(fill.orderId(), quantity, fill.price()));
        }
    }

    private static void closeLots(Map<String, Deque<Lot>> lotsBySymbol, Fill closingFill, boolean closingLong,
                                  Map<String, BigDecimal> realizedPnl, Map<String, Set<String>> linkedOrders,
                                  Map<String, Map<String, BigDecimal>> linkedPnl,
                                  Map<String, Map<String, BigDecimal>> linkedQuantity) {
        Deque<Lot> lots = lotsBySymbol.get(closingFill.optionSymbol());
        if (lots == null) {
            return;
        }
        BigDecimal remaining = closingFill.quantity().abs();
        while (remaining.signum() > 0 && !lots.isEmpty()) {
            Lot opening = lots.peekFirst();
            BigDecimal matched = remaining.min(opening.remaining());
            BigDecimal priceDifference = closingLong
                    ? closingFill.price().subtract(opening.price())
                    : opening.price().subtract(closingFill.price());
            BigDecimal pnl = priceDifference.multiply(matched).multiply(OPTION_MULTIPLIER);
            realizedPnl.merge(closingFill.orderId(), pnl, BigDecimal::add);
            realizedPnl.merge(opening.orderId(), pnl, BigDecimal::add);
            link(linkedOrders, opening.orderId(), closingFill.orderId());
            linkPnl(linkedPnl, opening.orderId(), closingFill.orderId(), pnl);
            linkedQuantity.computeIfAbsent(opening.orderId(), ignored -> new LinkedHashMap<>())
                    .merge(closingFill.orderId(), matched, BigDecimal::add);
            linkedQuantity.computeIfAbsent(closingFill.orderId(), ignored -> new LinkedHashMap<>())
                    .merge(opening.orderId(), matched, BigDecimal::add);
            opening.reduce(matched);
            remaining = remaining.subtract(matched);
            if (opening.remaining().signum() == 0) {
                lots.removeFirst();
            }
        }
    }

    private static void link(Map<String, Set<String>> linkedOrders, String firstOrderId, String secondOrderId) {
        if (firstOrderId.equals(secondOrderId)) {
            return;
        }
        linkedOrders.computeIfAbsent(firstOrderId, ignored -> new LinkedHashSet<>()).add(secondOrderId);
        linkedOrders.computeIfAbsent(secondOrderId, ignored -> new LinkedHashSet<>()).add(firstOrderId);
    }

    private static void linkPnl(Map<String, Map<String, BigDecimal>> linkedPnl,
                                String firstOrderId, String secondOrderId, BigDecimal pnl) {
        linkedPnl.computeIfAbsent(firstOrderId, ignored -> new LinkedHashMap<>())
                .merge(secondOrderId, pnl, BigDecimal::add);
        linkedPnl.computeIfAbsent(secondOrderId, ignored -> new LinkedHashMap<>())
                .merge(firstOrderId, pnl, BigDecimal::add);
    }

    public record Fill(String orderId, int legIndex, String optionSymbol, String side,
                       BigDecimal quantity, BigDecimal price, String timestamp) {
    }

    public record OrderMatches(BigDecimal realizedPnl, List<String> linkedOrderIds,
                               Map<String, BigDecimal> linkedPnl, Map<String, BigDecimal> linkedQuantity,
                               BigDecimal openQuantity) {
        public boolean hasOpenQuantity() {
            return openQuantity.signum() > 0;
        }
    }

    private static final class Lot {
        private final String orderId;
        private BigDecimal remaining;
        private final BigDecimal price;

        private Lot(String orderId, BigDecimal remaining, BigDecimal price) {
            this.orderId = orderId;
            this.remaining = remaining;
            this.price = price;
        }

        private String orderId() {
            return orderId;
        }

        private BigDecimal remaining() {
            return remaining;
        }

        private BigDecimal price() {
            return price;
        }

        private void reduce(BigDecimal quantity) {
            remaining = remaining.subtract(quantity);
        }
    }
}
