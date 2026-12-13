package com.miniwms;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:wechat-slots;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
        "wms.admin-password=test-admin-password", "wms.public-url=https://warehouse.example"
})
@AutoConfigureMockMvc
class WeChatSlotCodesTest {
    @Autowired WarehouseDb db;
    @Autowired Accounts accounts;
    @Autowired Catalog catalog;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired WeChatSlotCodes codes;
    @Autowired QrCodes qr;
    @MockitoBean WeChatClient client;
    private long adminId, slot;
    private MockHttpSession admin;
    private UUID token;
    private final String link = "https://mp.weixin.qq.com/a/AbC" + UUID.randomUUID();

    @BeforeEach
    void setup() throws Exception {
        admin = TestSessions.wechat(accounts, db, "admin");
        adminId = accounts.findByUsername("admin").id();
        var shelf = catalog.saveShelf(null, new Catalog.ShelfForm("Q" + UUID.randomUUID().toString().substring(0, 8),
                "微信标签", 1, 2L, List.of(1)), adminId);
        slot = db.jdbc.queryForObject("SELECT id FROM shelf_slots WHERE shelf_id=?", Long.class, shelf.id());
        token = UUID.fromString(db.jdbc.queryForObject("SELECT qr_token FROM shelf_slots WHERE id=?", String.class, slot));
        when(client.appId()).thenReturn("test-app");
        when(client.slotCode(token)).thenReturn(new WeChatClient.CodeImage(qr.png(link), "image/png"));
    }

    @Test
    void concurrentPrintsPersistThePlainPngAndReuseItAfterRestartWithoutWeChat() throws Exception {
        var pool = Executors.newFixedThreadPool(4);
        var barrier = new CyclicBarrier(4);
        try {
            var prints = java.util.stream.IntStream.range(0, 4).mapToObj(i -> pool.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return codes.image(slot);
            })).toList();
            byte[] png = prints.get(0).get(10, TimeUnit.SECONDS);
            for (var print : prints) assertThat(print.get(10, TimeUnit.SECONDS)).isEqualTo(png);
            verify(client, times(1)).slotCode(token);
            assertThat(qr.wechatLabel(png).link()).isEqualTo(link);
            assertThat(db.jdbc.queryForObject("SELECT png FROM wechat_slot_codes WHERE slot_id=?", byte[].class, slot))
                    .isEqualTo(png);
            var offline = new WeChatClient("test-app", "", json);
            var restarted = new WeChatSlotCodes(db, offline, qr);
            assertThat(restarted.image(slot)).isEqualTo(png);
            assertThat(restarted.resolve(link).id()).isEqualTo(slot);
            var other = new WeChatSlotCodes(db, new WeChatClient("another-app", "", json), qr);
            assertThatThrownBy(() -> other.resolve(link)).isInstanceOf(ResponseStatusException.class);
            assertThatThrownBy(() -> other.image(slot)).hasMessageContaining("尚未配置");
        } finally { pool.shutdownNow(); }
    }

    @Test
    void bothScanFormatsRespectActualWarehouseGrantsAndDeletion() throws Exception {
        var operator = user(Accounts.Role.OPERATOR, 2L);
        var outsider = user(Accounts.Role.ADMIN, 1L);
        String label = "/api/slots/" + slot + "/qrcode";
        String scan = "/api/slots/resolve/wechat";
        byte[] body = json.writeValueAsBytes(Map.of("code", link));
        mvc.perform(post(label).session(admin)).andExpect(status().isForbidden());
        mvc.perform(post(label).session(operator).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post(label).session(outsider).with(csrf()).param("warehouseId", "1")).andExpect(status().isForbidden());
        mvc.perform(get(label).session(admin)).andExpect(status().isOk()).andExpect(content().contentType("image/png"));
        verify(client, never()).slotCode(any());
        byte[] response = mvc.perform(post(label).session(admin).with(csrf())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(qr.wechatLabel(json.readTree(response).get("png").binaryValue()).link()).isEqualTo(link);
        mvc.perform(post(label).session(admin).with(csrf())).andExpect(status().isOk()).andExpect(content().bytes(response));
        verify(client, times(1)).slotCode(token);
        mvc.perform(get("/api/slots/resolve/" + token).session(operator)).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(slot));
        mvc.perform(post(scan).session(operator).with(csrf()).param("warehouseId", "1").contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(slot));
        mvc.perform(post(scan).session(outsider).with(csrf()).contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mvc.perform(post(scan).session(operator).with(csrf()).contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("code", link.toLowerCase())))).andExpect(status().isNotFound());
        mvc.perform(post(scan).session(operator).with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"code\":\"https://mp.weixin.qq.com.example.org/test\"}")).andExpect(status().isBadRequest());
        catalog.deleteSlot(slot, adminId, 2);
        mvc.perform(post(label).session(admin).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(post(scan).session(operator).with(csrf()).contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/slots/resolve/" + token).session(operator)).andExpect(status().isNotFound());
    }

    @Test
    void recoversSquareCodesWhenFinderPatternDetectionFails() throws Exception {
        String value = "https://mp.weixin.qq.com/a/AbC1f6c1b34-8bea-39a9-9bea-fced1681ddcc";
        var label = qr.wechatLabel(qr.png(value));
        assertThat(label.link()).isEqualTo(value);
        assertThat(qr.wechatLabel(label.png()).link()).isEqualTo(value);
    }

    @Test
    void invalidUpstreamImagesAreNeverStoredOrSilentlyReplacedByWebLabels() throws Exception {
        when(client.slotCode(token)).thenReturn(new WeChatClient.CodeImage(qr.png("https://example.org/qr"), "image/png"),
                new WeChatClient.CodeImage(qr.png(link), "image/png"));
        assertThatThrownBy(() -> codes.image(slot)).hasMessageContaining("无法识别");
        assertThat(db.jdbc.queryForObject("SELECT COUNT(*) FROM wechat_slot_codes WHERE slot_id=?", Integer.class, slot)).isZero();
        assertThat(qr.wechatLabel(codes.image(slot)).link()).isEqualTo(link);
    }

    private MockHttpSession user(Accounts.Role role, long warehouseId) {
        var account = accounts.save(null, new Accounts.Form("qr-" + UUID.randomUUID(), "标签测试", role,
                true, "qr-test-password", true, List.of(warehouseId)), adminId);
        return TestSessions.wechat(accounts, db, account.username());
    }
}
