package com.trades.trading;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

final class TradierCostData {
    private TradierCostData() {
    }

    static BigDecimal commission(JsonNode node) {
        BigDecimal value = explicitCharge(node, "commission", "commissions", "commission_amount",
                "total_commission");
        return value != null ? value : sumComponents(node, field -> field.contains("commission"));
    }

    static BigDecimal fees(JsonNode node) {
        BigDecimal value = explicitCharge(node, "fees", "fee", "fee_amount", "total_fees");
        return value != null ? value : sumComponents(node, field -> !field.contains("commission")
                && (field.contains("fee") || field.contains("tax") || field.contains("charge")));
    }

    static String withoutCosts(JsonNode source) {
        JsonNode sanitized = source.deepCopy();
        removeCostFields(sanitized);
        return sanitized.toString();
    }

    private static BigDecimal explicitCharge(JsonNode node, String... fields) {
        if (node == null) {
            return null;
        }
        for (String field : fields) {
            JsonNode value = node.get(field);
            if (value != null && !value.isNull()) {
                return decimal(value);
            }
        }
        return null;
    }

    private static BigDecimal sumComponents(JsonNode node, Predicate<String> matches) {
        if (node == null || !node.isObject()) {
            return null;
        }
        BigDecimal total = BigDecimal.ZERO;
        boolean found = false;
        for (Map.Entry<String, JsonNode> entry : node.properties()) {
            if (matches.test(entry.getKey().toLowerCase(Locale.ROOT))
                    && (entry.getValue().isNumber() || entry.getValue().isTextual())) {
                total = total.add(decimal(entry.getValue()));
                found = true;
            }
        }
        return found ? total : null;
    }

    private static BigDecimal decimal(JsonNode value) {
        BigDecimal amount = value.isNumber() ? value.decimalValue() : new BigDecimal(value.asText());
        return amount.abs();
    }

    private static void removeCostFields(JsonNode node) {
        if (node.isObject()) {
            ObjectNode object = (ObjectNode) node;
            List<String> remove = new ArrayList<>();
            object.properties().forEach(entry -> {
                String key = entry.getKey().toLowerCase(Locale.ROOT);
                if (key.contains("commission") || key.contains("fee")) {
                    remove.add(entry.getKey());
                } else {
                    removeCostFields(entry.getValue());
                }
            });
            remove.forEach(object::remove);
        } else if (node.isArray()) {
            ArrayNode array = (ArrayNode) node;
            array.forEach(TradierCostData::removeCostFields);
        }
    }
}
