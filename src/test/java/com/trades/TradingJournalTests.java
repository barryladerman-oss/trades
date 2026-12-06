package com.trades;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.trades.persistence.TradingJournalMapper;
import com.trades.trading.SpreadClassifier;
import com.trades.trading.SpreadClassifier.Leg;
import com.trades.trading.TradierEnvironment;
import com.trades.trading.TradierGateway;
import com.trades.trading.TradierProperties;
import com.trades.trading.OrdersCsv;
import com.trades.trading.TradingJournalController;
import com.trades.trading.TradingJournalCostDataCleanup;
import com.trades.trading.TradingJournalService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:trades-test;MODE=MariaDB;DB_CLOSE_DELAY=-1")
class TradingJournalTests {
    @Autowired
    private TradingJournalMapper mapper;

    @Autowired
    private com.trades.persistence.TradeOrderMapper orderMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private static Leg leg(String symbol, int quantity) {
        return Leg.parse(symbol, BigDecimal.valueOf(quantity));
    }

    @Test
    void classifiesSpreadsFromLegProperties() {
        assertThat(SpreadClassifier.classify(List.of(leg("SPY261127C00761000", 1)))).isEqualTo("SINGLE_LEG");
        assertThat(SpreadClassifier.classify(List.of(leg("GOOG261218C00305000", 1), leg("GOOG261218C00310000", 1))))
                .isEqualTo("VERTICAL");
        assertThat(SpreadClassifier.classify(List.of(leg("SPY261127C00761000", 1), leg("SPY261026C00761000", 1))))
                .isEqualTo("CALENDAR");
        assertThat(SpreadClassifier.classify(List.of(leg("SPY261127C00765000", 1), leg("SPY261026C00761000", 1))))
                .isEqualTo("DIAGONAL");
        assertThat(SpreadClassifier.classify(List.of(leg("SPY261127C00761000", 1), leg("SPY261127P00761000", 1))))
                .isEqualTo("STRADDLE");
        assertThat(SpreadClassifier.classify(List.of(leg("SPY261127C00761000", 1), leg("SPY261127P00750000", 1))))
                .isEqualTo("STRANGLE");
        assertThat(SpreadClassifier.classify(List.of(leg("SPY261127C00750000", 1), leg("SPY261127C00760000", 2),
                leg("SPY261127C00770000", 1)))).isEqualTo("BUTTERFLY");
        assertThat(SpreadClassifier.classify(List.of(leg("SPY261127P00740000", 1), leg("SPY261127P00750000", 1),
                leg("SPY261127C00770000", 1), leg("SPY261127C00780000", 1)))).isEqualTo("IRON_CONDOR");
        assertThat(SpreadClassifier.classify(List.of(leg("SPY261127P00740000", 1), leg("SPY261127P00760000", 1),
                leg("SPY261127C00760000", 1), leg("SPY261127C00780000", 1)))).isEqualTo("IRON_BUTTERFLY");
        assertThat(SpreadClassifier.classify(List.of(leg("SPY261127P00740000", 1), leg("SPY261026P00750000", 1),
                leg("SPY261026C00770000", 1), leg("SPY261127C00780000", 1)))).isEqualTo("DOUBLE_DIAGONAL");
    }

