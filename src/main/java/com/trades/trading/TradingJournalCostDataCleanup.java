package com.trades.trading;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

@Component
public class TradingJournalCostDataCleanup implements ApplicationRunner {
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public TradingJournalCostDataCleanup(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public void run(ApplicationArguments args) {
        sanitize("tradingJournalLegs", "legJson", "pk");
        sanitize("tradingJournalOptionOutcomes", "eventJson", "optionSymbol", "tradeEnvironmentsFk");
        sanitize("tradeOrderEvents", "requestJson", "pk");
        sanitize("tradeOrderEvents", "responseJson", "pk");
    }

    private void sanitize(String table, String column, String... keyColumns) {
        List<String> keys = List.of(keyColumns);
        String query = "SELECT " + String.join(", ", keys) + ", " + column + " AS storedJson FROM " + table
                + " WHERE " + column + " IS NOT NULL AND (LOWER(" + column
                + ") LIKE '%commission%' OR LOWER(" + column + ") LIKE '%fee%')";
        List<StoredJson> rows = jdbcTemplate.query(query, (result, row) -> {
            List<Object> rowKeys = new java.util.ArrayList<>();
            for (String key : keys) {
                rowKeys.add(result.getObject(key));
            }
            return new StoredJson(rowKeys, result.getString("storedJson"));
        });
        for (StoredJson row : rows) {
            String sanitized;
            try {
                JsonNode json = objectMapper.readTree(row.value());
                sanitized = TradierCostData.withoutCosts(json);
            } catch (JsonProcessingException exception) {
                throw new IllegalStateException("Could not clean cost fields from " + table + " row " + row.keys(),
                        exception);
            }
            if (!Objects.equals(row.value(), sanitized)) {
                String conditions = String.join(" AND ", keys.stream().map(key -> key + " = ?").toList());
                List<Object> parameters = new java.util.ArrayList<>();
                parameters.add(sanitized);
                parameters.addAll(row.keys());
                jdbcTemplate.update("UPDATE " + table + " SET " + column + " = ? WHERE " + conditions,
                        parameters.toArray());
            }
        }
    }

    private record StoredJson(List<Object> keys, String value) {
    }
}
