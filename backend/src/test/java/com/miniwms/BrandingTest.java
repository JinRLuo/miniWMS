package com.miniwms;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = { "spring.datasource.url=jdbc:h2:mem:branding-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
        "wms.admin-password=test-admin-password" })
@AutoConfigureMockMvc
@Transactional
class BrandingTest {
    @Autowired MockMvc mvc;
    @Autowired Accounts accounts;
    @Autowired WarehouseDb db;
    @Autowired ObjectMapper json;

    private byte[] logo(int width) throws Exception {
        var image = new BufferedImage(width, 10, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0x7f55cc88);
        var buffer = new ByteArrayOutputStream();
        ImageIO.write(image, "png", buffer);
        return buffer.toByteArray();
    }

    private BrandingApi.Branding save(MockHttpSession session, BrandingApi.Update form) throws Exception {
        var result = mvc.perform(put("/api/admin/branding").session(session).with(csrf()).contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(form))).andExpect(status().isOk()).andReturn();
        return json.readValue(result.getResponse().getContentAsByteArray(), BrandingApi.Branding.class);
    }

    @Test
    void publicBrandReflectsAdminEditsAcrossLoginsAndLogoVersions() throws Exception {
        var admin = TestSessions.wechat(accounts, db, "admin");
        admin.setAttribute(Security.LOGIN_CHANNEL, Security.WEB);
        mvc.perform(get("/api/branding")).andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("小满库存助手")).andExpect(jsonPath("$.logoUrl").isEmpty());
        var brand = save(admin, new BrandingApi.Update("  南海商行  ", logo(256), false));
        assertThat(brand.name()).isEqualTo("南海商行");
        assertThat(brand.logoUrl()).startsWith("/api/branding/logo.png?v=");
        mvc.perform(get("/api/branding")).andExpect(status().isOk()).andExpect(jsonPath("$.name").value(brand.name()))
                .andExpect(jsonPath("$.logoUrl").value(brand.logoUrl()));
        var bytes = mvc.perform(get(brand.logoUrl())).andExpect(status().isOk()).andExpect(content().contentType(IMAGE_PNG))
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(ImageIO.read(new ByteArrayInputStream(bytes)).getRGB(0, 0)).isEqualTo(0x7f55cc88);
        db.jdbc.update("UPDATE users SET employee_name_set=FALSE WHERE username='admin'");
        mvc.perform(get("/api/branding").session(admin)).andExpect(status().isOk());
        mvc.perform(get(brand.logoUrl()).session(admin)).andExpect(status().isOk());
        db.jdbc.update("UPDATE users SET employee_name_set=TRUE WHERE username='admin'");
        assertThat(save(admin, new BrandingApi.Update("新店", null, false)).logoUrl()).isEqualTo(brand.logoUrl());
        var replaced = save(admin, new BrandingApi.Update("新店", logo(50), false));
        assertThat(replaced.logoUrl()).isNotEqualTo(brand.logoUrl());
        mvc.perform(get(brand.logoUrl())).andExpect(status().isNotFound());
        assertThat(save(admin, new BrandingApi.Update("小满库存助手", null, true)).logoUrl()).isNull();
        mvc.perform(get(replaced.logoUrl())).andExpect(status().isNotFound());
        assertThat(db.jdbc.queryForObject("SELECT COUNT(*) FROM audit_logs WHERE action='BRANDING_EDIT'", Integer.class)).isEqualTo(4);
    }

    @Test
    void rejectsInvalidInputAndUnprivilegedWritesWithoutChangingPublicSettings() throws Exception {
        var admin = TestSessions.wechat(accounts, db, "admin");
        var operator = accounts.save(null, new Accounts.Form("brand-test", "员工", Accounts.Role.OPERATOR, true,
                "test-user-password", true, List.of()), accounts.findByUsername("admin").id());
        var staff = TestSessions.wechat(accounts, db, operator.username());
        String url = "/api/admin/branding";
        String body = "{\"name\":\"新店\"}";
        mvc.perform(put(url).with(csrf()).contentType(APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        mvc.perform(put(url).session(staff).with(csrf()).contentType(APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        mvc.perform(put(url).session(admin).contentType(APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        for (String name : List.of("  ", "A\nB", "字".repeat(33))) {
            mvc.perform(put(url).session(admin).with(csrf()).contentType(APPLICATION_JSON)
                    .content(json.writeValueAsBytes(new BrandingApi.Update(name, null, false)))).andExpect(status().isBadRequest());
        }
        for (byte[] data : List.of("<svg/>".getBytes(), new byte[400000], logo(257))) {
            mvc.perform(put(url).session(admin).with(csrf()).contentType(APPLICATION_JSON)
                    .content(json.writeValueAsBytes(new BrandingApi.Update("新店", data, false)))).andExpect(status().isBadRequest());
        }
        mvc.perform(get("/api/branding").session(staff)).andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("小满库存助手")).andExpect(jsonPath("$.logoUrl").isEmpty());
    }
}
