package com.miniwms;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

@Service
class WeChatSlotCodes {
    private final WarehouseDb db;
    private final WeChatClient client;
    private final QrCodes qrCodes;
    private final ConcurrentHashMap<Long, byte[]> generating = new ConcurrentHashMap<>();

    WeChatSlotCodes(WarehouseDb db, WeChatClient client, QrCodes qrCodes) {
        this.db = db;
        this.client = client;
        this.qrCodes = qrCodes;
    }

    private byte[] appId() { return client.appId().getBytes(StandardCharsets.UTF_8); }

    byte[] image(long slotId) {
        // Coalesce concurrent previews without holding an inventory lock or a JDBC connection during HTTP.
        byte[] image = generating.computeIfAbsent(slotId, this::loadOrCreate);
        generating.remove(slotId, image);
        return image;
    }

    private byte[] stored(long slotId) {
        return db.jdbc.query("SELECT png FROM wechat_slot_codes WHERE slot_id=? AND app_id=?",
                (rs, row) -> rs.getBytes(1), slotId, appId()).stream().findFirst().orElse(null);
    }

    private byte[] loadOrCreate(long slotId) {
        byte[] saved = stored(slotId);
        if (saved != null) return saved;
        var label = qrCodes.wechatLabel(client.slotCode(db.slotToken(slotId)).bytes());
        try {
            db.jdbc.update("INSERT INTO wechat_slot_codes(slot_id, app_id, code_url, png) VALUES (?,?,?,?)",
                    slotId, appId(), label.link().getBytes(StandardCharsets.UTF_8), label.png());
            return label.png();
        } catch (DuplicateKeyException race) {
            // Another application instance may already have saved a code for this slot.
            byte[] winner = stored(slotId);
            if (winner != null) return winner;
            throw ApiError.conflict("微信返回的二维码已绑定其他库位，请联系管理员");
        }
    }

    WarehouseDb.Slot resolve(String code) {
        if (!QrCodes.isWechatLink(code)) throw ApiError.bad("微信库位二维码格式无效");
        long id = db.one("SELECT slot_id FROM wechat_slot_codes WHERE app_id=? AND code_url=?",
                (rs, row) -> rs.getLong(1), "未找到对应的微信库位二维码", appId(), code.getBytes(StandardCharsets.UTF_8));
        return db.slot(id);
    }
}
