package com.miniwms;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.UUID;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
class BrandingApi {
    record Branding(String name, String logoUrl) {}
    record Update(String name, byte[] logoPng, boolean removeLogo) {}

    private final WarehouseDb db;
    private final Accounts accounts;

    BrandingApi(WarehouseDb db, Accounts accounts) {
        this.db = db;
        this.accounts = accounts;
    }

    @GetMapping("/branding")
    Branding get() {
        return db.one("SELECT name, logo_version FROM app_branding WHERE id=1", (row, n) -> {
            String version = row.getString("logo_version");
            return new Branding(row.getString("name"), version == null ? null : "/api/branding/logo.png?v=" + version);
        }, "软件设置不存在");
    }

    @GetMapping("/branding/logo.png")
    ResponseEntity<byte[]> logo(@RequestParam("v") String version) {
        byte[] png = db.one("SELECT logo_png FROM app_branding WHERE id=1 AND logo_version=?",
                (row, n) -> row.getBytes(1), "Logo 不存在", version);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG)
                .cacheControl(CacheControl.maxAge(Duration.ofDays(1))).body(png);
    }

    @PutMapping("/admin/branding")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Branding save(@AuthenticationPrincipal Accounts.Principal user, @RequestBody Update update) {
        String name = update.name() == null ? "" : update.name().strip();
        if (name.isBlank() || name.length() > 32 || name.codePoints().anyMatch(Character::isISOControl))
            throw ApiError.bad("请填写有效的软件名称，最多 32 个字符");
        if (update.removeLogo() && update.logoPng() != null) throw ApiError.bad("不能同时上传和移除 Logo");
        byte[] png = update.logoPng() == null ? null : validateLogo(update.logoPng());
        db.lockActor(user.id());
        if (accounts.find(user.id()).role() != Accounts.Role.ADMIN) throw ApiError.conflict("账号权限已变更");
        if (png != null || update.removeLogo()) {
            db.jdbc.update("UPDATE app_branding SET name=?, logo_version=?, logo_png=? WHERE id=1",
                    name, png == null ? null : UUID.randomUUID().toString(), png);
        } else {
            db.jdbc.update("UPDATE app_branding SET name=? WHERE id=1", name);
        }
        db.audit(user.id(), "BRANDING_EDIT", 1);
        return get();
    }

    // The browser scales uploads first. Bound the decoded image and publish only re-encoded pixels.
    private static byte[] validateLogo(byte[] bytes) {
        if (bytes.length > 384 * 1024) throw ApiError.bad("Logo 图片过大");
        var reader = ImageIO.getImageReadersByFormatName("png").next();
        var png = new ByteArrayOutputStream();
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes));
             var output = new MemoryCacheImageOutputStream(png)) {
            reader.setInput(input, true, true);
            if (reader.getWidth(0) > 256 || reader.getHeight(0) > 256)
                throw ApiError.bad("Logo 尺寸不能超过 256 × 256 像素");
            ImageIO.write(reader.read(0), "png", output);
        } catch (IOException | IllegalArgumentException e) {
            throw ApiError.bad("Logo 图片无效，请重新选择");
        } finally {
            reader.dispose();
        }
        return png.toByteArray();
    }
}
