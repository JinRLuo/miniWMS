package com.miniwms;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.assertj.core.api.Assertions.*;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = { "spring.datasource.url=jdbc:h2:mem:wechat-web-login-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
        "wms.admin-password=test-admin-password" })
@AutoConfigureMockMvc
class WeChatWebLoginTest {
    private static final String BASE = "/api/auth/wechat/web";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired Accounts accounts;
    @Autowired WeChatAccounts wechat;
    @Autowired WeChatWebLogins logins;
    @Autowired WarehouseDb db;
    @MockitoBean WeChatClient client;
    private String ticket;

    @BeforeEach
    void codes() throws Exception {
        var png = new QrCodes().png("web-login-test");
        when(client.webLoginCode(anyString(), eq("release"))).thenAnswer(call -> {
            ticket = call.getArgument(0); return new WeChatClient.CodeImage(png, "image/png");
        });
    }

    @Test
    void confirmedLoginUsesTheSameAccountAndSettingsAndRotatesTheBrowserSession() throws Exception {
        var user = user(true);
        var mini = miniSession(user);
        mvc.perform(put("/api/auth/preferences").session(mini).with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"weightUnit\":\"GRAM\"}")).andExpect(status().isOk());
        var browser = start();
        String originalId = browser.getId();
        var scanned = mvc.perform(get(BASE + "/scan/" + ticket).servletPath(BASE + "/scan/" + ticket).session(mini))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("WAITING")).andReturn();
        String code = json.readTree(scanned.getResponse().getContentAsByteArray()).get("verificationCode").asText();
        mvc.perform(get(BASE + "/status").session(browser)).andExpect(status().isOk())
                .andExpect(jsonPath("$.verificationCode").value(code)).andExpect(jsonPath("$.userId").doesNotExist());
        confirm(mini, ticket);
        mvc.perform(get("/api/auth/me").session(browser)).andExpect(status().isUnauthorized());
        mvc.perform(post(BASE + "/complete").session(browser).with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"role\":\"ADMIN\",\"userId\":1}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(user.id()))
                .andExpect(jsonPath("$.role").value("OPERATOR")).andExpect(jsonPath("$.wechatBound").value(true))
                .andExpect(jsonPath("$.openId").doesNotExist()).andExpect(jsonPath("$.passwordHash").doesNotExist());
        assertThat(browser.getId()).isNotEqualTo(originalId);
        mvc.perform(get("/api/stock/context").session(browser)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("EMPLOYEE_NAME_REQUIRED"));
        mvc.perform(put("/api/auth/profile").session(browser).with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"displayName\":\"仓库员工\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.employeeNameSet").value(true));
        mvc.perform(get("/api/auth/preferences").session(browser)).andExpect(status().isOk()).andExpect(jsonPath("$.weightUnit").value("GRAM"));
        mvc.perform(get("/api/stock/context").session(browser)).andExpect(status().isOk());
        mvc.perform(get("/api/admin/users").session(browser)).andExpect(status().isForbidden());
        assertThatThrownBy(() -> logins.consume(ticket, owner())).hasMessageContaining("不可重复使用");
        assertThat(db.jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id=?", Integer.class, user.id())).isEqualTo(1);
    }

    @Test
    void anotherBrowserCannotConsumeOrOverrideTheConfirmedTicket() throws Exception {
        var user = user(true); var mini = miniSession(user);
        var browser = start(); String confirmed = ticket;
        confirm(mini, confirmed);
        var other = start();
        mvc.perform(post(BASE + "/complete").session(other).with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"ticket\":\"" + confirmed + "\"}")).andExpect(status().isConflict());
        assertThatThrownBy(() -> logins.consume(confirmed, "another-owner")).hasMessageContaining("不属于当前浏览器");
        mvc.perform(post(BASE + "/complete").session(browser).with(csrf())).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(user.id()));
    }

    @Test
    void confirmationRequiresCsrfAndAnApprovedWechatIdentity() throws Exception {
        var browser = start();
        mvc.perform(post(BASE + "/start")).andExpect(status().isForbidden());
        mvc.perform(post(BASE + "/complete").session(browser)).andExpect(status().isForbidden());
        mvc.perform(post(BASE + "/confirm").with(csrf()).contentType(APPLICATION_JSON).content(body(ticket)))
                .andExpect(status().isUnauthorized());
        var pending = miniSession(user(false));
        mvc.perform(post(BASE + "/confirm").servletPath(BASE + "/confirm").session(pending).with(csrf())
                .contentType(APPLICATION_JSON).content(body(ticket))).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_PENDING"));
        mvc.perform(post("/api/auth/login").with(csrf()).param("username", "admin").param("password", "test-admin-password"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(BASE + "/status")).andExpect(status().isBadRequest());
    }

    @Test
    void refreshedExpiredAndCancelledCodesCannotLogIn() throws Exception {
        var mini = miniSession(user(true));
        var browser = start(); String old = ticket;
        mvc.perform(post(BASE + "/start").session(browser).with(csrf())).andExpect(status().isOk());
        mvc.perform(post(BASE + "/confirm").session(mini).with(csrf()).contentType(APPLICATION_JSON).content(body(old)))
                .andExpect(status().isConflict());
        db.jdbc.update("UPDATE wechat_web_logins SET expires_at=? WHERE ticket=?", db.now().getTime() - 1, ticket);
        mvc.perform(post(BASE + "/confirm").session(mini).with(csrf()).contentType(APPLICATION_JSON).content(body(ticket)))
                .andExpect(status().isBadRequest());
        mvc.perform(get(BASE + "/status").session(browser)).andExpect(status().isOk()).andExpect(jsonPath("$.state").value("EXPIRED"));
        browser = start();
        mvc.perform(post(BASE + "/cancel").session(mini).with(csrf()).contentType(APPLICATION_JSON).content(body(ticket)))
                .andExpect(status().isNoContent());
        mvc.perform(get(BASE + "/status").session(browser)).andExpect(status().isOk()).andExpect(jsonPath("$.state").value("CANCELLED"));
        mvc.perform(post(BASE + "/complete").session(browser).with(csrf())).andExpect(status().isConflict());
    }

    @Test
    void revocationAfterConfirmationBlocksLoginAndLiveRoleIsUsedWhenRestored() throws Exception {
        var user = user(true); var mini = miniSession(user); var browser = start();
        confirm(mini, ticket);
        save(user, false, true, Accounts.Role.OPERATOR);
        mvc.perform(post(BASE + "/complete").session(browser).with(csrf())).andExpect(status().isConflict());
        save(user, true, false, Accounts.Role.OPERATOR);
        mvc.perform(post(BASE + "/complete").session(browser).with(csrf())).andExpect(status().isConflict());
        save(user, true, true, Accounts.Role.ADMIN);
        mvc.perform(post(BASE + "/complete").session(browser).with(csrf())).andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("ADMIN"));
    }

    @Test
    void onlyOneConcurrentConsumptionCanSucceed() throws Exception {
        var user = user(true);
        var challenge = logins.create("concurrent-owner", "concurrent-requester");
        logins.confirm(challenge.ticket(), user.id());
        var barrier = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        java.util.concurrent.Callable<Boolean> attempt = () -> {
            barrier.await();
            try { logins.consume(challenge.ticket(), "concurrent-owner"); return true; }
            catch (org.springframework.web.server.ResponseStatusException rejected) { return false; }
        };
        try {
            var first = pool.submit(attempt); var second = pool.submit(attempt);
            assertThat(first.get() ^ second.get()).isTrue();
        } finally { pool.shutdownNow(); }
    }

    private MockHttpSession start() throws Exception {
        var session = new MockHttpSession();
        mvc.perform(post(BASE + "/start").session(session).with(csrf())).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store")).andExpect(jsonPath("$.image").value(startsWith("data:image/png;base64,")));
        return session;
    }
    private String owner() { return db.jdbc.queryForObject("SELECT owner_key FROM wechat_web_logins WHERE ticket=?", String.class, ticket); }
    private String body(String value) { return "{\"ticket\":\"" + value + "\"}"; }
    private void confirm(MockHttpSession session, String value) throws Exception {
        mvc.perform(post(BASE + "/confirm").session(session).with(csrf()).contentType(APPLICATION_JSON).content(body(value)))
                .andExpect(status().isNoContent());
    }
    private Accounts.Principal user(boolean approved) {
        var user = wechat.login(new WeChatClient.Identity("test-app", "web-" + UUID.randomUUID()));
        if (approved) save(user, true, true, Accounts.Role.OPERATOR);
        return accounts.find(user.id());
    }
    private void save(Accounts.Principal user, boolean approved, boolean active, Accounts.Role role) {
        accounts.save(user.id(), new Accounts.Form(user.username(), user.displayName(), role, active, null, approved,
                java.util.List.of(1L, 2L)), accounts.findByUsername("admin").id());
    }
    private MockHttpSession miniSession(Accounts.Principal user) throws Exception {
        var openId = db.jdbc.queryForObject("SELECT open_id FROM wechat_accounts WHERE user_id=?", byte[].class, user.id());
        when(client.verify("mini-login")).thenReturn(new WeChatClient.Identity("test-app", new String(openId, java.nio.charset.StandardCharsets.UTF_8)));
        return (MockHttpSession) mvc.perform(post("/api/auth/wechat/login").with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"loginCode\":\"mini-login\"}")).andExpect(status().isOk()).andReturn().getRequest().getSession(false);
    }
}
