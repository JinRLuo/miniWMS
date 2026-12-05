package com.miniwms;

import jakarta.validation.constraints.*;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class Accounts {
    enum Role { ADMIN, OPERATOR }
    record View(long id, String username, String displayName, Role role, boolean active,
                boolean approved, String phone, boolean wechatBound, boolean employeeNameSet, List<Long> warehouseIds) {}
    record Profile(@NotBlank @Size(max=100) String displayName) {}
    record Form(@NotBlank @Pattern(regexp="[A-Za-z0-9._-]{2,64}") String username,
                @NotBlank @Size(max=100) String displayName, @NotNull Role role, @NotNull Boolean active,
                @Size(min=12, max=72) String password, Boolean approved,
                @Size(max=1000) List<@NotNull @Positive Long> warehouseIds) {
        Form(String username, String displayName, Role role, Boolean active, String password) {
            this(username, displayName, role, active, password, null, null);
        }
        Form(String username, String displayName, Role role, Boolean active, String password, Boolean approved) {
            this(username, displayName, role, active, password, approved, null);
        }
    }
    record Principal(long id, String username, String displayName, String passwordHash, Role role, boolean active,
                     boolean approved, String phone, boolean wechatBound, boolean employeeNameSet, List<Long> warehouseIds)
            implements UserDetails {
        @Override public String getUsername() { return username; }
        @Override public String getPassword() { return passwordHash; }
        @Override public boolean isEnabled() { return active; }
        @Override public List<? extends GrantedAuthority> getAuthorities() {
            return List.of(new SimpleGrantedAuthority("ROLE_" + (approved ? role : "PENDING")));
        }

        View view() { return new View(id, username, displayName, role, active, approved, phone, wechatBound, employeeNameSet, warehouseIds); }
    }

    private static final String USERS_WITH_GRANTS = """
            SELECT u.*, uw.warehouse_id
            FROM users u LEFT JOIN user_warehouses uw ON uw.user_id=u.id
            """;

    private final WarehouseDb db;
    private final PasswordEncoder encoder;

    Accounts(WarehouseDb db, PasswordEncoder encoder) {
        this.db = db;
        this.encoder = encoder;
    }

    Principal findByUsername(String username) {
        return users("WHERE u.username=?", normalize(username)).stream()
                .findFirst().orElseThrow(() -> new UsernameNotFoundException("账号不存在"));
    }

    Principal find(long id) {
        return users("WHERE u.id=?", id).stream()
                .findFirst().orElseThrow(() -> ApiError.missing("账号不存在"));
    }

    List<View> list() {
        return users("WHERE u.deleted=FALSE").stream().map(Principal::view).toList();
    }

    private List<Principal> users(String where, Object... args) {
        return db.jdbc.query(USERS_WITH_GRANTS + where + " ORDER BY u.id, uw.warehouse_id", Accounts::readUsers, args);
    }

    private static List<Principal> readUsers(ResultSet rows) throws SQLException {
        List<Principal> users = new ArrayList<>();
        Principal current = null;
        while (rows.next()) {
            long id = rows.getLong("id");
            if (current == null || current.id() != id) {
                current = new Principal(id, rows.getString("username"), rows.getString("display_name"),
                        rows.getString("password_hash"), Role.valueOf(rows.getString("role")), rows.getBoolean("active"),
                        rows.getBoolean("approved"), rows.getString("phone"), "WECHAT".equals(rows.getString("login_provider")),
                        rows.getBoolean("employee_name_set"), new ArrayList<>());
                users.add(current);
            }
            Long warehouseId = rows.getObject("warehouse_id", Long.class);
            if (warehouseId != null) current.warehouseIds().add(warehouseId);
        }
        return users;
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public View saveProfile(long userId, Profile form) {
        db.one("SELECT id FROM users WHERE id=? FOR UPDATE", (r, n) -> r.getLong(1), "账号不存在", userId);
        var current = find(userId);
        if (!current.active() || !current.wechatBound()) throw ApiError.conflict("请重新使用微信登录");
        String name = form.displayName().strip();
        if (name.isBlank() || name.length() > 100 || name.codePoints().anyMatch(Character::isISOControl))
            throw ApiError.bad("请填写有效的员工姓名，最多 100 个字符");
        db.jdbc.update("UPDATE users SET display_name=?,employee_name_set=TRUE WHERE id=?", name, userId);
        db.audit(userId, current.employeeNameSet() ? "PROFILE_EDIT" : "PROFILE_SETUP", userId);
        return find(userId).view();
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public View save(Long id, Form form, long actor) {
        String username = normalize(form.username());
        String password = form.password() == null ? null : hash(form.password());
        long userId;
        if (id == null) {
            db.lockActor(actor);
            if (password == null) throw ApiError.bad("请设置初始密码");
            if (find(actor).role() != Role.ADMIN) throw ApiError.conflict("账号权限已变更");
            userId = db.insert("INSERT INTO users(username, display_name, password_hash, role, active, approved) VALUES(?,?,?,?,?,?)",
                    username, form.displayName().trim(), password, form.role().name(), form.active(), form.approved() == null || form.approved());
        } else {
            lockForManagement(actor, id);
            var current = find(id);
            if (id == actor && (!form.active() || Boolean.FALSE.equals(form.approved()) || form.role() != Role.ADMIN)) {
                throw ApiError.conflict("当前管理员账号必须保持启用及管理员权限");
            }
            if (current.wechatBound() && password != null) throw ApiError.bad("微信账号不支持设置或重置仓库密码");
            db.jdbc.update("UPDATE users SET username=?,display_name=?,password_hash=?,role=?,active=?,approved=? WHERE id=?",
                    username, form.displayName().trim(), password == null ? current.passwordHash() : password,
                    form.role().name(), form.active(), form.approved() == null ? current.approved() : form.approved(), id);
            userId = id;
        }
        if (form.warehouseIds() != null) {
            var requested = form.warehouseIds().stream().distinct().sorted().toList();
            var available = db.jdbc.query("SELECT id FROM warehouses WHERE id<>?", (r, n) -> r.getLong(1), Warehouses.DEMO_ID);
            if (!available.containsAll(requested)) throw ApiError.bad("所选仓库不存在，请刷新后重新选择");
            db.jdbc.update("DELETE FROM user_warehouses WHERE user_id=?", userId);
            for (long warehouseId : requested)
                db.jdbc.update("INSERT INTO user_warehouses(user_id,warehouse_id) VALUES(?,?)", userId, warehouseId);
        }
        db.audit(actor, id == null ? "USER_CREATE" : "USER_EDIT", userId);
        return find(userId).view();
    }

    private void lockForManagement(long actor, long target) {
        for (long id : java.util.stream.LongStream.of(actor, target).distinct().sorted().toArray()) {
            db.one("SELECT id FROM users WHERE id=? AND deleted=FALSE FOR UPDATE",
                    (r, n) -> r.getLong(1), "账号不存在或已删除", id);
        }
        var administrator = find(actor);
        if (!administrator.active() || !administrator.approved() || administrator.role() != Role.ADMIN)
            throw ApiError.conflict("账号权限已变更");
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public void delete(long id, long actor) {
        lockForManagement(actor, id);
        if (id == actor) throw ApiError.conflict("无法删除当前登录的管理员账号");
        db.jdbc.update("UPDATE users SET deleted=TRUE,active=FALSE,approved=FALSE WHERE id=?", id);
        db.jdbc.update("DELETE FROM user_warehouses WHERE user_id=?", id);
        db.audit(actor, "USER_DELETE", id);
    }

    long initialize(String password) {
        return db.jdbc.query("SELECT id FROM users WHERE role='ADMIN' AND active=TRUE AND approved=TRUE ORDER BY id", (r, n) -> r.getLong(1))
                .stream().findFirst().orElseGet(() -> {
                    if (password.isBlank()) throw new IllegalStateException("首次启动请设置 WMS_ADMIN_PASSWORD");
                    long id = db.insert(
                            "INSERT INTO users(username,display_name,password_hash,role) VALUES('admin',?,?,'ADMIN')",
                            "仓库管理员", hash(password));
                    db.jdbc.update("INSERT INTO user_warehouses(user_id,warehouse_id) SELECT ?,id FROM warehouses WHERE id<>?",
                            id, Warehouses.DEMO_ID);
                    return id;
                });
    }

    private String hash(String password) {
        int bytes = password.getBytes(StandardCharsets.UTF_8).length;
        if (password.length() < 12 || bytes > 72) throw ApiError.bad("密码至少 12 个字符，最多 72 字节");
        return encoder.encode(password);
    }

    private String normalize(String username) {
        return username.trim().toLowerCase(Locale.ROOT);
    }
}
