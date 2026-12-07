package com.miniwms;

import jakarta.validation.constraints.*;
import java.nio.charset.StandardCharsets;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class Stock {
    enum Type { IN, OUT, TRANSFER_OUT, TRANSFER_IN }

    record Adjust(@NotNull UUID requestId, @NotNull @Positive Long slotId, @NotNull @Positive Long productId,
                  @NotNull @Positive @Digits(integer=10, fraction=3) BigDecimal quantity, @Size(max=80) String documentNo,
                  @Size(max=500) String note,
                  @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) @Positive Integer pieceCount) {
        Adjust(UUID requestId, Long slotId, Long productId, int quantity, String documentNo, String note) {
            this(requestId, slotId, productId, BigDecimal.valueOf(quantity), documentNo, note, null);
        }
        Adjust(UUID requestId, Long slotId, Long productId, BigDecimal quantity, String documentNo, String note) {
            this(requestId, slotId, productId, quantity, documentNo, note, null);
        }
        Adjust(UUID requestId, Long slotId, Long productId, int quantity, String documentNo, String note, Integer pieceCount) {
            this(requestId, slotId, productId, BigDecimal.valueOf(quantity), documentNo, note, pieceCount);
        }
        public Adjust { if (quantity != null) quantity = quantity.stripTrailingZeros(); }
    }

    record Transfer(@NotNull UUID requestId, @NotNull @Positive Long sourceSlotId,
                    @NotNull @Positive Long targetSlotId, @NotNull @Positive Long productId,
                    @NotNull @Positive @Digits(integer=10, fraction=3) BigDecimal quantity, @Size(max=500) String note,
                    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) @Positive Integer pieceCount) {
        Transfer(UUID requestId, Long sourceSlotId, Long targetSlotId, Long productId, int quantity, String note) {
            this(requestId, sourceSlotId, targetSlotId, productId, BigDecimal.valueOf(quantity), note, null);
        }
        Transfer(UUID requestId, Long sourceSlotId, Long targetSlotId, Long productId, BigDecimal quantity, String note) {
            this(requestId, sourceSlotId, targetSlotId, productId, quantity, note, null);
        }
        public Transfer { if (quantity != null) quantity = quantity.stripTrailingZeros(); }
    }

    record CountForm(@NotNull @Positive Long productId, @NotNull @PositiveOrZero Integer pieceCount,
                     @NotNull @PositiveOrZero @Digits(integer=10, fraction=3) BigDecimal expectedQuantity,
                     @PositiveOrZero Integer expectedPieceCount, @NotBlank @Size(max=500) String note) {}
    record Unbind(@NotNull UUID requestId, @NotNull @Positive Long productId,
                  @NotNull @PositiveOrZero @Digits(integer=10, fraction=3) BigDecimal expectedQuantity,
                  @PositiveOrZero Integer expectedPieceCount, @Positive Integer pieceCount, @Size(max=450) String note) {
        public Unbind { if (expectedQuantity != null) expectedQuantity = expectedQuantity.stripTrailingZeros(); }
    }
    record Change(long slotId, Type type, BigDecimal beforeQty, BigDecimal afterQty, Integer beforePieces, Integer afterPieces) {}
    record Result(String documentNo, List<Change> changes) {}
    private record Request(long id, String fingerprint) {}

    private static final RowMapper<Change> CHANGE = (r, n) -> new Change(
            r.getLong("slot_id"), Type.valueOf(r.getString("type")), r.getBigDecimal("before_qty"), r.getBigDecimal("after_qty"),
            r.getObject("before_pieces", Integer.class), r.getObject("after_pieces", Integer.class));

    private final WarehouseDb db;
    private final com.fasterxml.jackson.databind.ObjectMapper json;

    Stock(WarehouseDb db, com.fasterxml.jackson.databind.ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Result adjust(long actor, Type type, Adjust form) { return adjust(actor, type, form, 1); }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Result adjust(long actor, Type type, Adjust form, long warehouseId) {
        if (type != Type.IN && type != Type.OUT) throw ApiError.bad("出入库类型无效");
        var request = begin(actor, form.requestId(), fingerprint(type, form));
        db.requireWarehouseAccess(actor, warehouseId);
        Result previous = previous(request.id());
        if (previous != null) {
            db.requireWarehouse(db.historicalSlot(form.slotId()), warehouseId);
            return previous;
        }

        db.lockSlot(form.slotId());
        var slot = db.slot(form.slotId());
        db.requireWarehouse(slot, warehouseId);
        checkSource(slot, form.productId());
        validateQuantity(form.quantity(), slot);
        validatePieces(form.pieceCount(), slot);
        boolean productActive = db.lockProduct(form.productId());
        if (type == Type.IN && !productActive) throw ApiError.conflict("商品已停用，无法入库");
        BigDecimal after = type == Type.IN ? add(slot.quantity(), form.quantity()) : deduct(slot.quantity(), form.quantity());
        String documentNo = Catalog.optional(form.documentNo());
        if (documentNo == null) documentNo = type + "-" + UUID.randomUUID();
        Integer afterPieces = !slot.tracksPieces() ? null : changePieces(slot.pieceCount(), form.pieceCount(), type == Type.IN);
        validateBalance(after, afterPieces);
        var change = new Change(slot.id(), type, slot.quantity(), after, slot.pieceCount(), afterPieces);
        write(request.id(), null, form.productId(), actor, documentNo, form.note(), change, db.now().getTime());
        return new Result(documentNo, List.of(change));
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Result transfer(long actor, Transfer form) { return transfer(actor, form, 1); }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Result transfer(long actor, Transfer form, long warehouseId) {
        var request = begin(actor, form.requestId(), fingerprint("TRANSFER", form));
        db.requireWarehouseAccess(actor, warehouseId);
        Result previous = previous(request.id());
        if (previous != null) {
            db.requireWarehouse(db.historicalSlot(form.sourceSlotId()), warehouseId);
            db.requireWarehouse(db.historicalSlot(form.targetSlotId()), warehouseId);
            return previous;
        }
        if (form.sourceSlotId().equals(form.targetSlotId())) throw ApiError.bad("请选择不同的来源和目标库位");

        db.lockSlot(Math.min(form.sourceSlotId(), form.targetSlotId()));
        db.lockSlot(Math.max(form.sourceSlotId(), form.targetSlotId()));
        var source = db.slot(form.sourceSlotId());
        var target = db.slot(form.targetSlotId());
        db.requireWarehouse(source, warehouseId);
        db.requireWarehouse(target, warehouseId);
        checkSource(source, form.productId());
        validateQuantity(form.quantity(), source);
        validatePieces(form.pieceCount(), source);
        if (!target.active()) throw ApiError.conflict("目标库位已停用");
        if (target.productId() != null && !target.productId().equals(form.productId())) {
            throw ApiError.conflict("目标库位已绑定其他商品");
        }
        boolean productActive = db.lockProduct(form.productId());
        if (!productActive && target.productId() == null) throw ApiError.conflict("停用商品不能绑定到空库位");

        BigDecimal sourceAfter = deduct(source.quantity(), form.quantity());
        BigDecimal targetAfter = add(target.quantity(), form.quantity());
        Integer sourcePieces = !source.tracksPieces() ? null : changePieces(source.pieceCount(), form.pieceCount(), false);
        Integer targetBeforePieces = !source.tracksPieces() ? null : target.productId() == null ? Integer.valueOf(0) : target.pieceCount();
        if (source.tracksPieces() && targetBeforePieces == null) throw ApiError.conflict("目标格子个数待盘点，请先由管理员盘点实际个数");
        Integer targetPieces = !source.tracksPieces() ? null : changePieces(targetBeforePieces, form.pieceCount(), true);
        validateBalance(sourceAfter, sourcePieces);
        validateBalance(targetAfter, targetPieces);
        if (target.productId() == null) {
            db.jdbc.update("UPDATE shelf_slots SET product_id=? WHERE id=?", form.productId(), target.id());
        }
        var now = db.now().getTime();
        String documentNo = "MV-" + UUID.randomUUID();
        long transferId = db.insert("""
            INSERT INTO stock_transfers(request_id,transfer_no,product_id,source_slot_id,target_slot_id,quantity,
                                        operator_id,created_at,piece_count)
            VALUES(?,?,?,?,?,?,?,?,?)
            """, request.id(), documentNo, form.productId(), source.id(), target.id(), form.quantity(), actor, now, form.pieceCount());
        var out = new Change(source.id(), Type.TRANSFER_OUT, source.quantity(), sourceAfter, source.pieceCount(), sourcePieces);
        var in = new Change(target.id(), Type.TRANSFER_IN, target.quantity(), targetAfter, targetBeforePieces, targetPieces);
        write(request.id(), transferId, form.productId(), actor, documentNo, form.note(), out, now);
        write(request.id(), transferId, form.productId(), actor, documentNo, form.note(), in, now);
        return new Result(documentNo, List.of(out, in));
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public WarehouseDb.Slot count(long actor, long slotId, CountForm form, long warehouseId) {
        db.lockActor(actor);
        db.requireWarehouseAccess(actor, warehouseId);
        db.lockSlot(slotId);
        var slot = db.slot(slotId);
        db.requireWarehouse(slot, warehouseId);
        if (!slot.tracksPieces() || slot.productId() == null) throw ApiError.bad("仅支持盘点已绑定鱼胶的格子");
        if (!Objects.equals(slot.productId(), form.productId()) || slot.quantity().compareTo(form.expectedQuantity()) != 0
                || !Objects.equals(slot.pieceCount(), form.expectedPieceCount()))
            throw ApiError.conflict("库存已变化，请刷新后重新盘点");
        if (form.pieceCount() == null || form.pieceCount() < 0 || Catalog.optional(form.note()) == null)
            throw ApiError.bad("请填写实际个数和盘点说明");
        validateBalance(slot.quantity(), form.pieceCount());
        db.jdbc.update("UPDATE inventory SET piece_count=?,updated_at=CURRENT_TIMESTAMP(6) WHERE slot_id=?", form.pieceCount(), slotId);
        db.jdbc.update("""
            INSERT INTO inventory_counts(slot_id,product_id,operator_id,quantity,before_pieces,after_pieces,note,created_at)
            VALUES(?,?,?,?,?,?,?,?)
            """, slotId, slot.productId(), actor, slot.quantity(), slot.pieceCount(), form.pieceCount(), form.note().trim(), db.now().getTime());
        db.audit(actor, "INVENTORY_COUNT", slotId);
        return db.slot(slotId);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Result unbind(long actor, long slotId, Unbind form, long warehouseId) {
        var request = begin(actor, form.requestId(), fingerprint("UNBIND:" + slotId, form));
        db.requireWarehouseAccess(actor, warehouseId);
        var previous = previous(request.id());
        if (previous != null) {
            db.requireWarehouse(db.historicalSlot(slotId), warehouseId);
            return previous;
        }
        db.lockSlot(slotId);
        var slot = db.slot(slotId);
        db.requireWarehouse(slot, warehouseId);
        if (slot.productId() == null) throw ApiError.bad("仅支持解绑已绑定商品的库位");
        if (!Objects.equals(slot.productId(), form.productId()) || slot.quantity().compareTo(form.expectedQuantity()) != 0
                || (slot.tracksPieces() && !Objects.equals(slot.pieceCount(), form.expectedPieceCount())))
            throw ApiError.conflict("库位商品或库存已变化，请刷新后重新确认解绑");
        db.lockProduct(slot.productId());
        if (slot.tracksPieces()) {
            if (slot.pieceCount() == null) {
                if (slot.quantity().signum() > 0 && (form.pieceCount() == null || form.pieceCount() <= 0))
                    throw ApiError.bad("个数待盘点，请填写格子中实际剩余个数后解绑");
                slot = count(actor, slotId, new CountForm(slot.productId(), slot.quantity().signum() == 0 ? 0 : form.pieceCount(),
                        slot.quantity(), null, "解绑前清点实际个数"), warehouseId);
            } else if (form.pieceCount() != null && !form.pieceCount().equals(slot.pieceCount())) {
                throw ApiError.conflict("实际个数与库存不一致，请先盘点后再解绑");
            }
            validateBalance(slot.quantity(), slot.pieceCount());
        } else if (form.pieceCount() != null) {
            throw ApiError.bad("当前商品无需填写个数");
        }
        String documentNo = (slot.quantity().signum() > 0 ? "OUT-" : "UNBIND-") + UUID.randomUUID();
        List<Change> changes = List.of();
        if (slot.quantity().signum() > 0) {
            Integer beforePieces = slot.tracksPieces() ? slot.pieceCount() : null;
            Integer afterPieces = slot.tracksPieces() ? Integer.valueOf(0) : null;
            var change = new Change(slotId, Type.OUT, slot.quantity(), slot.quantity().subtract(slot.quantity()), beforePieces, afterPieces);
            String note = Catalog.optional(form.note());
            write(request.id(), null, slot.productId(), actor, documentNo,
                    "解绑商品，剩余库存全部出库" + (note == null ? "" : "；" + note), change, db.now().getTime());
            changes = List.of(change);
        }
        db.jdbc.update("UPDATE shelf_slots SET product_id=NULL,active=TRUE WHERE id=?", slotId);
        db.jdbc.update("UPDATE stock_requests SET result_document_no=? WHERE id=?", documentNo, request.id());
        db.audit(actor, "SLOT_UNBIND", slotId);
        return new Result(documentNo, changes);
    }

    private void validatePieces(Integer pieces, WarehouseDb.Slot slot) {
        if (!slot.tracksPieces()) {
            if (pieces != null) throw ApiError.bad("当前商品无需填写个数");
            return;
        }
        if (pieces == null || pieces <= 0) throw ApiError.bad("鱼胶出入库须同时填写重量和个数，个数须为正整数");
        if (slot.pieceCount() == null) throw ApiError.conflict("当前格子个数待盘点，请先由管理员盘点实际个数");
    }

    private Integer changePieces(int before, int pieces, boolean inbound) {
        long after = (long) before + (inbound ? (long) pieces : -(long) pieces);
        if (after < 0) throw ApiError.conflict("个数库存不足，当前可用个数为 " + before);
        if (after > Integer.MAX_VALUE) throw ApiError.conflict("超出该格子的个数库存上限");
        return (int) after;
    }

    private void validateBalance(BigDecimal quantity, Integer pieces) {
        if (pieces != null && (quantity.signum() == 0) != (pieces == 0))
            throw ApiError.bad("重量和个数须同时清零或同时有结余，请核对实际库存和操作数量");
    }

    private Request begin(long actor, UUID requestId, String fingerprint) {
        db.lockActor(actor);
        var existing = db.jdbc.query("SELECT id,fingerprint FROM stock_requests WHERE operator_id=? AND request_id=?",
                (r, n) -> new Request(r.getLong(1), r.getString(2)), actor, requestId.toString());
        if (!existing.isEmpty()) {
            Request original = existing.get(0);
            if (!original.fingerprint().equals(fingerprint)) throw ApiError.conflict("请求编号已用于其他库存操作");
            return original;
        }
        long id = db.insert("INSERT INTO stock_requests(operator_id,request_id,fingerprint) VALUES(?,?,?)",
                actor, requestId.toString(), fingerprint);
        return new Request(id, fingerprint);
    }

    private Result previous(long request) {
        var rows = db.jdbc.query("SELECT * FROM stock_movements WHERE request_id=? ORDER BY id", (r, n) ->
                new Result(r.getString("document_no"), List.of(CHANGE.mapRow(r, n))), request);
        if (rows.isEmpty()) {
            String documentNo = db.jdbc.queryForObject("SELECT result_document_no FROM stock_requests WHERE id=?", String.class, request);
            return documentNo == null ? null : new Result(documentNo, List.of());
        }
        return new Result(rows.get(0).documentNo(), rows.stream().flatMap(row -> row.changes().stream()).toList());
    }

    private void write(long request, Long transfer, long product, long actor, String documentNo,
                       String note, Change change, long at) {
        db.jdbc.update("UPDATE inventory SET quantity=?,piece_count=COALESCE(?,piece_count),updated_at=CURRENT_TIMESTAMP(6) WHERE slot_id=?",
                change.afterQty(), change.afterPieces(), change.slotId());
        db.jdbc.update("""
            INSERT INTO stock_movements(request_id,transfer_id,product_id,slot_id,type,quantity,before_qty,after_qty,
                                        operator_id,document_no,note,created_at,piece_count,before_pieces,after_pieces)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            """, request, transfer, product, change.slotId(), change.type().name(),
                change.afterQty().subtract(change.beforeQty()).abs(), change.beforeQty(), change.afterQty(),
                actor, documentNo, Catalog.optional(note), at,
                change.afterPieces() == null ? null : Math.abs(change.afterPieces() - change.beforePieces()), change.beforePieces(), change.afterPieces());
    }

    private void checkSource(WarehouseDb.Slot slot, long expectedProduct) {
        if (!slot.active()) throw ApiError.conflict("库位已停用");
        if (slot.productId() == null) throw ApiError.conflict("库位尚未绑定商品");
        if (!Objects.equals(slot.productId(), expectedProduct)) throw ApiError.conflict("库位商品已变更，请重新确认");
    }

    private void validateQuantity(BigDecimal quantity, WarehouseDb.Slot slot) {
        if (quantity == null || quantity.signum() <= 0 || quantity.stripTrailingZeros().scale() > 3)
            throw ApiError.bad("数量必须大于零，最多支持三位小数");
        if (!slot.isWeight() && quantity.stripTrailingZeros().scale() > 0)
            throw ApiError.bad("按数量管理的操作数量必须为整数");
    }

    private BigDecimal deduct(BigDecimal before, BigDecimal quantity) {
        if (quantity.compareTo(before) > 0) throw ApiError.conflict("库存不足，当前可用库存为 " + before.stripTrailingZeros().toPlainString());
        return before.subtract(quantity);
    }

    private BigDecimal add(BigDecimal before, BigDecimal quantity) {
        BigDecimal after = before.add(quantity);
        if (after.compareTo(BigDecimal.valueOf(Integer.MAX_VALUE)) > 0) throw ApiError.conflict("超出该库位的库存数量上限");
        return after;
    }

    private String fingerprint(Object type, Record form) {
        try {
            byte[] payload = (type + "\n" + json.writer().with(com.fasterxml.jackson.core.JsonGenerator.Feature.WRITE_BIGDECIMAL_AS_PLAIN).writeValueAsString(form))
                    .getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
        } catch (NoSuchAlgorithmException | com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
