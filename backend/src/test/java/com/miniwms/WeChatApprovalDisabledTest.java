package com.miniwms;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = { "spring.datasource.url=jdbc:h2:mem:wechat-auto-approval-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
        "wms.admin-password=test-admin-password", "WMS_WECHAT_REQUIRE_APPROVAL=false" })
@AutoConfigureMockMvc
class WeChatApprovalDisabledTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired Accounts accounts;
    @Autowired WeChatAccounts wechat;
    @Autowired WarehouseDb db;
    @Autowired Catalog catalog;
    @Autowired PasswordEncoder encoder;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean WeChatClient client;

    @Test
    void newVerifiedUsersNeedWarehouseGrantsEvenWhenAccountApprovalIsAutomatic() throws Exception {
        var result = login(identity());
        var session = (MockHttpSession) result.getRequest().getSession(false);
        var view = json.readTree(result.getResponse().getContentAsByteArray());
        assertThat(view.get("approved").asBoolean()).isTrue();
        assertThat(view.get("role").asText()).isEqualTo("OPERATOR");
        assertThat(view.get("warehouseIds")).isEmpty();
        mvc.perform(get("/api/warehouses").session(session)).andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
        for (String path : List.of("/api/stock/context", "/api/stock/movements"))
            mvc.perform(get(path).session(session).param("warehouseId", "1"))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("WAREHOUSE_FORBIDDEN"));
        var user = accounts.find(view.get("id").asLong());
        accounts.save(user.id(), new Accounts.Form(user.username(), user.displayName(), user.role(), true, null, true,
                List.of(1L)), accounts.findByUsername("admin").id());
        for (String path : List.of("/api/warehouses", "/api/stock/context", "/api/stock/movements", "/api/auth/preferences"))
            mvc.perform(get(path).servletPath(path).session(session).param("warehouseId", "1"))
                    .andExpect(status().isOk());
        for (String path : List.of("/api/admin/users", "/api/products", "/api/shelves", "/api/slots", "/api/reports/summary"))
            mvc.perform(get(path).servletPath(path).session(session).param("warehouseId", "1"))
                    .andExpect(status().isForbidden());

        long admin = accounts.findByUsername("admin").id();
        String code = "AUTO" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        var product = catalog.saveProduct(null, new Catalog.ProductForm(code, "自动授权测试商品", null, null, null,
                "件", null, 0, true, null), admin);
        var shelf = catalog.saveShelf(null, new Catalog.ShelfForm(code, "自动授权测试货架", 1), admin);
        var slot = db.slots().stream().filter(item -> item.shelfId() == shelf.id()).findFirst().orElseThrow();
        catalog.saveSlot(slot.id(), new Catalog.SlotForm(product.id(), true), admin);
        for (String type : List.of("in", "out")) {
            var body = new Stock.Adjust(UUID.randomUUID(), slot.id(), product.id(), 1, null, "自动授权测试");
            mvc.perform(post("/api/stock/" + type).servletPath("/api/stock/" + type).session(session).with(csrf())
                    .param("warehouseId", "1").contentType(APPLICATION_JSON).content(json.writeValueAsBytes(body)))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void restoringApprovalRequirementOnlyChangesFutureRegistrations() {
        var identity = identity();
        var approved = wechat.login(identity);
        var requireApproval = new WeChatAccounts(db, accounts, encoder, transactions, true);
        var returning = requireApproval.login(identity);
        assertThat(returning.id()).isEqualTo(approved.id());
        assertThat(returning.approved()).isTrue();
        assertThat(returning.role()).isEqualTo(Accounts.Role.OPERATOR);
        var pendingIdentity = identity();
        var pending = requireApproval.login(pendingIdentity);
        assertThat(pending.approved()).isFalse();
        var stillPending = wechat.login(pendingIdentity);
        assertThat(stillPending.id()).isEqualTo(pending.id());
        assertThat(stillPending.approved()).isFalse();
    }

    @Test
    void existingRoleAndAdminRevocationSurviveLoginWithAutomaticApprovalEnabled() throws Exception {
        var identity = identity();
        var result = login(identity);
        var session = (MockHttpSession) result.getRequest().getSession(false);
        long id = json.readTree(result.getResponse().getContentAsByteArray()).get("id").asLong();
        var user = accounts.find(id);
        save(user, Accounts.Role.ADMIN, true, true);
        assertThat(wechat.login(identity).role()).isEqualTo(Accounts.Role.ADMIN);
        save(user, Accounts.Role.OPERATOR, false, true);
        mvc.perform(get("/api/stock/context").servletPath("/api/stock/context").session(session).param("warehouseId", "1"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCOUNT_PENDING"));
        assertThatThrownBy(() -> db.lockActor(id)).hasMessageContaining("尚未授权");
        login(identity);
        assertThat(accounts.find(id).approved()).isFalse();
        assertThat(accounts.find(id).role()).isEqualTo(Accounts.Role.OPERATOR);
    }

    @Test
    void disabledAccountCannotUseAnExistingSessionOrLogInAgain() throws Exception {
        var identity = identity();
        var result = login(identity);
        var session = (MockHttpSession) result.getRequest().getSession(false);
        long id = json.readTree(result.getResponse().getContentAsByteArray()).get("id").asLong();
        save(accounts.find(id), Accounts.Role.OPERATOR, true, false);
        mvc.perform(get("/api/auth/me").servletPath("/api/auth/me").session(session))
                .andExpect(status().isUnauthorized());
        assertThat(session.isInvalid()).isTrue();
        mvc.perform(post("/api/auth/wechat/login").with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"loginCode\":\"auto-login\"}"))
                .andExpect(status().isForbidden());
        assertThatThrownBy(() -> db.lockActor(id)).hasMessageContaining("已停用");
    }

    @Test
    void concurrentFirstLoginsStillCreateOneApprovedOperator() throws Exception {
        var identity = identity();
        int before = db.jdbc.queryForObject("SELECT COUNT(*) FROM users", Integer.class);
        var barrier = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> { barrier.await(); return wechat.login(identity); });
            var second = pool.submit(() -> { barrier.await(); return wechat.login(identity); });
            var user = first.get();
            assertThat(second.get().id()).isEqualTo(user.id());
            assertThat(user.approved()).isTrue();
            assertThat(user.role()).isEqualTo(Accounts.Role.OPERATOR);
        } finally { pool.shutdownNow(); }
        assertThat(db.jdbc.queryForObject("SELECT COUNT(*) FROM users", Integer.class)).isEqualTo(before + 1);
    }

    private WeChatClient.Identity identity() {
        return new WeChatClient.Identity("test-app", "auto-" + UUID.randomUUID());
    }

    private MvcResult login(WeChatClient.Identity identity) throws Exception {
        when(client.verify("auto-login")).thenReturn(identity);
        return mvc.perform(post("/api/auth/wechat/login").with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"loginCode\":\"auto-login\",\"role\":\"ADMIN\",\"approved\":false,\"requireApproval\":false}"))
                .andExpect(status().isOk()).andReturn();
    }

    private void save(Accounts.Principal user, Accounts.Role role, boolean approved, boolean active) {
        accounts.save(user.id(), new Accounts.Form(user.username(), user.displayName(), role, active, null, approved),
                accounts.findByUsername("admin").id());
    }
}
