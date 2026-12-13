package com.miniwms;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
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
class FishSlotLifecycleTest {
    @Autowired WarehouseDb db;
    @Autowired Catalog catalog;
    @Autowired Stock stock;
    @Autowired Accounts accounts;
    @Autowired Reports reports;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    long admin, slot;
    Catalog.Product product;
    Catalog.Shelf shelf;
    MockHttpSession session;

    @BeforeEach
    void fixture() {
        admin = accounts.findByUsername("admin").id();
        product = catalog.saveProduct(null, new Catalog.ProductForm("LIFE-" + UUID.randomUUID(), "鱼胶", null, null, null,
                "斤", null, null, true, null, 2L, "生命周期白花", new BigDecimal("33.5")), admin);
        shelf = catalog.saveShelf(null, new Catalog.ShelfForm("F" + UUID.randomUUID().toString().substring(0,8), "格子生命周期", 1, 2L, List.of(3)), admin);
        slot = cells().get(0).id();
        catalog.saveSlot(slot, new Catalog.SlotForm(product.id(), true), admin, 2);
        session = TestSessions.wechat(accounts, db, "admin");
    }

    @Test
    void unbindingShipsBothBalancesOnceKeepsHistoryAndQrAndAllowsRebinding() throws Exception {
        inbound("2.5", 73);
        String token = token(slot);
        var form = unbindForm();
        var result = stock.unbind(admin, slot, form, 2);
        assertThat(result.changes()).hasSize(1);
        assertThat(result.changes().get(0).type()).isEqualTo(Stock.Type.OUT);
        assertThat(result.changes().get(0).beforePieces()).isEqualTo(73);
        assertThat(db.slot(slot).quantity()).isZero();
        assertThat(db.slot(slot).productId()).isNull();
        assertThat(db.slot(slot).active()).isTrue();
        assertThat(db.jdbc.queryForObject("SELECT piece_count FROM inventory WHERE slot_id=?", Integer.class, slot)).isZero();
        assertThat(db.resolve(UUID.fromString(token)).id()).isEqualTo(slot);
        assertThat(stock.unbind(admin, slot, form, 2)).isEqualTo(result);
        mvc.perform(get("/api/stock/movements").session(session).param("warehouseId","2").param("productId", "" + product.id()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows.length()").value(2))
                .andExpect(jsonPath("$.rows[0].type").value("OUT")).andExpect(jsonPath("$.rows[0].pieceCount").value(73))
                .andExpect(jsonPath("$.rows[0].note").value(org.hamcrest.Matchers.containsString("解绑商品")));
        catalog.saveSlot(slot, new Catalog.SlotForm(product.id(), true), admin, 2);
        inbound("1", 9);
        assertThat(stock.unbind(admin, slot, form, 2)).isEqualTo(result);
        assertThat(db.slot(slot).quantity()).isEqualByComparingTo("1");
        assertThat(db.slot(slot).pieceCount()).isEqualTo(9);
        assertThat(db.slot(slot).productId()).isEqualTo(product.id());
    }

    @Test
    void emptyUnbindRetriesNeverUnbindANewerBindingOrCreateZeroQuantityMovements() {
        var form = unbindForm();
        var result = stock.unbind(admin, slot, form, 2);
        assertThat(result.changes()).isEmpty();
        catalog.saveSlot(slot, new Catalog.SlotForm(product.id(), true), admin, 2);
        inbound("1", 8);
        assertThat(stock.unbind(admin, slot, form, 2)).isEqualTo(result);
        assertThat(db.slot(slot).productId()).isEqualTo(product.id());
        assertThat(db.slot(slot).pieceCount()).isEqualTo(8);
        assertThat(db.jdbc.queryForObject("SELECT COUNT(*) FROM stock_movements WHERE slot_id=? AND type='OUT'", Integer.class, slot)).isZero();
    }

    @Test
    void unknownLegacyCountsMustBeEnteredAndAreCountedAndShippedInOneAction() {
        inbound("2", 40);
        db.jdbc.update("UPDATE inventory SET piece_count=NULL WHERE slot_id=?", slot);
        var form = unbindForm();
        assertThatThrownBy(() -> stock.unbind(admin, slot, form, 2)).hasMessageContaining("实际剩余个数");
        assertThat(db.slot(slot).quantity()).isEqualByComparingTo("2");
        assertThat(db.slot(slot).productId()).isEqualTo(product.id());
        var counted = new Stock.Unbind(form.requestId(), product.id(), form.expectedQuantity(), null, 37, "清点后解绑");
        stock.unbind(admin, slot, counted, 2);
        assertThat(db.slot(slot).quantity()).isZero();
        assertThat(db.jdbc.queryForObject("SELECT after_pieces FROM inventory_counts WHERE slot_id=?", Integer.class, slot)).isEqualTo(37);
        assertThat(db.jdbc.queryForObject("SELECT piece_count FROM stock_movements WHERE slot_id=? AND type='OUT'", Integer.class, slot)).isEqualTo(37);
    }

    @Test
    void staleSnapshotsWrongWarehousesAndOperatorsCannotUnbindOrDelete() throws Exception {
        var stale = unbindForm();
        inbound("1", 5);
        assertThatThrownBy(() -> stock.unbind(admin, slot, stale, 2)).hasMessageContaining("库存已变化");
        assertThatThrownBy(() -> stock.unbind(admin, slot, unbindForm(), 1)).hasMessageContaining("不属于当前仓库");
        assertThatThrownBy(() -> catalog.deleteSlot(slot, admin, 2)).hasMessageContaining("请先解绑");
        assertThatThrownBy(() -> catalog.saveSlot(slot, new Catalog.SlotForm(product.id(), false), admin, 2)).hasMessageContaining("无需停用");
        var operator = accounts.save(null, new Accounts.Form("life-op-" + UUID.randomUUID(), "操作员", Accounts.Role.OPERATOR, true, "test-password", true, java.util.List.of(1L, 2L)), admin);
        var own = TestSessions.wechat(accounts, db, operator.username());
        mvc.perform(post("/api/slots/" + slot + "/unbind").session(own).with(csrf()).param("warehouseId","2")
                .contentType(APPLICATION_JSON).content(json.writeValueAsBytes(unbindForm()))).andExpect(status().isForbidden());
        mvc.perform(delete("/api/slots/" + cells().get(1).id()).session(own).with(csrf()).param("warehouseId","2")).andExpect(status().isForbidden());
        assertThat(db.slot(slot).quantity()).isEqualByComparingTo("1");
        assertThat(db.slot(slot).pieceCount()).isEqualTo(5);
    }

    @Test
    void deletingAnEmptyPreviouslyUsedCellHidesItInvalidatesQrKeepsHistoryAndNeverReusesItsCode() throws Exception {
        var inbound = inbound("0.5", 4);
        String code = db.slot(slot).code(), token = token(slot);
        stock.unbind(admin, slot, unbindForm(), 2);
        long totalSlots = reports.summary(2).slots();
        mvc.perform(delete("/api/slots/" + slot).session(session).with(csrf()).param("warehouseId","2")).andExpect(status().isNoContent());
        catalog.deleteSlot(slot, admin, 2);
        assertThat(cells()).hasSize(2).noneMatch(s -> s.id() == slot);
        assertThat(reports.summary(2).slots()).isEqualTo(totalSlots - 1);
        mvc.perform(get("/api/slots/resolve/" + token).session(session)).andExpect(status().isNotFound());
        mvc.perform(get("/api/slots/" + slot + "/qrcode").session(session)).andExpect(status().isNotFound());
        assertThatThrownBy(() -> db.byCode(code, 2)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> catalog.saveSlot(slot, new Catalog.SlotForm(product.id(), true), admin, 2)).hasMessageContaining("已删除");
        stock.adjust(admin, Stock.Type.IN, inbound, 2);
        assertThat(db.historicalSlot(slot).quantity()).isZero();
        mvc.perform(get("/api/stock/movements").session(session).param("warehouseId","2").param("slotId", "" + slot))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows.length()").value(2));
        catalog.saveShelf(shelf.id(), shelfForm(1, List.of(3)), admin);
        assertThat(cells()).hasSize(3).extracting(WarehouseDb.Slot::cellNo).containsExactly(2, 3, 4);
        assertThat(cells()).noneMatch(s -> s.code().equals(code));
    }

    @Test
    void deletingShelfRequiresAllSlotsToBeEmptyAndPreservesHistoryAndOldCodes() throws Exception {
        String path = "/api/shelves/" + shelf.id();
        String code = db.slot(slot).code(), oldToken = token(slot);
        var initial = cells();
        mvc.perform(delete(path).session(session).with(csrf()).param("warehouseId", "1")).andExpect(status().isConflict());
        mvc.perform(delete(path).session(session).with(csrf()).param("warehouseId", "2")).andExpect(status().isConflict());
        inbound("0.5", 4);
        mvc.perform(delete(path).session(session).with(csrf()).param("warehouseId", "2")).andExpect(status().isConflict());
        assertThat(cells()).hasSize(3);
        assertThat(db.slot(slot).quantity()).isEqualByComparingTo("0.5");
        stock.unbind(admin, slot, unbindForm(), 2);
        catalog.deleteSlot(initial.get(1).id(), admin, 2);
        long total = reports.summary(2).slots();
        for (int attempt = 0; attempt < 2; attempt++)
            mvc.perform(delete(path).session(session).with(csrf()).param("warehouseId", "2")).andExpect(status().isNoContent());
        assertThat(catalog.shelves(2)).doesNotContain(shelf);
        assertThat(cells()).isEmpty();
        assertThat(reports.summary(2).slots()).isEqualTo(total - 2);
        assertThat(db.jdbc.queryForObject("SELECT COUNT(*) FROM audit_logs WHERE action='SHELF_DELETE' AND target_id=?", Integer.class, shelf.id())).isOne();
        for (var cell : initial) {
            assertThat(db.historicalSlot(cell.id()).active()).isFalse();
            assertThat(db.jdbc.queryForObject("SELECT COUNT(*) FROM audit_logs WHERE action='SLOT_DELETE' AND target_id=?", Integer.class, cell.id())).isOne();
        }
        mvc.perform(get("/api/slots/resolve/" + oldToken).session(session)).andExpect(status().isNotFound());
        mvc.perform(get("/api/slots/" + slot + "/qrcode").session(session)).andExpect(status().isNotFound());
        assertThatThrownBy(() -> db.byCode(code, 2)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> catalog.saveShelf(shelf.id(), shelfForm(1, List.of(4)), admin)).hasMessageContaining("已删除");
        mvc.perform(post("/api/shelves").session(session).with(csrf()).param("warehouseId", "2")
                .contentType(APPLICATION_JSON).content(json.writeValueAsBytes(shelfForm(1, List.of(1)))))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/stock/movements").session(session).param("warehouseId","2").param("slotId", "" + slot))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows.length()").value(2));
    }

