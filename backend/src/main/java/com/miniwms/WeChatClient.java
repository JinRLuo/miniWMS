package com.miniwms;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

/** Only a server-verified WeChat identity may reach the account service. */
@Component
class WeChatClient {
    record Identity(String appId, String openId) {}
    record CodeImage(byte[] bytes, String type) {}
    private final String appId;
    private final String secret;
    private final ObjectMapper json;
    private final HttpClient http;
    private final URI origin;
    private String accessToken;
    private Instant tokenExpiresAt = Instant.EPOCH;

    @Autowired
    WeChatClient(@Value("${wms.wechat.app-id:}") String appId,
                 @Value("${wms.wechat.app-secret:}") String secret, ObjectMapper json) {
        this(appId, secret, json, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER).build(), URI.create("https://api.weixin.qq.com"));
    }

    // Test seam; production has no configurable upstream URL.
    WeChatClient(String appId, String secret, ObjectMapper json, HttpClient http, URI origin) {
        this.appId = appId; this.secret = secret; this.json = json; this.http = http; this.origin = origin;
    }

    Identity verify(String loginCode) {
        if (appId.isBlank() || secret.isBlank()) throw unavailable("尚未配置微信登录，请联系管理员");
        var sessionUri = UriComponentsBuilder.fromUri(origin).path("/sns/jscode2session")
                .queryParam("appid", appId).queryParam("secret", secret).queryParam("js_code", loginCode)
                .queryParam("grant_type", "authorization_code").build().encode().toUri();
        var session = exchange(HttpRequest.newBuilder(sessionUri).GET());
        int error = session.path("errcode").asInt();
        if (error == 40029 || error == 40163) throw ApiError.bad("微信登录凭证已失效，请重新登录");
        if (error != 0) throw unavailable("微信登录暂不可用，请联系管理员检查配置或稍后重试");
        String openId = session.path("openid").asText();
        if (!openId.matches("[A-Za-z0-9_-]{1,128}")) throw unavailable("微信身份校验失败，请重新登录");

        return new Identity(appId, openId);
    }

    CodeImage webLoginCode(String ticket, String environment) {
        if (!ticket.matches("[0-9a-f]{32}")) throw ApiError.bad("登录码无效");
        var payload = Map.of("scene", ticket, "page", "pages/web-login/index", "width", 430,
                "check_path", environment.equals("release"), "env_version", environment);
        return requestImage("/wxa/getwxacodeunlimit", payload, "微信登录码", "网页登录确认页");
    }

    String appId() { return appId; }

    CodeImage slotCode(UUID token) {
        var payload = Map.of("path", "pages/operations/index?token=" + token, "width", 600);
        return requestImage("/cgi-bin/wxaapp/createwxaqrcode", payload, "微信方形码", "出入库页");
    }

    private CodeImage requestImage(String path, Map<String, ?> payload, String name, String page) {
        if (appId.isBlank() || secret.isBlank()) throw unavailable("尚未配置微信小程序，请联系管理员");
        var uri = UriComponentsBuilder.fromUri(origin).path(path)
                .queryParam("access_token", accessToken()).build().encode().toUri();
        try {
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(8))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(payload))).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) throw unavailable(name + "暂不可用，请稍后重试");
            byte[] bytes = response.body();
            if (bytes.length > 1024 * 1024) throw unavailable(name + "返回异常，请稍后重试");
            if (bytes.length >= 8 && bytes[0] == (byte) 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G')
                return new CodeImage(bytes, "image/png");
            if (bytes.length >= 3 && bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xd8 && bytes[2] == (byte) 0xff)
                return new CodeImage(bytes, "image/jpeg");
            var error = json.readTree(bytes);
            int code = error == null ? -1 : error.path("errcode").asInt(-1);
            if (code == 40001 || code == 42001) clearAccessToken();
            if (code == 41030) throw unavailable("请先发布包含" + page + "的小程序版本，再生成" + name);
            if (code == 85412) throw unavailable("请先完成小程序主体认证，再生成" + name);
            if (code == 45029) throw unavailable(name + "生成数量已达上限，已保存的码仍可使用");
            throw unavailable(name + "生成失败，请联系管理员检查接口权限及配置");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); throw unavailable("微信服务请求中断，请重试");
        } catch (IOException | IllegalArgumentException e) {
            throw unavailable(name + "暂不可用，请稍后重试");
        }
    }

    private synchronized String accessToken() {
        if (accessToken != null && Instant.now().isBefore(tokenExpiresAt)) return accessToken;
        try {
            var request = HttpRequest.newBuilder(origin.resolve("/cgi-bin/stable_token"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(Map.of(
                            "grant_type", "client_credential", "appid", appId, "secret", secret, "force_refresh", false))));
            var result = exchange(request);
            if (result.path("errcode").asInt() == 40164)
                throw unavailable("请在微信公众平台将服务器出口 IP 加入接口调用 IP 白名单");
            String token = result.path("access_token").asText();
            int expires = result.path("expires_in").asInt();
            if (result.path("errcode").asInt() != 0 || token.isBlank() || token.length() > 2048 || expires <= 60)
                throw unavailable("微信制码服务尚未就绪，请联系管理员检查配置");
            accessToken = token;
            tokenExpiresAt = Instant.now().plusSeconds(Math.min(expires, 7200) - 60);
            return token;
        } catch (IOException e) { throw unavailable("微信制码服务暂不可用，请稍后重试"); }
    }

    private synchronized void clearAccessToken() { accessToken = null; tokenExpiresAt = Instant.EPOCH; }

    private JsonNode exchange(HttpRequest.Builder builder) {
        try {
            var response = http.send(builder.timeout(Duration.ofSeconds(8)).build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) throw unavailable("微信服务暂不可用，请稍后重试");
            var value = json.readTree(response.body());
            if (value == null || !value.isObject()) throw unavailable("微信服务返回格式无效，请稍后重试");
            return value;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable("微信服务请求中断，请重试");
        } catch (IOException | IllegalArgumentException e) {
            // Upstream URLs/errors can contain credentials; never echo or log them.
            throw unavailable("微信服务暂不可用，请稍后重试");
        }
    }

    private static ResponseStatusException unavailable(String message) {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, message);
    }
}
