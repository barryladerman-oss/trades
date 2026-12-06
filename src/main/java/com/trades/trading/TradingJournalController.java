package com.trades.trading;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/trades/journal")
public class TradingJournalController {
    private final JdbcTemplate jdbcTemplate;
    private final TradierEnvironment environmentSource;
    private final TradierGateway gateway;
    private final TradingJournalPairingStore pairingStore;

    public TradingJournalController(JdbcTemplate jdbcTemplate, TradierEnvironment environmentSource) {
        this(jdbcTemplate, environmentSource, null, new TradingJournalPairingStore(jdbcTemplate));
    }

    public TradingJournalController(JdbcTemplate jdbcTemplate, TradierEnvironment environmentSource,
                                   TradierGateway gateway) {
        this(jdbcTemplate, environmentSource, gateway, new TradingJournalPairingStore(jdbcTemplate));
    }

    @Autowired
    public TradingJournalController(JdbcTemplate jdbcTemplate, TradierEnvironment environmentSource,
                                   TradierGateway gateway, TradingJournalPairingStore pairingStore) {
        this.jdbcTemplate = jdbcTemplate;
        this.environmentSource = environmentSource;
        this.gateway = gateway;
        this.pairingStore = pairingStore;
    }

    @GetMapping
    public List<Map<String, Object>> journal(
            @RequestParam(name = "refreshMoneyness", defaultValue = "false") boolean refreshMoneyness) {
        return buildJournal(refreshMoneyness);
    }

    public List<Map<String, Object>> journal() {
        return buildJournal(false);
    }

