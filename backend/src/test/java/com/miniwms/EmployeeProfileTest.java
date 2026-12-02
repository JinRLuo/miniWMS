package com.miniwms;

import java.util.List;
import java.util.UUID;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = { "spring.datasource.url=jdbc:h2:mem:employee-profile-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
        "wms.admin-password=test-admin-password", "wms.wechat.require-approval=false" })
@AutoConfigureMockMvc
class EmployeeProfileTest {
    @Autowired MockMvc mvc;
    @Autowired Accounts accounts;
    @Autowired WarehouseDb db;
    @Autowired ObjectMapper json;
    @MockitoBean WeChatClient client;

    @Test
    void passwordLoginPasswordChangesAndPasswordAccountCreationAreClosed() throws Exception {
        mvc.perform(post("/api/auth/login").with(csrf()).param("username", "admin").param("password", "test-admin-password"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized());
        var session = TestSessions.wechat(accounts, db, "admin");
        mvc.perform(post("/api/auth/login").session(session).with(csrf()).param("username", "admin").param("password", "test-admin-password"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/auth/password").session(session).with(csrf()).contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/users").session(session).with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"username\":\"new-user\",\"displayName\":\"员工\",\"role\":\"OPERATOR\",\"active\":true,\"password\":\"some-password-2026\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/admin/users/" + accounts.findByUsername("admin").id()).session(session).with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"username\":\"admin\",\"displayName\":\"员工\",\"role\":\"ADMIN\",\"active\":true,\"password\":\"some-password-2026\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void aWebSessionCannotSkipEmployeeNameSetupAndMiniProgramKeepsWechatAccess() throws Exception {
        var mini = login();
        var user = me(mini);
        accounts.save(user.id(), new Accounts.Form(user.username(), user.displayName(), user.role(), true, null, true,
                List.of(1L)), accounts.findByUsername("admin").id());
        // The web confirmation endpoint issues this server-side session marker.
        var browser = login();
        browser.setAttribute(Security.LOGIN_CHANNEL, Security.WEB);
        for (String path : List.of("/api/warehouses", "/api/stock/context", "/api/auth/preferences", "/api/admin/users"))
            mvc.perform(get(path).session(browser)).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("EMPLOYEE_NAME_REQUIRED"));
        mvc.perform(post("/api/stock/in").session(browser).with(csrf()).contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("EMPLOYEE_NAME_REQUIRED"));
        mvc.perform(get("/api/warehouses").session(mini)).andExpect(status().isOk());
        mvc.perform(put("/api/auth/profile").session(browser).with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"displayName\":\"  张三  \",\"userId\":1,\"role\":\"ADMIN\",\"approved\":false}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.displayName").value("张三"))
                .andExpect(jsonPath("$.employeeNameSet").value(true)).andExpect(jsonPath("$.id").value(user.id()))
                .andExpect(jsonPath("$.role").value("OPERATOR")).andExpect(jsonPath("$.wechatBound").value(true));
        mvc.perform(get("/api/stock/context").session(browser)).andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").session(mini)).andExpect(status().isOk()).andExpect(jsonPath("$.displayName").value("张三"));
        mvc.perform(put("/api/auth/profile").session(mini).with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"displayName\":\"李四\"}")) .andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").session(browser)).andExpect(status().isOk()).andExpect(jsonPath("$.displayName").value("李四"));
        assertThat(db.jdbc.queryForObject("SELECT COUNT(*) FROM wechat_accounts WHERE user_id=?", Integer.class, user.id())).isEqualTo(1);
        assertThat(accounts.find(user.id()).role()).isEqualTo(Accounts.Role.OPERATOR);
    }

    @Test
    void invalidOrUntrustedProfileRequestsDoNotMarkTheNameAsSet() throws Exception {
        var session = login(); var user = me(session);
        for (String name : List.of("", "   ", "x".repeat(101), "A\nB")) {
            mvc.perform(put("/api/auth/profile").session(session).with(csrf()).contentType(APPLICATION_JSON)
                    .content(json.writeValueAsBytes(new Accounts.Profile(name)))).andExpect(status().isBadRequest());
            assertThat(accounts.find(user.id()).employeeNameSet()).isFalse();
        }
        mvc.perform(put("/api/auth/profile").session(session).contentType(APPLICATION_JSON).content("{\"displayName\":\"员工\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/auth/profile").with(csrf()).contentType(APPLICATION_JSON).content("{\"displayName\":\"员工\"}"))
                .andExpect(status().isUnauthorized());
        db.jdbc.update("UPDATE users SET active=FALSE WHERE id=?", user.id());
        mvc.perform(put("/api/auth/profile").session(session).with(csrf()).contentType(APPLICATION_JSON).content("{\"displayName\":\"员工\"}"))
                .andExpect(status().isUnauthorized());
        assertThat(accounts.find(user.id()).employeeNameSet()).isFalse();
    }

    @Test
    void oldSessionsReconnectThroughWechatRatherThanRestoringPasswordAccess() throws Exception {
        var session = login();
        session.removeAttribute(Security.LOGIN_CHANNEL);
        mvc.perform(get("/api/auth/me").session(session)).andExpect(status().isUnauthorized());
        assertThat(session.isInvalid()).isTrue();
        var fresh = login();
        db.jdbc.update("UPDATE users SET login_provider='PASSWORD' WHERE id=?", me(fresh).id());
        mvc.perform(get("/api/auth/me").session(fresh)).andExpect(status().isUnauthorized());
        assertThat(fresh.isInvalid()).isTrue();
    }

    private MockHttpSession login() throws Exception {
        // Calls within a single test intentionally resolve the same WeChat identity.
        // Use a fresh identity for each test, but retain it for both devices in that test.
        if (currentIdentity == null) currentIdentity = new WeChatClient.Identity("profile-test", UUID.randomUUID().toString());
        when(client.verify("profile-code")).thenReturn(currentIdentity);
        return (MockHttpSession) mvc.perform(post("/api/auth/wechat/login").with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"loginCode\":\"profile-code\"}")).andExpect(status().isOk()).andReturn().getRequest().getSession(false);
    }
    private WeChatClient.Identity currentIdentity;
    private Accounts.View me(MockHttpSession session) throws Exception {
        return json.readValue(mvc.perform(get("/api/auth/me").session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray(), Accounts.View.class);
    }
}