    @Test
    void shelfDeletionChecksHiddenBalancesAndSupportsShelvesWithoutSlots() {
        stock.unbind(admin, slot, unbindForm(), 2);
        db.jdbc.update("UPDATE inventory SET piece_count=2 WHERE slot_id=?", slot);
        assertThatThrownBy(() -> catalog.deleteShelf(shelf.id(), admin, 2)).hasMessageContaining("库存");
        assertThat(cells()).hasSize(3);
        db.jdbc.update("UPDATE inventory SET piece_count=0,quantity=1 WHERE slot_id=?", slot);
        assertThatThrownBy(() -> catalog.deleteShelf(shelf.id(), admin, 2)).hasMessageContaining("库存");
        db.jdbc.update("UPDATE inventory SET quantity=0 WHERE slot_id=?", slot);
        catalog.saveShelf(shelf.id(), shelfForm(1, List.of(0)), admin);
        catalog.deleteShelf(shelf.id(), admin, 2);
        assertThat(catalog.shelves(2)).doesNotContain(shelf);
    }

    @Test
    void reducingCellCountsRemovesOnlyEmptyCellsAndCanLeaveALayerEmpty() {
        catalog.saveShelf(shelf.id(), shelfForm(1, List.of(1)), admin);
        assertThat(cells()).hasSize(1).extracting(WarehouseDb.Slot::id).containsExactly(slot);
        assertThatThrownBy(() -> catalog.saveShelf(shelf.id(), shelfForm(1, List.of(0)), admin)).hasMessageContaining("先解绑");
        assertThat(cells()).hasSize(1);
        stock.unbind(admin, slot, unbindForm(), 2);
        catalog.saveShelf(shelf.id(), shelfForm(1, List.of(0)), admin);
        assertThat(cells()).isEmpty();
        catalog.saveShelf(shelf.id(), shelfForm(2, List.of(0, 2)), admin);
        var removedLayer = cells();
        catalog.saveShelf(shelf.id(), shelfForm(1, List.of(0)), admin);
        assertThat(cells()).isEmpty();
        assertThat(removedLayer).allMatch(s -> Boolean.TRUE.equals(db.jdbc.queryForObject("SELECT deleted FROM shelf_slots WHERE id=?", Boolean.class, s.id())));
    }

