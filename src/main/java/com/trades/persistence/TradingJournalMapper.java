package com.trades.persistence;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Mapper
public interface TradingJournalMapper {
    // Orders rebuilt from the account history feed carry ids starting with "H" and are regenerated on each import.
    @Delete("DELETE FROM tradeOrderEvents WHERE tradierOrderId LIKE 'H%'")
    int deleteImportedHistoryEvents();

    @Delete("DELETE FROM tradeOrderLegs WHERE tradeOrdersFk IN (SELECT pk FROM tradeOrders WHERE tradierOrderId LIKE 'H%')")
    int deleteImportedHistoryOrderLegs();

    @Delete("DELETE FROM tradeOrders WHERE tradierOrderId LIKE 'H%'")
    int deleteImportedHistoryOrders();

    @Delete("DELETE FROM tradingJournalLegs WHERE tradierOrderId LIKE 'H%'")
    int deleteImportedHistoryJournalLegs();

    @Insert("""
            INSERT INTO ivTrackedSymbols (symbol)
            VALUES (#{symbol})
            ON DUPLICATE KEY UPDATE symbol = VALUES(symbol)
            """)
    int trackSymbol(@Param("symbol") String symbol);

    @Select("SELECT pk FROM ivTrackedSymbols WHERE symbol = #{symbol}")
    Integer findSymbolPk(@Param("symbol") String symbol);

    @Insert("""
            INSERT INTO tradingJournalLegs (
                tradierOrderId, tradierLegId, legIndex, ivTrackedSymbolsFk, spreadTypesFk, optionTypesFk,
                openingActionsFk, tradeEnvironmentsFk, orderClass, orderKind, orderStatus, orderDuration,
                orderQuantity, orderPrice, orderAvgFillPrice, orderExecQuantity, orderCreatedAt,
                orderTransactionAt,
                side, optionSymbol, expiration, strike,
                legStatus, legQuantity,
                legAvgFillPrice, legExecQuantity, legRemainingQuantity, legJson)
            VALUES (
                #{leg.tradierOrderId}, #{leg.tradierLegId}, #{leg.legIndex}, #{leg.symbolPk},
                (SELECT pk FROM spreadTypes WHERE code = #{leg.spreadType}),
                (SELECT pk FROM optionTypes WHERE code = #{leg.optionType}),
                (SELECT pk FROM openingActions WHERE code = #{leg.action}),
                (SELECT pk FROM tradeEnvironments WHERE code = #{leg.environment}),
                #{leg.orderClass}, #{leg.orderKind}, #{leg.orderStatus}, #{leg.orderDuration},
                #{leg.orderQuantity}, #{leg.orderPrice}, #{leg.orderAvgFillPrice}, #{leg.orderExecQuantity},
                #{leg.orderCreatedAt}, #{leg.orderTransactionAt}, #{leg.side},
                #{leg.optionSymbol},
                #{leg.expiration}, #{leg.strike}, #{leg.legStatus}, #{leg.legQuantity},
                #{leg.legAvgFillPrice}, #{leg.legExecQuantity}, #{leg.legRemainingQuantity}, #{leg.legJson})
            ON DUPLICATE KEY UPDATE
                tradierLegId = VALUES(tradierLegId),
                ivTrackedSymbolsFk = VALUES(ivTrackedSymbolsFk),
                spreadTypesFk = VALUES(spreadTypesFk),
                optionTypesFk = VALUES(optionTypesFk),
                openingActionsFk = VALUES(openingActionsFk),
                orderClass = VALUES(orderClass),
                orderKind = VALUES(orderKind),
                orderStatus = VALUES(orderStatus),
                orderDuration = VALUES(orderDuration),
                orderQuantity = VALUES(orderQuantity),
                orderPrice = VALUES(orderPrice),
                orderAvgFillPrice = VALUES(orderAvgFillPrice),
                orderExecQuantity = VALUES(orderExecQuantity),
                orderCreatedAt = VALUES(orderCreatedAt),
                orderTransactionAt = VALUES(orderTransactionAt),
                side = VALUES(side),
                optionSymbol = VALUES(optionSymbol),
                expiration = VALUES(expiration),
                strike = VALUES(strike),
                legStatus = VALUES(legStatus),
                legQuantity = VALUES(legQuantity),
                legAvgFillPrice = VALUES(legAvgFillPrice),
                legExecQuantity = VALUES(legExecQuantity),
                legRemainingQuantity = VALUES(legRemainingQuantity),
                legJson = VALUES(legJson),
                importedAt = CURRENT_TIMESTAMP
            """)
    int upsertLeg(@Param("leg") ImportedLeg leg);

    @Insert("""
            INSERT INTO tradingJournalOptionOutcomes (optionSymbol, tradeEnvironmentsFk, outcome, eventDate, eventJson)
            VALUES (#{optionSymbol}, (SELECT pk FROM tradeEnvironments WHERE code = #{environment}),
                    #{outcome}, #{eventDate}, #{eventJson})
            ON DUPLICATE KEY UPDATE
                outcome = VALUES(outcome),
                eventDate = VALUES(eventDate),
                eventJson = VALUES(eventJson)
            """)
    int upsertOptionOutcome(@Param("optionSymbol") String optionSymbol,
                            @Param("environment") String environment,
                            @Param("outcome") String outcome,
                            @Param("eventDate") LocalDateTime eventDate,
                            @Param("eventJson") String eventJson);

    @Delete("DELETE FROM tradingJournalPairings")
    int deleteJournalPairings();

    @Delete("DELETE FROM tradingJournalPairingSnapshots")
    int deleteJournalPairingSnapshots();

    record ImportedLeg(
            String tradierOrderId, String tradierLegId, int legIndex, int symbolPk, String spreadType,
            String optionType, String action, String environment, String orderClass, String orderKind,
            String orderStatus, String orderDuration, BigDecimal orderQuantity, BigDecimal orderPrice,
            BigDecimal orderAvgFillPrice, BigDecimal orderExecQuantity, LocalDateTime orderCreatedAt,
            LocalDateTime orderTransactionAt,
            String side, String optionSymbol, LocalDate expiration,
            BigDecimal strike, String legStatus, BigDecimal legQuantity, BigDecimal legAvgFillPrice,
            BigDecimal legExecQuantity, BigDecimal legRemainingQuantity, String legJson) {
    }
}
