package com.miniwms;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = { "spring.datasource.url=jdbc:h2:mem:warehouse-access-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.flyway.url=${spring.datasource.url}", "spring.flyway.user=sa",
        "spring.datasource.hikari.maximum-pool-size=1", "spring.datasource.hikari.connection-timeout=2000",
        "wms.admin-password=test-admin-password" })
@AutoConfigureMockMvc
class WarehouseAccessTest {
    @Autowired Accounts accounts;
    @Autowired WeChatAccounts wechat;
    @Autowired WarehouseDb db;
    @Autowired Catalog catalog;
    @Autowired Stock stock;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @Test
    void aSingleConnectionCanServeConcurrentStockPageRequests() throws Exception {
        var user = user();
        grant(user, Accounts.Role.ADMIN, List.of(2L, 1L));
        var session = session(user.username());
        var endpoints = List.of("/api/reports/summary", "/api/products", "/api/shelves", "/api/slots", "/api/stock/context");
        var executor = Executors.newFixedThreadPool(endpoints.size());
        try {
            var requests = endpoints.stream().map(path -> executor.submit(() ->
                    mvc.perform(get(path).session(session).param("warehouseId", "2")).andExpect(status().isOk()))).toList();
            for (var request : requests) request.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
        mvc.perform(get("/api/auth/me").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.warehouseIds[0]").value(1)).andExpect(jsonPath("$.warehouseIds[1]").value(2));
    }

    @Test
    void newAccountsHaveNoWarehousesAndOnlyAnAdministratorCanGrantThem() throws Exception {
        var user = wechat.login(new WeChatClient.Identity("test-app", UUID.randomUUID().toString()));
        assertThat(user.warehouseIds()).isEmpty();
        var operator = user();
        var session = session(operator.username());
        mvc.perform(get("/api/warehouses").session(session)).andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
        mvc.perform(get("/api/auth/me").session(session)).andExpect(status().isOk()).andExpect(jsonPath("$.warehouseIds").isEmpty());
        mvc.perform(get("/api/auth/wechat/demo-warehouse").session(session).param("warehouseId", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.warehouse.id").value(Warehouses.DEMO_ID))
                .andExpect(jsonPath("$.products.length()").value(6));
        for (String path : List.of("/api/stock/context", "/api/stock/movements", "/api/stock/transfers", "/api/stock/movements.csv"))
            for (String id : List.of("1", "2"))
                mvc.perform(get(path).session(session).param("warehouseId", id)).andExpect(status().isForbidden())
                        .andExpect(jsonPath("$.code").value("WAREHOUSE_FORBIDDEN"));
        mvc.perform(get("/api/admin/warehouses").session(session)).andExpect(status().isForbidden());
        mvc.perform(put("/api/admin/users/" + user.id()).session(session).with(csrf()).contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(form(user.view(), Accounts.Role.OPERATOR, List.of(2L)))))
                .andExpect(status().isForbidden());
        grant(operator, Accounts.Role.OPERATOR, List.of(2L));
        mvc.perform(get("/api/warehouses").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].id").value(2));
        mvc.perform(get("/api/stock/context").session(session).param("warehouseId", "2")).andExpect(status().isOk());
        mvc.perform(post("/api/stock/in").session(session).with(csrf()).param("warehouseId", Long.toString(Warehouses.DEMO_ID)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("WAREHOUSE_FORBIDDEN"));
        mvc.perform(put("/api/admin/users/" + operator.id()).session(session("admin")).with(csrf()).contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(form(operator, Accounts.Role.OPERATOR, List.of(Warehouses.DEMO_ID)))))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/stock/context").session(session)).andExpect(status().isForbidden());
        mvc.perform(get("/api/stock/context").session(session).param("warehouseId", "1", "2")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/stock/context").session(session).param("warehouseId", "invalid")).andExpect(status().isBadRequest());
    }

    @Test
    void tokenAndQrLookupsCheckTheActualWarehouseAndAdministratorsAlsoNeedGrants() throws Exception {
        var user = user();
        grant(user, Accounts.Role.ADMIN, List.of(2L));
        var session = session(user.username());
        var snack = fixture(1);
        var fish = fixture(2);
        String token = db.jdbc.queryForObject("SELECT qr_token FROM shelf_slots WHERE id=?", String.class, snack.id());
        mvc.perform(get("/api/slots/resolve/" + token).session(session).param("warehouseId", "2"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("WAREHOUSE_FORBIDDEN"));
        mvc.perform(get("/api/slots/" + snack.id() + "/qrcode").session(session).param("warehouseId", "2"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/slots/" + fish.id() + "/qrcode").session(session)).andExpect(status().isOk());
        for (String path : List.of("/api/products", "/api/shelves", "/api/slots", "/api/slots/by-code/" + snack.code(),
                "/api/reports/summary", "/api/reports/trend", "/api/reports/products"))
            mvc.perform(get(path).session(session).param("warehouseId", "1")).andExpect(status().isForbidden());
        grant(user, Accounts.Role.ADMIN, List.of());
        mvc.perform(get("/api/admin/users").session(session)).andExpect(status().isOk());
        mvc.perform(get("/api/admin/warehouses").session(session)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
        mvc.perform(get("/api/warehouses").session(session)).andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
    }

    @Test
    void revocationBlocksWritesAndIdempotentReplaysOnTheExistingSession() throws Exception {
        var user = user();
        grant(user, Accounts.Role.OPERATOR, List.of(1L));
        var session = session(user.username());
        var slot = fixture(1);
        long admin = accounts.findByUsername("admin").id();
        var product = catalog.saveProduct(null, new Catalog.ProductForm("P" + UUID.randomUUID(), "权限测试商品", null,
                null, null, "件", null, 0, true, null), admin);
        catalog.saveSlot(slot.id(), new Catalog.SlotForm(product.id(), true), admin);
        var form = new Stock.Adjust(UUID.randomUUID(), slot.id(), product.id(), 1, null, null);
        mvc.perform(post("/api/stock/in").session(session).with(csrf()).contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(form))).andExpect(status().isOk());
        grant(user, Accounts.Role.OPERATOR, List.of());
        for (String type : List.of("in", "out", "transfer"))
            mvc.perform(post("/api/stock/" + type).session(session).with(csrf()).contentType(APPLICATION_JSON)
                    .content(json.writeValueAsBytes(form))).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("WAREHOUSE_FORBIDDEN"));
        assertThatThrownBy(() -> stock.adjust(user.id(), Stock.Type.IN, form, 1)).isInstanceOf(ApiError.WarehouseAccessDenied.class);
        assertThat(db.slot(slot.id()).quantity()).isEqualByComparingTo("1");
        mvc.perform(get("/api/auth/me").session(session)).andExpect(status().isOk()).andExpect(jsonPath("$.warehouseIds").isEmpty());
        grant(user, Accounts.Role.OPERATOR, List.of(1L));
        mvc.perform(post("/api/stock/in").session(session).with(csrf()).contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(form))).andExpect(status().isOk());
        assertThat(db.slot(slot.id()).quantity()).isEqualByComparingTo("1");
    }

    @Test
    void invalidGrantRollsBackTheWholeAccountEditAndOmittedGrantsPreserveTheScope() throws Exception {
        var user = user();
        grant(user, Accounts.Role.OPERATOR, List.of(2L, 2L));
        var admin = session("admin");
        var invalid = new Accounts.Form(user.username(), "不得保存", Accounts.Role.ADMIN, true, null, true, List.of(99999L));
        mvc.perform(put("/api/admin/users/" + user.id()).session(admin).with(csrf()).contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(invalid))).andExpect(status().isBadRequest());
        assertThat(accounts.find(user.id()).displayName()).isEqualTo(user.displayName());
        assertThat(accounts.find(user.id()).role()).isEqualTo(Accounts.Role.OPERATOR);
        accounts.save(user.id(), new Accounts.Form(user.username(), "改名", user.role(), true, null), accounts.findByUsername("admin").id());
        assertThat(accounts.find(user.id()).warehouseIds()).containsExactly(2L);
        var malformed = new Accounts.Form(user.username(), user.displayName(), user.role(), true, null, true, List.of(-1L));
        mvc.perform(put("/api/admin/users/" + user.id()).session(admin).with(csrf()).contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(malformed))).andExpect(status().isBadRequest());
    }

    private Accounts.View user() {
        return accounts.save(null, new Accounts.Form("warehouse-" + UUID.randomUUID(), "仓库权限测试", Accounts.Role.OPERATOR,
                true, "test-password"), accounts.findByUsername("admin").id());
    }
    private Accounts.Form form(Accounts.View user, Accounts.Role role, List<Long> ids) {
        return new Accounts.Form(user.username(), user.displayName(), role, true, null, true, ids);
    }
    private void grant(Accounts.View user, Accounts.Role role, List<Long> ids) throws Exception {
        mvc.perform(put("/api/admin/users/" + user.id()).session(session("admin")).with(csrf()).contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(form(user, role, ids)))).andExpect(status().isOk());
    }
    private MockHttpSession session(String username) { return TestSessions.wechat(accounts, db, username); }
    private WarehouseDb.Slot fixture(long warehouseId) {
        String code = "S" + UUID.randomUUID().toString().substring(0, 8);
        var shelf = catalog.saveShelf(null, new Catalog.ShelfForm(code, "权限测试货架", 1, warehouseId, List.of(1)),
                accounts.findByUsername("admin").id());
        return db.slots(warehouseId).stream().filter(slot -> slot.shelfId() == shelf.id()).findFirst().orElseThrow();
    }
}
