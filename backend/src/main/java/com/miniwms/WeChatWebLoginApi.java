package com.miniwms;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.NotNull;
import java.util.Base64;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy;
import org.springframework.security.web.authentication.session.CompositeSessionAuthenticationStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfAuthenticationStrategy;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth/wechat/web")
class WeChatWebLoginApi {
    record Confirmation(@NotNull @Pattern(regexp="[0-9a-f]{32}") String ticket) {}
    record Start(String image, String verificationCode, long expiresAt) {}
    private static final String OWNER = "wms.wechat.web.owner";
    private static final String TICKET = "wms.wechat.web.ticket";
    private final WeChatWebLogins logins;
    private final WeChatClient client;
    private final SecurityContextRepository contexts;
    private final CompositeSessionAuthenticationStrategy sessions;
    private final String environment;

    WeChatWebLoginApi(WeChatWebLogins logins, WeChatClient client, SecurityContextRepository contexts,
                      CookieCsrfTokenRepository csrf, @Value("${wms.wechat.web-login-env:release}") String environment) {
        this.logins = logins; this.client = client; this.contexts = contexts; this.environment = environment;
        if (!List.of("release", "trial", "develop").contains(environment)) throw new IllegalArgumentException("Invalid WeChat web login environment");
        sessions = new CompositeSessionAuthenticationStrategy(List.of(new ChangeSessionIdAuthenticationStrategy(), new CsrfAuthenticationStrategy(csrf)));
    }

    @PostMapping("/start")
    ResponseEntity<Start> start(HttpServletRequest request) {
        anonymous(request);
        var session = request.getSession(true);
        if (session.getAttribute(OWNER) == null) session.setAttribute(OWNER, logins.nonce());
        var ticket = logins.create(owner(session), WeChatWebLogins.digest(request.getRemoteAddr()));
        var image = client.webLoginCode(ticket.ticket(), environment);
        session.setAttribute(TICKET, ticket.ticket());
        return noCache(new Start("data:" + image.type() + ";base64," + Base64.getEncoder().encodeToString(image.bytes()), ticket.verificationCode(), ticket.expiresAt()));
    }

    @GetMapping("/status")
    ResponseEntity<WeChatWebLogins.Status> status(HttpServletRequest request) {
        var session = browserSession(request);
        return noCache(logins.status((String) session.getAttribute(TICKET), owner(session)));
    }

    @GetMapping("/scan/{ticket}")
    ResponseEntity<WeChatWebLogins.Status> scan(@PathVariable String ticket, @AuthenticationPrincipal Accounts.Principal user) {
        return noCache(logins.scan(ticket, user.id()));
    }

    @PostMapping("/confirm")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    void confirm(@Valid @RequestBody Confirmation form, @AuthenticationPrincipal Accounts.Principal user) { logins.confirm(form.ticket(), user.id()); }

    @PostMapping("/cancel")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    void cancel(@Valid @RequestBody Confirmation form, @AuthenticationPrincipal Accounts.Principal user) { logins.cancel(form.ticket(), user.id()); }

    @PostMapping("/complete")
    ResponseEntity<Accounts.View> complete(HttpServletRequest request, HttpServletResponse response) {
        anonymous(request);
        var session = browserSession(request);
        var user = logins.consume((String) session.getAttribute(TICKET), owner(session));
        session.removeAttribute(TICKET); session.removeAttribute(OWNER);
        var auth = UsernamePasswordAuthenticationToken.authenticated(user, null, user.getAuthorities());
        sessions.onAuthentication(auth, request, response);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(auth);
        SecurityContextHolder.setContext(context);
        contexts.saveContext(context, request, response);
        request.getSession().setAttribute(Security.LOGIN_CHANNEL, Security.WEB);
        return noCache(user.view());
    }

    private static void anonymous(HttpServletRequest request) {
        if (request.getUserPrincipal() != null) throw ApiError.conflict("当前浏览器已登录，请先退出当前账号");
    }
    private static HttpSession browserSession(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null || session.getAttribute(OWNER) == null || session.getAttribute(TICKET) == null)
            throw ApiError.bad("登录码已失效，请重新生成");
        return session;
    }
    private static String owner(HttpSession session) { return WeChatWebLogins.digest((String) session.getAttribute(OWNER)); }
    private static <T> ResponseEntity<T> noCache(T value) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value); }
}
