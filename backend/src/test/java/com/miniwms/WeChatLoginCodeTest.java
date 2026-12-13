package com.miniwms;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class WeChatLoginCodeTest {
    private HttpServer server;
    private WeChatClient client;
    private final ObjectMapper json = new ObjectMapper();
    private final List<JsonNode> tokenBodies = new ArrayList<>();
    private final List<JsonNode> codeBodies = new ArrayList<>();
    private String tokenBody = "{\"access_token\":\"private-access-token\",\"expires_in\":7200}";
    private byte[] codeBody;
    private String codePath = "/wxa/getwxacodeunlimit";

    @BeforeEach
    void start() throws Exception {
        codeBody = new QrCodes().png("login-code-test");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", request -> {
            byte[] response;
            var body = json.readTree(request.getRequestBody());
            if (request.getRequestURI().getPath().equals("/cgi-bin/stable_token")) {
                tokenBodies.add(body); response = tokenBody.getBytes(StandardCharsets.UTF_8);
            } else {
                assertThat(request.getRequestURI().getPath()).isEqualTo(codePath);
                codeBodies.add(body); response = codeBody;
            }
            request.sendResponseHeaders(200, response.length);
            request.getResponseBody().write(response); request.close();
        });
        server.start();
        client = new WeChatClient("test-app", "private-app-secret", json, HttpClient.newHttpClient(),
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()));
    }

    @AfterEach void stop() { server.stop(0); }

    @Test
    void generatesTheMiniProgramConfirmationCodeAndCachesOnlyTheServerSideAccessToken() {
        String ticket = "a".repeat(32);
        assertThat(client.webLoginCode(ticket, "release").type()).isEqualTo("image/png");
        client.webLoginCode(ticket, "trial");
        assertThat(tokenBodies).hasSize(1);
        assertThat(tokenBodies.get(0).path("force_refresh").asBoolean()).isFalse();
        assertThat(tokenBodies.get(0).path("secret").asText()).isEqualTo("private-app-secret");
        assertThat(codeBodies).hasSize(2);
        assertThat(codeBodies.get(0).path("page").asText()).isEqualTo("pages/web-login/index");
        assertThat(codeBodies.get(0).path("scene").asText()).isEqualTo(ticket);
        assertThat(codeBodies.get(0).path("check_path").asBoolean()).isTrue();
        assertThat(codeBodies.get(1).path("env_version").asText()).isEqualTo("trial");
        assertThat(codeBodies.get(1).path("check_path").asBoolean()).isFalse();
        assertThat(codeBodies.toString()).doesNotContain("private-app-secret", "private-access-token");
    }

    @Test
    void slotCodeUsesTheSquareCodeEndpointAndCarriesTheFullSlotToken() {
        codePath = "/cgi-bin/wxaapp/createwxaqrcode";
        UUID token = UUID.randomUUID();
        assertThat(client.slotCode(token).bytes()).isEqualTo(codeBody);
        assertThat(codeBodies).hasSize(1);
        var request = codeBodies.get(0);
        assertThat(request.get("path").asText()).isEqualTo("pages/operations/index?token=" + token);
        assertThat(request.get("width").asInt()).isEqualTo(600);
        assertThat(request.size()).isEqualTo(2);
        codeBody = "{\"errcode\":45029,\"errmsg\":\"private-access-token\"}".getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> client.slotCode(token)).hasMessageContaining("上限").hasMessageNotContaining("private-access-token");
    }

    @Test
    void upstreamErrorsExplainRequiredSetupWithoutLeakingSecretsAndExpiredTokensAreDiscarded() {
        codeBody = "{\"errcode\":40001,\"errmsg\":\"private-app-secret private-access-token\"}".getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> client.webLoginCode("a".repeat(32), "release"))
                .hasMessageNotContaining("private-app-secret").hasMessageNotContaining("private-access-token");
        codeBody = "{\"errcode\":41030}".getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> client.webLoginCode("a".repeat(32), "release")).hasMessageContaining("先发布");
        assertThat(tokenBodies).hasSize(2);
    }

    @Test
    void tokenIpWhitelistErrorsCannotGenerateACode() {
        tokenBody = "{\"errcode\":40164,\"errmsg\":\"private-app-secret\"}";
        assertThatThrownBy(() -> client.webLoginCode("a".repeat(32), "release"))
                .hasMessageContaining("IP 白名单").hasMessageNotContaining("private-app-secret");
        assertThat(codeBodies).isEmpty();
    }
}
