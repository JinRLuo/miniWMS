package com.miniwms;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class WeChatWebLogins {
    record Ticket(String ticket, String ownerKey, String state, Long userId, String verificationCode, long expiresAt) {}
    record Status(String state, String verificationCode, long expiresAt) {}
    private final WarehouseDb db;
    private final Accounts accounts;
    private final SecureRandom random = new SecureRandom();

    WeChatWebLogins(WarehouseDb db, Accounts accounts) { this.db = db; this.accounts = accounts; }

    static String digest(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    String nonce() { byte[] bytes = new byte[16]; random.nextBytes(bytes); return HexFormat.of().formatHex(bytes); }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Ticket create(String owner, String requester) {
        long now = db.now().getTime();
        db.jdbc.update("DELETE FROM wechat_web_logins WHERE expires_at<?", now - 3600000);
        long ownerCount = db.jdbc.queryForObject("SELECT COUNT(*) FROM wechat_web_logins WHERE owner_key=? AND created_at>?",
                Long.class, owner, now - 60000);
        long requesterCount = db.jdbc.queryForObject("SELECT COUNT(*) FROM wechat_web_logins WHERE requester_key=? AND created_at>?",
                Long.class, requester, now - 60000);
        if (ownerCount >= 5 || requesterCount >= 60)
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "登录码刷新过于频繁，请稍后重试");
        db.jdbc.update("UPDATE wechat_web_logins SET state='CANCELLED' WHERE owner_key=? AND state IN ('WAITING','CONFIRMED')", owner);
        String ticket = nonce();
        String code = String.format(java.util.Locale.ROOT, "%06d", random.nextInt(1000000));
        db.jdbc.update("INSERT INTO wechat_web_logins(ticket,owner_key,requester_key,state,verification_code,created_at,expires_at) VALUES(?,?,?,'WAITING',?,?,?)",
                ticket, owner, requester, code, now, now + 300000);
        return find(ticket, false);
    }

    Status status(String ticket, String owner) {
        var current = owned(ticket, owner, false);
        return new Status(current.expiresAt() <= db.now().getTime() ? "EXPIRED" : current.state(), current.verificationCode(), current.expiresAt());
    }

    Status scan(String ticket, long actor) {
        requireWechat(actor);
        var current = live(ticket, false);
        if (current.state().equals("CONFIRMED") && !Long.valueOf(actor).equals(current.userId()))
            throw ApiError.conflict("此登录码已由其他账号确认，请在网页刷新");
        return new Status(current.state(), current.verificationCode(), current.expiresAt());
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public void confirm(String ticket, long actor) {
        var current = live(ticket, true);
        db.lockActor(actor);
        requireWechat(actor);
        if (current.state().equals("CONFIRMED")) {
            if (Long.valueOf(actor).equals(current.userId())) return;
            throw ApiError.conflict("此登录码已由其他账号确认，请在网页刷新");
        }
        db.jdbc.update("UPDATE wechat_web_logins SET state='CONFIRMED',user_id=? WHERE ticket=?", actor, ticket);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public void cancel(String ticket, long actor) {
        var current = live(ticket, true);
        requireWechat(actor);
        if (current.state().equals("CONFIRMED") && !Long.valueOf(actor).equals(current.userId()))
            throw ApiError.conflict("此登录码已由其他账号确认");
        db.jdbc.update("UPDATE wechat_web_logins SET state='CANCELLED' WHERE ticket=?", ticket);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Accounts.Principal consume(String ticket, String owner) {
        var current = owned(ticket, owner, true);
        if (current.expiresAt() <= db.now().getTime()) throw ApiError.bad("登录码已过期，请在网页刷新");
        if (!current.state().equals("CONFIRMED") || current.userId() == null) throw ApiError.conflict("请先在微信中确认登录，此登录码不可重复使用");
        db.lockActor(current.userId());
        var user = requireWechat(current.userId());
        db.jdbc.update("UPDATE wechat_web_logins SET state='USED' WHERE ticket=?", ticket);
        db.audit(user.id(), "WECHAT_WEB_LOGIN", user.id());
        return user;
    }

    private Accounts.Principal requireWechat(long actor) {
        var user = accounts.find(actor);
        if (!user.wechatBound() || !user.active() || !user.approved())
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "请使用已获授权且启用的微信账号确认登录");
        return user;
    }

    private Ticket owned(String ticket, String owner, boolean lock) {
        var current = find(ticket, lock);
        if (!current.ownerKey().equals(owner)) throw ApiError.missing("此登录码不属于当前浏览器，请重新生成");
        return current;
    }

    private Ticket live(String ticket, boolean lock) {
        var current = find(ticket, lock);
        if (current.expiresAt() <= db.now().getTime()) throw ApiError.bad("登录码已过期，请在网页刷新");
        if (!current.state().equals("WAITING") && !current.state().equals("CONFIRMED"))
            throw ApiError.conflict("此登录码已失效，请在网页刷新");
        return current;
    }

    private Ticket find(String ticket, boolean lock) {
        if (ticket == null || !ticket.matches("[0-9a-f]{32}")) throw ApiError.bad("登录码无效，请重新扫描网页上的小程序码");
        return db.one("SELECT * FROM wechat_web_logins WHERE ticket=?" + (lock ? " FOR UPDATE" : ""), (r, n) ->
                new Ticket(r.getString("ticket"), r.getString("owner_key"), r.getString("state"), r.getObject("user_id", Long.class),
                        r.getString("verification_code"), r.getLong("expires_at")), "登录码不存在或已过期，请在网页刷新", ticket);
    }
}