    @Test
    void unbindAndConcurrentInboundCannotLoseOrDoubleShipInventory() throws Exception {
        inbound("5", 50);
        var form = unbindForm();
        var operator = accounts.save(null, new Accounts.Form("life-race-" + UUID.randomUUID(), "并发操作员", Accounts.Role.OPERATOR, true, "test-password", true, java.util.List.of(1L, 2L)), admin);
        var executor = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            var unbind = executor.submit(() -> { start.await(); try { stock.unbind(admin, slot, form, 2); return true; } catch (ResponseStatusException ex) { return false; } });
            var entry = executor.submit(() -> { start.await(); try { stock.adjust(operator.id(), Stock.Type.IN,
                    new Stock.Adjust(UUID.randomUUID(), slot, product.id(), 1, null, null, 10), 2); return true; } catch (ResponseStatusException ex) { return false; } });
            start.countDown();
            boolean unbound = unbind.get(), added = entry.get();
            assertThat(unbound ^ added).isTrue();
            var current = db.slot(slot);
            assertThat(current.quantity()).isEqualByComparingTo(unbound ? "0" : "6");
            assertThat(db.jdbc.queryForObject("SELECT piece_count FROM inventory WHERE slot_id=?", Integer.class, slot)).isEqualTo(unbound ? 0 : 60);
        } finally { executor.shutdownNow(); }
    }

    List<WarehouseDb.Slot> cells() { return db.slots(2).stream().filter(s -> s.shelfId() == shelf.id()).toList(); }
    Stock.Unbind unbindForm() { var current = db.slot(slot); return new Stock.Unbind(UUID.randomUUID(), product.id(), current.quantity(), current.pieceCount(), null, null); }
    Catalog.ShelfForm shelfForm(int layers, List<Integer> counts) { return new Catalog.ShelfForm(shelf.code(), shelf.name(), layers, 2L, counts); }
    String token(long id) { return db.jdbc.queryForObject("SELECT qr_token FROM shelf_slots WHERE id=?", String.class, id); }
    Stock.Adjust inbound(String weight, int pieces) {
        var form = new Stock.Adjust(UUID.randomUUID(), slot, product.id(), new BigDecimal(weight), null, null, pieces);
        stock.adjust(admin, Stock.Type.IN, form, 2); return form;
    }
}