    @Test
    void importsAccountOrdersIntoJournalAndGroupsThemByOrderId() throws Exception {
        TradierGateway gateway = mock(TradierGateway.class);
        when(gateway.accountOrders()).thenReturn(new ObjectMapper().readTree("""
                {"orders":{"order":[
                 {"id":9001,"type":"debit","symbol":"JRNL","side":"buy","quantity":2.0,"status":"filled",
                  "duration":"day","price":1.5,"avg_fill_price":1.4,"exec_quantity":2.0,
                  "create_date":"2026-10-23T18:20:46.397Z","transaction_date":"2026-10-23T18:20:46.428Z",
                  "class":"multileg","num_legs":2,"strategy":"spread","leg":[
                   {"id":9002,"type":"debit","symbol":"JRNL","side":"buy_to_open","quantity":1.0,
                    "status":"filled","option_symbol":"JRNL261127C00761000"},
                   {"id":9003,"type":"debit","symbol":"JRNL","side":"sell_to_open","quantity":1.0,
                    "status":"filled","option_symbol":"JRNL261026C00761000"}]},
                 {"id":9004,"type":"market","symbol":"JRNL","side":"buy","quantity":10.0,"status":"filled",
                  "duration":"day","class":"equity","create_date":"2026-10-23T18:20:46.397Z"}]}}
                """));
        TradingJournalService service = new TradingJournalService(mapper, orderMapper, gateway);

        assertThat(service.importOrders()).isEqualTo(3);
        assertThat(service.importOrders()).isEqualTo(3);

        List<Map<String, Object>> summary = jdbcTemplate.queryForList(
                "SELECT * FROM tradingJournalOrders WHERE symbol = 'JRNL' ORDER BY tradierOrderId");
        assertThat(summary).hasSize(2);
        assertThat(summary.get(0)).containsEntry("spreadType", "CALENDAR").containsEntry("legCount", 2L);
        assertThat(summary.get(1)).containsEntry("spreadType", "SINGLE_LEG");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM tradingJournalLegDetails WHERE tradierOrderId = '9001' "
                        + "AND spreadType = 'CALENDAR'", Integer.class)).isEqualTo(2);
        Map<String, Object> journalOrder = new TradingJournalController(jdbcTemplate,
                new TradierEnvironment(new TradierProperties("A", "t", "SANDBOX", "L", "lt")))
                .journal().stream().filter(row -> "9001".equals(row.get("tradierOrderId")))
                .findFirst().orElseThrow();
        assertThat(journalOrder).containsEntry("orderKind", "DEBIT");
    }

    @Test
    void doesNotPersistBrokerCostsFromOrderImports() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        TradierGateway gateway = mock(TradierGateway.class);
        when(gateway.accountOrders()).thenReturn(objectMapper.readTree("""
                        {"orders":{"order":[
                         {"id":9301,"type":"debit","symbol":"COSTJ","side":"buy","quantity":1.0,"status":"filled",
                          "duration":"day","price":1.0,"avg_fill_price":1.0,"exec_quantity":1.0,
                          "commission":1.25,"fees":0.30,"class":"option","create_date":"2026-10-23T18:20:46Z",
                          "transaction_date":"2026-10-23T18:20:46Z","option_symbol":"COSTJ261127C00761000",
                          "side":"buy_to_open"}]}}
                        """), objectMapper.readTree("""
                        {"orders":{"order":[
                         {"id":9301,"type":"debit","symbol":"COSTJ","side":"buy","quantity":1.0,"status":"filled",
                          "duration":"day","price":1.0,"avg_fill_price":1.0,"exec_quantity":1.0,
                          "class":"option","create_date":"2026-10-23T18:20:46Z",
                          "transaction_date":"2026-10-23T18:20:46Z","option_symbol":"COSTJ261127C00761000",
                          "side":"buy_to_open"}]}}
                        """));
        TradingJournalService service = new TradingJournalService(mapper, orderMapper, gateway);

        service.importOrders();
        service.importOrders();

        String storedLeg = jdbcTemplate.queryForObject(
                "SELECT legJson FROM tradingJournalLegs WHERE tradierOrderId = '9301'", String.class);
        assertThat(storedLeg).doesNotContain("commission", "fees");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT CONCAT(COALESCE(requestJson, ''), COALESCE(responseJson, '')) "
                        + "FROM tradeOrderEvents WHERE tradierOrderId = '9301' ORDER BY pk DESC LIMIT 1",
                String.class)).doesNotContain("commission", "fees");

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM tradeOrders WHERE tradierOrderId IN ('9001', '9004')", Integer.class))
                .isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM tradeOrderLegs l JOIN tradeOrders o ON o.pk = l.tradeOrdersFk "
                        + "WHERE o.tradierOrderId = '9001'", Integer.class)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM tradeOrderEvents WHERE tradierOrderId = '9001'", Integer.class))
                .isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT os.code FROM tradeOrders o JOIN orderStatuses os ON os.pk = o.orderStatusesFk "
                        + "WHERE o.tradierOrderId = '9001'", String.class)).isEqualTo("FILLED");
    }

    @Test
    void removesPreviouslyStoredCostsFromJournalJson() {
        mapper.trackSymbol("CLEANUP");
        jdbcTemplate.update("""
                        INSERT INTO tradeOrderEvents
                            (ivTrackedSymbolsFk, tradeEnvironmentsFk, tradeOrdersFk, orderEventTypesFk, succeeded,
                             endpoint, tradierOrderId, requestJson, responseJson)
                        VALUES ((SELECT pk FROM ivTrackedSymbols WHERE symbol = 'CLEANUP'),
                                (SELECT pk FROM tradeEnvironments WHERE code = 'SANDBOX'), NULL,
                                (SELECT pk FROM orderEventTypes WHERE code = 'STATUS'), TRUE,
                                'test', 'CLEANUP', ?, ?)
                        """, "{\"commission\":1.25}", "{\"fees\":0.30}");
        jdbcTemplate.update("""
                        INSERT INTO tradingJournalOptionOutcomes
                            (optionSymbol, tradeEnvironmentsFk, outcome, eventDate, eventJson)
                        VALUES (?, (SELECT pk FROM tradeEnvironments WHERE code = 'SANDBOX'), ?, ?, ?)
                        """, "CLEANUP261127C00001000", "EXPIRED", LocalDateTime.of(2026, 11, 27, 21, 0),
                        "{\"commission\":0.65,\"fees\":0.15,\"type\":\"option\"}");

        new TradingJournalCostDataCleanup(jdbcTemplate, new ObjectMapper())
                        .run(new DefaultApplicationArguments(new String[0]));

        assertThat(jdbcTemplate.queryForObject(
                        "SELECT CONCAT(requestJson, responseJson) FROM tradeOrderEvents "
                                + "WHERE tradierOrderId = 'CLEANUP'", String.class))
                        .doesNotContain("commission", "fees");
        assertThat(jdbcTemplate.queryForObject("""
                        SELECT eventJson FROM tradingJournalOptionOutcomes
                        WHERE optionSymbol = 'CLEANUP261127C00001000'
                        """, String.class)).doesNotContain("commission", "fees");
    }

    @Test
    void importsBothEnvironmentsAndAssignsOptionAlphaToEarlierLiveOrders() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        TradierGateway gateway = mock(TradierGateway.class);
        when(gateway.accountOrders()).thenReturn(objectMapper.readTree("{\"orders\":\"null\"}"));
        when(gateway.accountOrders("LIVE")).thenReturn(objectMapper.readTree("""
                {"orders":{"order":[
                 {"id":9101,"type":"debit","symbol":"LIVEJ","side":"buy","quantity":1.0,"status":"filled",
                  "duration":"day","price":1.5,"avg_fill_price":1.4,"exec_quantity":1.0,
                  "create_date":"2026-10-23T18:20:46.397Z","transaction_date":"2026-10-23T18:20:46.428Z",
                  "class":"multileg","num_legs":2,"leg":[
                   {"id":9102,"side":"buy_to_open","quantity":1.0,"status":"filled",
                    "option_symbol":"LIVEJ261127C00761000"},
                   {"id":9103,"side":"sell_to_open","quantity":1.0,"status":"filled",
                    "option_symbol":"LIVEJ261127C00766000"}]}]}}
                """));
        TradierEnvironment environment = new TradierEnvironment(new TradierProperties("A", "t", "SANDBOX", "L", "lt"));
        new TradingJournalService(mapper, orderMapper, gateway, environment).importOrders();

        assertThat(jdbcTemplate.queryForObject(
                "SELECT tradierPartner FROM tradingJournalOrders WHERE tradierOrderId = '9101'", String.class))
                .isEqualTo("Option Alpha");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT environment FROM tradingJournalOrders WHERE tradierOrderId = '9101'", String.class))
                .isEqualTo("LIVE");
    }

    @Test
    void importsHistoryFillsAsJournalOrdersWithInferredOpenClose() throws Exception {
        TradierGateway gateway = mock(TradierGateway.class);
        when(gateway.accountHistory("LIVE")).thenReturn(new ObjectMapper().readTree("""
                {"history":{"event":[
                 {"amount":300.0,"commission":1.00,"fees":0.30,"date":"2026-10-30T00:00:00Z","type":"trade","trade":{"price":1.5,"quantity":-2.0,
                  "symbol":"HISTJ261109P00280000","trade_type":"option"}},
                 {"amount":-200.0,"commission":1.25,"fees":0.20,"date":"2026-10-29T00:00:00Z","type":"trade","trade":{"price":1.0,"quantity":2.0,
                  "symbol":"HISTJ261109P00280000","trade_type":"option"}}]}}
                """));
        TradierEnvironment environment = new TradierEnvironment(new TradierProperties("A", "t", "SANDBOX", "L", "lt"));
        TradingJournalService service = new TradingJournalService(mapper, orderMapper, gateway, environment);

        assertThat(service.importHistory()).isEqualTo(2);
        assertThat(service.importHistory()).isEqualTo(2);

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT l.action, o.tradierPartner FROM tradingJournalLegDetails l "
                        + "JOIN tradingJournalOrders o ON o.tradierOrderId = l.tradierOrderId "
                        + "WHERE o.symbol = 'HISTJ' ORDER BY l.tradierOrderId");
        assertThat(rows).extracting(row -> row.get("action")).containsExactly("BTO", "STC");
        assertThat(rows).extracting(row -> row.get("tradierPartner")).containsOnly("Option Alpha");

        environment.switchTo("LIVE");
        List<Map<String, Object>> journal = new TradingJournalController(jdbcTemplate, environment).journal().stream()
                .filter(row -> "HISTJ".equals(row.get("symbol"))).toList();
        Map<String, Object> opening = journal.stream()
                .filter(row -> "BTO".equals(row.get("side"))).findFirst().orElseThrow();
        Map<String, Object> closing = journal.stream()
                .filter(row -> "STC".equals(row.get("side"))).findFirst().orElseThrow();
        assertThat(opening.get("linkedOrderIds")).isEqualTo(List.of(closing.get("tradierOrderId")));
        assertThat(closing.get("linkedOrderIds")).isEqualTo(List.of(opening.get("tradierOrderId")));
        assertThat((BigDecimal) opening.get("roundTripPnl")).isEqualByComparingTo("100.00");
        assertThat((BigDecimal) closing.get("roundTripPnl")).isEqualByComparingTo("100.00");
        assertThat(opening).doesNotContainKeys("roundTripCommission", "roundTripFees", "netRoundTripPnl");
        Map<?, ?> linkedPnl = (Map<?, ?>) opening.get("linkedPnl");
        assertThat((BigDecimal) linkedPnl.get(closing.get("tradierOrderId"))).isEqualByComparingTo("100.00");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM tradingJournalPairings WHERE openingOrderId = ? AND closingOrderId = ?",
                Integer.class, opening.get("tradierOrderId"), closing.get("tradierOrderId"))).isEqualTo(1);
    }

    @Test
    void doesNotPersistAccountHistoryCostsForCsvCoveredFills(@TempDir Path tempDir) throws Exception {
        String csv = """
                "ID","Parent ID","Symbol","Side","QTY","Type","Dur","Filled/Qty","Status","Class","Price","Remaining Qty","Reason","Last Fill Price","Last Fill Qty","Create Date","Transaction Date","Expiration Date","Strike","Option Type","Tag"
                "CSV-MATCH-OPEN",,"COSTFIX","buy_to_open",1,"debit","day",,"filled","option",1,0,,1,1,"2026-10-30T13:45:16.408Z","2026-10-30T13:45:16.551Z","2026-11-27",100,"Call",
                "CSV-MATCH-CLOSE",,"COSTFIX","sell_to_close",1,"credit","day",,"filled","option",1.5,0,,1.5,1,"2026-10-30T14:45:16.408Z","2026-10-30T14:45:16.551Z","2026-11-27",100,"Call",
                """;
        Files.writeString(tempDir.resolve("orders.csv"), csv);

        TradierGateway gateway = mock(TradierGateway.class);
        when(gateway.accountHistory("SANDBOX")).thenReturn(new ObjectMapper().readTree("{\"history\":{\"event\":[]}}"));
        when(gateway.accountHistory("LIVE")).thenReturn(new ObjectMapper().readTree("""
                {"history":{"event":[
                 {"date":"2026-10-30T13:45:16.551Z","type":"trade","commission":0.65,"fees":0.15,
                  "trade":{"price":1.0,"quantity":1.0,"symbol":"COSTFIX261127C00100000","trade_type":"option"}},
                 {"date":"2026-10-30T14:45:16.551Z","type":"trade","commission":0.65,"fees":0.20,
                  "trade":{"price":1.5,"quantity":-1.0,"symbol":"COSTFIX261127C00100000","trade_type":"option"}}]}}
                """));
        TradierEnvironment environment = new TradierEnvironment(
                new TradierProperties("A", "t", "SANDBOX", "L", "lt"));
        TradingJournalService service = new TradingJournalService(mapper, orderMapper, gateway, environment);
        ReflectionTestUtils.setField(service, "ordersCsv", new OrdersCsv(tempDir.toString()));

        service.importHistory();

        assertThat(jdbcTemplate.queryForObject(
                "SELECT legJson FROM tradingJournalLegs WHERE tradierOrderId = 'CSV-MATCH-OPEN'",
                String.class)).doesNotContain("commission", "fees");

        jdbcTemplate.update("UPDATE tradingJournalLegs SET legExecQuantity = 0 "
                + "WHERE tradierOrderId IN ('CSV-MATCH-OPEN', 'CSV-MATCH-CLOSE')");
        environment.switchTo("LIVE");
        Map<String, Object> opening = new TradingJournalController(jdbcTemplate, environment).journal().stream()
                .filter(row -> "CSV-MATCH-OPEN".equals(row.get("tradierOrderId"))).findFirst().orElseThrow();
        assertThat((BigDecimal) opening.get("roundTripPnl")).isEqualByComparingTo("50.00");
        assertThat(opening).doesNotContainKeys("roundTripCommission", "roundTripFees", "netRoundTripPnl");
    }

    @Test
    void summarizesAccountCostsFromTradierHistoryWithinSelectedDateRange() throws Exception {
        LocalDate start = LocalDate.of(2026, 10, 1);
        LocalDate end = LocalDate.of(2026, 10, 31);
        TradierGateway gateway = mock(TradierGateway.class);
        when(gateway.accountHistory("SANDBOX", start, end)).thenReturn(new ObjectMapper().readTree("""
                {"history":{"event":[
                 {"date":"2026-10-10T00:00:00Z","commission":1.00,"fees":0.20},
                 {"date":"2026-10-20T00:00:00Z","trade":{"commission":0.75,"regulatory_fee":0.15}},
                 {"date":"2026-10-25T00:00:00Z","type":"dividend"},
                 {"date":"2026-11-01T00:00:00Z","commission":100.00,"fees":100.00}
                ]}}
                """));
        TradierEnvironment environment = new TradierEnvironment(
                new TradierProperties("A", "t", "SANDBOX", "L", "lt"));

        TradingJournalController.AccountCostSummary summary =
                new TradingJournalController(jdbcTemplate, environment, gateway).accountCosts(start, end);

        assertThat(summary.environment()).isEqualTo("SANDBOX");
        assertThat(summary.historyEvents()).isEqualTo(3);
        assertThat(summary.eventsWithCommissions()).isEqualTo(2);
        assertThat(summary.eventsWithFees()).isEqualTo(2);
        assertThat(summary.eventsWithReportedCosts()).isEqualTo(2);
        assertThat(summary.commissions()).isEqualByComparingTo("1.75");
        assertThat(summary.feesAndCharges()).isEqualByComparingTo("0.35");
        assertThat(summary.totalCosts()).isEqualByComparingTo("2.10");
        verify(gateway).accountHistory("SANDBOX", start, end);
    }

    @Test
    void importsOptionOutcomeEventsForJournalLegs() throws Exception {
        TradierGateway gateway = mock(TradierGateway.class);
        when(gateway.underlyingClose("OUTJ", LocalDate.of(2026, 11, 9)))
                .thenReturn(new BigDecimal("210.00"));
        when(gateway.accountHistory("LIVE")).thenReturn(new ObjectMapper().readTree("""
                {"history":{"event":[
                 {"type":"trade","date":"2026-10-30T00:00:00Z","trade":{"price":1.5,"quantity":-1.0,
                  "symbol":"OUTJ261109C00200000","trade_type":"option"}},
                 {"type":"option","date":"2026-11-09T21:00:00Z","description":"Option assigned",
                  "option":{"symbol":"OUTJ261109C00200000","type":"assignment"}}
                ]}}
                """));
        TradierEnvironment environment = new TradierEnvironment(new TradierProperties("A", "t", "SANDBOX", "L", "lt"));
        TradingJournalService service = new TradingJournalService(mapper, orderMapper, gateway, environment);
        service.importHistory();

        assertThat(jdbcTemplate.queryForObject(
                "SELECT expirationOutcome FROM tradingJournalLegDetails "
                        + "WHERE optionSymbol = 'OUTJ261109C00200000'", String.class)).isEqualTo("ASSIGNED");
        environment.switchTo("LIVE");
        TradingJournalController controller = new TradingJournalController(jdbcTemplate, environment, gateway);
        Map<String, Object> fromDatabase = controller.journal()
                .stream().filter(row -> "OUTJ".equals(row.get("symbol"))).findFirst().orElseThrow();
        assertThat(fromDatabase).doesNotContainKey("expirationMoneyness");
        verify(gateway, never()).underlyingClose(anyString(), any(LocalDate.class));
        Map<String, Object> outcome = controller.journal(true)
                .stream().filter(row -> "OUTJ".equals(row.get("symbol"))).findFirst().orElseThrow();
        assertThat(outcome.get("expirationMoneyness")).as("journal row %s", outcome).isEqualTo("ITM");
        assertThat(controller.journal().stream().filter(row -> "OUTJ".equals(row.get("symbol")))
                .findFirst().orElseThrow().get("expirationMoneyness")).isEqualTo("ITM");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM tradingJournalUnderlyingCloses WHERE symbol = 'OUTJ'", Integer.class))
                .isEqualTo(1);
        verify(gateway, times(1)).underlyingClose("OUTJ", LocalDate.of(2026, 11, 9));
    }

    @Test
    void combinesLegsWhoseIdsDifferOnlyByTrailingDigitIntoOneSpread() throws Exception {
        TradierGateway gateway = mock(TradierGateway.class);
        when(gateway.accountHistory("LIVE")).thenReturn(new ObjectMapper().readTree("""
                {"history":{"event":[
                 {"amount":-100.0,"date":"2026-10-28T00:00:00Z","type":"trade","trade":{"price":1.0,"quantity":1.0,
                  "symbol":"VERTJ261127C00760000","trade_type":"option"}},
                 {"amount":50.0,"date":"2026-10-28T00:00:00Z","type":"trade","trade":{"price":0.5,"quantity":-1.0,
                  "symbol":"VERTJ261127C00765000","trade_type":"option"}}]}}
                """));
        TradierEnvironment environment = new TradierEnvironment(new TradierProperties("A", "t", "SANDBOX", "L", "lt"));
        TradingJournalService service = new TradingJournalService(mapper, orderMapper, gateway, environment);

        assertThat(service.importHistory()).isEqualTo(2);

        List<Map<String, Object>> orders = jdbcTemplate.queryForList(
                "SELECT spreadType, legCount FROM tradingJournalOrders WHERE symbol = 'VERTJ'");
        assertThat(orders).hasSize(1);
        assertThat(orders.get(0)).containsEntry("spreadType", "VERTICAL").containsEntry("legCount", 2L);
    }
}