    private List<Map<String, Object>> buildJournal(boolean refreshMoneyness) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT tradierOrderId, legIndex, symbol, spreadType, orderKind, orderStatus, side, optionType,
                       optionSymbol, CAST(expiration AS CHAR(10)) AS expiration, strike, orderQuantity,
                       orderAvgFillPrice, orderExecQuantity, legQuantity,
                       legAvgFillPrice, legExecQuantity, CAST(orderCreatedAt AS CHAR(30)) AS orderCreatedAt,
                       CAST(orderTransactionAt AS CHAR(30)) AS orderTransactionAt, environment, tradierPartner,
                       expirationOutcome
                FROM tradingJournalLegDetails
                WHERE environment = ?
                ORDER BY orderCreatedAt DESC, tradierOrderId DESC, legIndex
                """, environmentSource.environment());
        String environment = environmentSource.environment();
        List<RoundTripPnlCalculator.Fill> fills = rows.stream()
                .map(TradingJournalController::toFill)
                .filter(java.util.Objects::nonNull)
                .toList();
        Map<String, RoundTripPnlCalculator.OrderMatches> calculatedMatches =
                RoundTripPnlCalculator.calculate(fills);
        Map<String, RoundTripPnlCalculator.OrderMatches> cachedMatches = pairingStore.readIfAvailable(environment);
        if (cachedMatches == null) {
            cachedMatches = calculatedMatches;
            pairingStore.save(environment, rows, calculatedMatches);
        }
        Map<String, RoundTripPnlCalculator.OrderMatches> matches = cachedMatches;
        rows.forEach(row -> {
            String orderId = String.valueOf(row.get("tradierOrderId"));
            RoundTripPnlCalculator.OrderMatches orderMatches = matches.get(orderId);
            row.put("roundTripPnl", orderMatches == null ? null : orderMatches.realizedPnl());
            row.put("linkedOrderIds", orderMatches == null ? List.of() : orderMatches.linkedOrderIds());
            row.put("linkedPnl", orderMatches == null ? Map.of() : orderMatches.linkedPnl());
            RoundTripPnlCalculator.OrderMatches currentMatches = calculatedMatches.get(orderId);
            row.put("hasOpenQuantity", currentMatches != null && currentMatches.hasOpenQuantity());
            row.put("openQuantity", currentMatches == null ? BigDecimal.ZERO : currentMatches.openQuantity());
        });
        enrichMoneyness(rows, refreshMoneyness);
        return rows;
    }

    @GetMapping("/costs")
    public AccountCostSummary accountCosts(
            @RequestParam(name = "startDate", required = false) LocalDate startDate,
            @RequestParam(name = "endDate", required = false) LocalDate endDate) {
        if (startDate != null && endDate != null && startDate.isAfter(endDate)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Start date must not be after end date.");
        }
        if (gateway == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Tradier account history is unavailable.");
        }
        JsonNode response = gateway.accountHistory(environmentSource.environment(), startDate, endDate);
        if (response == null || response.has("errors")) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Tradier returned no account history.");
        }
        JsonNode historyEvents = response.path("history").path("event");
        List<JsonNode> events = new ArrayList<>();
        if (historyEvents.isArray()) {
            historyEvents.forEach(events::add);
        } else if (historyEvents.isObject()) {
            events.add(historyEvents);
        } else if (!historyEvents.isMissingNode() && !historyEvents.isNull()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Tradier returned an invalid account history response.");
        }

        BigDecimal commissions = BigDecimal.ZERO;
        BigDecimal feesAndCharges = BigDecimal.ZERO;
        int inRangeEvents = 0;
        int commissionEvents = 0;
        int feeEvents = 0;
        int reportedEvents = 0;
        for (JsonNode event : events) {
            LocalDate date = historyDate(event);
            if (startDate != null && (date == null || date.isBefore(startDate))
                    || endDate != null && (date == null || date.isAfter(endDate))) {
                continue;
            }
            inRangeEvents++;
            JsonNode trade = event.path("trade");
            BigDecimal commission = firstCharge(TradierCostData.commission(event), TradierCostData.commission(trade));
            BigDecimal fees = firstCharge(TradierCostData.fees(event), TradierCostData.fees(trade));
            if (commission != null || fees != null) {
                reportedEvents++;
            }
            if (commission != null) {
                commissionEvents++;
                commissions = commissions.add(commission);
            }
            if (fees != null) {
                feeEvents++;
                feesAndCharges = feesAndCharges.add(fees);
            }
        }
        return new AccountCostSummary(environmentSource.environment(), startDate, endDate, inRangeEvents,
                commissionEvents, feeEvents, reportedEvents, commissions, feesAndCharges,
                commissions.add(feesAndCharges));
    }

    private static BigDecimal firstCharge(BigDecimal eventCharge, BigDecimal tradeCharge) {
        return eventCharge == null ? tradeCharge : eventCharge;
    }

    private static LocalDate historyDate(JsonNode event) {
        String timestamp = event.path("date").asText(null);
        if (timestamp == null || timestamp.length() < 10) {
            return null;
        }
        try {
            return LocalDate.parse(timestamp.substring(0, 10));
        } catch (DateTimeParseException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Tradier returned an invalid account history date.", exception);
        }
    }

    public record AccountCostSummary(String environment, LocalDate startDate, LocalDate endDate,
                                     int historyEvents, int eventsWithCommissions, int eventsWithFees,
                                     int eventsWithReportedCosts, BigDecimal commissions,
                                     BigDecimal feesAndCharges, BigDecimal totalCosts) {
    }

    private void enrichMoneyness(List<Map<String, Object>> rows, boolean refreshMissingPrices) {
        Map<String, BigDecimal> closingPrices = new HashMap<>();
        Map<String, String> errors = new HashMap<>();
        String environment = environmentSource.environment();
        for (Map<String, Object> row : rows) {
            if (row.get("expirationOutcome") == null || row.get("expiration") == null
                    || row.get("strike") == null) {
                continue;
            }
            String symbol = String.valueOf(row.get("symbol"));
            String expiration = String.valueOf(row.get("expiration"));
            String optionType = String.valueOf(row.get("optionType"));
            if (!"CALL".equalsIgnoreCase(optionType) && !"PUT".equalsIgnoreCase(optionType)) {
                continue;
            }
            String key = symbol + "|" + expiration;
            if (!closingPrices.containsKey(key) && !errors.containsKey(key)) {
                BigDecimal cached = cachedUnderlyingClose(symbol, expiration, environment);
                if (cached != null) {
                    closingPrices.put(key, cached);
                }
            }
            if (refreshMissingPrices && !closingPrices.containsKey(key) && !errors.containsKey(key)) {
                try {
                    BigDecimal fetched = gateway == null ? null
                            : gateway.underlyingClose(symbol, LocalDate.parse(expiration));
                    closingPrices.put(key, fetched);
                    if (fetched != null) {
                        saveUnderlyingClose(symbol, expiration, environment, fetched);
                    }
                } catch (RuntimeException exception) {
                    errors.put(key, String.valueOf(exception.getMessage()));
                }
            }
            BigDecimal close = closingPrices.get(key);
            if (close == null) {
                if (errors.containsKey(key)) {
                    row.put("expirationMoneynessError", errors.get(key));
                }
                continue;
            }
            BigDecimal strike = decimal(row.get("strike"));
            int comparison = close.compareTo(strike);
            boolean inTheMoney = "CALL".equalsIgnoreCase(optionType)
                    ? comparison > 0 : comparison < 0;
            row.put("expirationUnderlyingClose", close);
            row.put("expirationMoneyness", comparison == 0 ? "ATM" : inTheMoney ? "ITM" : "OTM");
        }
    }

    private BigDecimal cachedUnderlyingClose(String symbol, String expiration, String environment) {
        List<BigDecimal> values = jdbcTemplate.query("""
                SELECT closePrice FROM tradingJournalUnderlyingCloses
                WHERE symbol = ? AND expirationDate = ?
                  AND tradeEnvironmentsFk = (SELECT pk FROM tradeEnvironments WHERE code = ?)
                """, (resultSet, rowNumber) -> resultSet.getBigDecimal(1), symbol,
                LocalDate.parse(expiration), environment);
        return values.isEmpty() ? null : values.get(0);
    }

    private void saveUnderlyingClose(String symbol, String expiration, String environment, BigDecimal close) {
        jdbcTemplate.update("""
                INSERT INTO tradingJournalUnderlyingCloses (
                    symbol, expirationDate, tradeEnvironmentsFk, closePrice, fetchedAt)
                VALUES (?, ?, (SELECT pk FROM tradeEnvironments WHERE code = ?), ?, CURRENT_TIMESTAMP)
                ON DUPLICATE KEY UPDATE closePrice = VALUES(closePrice), fetchedAt = CURRENT_TIMESTAMP
                """, symbol, LocalDate.parse(expiration), environment, close);
    }

    private static RoundTripPnlCalculator.Fill toFill(Map<String, Object> row) {
        String side = String.valueOf(row.get("side"));
        BigDecimal quantity = decimal(row.get("legExecQuantity"));
        if ((quantity == null || quantity.signum() == 0)
                && "FILLED".equalsIgnoreCase(String.valueOf(row.get("orderStatus")))) {
            quantity = decimal(row.get("legQuantity"));
        }
        if (quantity == null || quantity.signum() == 0) {
            return null;
        }
        Object timestamp = row.get("orderTransactionAt") == null
                ? row.get("orderCreatedAt") : row.get("orderTransactionAt");
        return new RoundTripPnlCalculator.Fill(
                String.valueOf(row.get("tradierOrderId")),
                ((Number) row.get("legIndex")).intValue(),
                (String) row.get("optionSymbol"),
                side,
                quantity,
                decimal(row.get("legAvgFillPrice")),
                timestamp == null ? null : timestamp.toString());
    }

    private static BigDecimal decimal(Object value) {
        if (value == null) {
            return null;
        }
        return value instanceof BigDecimal decimal ? decimal : new BigDecimal(value.toString());
    }
}
