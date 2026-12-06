package com.trades.trading;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public interface TradierGateway {
    List<SymbolSuggestion> symbols(String query);

    List<LocalDate> expirations(String symbol);

    List<BigDecimal> strikes(String symbol, LocalDate expiration, OptionType optionType);

    BigDecimal underlyingPrice(String symbol);

    UnderlyingQuote underlyingQuote(String symbol);

    default BigDecimal underlyingClose(String symbol, LocalDate date) {
        return null;
    }

    BigDecimal underlyingThirtyDayAtmIv(String symbol);

    List<UnderlyingBar> underlyingTimesales(String symbol);

    List<OptionQuote> quotes(TradeRequest trade);

    JsonNode preview(TradeRequest trade);

    default JsonNode accountHistory(String environment) {
        throw new UnsupportedOperationException("Account history is not supported.");
    }

    default JsonNode accountHistory(String environment, LocalDate startDate, LocalDate endDate) {
        return accountHistory(environment);
    }

    default JsonNode accountOrders(String environment) {
        throw new UnsupportedOperationException("Account order listing by environment is not supported.");
    }

    default JsonNode accountOrders() {
        throw new UnsupportedOperationException("Account order listing is not supported.");
    }

    default JsonNode orderStatus(String orderId) {
        throw new UnsupportedOperationException("Order status lookup is not supported.");
    }

    default JsonNode accountPositions() {
        throw new UnsupportedOperationException("Account positions are not supported.");
    }

    default JsonNode accountPositions(String environment) {
        return accountPositions();
    }

    default JsonNode cancelOrder(String orderId) {
        throw new UnsupportedOperationException("Order cancellation is not supported.");
    }

    default java.util.Map<String, List<String>> previewRequest(TradeRequest trade) {
        return java.util.Map.of();
    }

    JsonNode submit(TradeRequest trade);
}
