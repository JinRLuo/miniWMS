package com.miniwms;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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

@SpringBootTest(properties = { "spring.datasource.url=jdbc:h2:mem:product-lifecycle-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
        "wms.admin-password=test-admin-password" })
@AutoConfigureMockMvc
class ProductLifecycleTest {
    @Autowired Accounts accounts;
    @Autowired Catalog catalog;
    @Autowired WarehouseDb db;
    @Autowired Stock stock;
    @Autowired Reports reports;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @ParameterizedTest
    @ValueSource(longs = {1, 2})
    void deletionRequiresZeroInventoryAndNoBindingsAndPreservesEveryHistoricalView(long warehouse) throws Exception {
        long admin = admin();
        var product = catalog.saveProduct(null, form(warehouse, null, "白花", warehouse == 2 ? new BigDecimal("128.50") : null), admin);
        var slots = slots(warehouse);
        long source = slots.get(0).id(), target = slots.get(1).id();
        catalog.saveSlot(source, new Catalog.SlotForm(product.id(), true), admin, warehouse);
        var in = new Stock.Adjust(UUID.randomUUID(), source, product.id(), 2, "PRODUCT-IN", null, warehouse == 2 ? 2 : null);
        var original = stock.adjust(admin, Stock.Type.IN, in, warehouse);
        var session = session("admin");
        mvc.perform(delete("/api/products/" + product.id()).session(session).with(csrf()).param("warehouseId", "" + warehouse))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("清空")));
        stock.transfer(admin, new Stock.Transfer(UUID.randomUUID(), source, target, product.id(), BigDecimal.ONE, null, warehouse == 2 ? 1 : null), warehouse);
        for (long slot : List.of(source, target))
            stock.adjust(admin, Stock.Type.OUT, new Stock.Adjust(UUID.randomUUID(), slot, product.id(), 1, "PRODUCT-OUT", null, warehouse == 2 ? 1 : null), warehouse);
        mvc.perform(delete("/api/products/" + product.id()).session(session).with(csrf()).param("warehouseId", "" + warehouse))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("解绑")));
        for (long id : List.of(source, target)) {
            var slot = db.slot(id);
            if (warehouse == 2) stock.unbind(admin, id, new Stock.Unbind(UUID.randomUUID(), product.id(), slot.quantity(), slot.pieceCount(), null, null), warehouse);
            else catalog.saveSlot(id, new Catalog.SlotForm(null, true), admin, warehouse);
        }
        long before = reports.summary(warehouse).products();
        mvc.perform(delete("/api/products/" + product.id()).session(session).with(csrf()).param("warehouseId", "" + warehouse)).andExpect(status().isNoContent());
        mvc.perform(delete("/api/products/" + product.id()).session(session).with(csrf()).param("warehouseId", "" + warehouse)).andExpect(status().isNoContent());
        assertThat(db.jdbc.queryForObject("SELECT deleted FROM products WHERE id=?", Boolean.class, product.id())).isTrue();
        assertThat(db.jdbc.queryForObject("SELECT COUNT(*) FROM audit_logs WHERE action='PRODUCT_DELETE' AND target_id=?", Integer.class, product.id())).isEqualTo(1);
        assertThat(catalog.products(warehouse)).noneMatch(p -> p.id() == product.id());
        assertThat(reports.summary(warehouse).products()).isEqualTo(before - 1);
        mvc.perform(get("/api/stock/context").session(session).param("warehouseId", "" + warehouse))
                .andExpect(status().isOk()).andExpect(jsonPath("$.historyProducts[?(@.id == " + product.id() + ")].sku").value(org.hamcrest.Matchers.contains(product.sku())));
        mvc.perform(get("/api/stock/movements").session(session).param("warehouseId", "" + warehouse).param("productId", "" + product.id()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows.length()").value(5));
        mvc.perform(get("/api/stock/transfers").session(session).param("warehouseId", "" + warehouse).param("productId", "" + product.id()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows.length()").value(1));
        var export = mvc.perform(get("/api/stock/movements.csv").session(session).param("warehouseId", "" + warehouse).param("productId", "" + product.id()))
                .andExpect(request().asyncStarted()).andReturn();
        String csv = mvc.perform(asyncDispatch(export)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(csv).contains(product.sku(), product.name(), "PRODUCT-IN", "PRODUCT-OUT");
        assertThat(reports.products(null, null, warehouse)).filteredOn(p -> p.id() == product.id()).singleElement()
                .satisfies(p -> { assertThat(p.inbound()).isEqualByComparingTo("2"); assertThat(p.outbound()).isEqualByComparingTo("2"); });
        assertThat(stock.adjust(admin, Stock.Type.IN, in, warehouse)).isEqualTo(original);
        assertThat(db.slot(source).quantity()).isZero();
        assertThatThrownBy(() -> catalog.saveSlot(source, new Catalog.SlotForm(product.id(), true), admin, warehouse)).hasMessageContaining("已删除");
        mvc.perform(put("/api/products/" + product.id()).session(session).with(csrf()).param("warehouseId", "" + warehouse)
                .contentType(APPLICATION_JSON).content(json.writeValueAsBytes(form(warehouse, product.sku(), "白花", null)))).andExpect(status().isNotFound());
    }

    @Test
    void deletionChecksPieceCountsInactiveBindingsWarehouseAndRole() throws Exception {
        var product = catalog.saveProduct(null, form(2, null, "白花", null), admin());
        long slot = slots(2).get(0).id();
        catalog.saveSlot(slot, new Catalog.SlotForm(product.id(), true), admin(), 2);
        db.jdbc.update("UPDATE inventory SET quantity=0,piece_count=1 WHERE slot_id=?", slot);
        assertThatThrownBy(() -> catalog.deleteProduct(product.id(), admin(), 2)).hasMessageContaining("清空");
        db.jdbc.update("UPDATE inventory SET piece_count=0 WHERE slot_id=?", slot);
        db.jdbc.update("UPDATE shelf_slots SET active=FALSE WHERE id=?", slot);
        assertThatThrownBy(() -> catalog.deleteProduct(product.id(), admin(), 2)).hasMessageContaining("解绑");
        mvc.perform(delete("/api/products/" + product.id()).session(session("admin")).with(csrf()).param("warehouseId", "1"))
                .andExpect(status().isConflict());
        var operator = accounts.save(null, new Accounts.Form("delete-op-" + UUID.randomUUID(), "操作员", Accounts.Role.OPERATOR,
                true, "test-password", true, List.of(2L)), admin());
        mvc.perform(delete("/api/products/" + product.id()).session(session(operator.username())).with(csrf()).param("warehouseId", "2"))
                .andExpect(status().isForbidden());
        assertThat(db.jdbc.queryForObject("SELECT deleted FROM products WHERE id=?", Boolean.class, product.id())).isFalse();
    }

    @Test
    void varietyAndPriceCanChangeWithStockAndHistoryWithoutChangingInventoryOrMovements() throws Exception {
        var product = catalog.saveProduct(null, form(2, null, "白花", null), admin());
        long slot = slots(2).get(0).id();
        catalog.saveSlot(slot, new Catalog.SlotForm(product.id(), true), admin(), 2);
        stock.adjust(admin(), Stock.Type.IN, new Stock.Adjust(UUID.randomUUID(), slot, product.id(), 2, "RENAME", null, 5), 2);
        var body = form(2, product.sku(), "新白花", new BigDecimal("999.99"));
        mvc.perform(put("/api/products/" + product.id()).session(session("admin")).with(csrf()).param("warehouseId", "2")
                .contentType(APPLICATION_JSON).content(json.writeValueAsBytes(body))).andExpect(status().isOk())
                .andExpect(jsonPath("$.variety").value("新白花")).andExpect(jsonPath("$.unitPrice").value(999.99));
        assertThat(db.slot(slot).quantity()).isEqualByComparingTo("2");
        assertThat(db.slot(slot).pieceCount()).isEqualTo(5);
        assertThat(db.slot(slot).unitPrice()).isEqualByComparingTo("999.99");
        mvc.perform(get("/api/products").session(session("admin")).param("warehouseId", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.id == " + product.id() + ")].unitPrice").value(org.hamcrest.Matchers.contains(999.99)));
        mvc.perform(get("/api/slots").session(session("admin")).param("warehouseId", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.id == " + slot + ")].unitPrice").value(org.hamcrest.Matchers.contains(999.99)));
        mvc.perform(get("/api/stock/movements").session(session("admin")).param("warehouseId", "2").param("variety", "新白花"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows[0].product").value("新白花 · 33头"))
                .andExpect(jsonPath("$.rows[0].quantity").value(2)).andExpect(jsonPath("$.rows[0].pieceCount").value(5));
        assertThat(db.jdbc.queryForObject("SELECT COUNT(*) FROM stock_movements WHERE product_id=?", Integer.class, product.id())).isEqualTo(1);
        for (String invalid : List.of("-0.01", "1.001", "10000000000"))
            mvc.perform(put("/api/products/" + product.id()).session(session("admin")).with(csrf()).param("warehouseId", "2")
                    .contentType(APPLICATION_JSON).content(json.writeValueAsBytes(form(2, product.sku(), "无效修改", new BigDecimal(invalid)))))
                    .andExpect(status().isBadRequest());
        assertThat(db.slot(slot).unitPrice()).isEqualByComparingTo("999.99");
        var free = catalog.saveProduct(product.id(), form(2, product.sku(), "新白花", BigDecimal.ZERO), admin());
        assertThat(free.unitPrice()).isZero();
    }

    @Test
    void concurrentBindingAndDeletionCannotCreateABindingToADeletedProduct() throws Exception {
        var product = catalog.saveProduct(null, form(1, null, "商品", null), admin());
        long slot = slots(1).get(0).id();
        var other = accounts.save(null, new Accounts.Form("bind-admin-" + UUID.randomUUID(), "其他管理员", Accounts.Role.ADMIN,
                true, "test-password", true, List.of(1L)), admin());
        var pool = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            var deletion = pool.submit(() -> { start.await(); try { catalog.deleteProduct(product.id(), admin(), 1); return true; } catch (ResponseStatusException ex) { return false; } });
            var binding = pool.submit(() -> { start.await(); try { catalog.saveSlot(slot, new Catalog.SlotForm(product.id(), true), other.id(), 1); return true; } catch (ResponseStatusException ex) { return false; } });
            start.countDown();
            boolean deleted = deletion.get(), bound = binding.get();
            assertThat(deleted ^ bound).isTrue();
            assertThat(db.jdbc.queryForObject("SELECT deleted FROM products WHERE id=?", Boolean.class, product.id())).isEqualTo(deleted);
            assertThat(db.slot(slot).productId()).isEqualTo(bound ? product.id() : null);
        } finally { pool.shutdownNow(); }
    }

    private long admin() { return accounts.findByUsername("admin").id(); }
    private MockHttpSession session(String username) { return TestSessions.wechat(accounts, db, username); }
    private Catalog.ProductForm form(long warehouse, String sku, String variety, BigDecimal price) {
        return new Catalog.ProductForm(sku == null ? "PRODUCT-" + UUID.randomUUID() : sku, "测试商品", null, null, null,
                warehouse == 2 ? "斤" : "件", null, null, true, null, warehouse, warehouse == 2 ? variety : null,
                warehouse == 2 ? new BigDecimal("33") : null, price);
    }
    private List<WarehouseDb.Slot> slots(long warehouse) {
        var shelf = catalog.saveShelf(null, new Catalog.ShelfForm("D" + UUID.randomUUID().toString().substring(0, 8), "删除测试", 2,
                warehouse, warehouse == 2 ? List.of(1, 1) : null), admin());
        return db.slots(warehouse).stream().filter(slot -> slot.shelfId() == shelf.id()).toList();
    }
}
