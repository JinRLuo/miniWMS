package com.miniwms;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:miniwms-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
        "wms.admin-password=test-admin-password", "wms.public-url=https://warehouse.example"
})
@AutoConfigureMockMvc
class FishPieceCountTest {
    @Autowired WarehouseDb db;
    @Autowired Catalog catalog;
    @Autowired Stock stock;
    @Autowired Accounts accounts;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    private long admin, source, target;
    private Catalog.Product product;
    private MockHttpSession session;

    @BeforeEach
    void fixture() {
        admin = accounts.findByUsername("admin").id();
        product = catalog.saveProduct(null, form(new BigDecimal("33.125"), null), admin);
        var shelf = catalog.saveShelf(null, new Catalog.ShelfForm("P" + UUID.randomUUID().toString().substring(0, 8),
                "真实个数", 1, 2L, List.of(2)), admin);
        var slots = db.slots(2).stream().filter(s -> s.shelfId() == shelf.id()).toList();
        source = slots.get(0).id(); target = slots.get(1).id();
        catalog.saveSlot(source, new Catalog.SlotForm(product.id(), true), admin, 2);
        session = TestSessions.wechat(accounts, db, "admin");
    }

    @Test
    void decimalSpecificationsRoundTripAndFilterAcrossAllReportsWithoutChangingActualCounts() throws Exception {
        mvc.perform(get("/api/products").session(session).param("warehouseId", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.id == " + product.id() + ")].headCount").value(org.hamcrest.Matchers.contains(33.125)));
        assertThat(product.name()).isEqualTo("实际白花 · 33.125头");
        inbound("5", 147);
        var scaled = form(new BigDecimal("33.1250"), "只改备注");
        catalog.saveProduct(product.id(), scaled, admin);
        assertThat(db.slot(source).pieceCount()).isEqualTo(147);
        for (String endpoint : List.of("/stock/movements", "/stock/transfers", "/reports/trend", "/reports/products")) {
            mvc.perform(get("/api" + endpoint).session(session).param("warehouseId", "2")
                    .param("variety", "实际白花").param("headCount", "33.125")).andExpect(status().isOk());
        }
        var rows = json.readTree(mvc.perform(get("/api/reports/products").session(session).param("warehouseId", "2")
                .param("headCount", "33.125").param("variety", "实际白花")).andReturn().getResponse().getContentAsByteArray());
        assertThat(rows.findValuesAsText("sku")).contains(product.sku());
        var actual = catalog.products(2).stream().filter(p -> p.id() == product.id()).findFirst().orElseThrow();
        assertThat(actual.pieceCount()).isEqualTo(147L);
        var export = mvc.perform(get("/api/stock/movements.csv").session(session).param("warehouseId", "2")
                .param("productId", "" + product.id()).param("headCount", "33.125")).andExpect(request().asyncStarted()).andReturn();
        String csv = mvc.perform(asyncDispatch(export)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(csv).contains("\"33.125\",\"147\",\"0\",\"147\"");
        for (String heads : List.of("0", "-0.5", "100000.001", "33.1251")) {
            mvc.perform(post("/api/products").session(session).with(csrf()).param("warehouseId", "2")
                    .contentType(APPLICATION_JSON).content(json.writeValueAsBytes(form(new BigDecimal(heads), null))))
                    .andExpect(status().isBadRequest());
        }
        assertThat(catalog.saveProduct(null, new Catalog.ProductForm("SMALL-" + UUID.randomUUID(), "鱼胶", null, null, null,
                "斤", null, null, true, null, 2L, "小头数", new BigDecimal("0.125")), admin).headCount()).isEqualByComparingTo("0.125");
    }

    @Test
    void fishRequiresWeightAndPositiveIntegerPiecesAndNeverChangesStockOnInvalidInput() throws Exception {
        for (String pieces : List.of("null", "0", "-1", "2.5", "2147483648")) {
            mvc.perform(post("/api/stock/in").session(session).with(csrf()).param("warehouseId", "2")
                    .contentType(APPLICATION_JSON).content("{\"requestId\":\"" + UUID.randomUUID() + "\",\"slotId\":" + source +
                            ",\"productId\":" + product.id() + ",\"quantity\":1,\"pieceCount\":" + pieces + "}"))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(post("/api/stock/in").session(session).with(csrf()).param("warehouseId", "2")
                .contentType(APPLICATION_JSON).content("{\"requestId\":\"" + UUID.randomUUID() + "\",\"slotId\":" + source +
                        ",\"productId\":" + product.id() + ",\"pieceCount\":3}"))
                .andExpect(status().isBadRequest());
        assertThat(db.slot(source).quantity()).isZero();
        assertThat(db.slot(source).pieceCount()).isZero();
    }

    @Test
    void correctingStockedHeadsUpdatesSpecificationAndHistoryFiltersWithoutChangingAnyBalancesOrMovements() throws Exception {
        inbound("5", 147);
        stock.adjust(admin, Stock.Type.OUT, new Stock.Adjust(UUID.randomUUID(), source, product.id(), new BigDecimal("1.25"), null, null, 17), 2);
        var move = new Stock.Transfer(UUID.randomUUID(), source, target, product.id(), new BigDecimal("0.5"), null, 5);
        var moved = stock.transfer(admin, move, 2);
        var inventory = db.jdbc.queryForList("SELECT * FROM inventory WHERE slot_id IN (?,?) ORDER BY slot_id", source, target);
        var slots = db.jdbc.queryForList("SELECT * FROM shelf_slots WHERE id IN (?,?) ORDER BY id", source, target);
        var movements = db.jdbc.queryForList("SELECT * FROM stock_movements WHERE product_id=? ORDER BY id", product.id());
        var transfers = db.jdbc.queryForList("SELECT * FROM stock_transfers WHERE product_id=? ORDER BY id", product.id());

        mvc.perform(put("/api/products/" + product.id()).session(session).with(csrf()).param("warehouseId", "2")
                .contentType(APPLICATION_JSON).content(json.writeValueAsBytes(form(new BigDecimal("33.5"), "修正已有规格"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.headCount").value(33.5))
                .andExpect(jsonPath("$.name").value("实际白花 · 33.5头"))
                .andExpect(jsonPath("$.quantity").value(3.75)).andExpect(jsonPath("$.pieceCount").value(130));
        assertThat(db.slot(source).headCount()).isEqualByComparingTo("33.5");
        assertThat(db.jdbc.queryForList("SELECT * FROM inventory WHERE slot_id IN (?,?) ORDER BY slot_id", source, target)).isEqualTo(inventory);
        assertThat(db.jdbc.queryForList("SELECT * FROM shelf_slots WHERE id IN (?,?) ORDER BY id", source, target)).isEqualTo(slots);
        assertThat(db.jdbc.queryForList("SELECT * FROM stock_movements WHERE product_id=? ORDER BY id", product.id())).isEqualTo(movements);
        assertThat(db.jdbc.queryForList("SELECT * FROM stock_transfers WHERE product_id=? ORDER BY id", product.id())).isEqualTo(transfers);
        assertThat(stock.transfer(admin, move, 2)).isEqualTo(moved);

        mvc.perform(get("/api/stock/movements").session(session).param("warehouseId", "2")
                .param("productId", "" + product.id()).param("headCount", "33.125"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows").isEmpty());
        mvc.perform(get("/api/stock/movements").session(session).param("warehouseId", "2")
                .param("productId", "" + product.id()).param("headCount", "33.5"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows.length()").value(4))
                .andExpect(jsonPath("$.rows[0].product").value("实际白花 · 33.5头"));
    }

    @Test
    void legacyHeadsCanBeCorrectedBeforeActualPiecesHaveBeenCounted() throws Exception {
        inbound("5", 147);
        db.jdbc.update("UPDATE inventory SET piece_count=NULL WHERE slot_id=?", source);
        var movements = db.jdbc.queryForList("SELECT * FROM stock_movements WHERE product_id=? ORDER BY id", product.id());
        mvc.perform(put("/api/products/" + product.id()).session(session).with(csrf()).param("warehouseId", "2")
                .contentType(APPLICATION_JSON).content(json.writeValueAsBytes(form(new BigDecimal("38.75"), null))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.headCount").value(38.75));
        assertThat(db.slot(source).quantity()).isEqualByComparingTo("5");
        assertThat(db.slot(source).pieceCount()).isNull();
        assertThat(db.jdbc.queryForList("SELECT * FROM stock_movements WHERE product_id=? ORDER BY id", product.id())).isEqualTo(movements);
    }

    @Test
    void retriesIncludePiecesAndTransfersMoveBothBalancesAtomically() {
        var in = new Stock.Adjust(UUID.randomUUID(), source, product.id(), new BigDecimal("5"), null, null, 147);
        var result = stock.adjust(admin, Stock.Type.IN, in, 2);
        assertThat(stock.adjust(admin, Stock.Type.IN, in, 2)).isEqualTo(result);
        assertThatThrownBy(() -> stock.adjust(admin, Stock.Type.IN,
                new Stock.Adjust(in.requestId(), source, product.id(), new BigDecimal("5"), null, null, 148), 2))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("请求编号");
        var move = new Stock.Transfer(UUID.randomUUID(), source, target, product.id(), new BigDecimal("1.125"), null, 17);
        var transferred = stock.transfer(admin, move, 2);
        assertThat(stock.transfer(admin, move, 2)).isEqualTo(transferred);
        assertThat(db.slot(source).quantity()).isEqualByComparingTo("3.875");
        assertThat(db.slot(source).pieceCount()).isEqualTo(130);
        assertThat(db.slot(target).pieceCount()).isEqualTo(17);
        stock.adjust(admin, Stock.Type.OUT, new Stock.Adjust(UUID.randomUUID(), target, product.id(), new BigDecimal("1.125"), null, null, 17), 2);
        assertThat(db.slot(target).quantity()).isZero();
        assertThat(db.slot(target).pieceCount()).isZero();
        assertThatThrownBy(() -> stock.adjust(admin, Stock.Type.OUT,
                new Stock.Adjust(UUID.randomUUID(), source, product.id(), new BigDecimal("1"), null, null, 131), 2))
                .hasMessageContaining("个数库存不足");
        assertThatThrownBy(() -> stock.adjust(admin, Stock.Type.OUT,
                new Stock.Adjust(UUID.randomUUID(), source, product.id(), new BigDecimal("3.875"), null, null, 1), 2))
                .hasMessageContaining("同时清零");
        assertThat(db.slot(source).quantity()).isEqualByComparingTo("3.875");
        assertThat(db.slot(source).pieceCount()).isEqualTo(130);
        assertThat(db.jdbc.queryForObject("SELECT SUM(piece_count) FROM stock_movements WHERE product_id=? AND type='TRANSFER_OUT'", Integer.class, product.id())).isEqualTo(17);
    }

    @Test
    void historicalBalancesMustBeCountedAndOnlyAnAdministratorCanRecordAnAuditedCount() throws Exception {
        db.jdbc.update("UPDATE inventory SET quantity=5,piece_count=NULL WHERE slot_id=?", source);
        assertThatThrownBy(() -> inbound("1", 20)).hasMessageContaining("待盘点");
        assertThat(catalog.products(2).stream().filter(p -> p.id() == product.id()).findFirst().orElseThrow().pieceCount()).isNull();
        var count = new Stock.CountForm(product.id(), 143, new BigDecimal("5"), null, "历史期初实际盘点");
        var operator = accounts.save(null, new Accounts.Form("count-" + UUID.randomUUID(), "盘点权限", Accounts.Role.OPERATOR, true, "test-password", true, java.util.List.of(1L, 2L)), admin);
        mvc.perform(put("/api/slots/" + source + "/piece-count").session(TestSessions.wechat(accounts, db, operator.username()))
                .with(csrf()).param("warehouseId", "2").contentType(APPLICATION_JSON).content(json.writeValueAsBytes(count)))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/slots/" + source + "/piece-count").session(session).with(csrf()).param("warehouseId", "1")
                .contentType(APPLICATION_JSON).content(json.writeValueAsBytes(count))).andExpect(status().isConflict());
        mvc.perform(put("/api/slots/" + source + "/piece-count").session(session).with(csrf()).param("warehouseId", "2")
                .contentType(APPLICATION_JSON).content(json.writeValueAsBytes(count)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.quantity").value(5)).andExpect(jsonPath("$.pieceCount").value(143));
        inbound("1", 20);
        mvc.perform(put("/api/slots/" + source + "/piece-count").session(session).with(csrf()).param("warehouseId", "2")
                .contentType(APPLICATION_JSON).content(json.writeValueAsBytes(count))).andExpect(status().isConflict());
        assertThat(db.slot(source).quantity()).isEqualByComparingTo("6");
        assertThat(db.slot(source).pieceCount()).isEqualTo(163);
        assertThat(db.jdbc.queryForObject("SELECT after_pieces FROM inventory_counts WHERE slot_id=?", Integer.class, source)).isEqualTo(143);
    }

    @Test
    void concurrentOutboundsCannotOverdrawPiecesEvenWhenThereIsEnoughWeight() throws Exception {
        inbound("10", 10);
        var other = accounts.save(null, new Accounts.Form("pieces-" + UUID.randomUUID(), "并发个数", Accounts.Role.OPERATOR, true, "test-password", true, java.util.List.of(1L, 2L)), admin);
        var start = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var jobs = List.of(admin, other.id()).stream().map(actor -> executor.submit(() -> {
                start.await();
                try { stock.adjust(actor, Stock.Type.OUT, new Stock.Adjust(UUID.randomUUID(), source, product.id(), new BigDecimal("1"), null, null, 7), 2); return true; }
                catch (ResponseStatusException ex) { assertThat(ex.getReason()).contains("个数库存不足"); return false; }
            })).toList();
            start.countDown();
            int successes = 0;
            for (var job : jobs) if (job.get()) successes++;
            assertThat(successes).isEqualTo(1);
            assertThat(db.slot(source).quantity()).isEqualByComparingTo("9");
            assertThat(db.slot(source).pieceCount()).isEqualTo(3);
        } finally { executor.shutdownNow(); }
    }

    @Test
    void unknownTargetCountsAndCountOverflowRejectTransfersWithoutChangingEitherSlot() {
        inbound("10", 100);
        catalog.saveSlot(target, new Catalog.SlotForm(product.id(), true), admin, 2);
        db.jdbc.update("UPDATE inventory SET quantity=1,piece_count=NULL WHERE slot_id=?", target);
        assertThatThrownBy(() -> stock.transfer(admin, new Stock.Transfer(UUID.randomUUID(), source, target,
                product.id(), new BigDecimal("1"), null, 1), 2)).hasMessageContaining("目标格子个数待盘点");
        assertThat(db.slot(source).pieceCount()).isEqualTo(100);
        assertThat(db.slot(target).pieceCount()).isNull();
        db.jdbc.update("UPDATE inventory SET piece_count=? WHERE slot_id=?", Integer.MAX_VALUE, target);
        assertThatThrownBy(() -> stock.transfer(admin, new Stock.Transfer(UUID.randomUUID(), source, target,
                product.id(), new BigDecimal("1"), null, 1), 2)).hasMessageContaining("个数库存上限");
        assertThat(db.slot(source).quantity()).isEqualByComparingTo("10");
        assertThat(db.slot(source).pieceCount()).isEqualTo(100);
        assertThat(db.slot(target).quantity()).isEqualByComparingTo("1");
        assertThat(db.slot(target).pieceCount()).isEqualTo(Integer.MAX_VALUE);
    }

    private Catalog.ProductForm form(BigDecimal heads, String note) {
        return new Catalog.ProductForm(product == null ? "PIECE-" + UUID.randomUUID() : product.sku(), "鱼胶", null, null, null,
                "斤", null, null, true, note, 2L, "实际白花", heads);
    }
    private void inbound(String weight, int pieces) {
        stock.adjust(admin, Stock.Type.IN, new Stock.Adjust(UUID.randomUUID(), source, product.id(), new BigDecimal(weight), null, null, pieces), 2);
    }
}
