package com.miniwms;

import jakarta.validation.constraints.*;
import java.net.URI;
import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class Catalog {
    record Product(long id, String sku, String name, String barcode, String category, String specification,
                   String unit, String imageUrl, BigDecimal warningLevel, boolean active, String note, BigDecimal quantity,
                   long warehouseId, String variety, BigDecimal headCount, boolean specificationLocked, Long pieceCount,
                   BigDecimal unitPrice) {}

    record ProductForm(@NotBlank @Size(max=64) String sku, @NotBlank @Size(max=160) String name,
                       @Size(max=80) String barcode, @Size(max=80) String category,
                       @Size(max=100) String specification, @NotBlank @Size(max=16) String unit,
                       @Size(max=512) String imageUrl, @PositiveOrZero @Digits(integer=10, fraction=3) BigDecimal warningLevel,
                       @NotNull Boolean active, @Size(max=500) String note, @Positive Long warehouseId,
                       @Size(max=100) String variety, @Positive @DecimalMax("100000") @Digits(integer=6, fraction=3) BigDecimal headCount,
                       @PositiveOrZero @Digits(integer=10, fraction=2) BigDecimal unitPrice) {
        ProductForm(String sku, String name, String barcode, String category, String specification, String unit,
                    String imageUrl, BigDecimal warningLevel, Boolean active, String note, Long warehouseId, String variety, BigDecimal headCount) {
            this(sku, name, barcode, category, specification, unit, imageUrl, warningLevel, active, note, warehouseId, variety, headCount, null);
        }
        ProductForm(String sku, String name, String barcode, String category, String specification, String unit,
                    String imageUrl, BigDecimal warningLevel, Boolean active, String note, Long warehouseId, String variety, int headCount) {
            this(sku, name, barcode, category, specification, unit, imageUrl, warningLevel, active, note, warehouseId, variety, BigDecimal.valueOf(headCount));
        }
        ProductForm(String sku, String name, String barcode, String category, String specification, String unit,
                    String imageUrl, Integer warningLevel, Boolean active, String note) {
            this(sku, name, barcode, category, specification, unit, imageUrl,
                    warningLevel == null ? null : BigDecimal.valueOf(warningLevel), active, note, 1L, null, null);
        }
    }

    record Shelf(long id, String code, String name, int layerCount, long warehouseId) {}
    record ShelfForm(@NotBlank @Pattern(regexp="[A-Za-z0-9]{1,32}") String code,
                     @NotBlank @Size(max=100) String name, @NotNull @Min(1) @Max(100) Integer layerCount,
                     @Positive Long warehouseId, @Size(max=100) List<@NotNull @Min(0) @Max(100) Integer> cellCounts) {
        ShelfForm(String code, String name, Integer layerCount) { this(code, name, layerCount, 1L, null); }
    }
    record SlotForm(@Positive Long productId, @NotNull Boolean active) {}

    private static final String PRODUCT_VIEW = """
        SELECT p.*, COALESCE(t.quantity, 0) AS total,
               CASE WHEN p.head_count IS NULL OR t.unknown_counts>0 THEN NULL ELSE COALESCE(t.piece_count,0) END AS total_pieces,
               EXISTS(SELECT 1 FROM stock_movements m WHERE m.product_id=p.id) AS specification_locked FROM products p
        LEFT JOIN (SELECT s.product_id, SUM(i.quantity) AS quantity, SUM(i.piece_count) AS piece_count,
                          SUM(CASE WHEN i.piece_count IS NULL THEN 1 ELSE 0 END) AS unknown_counts FROM shelf_slots s
                   JOIN inventory i ON s.id=i.slot_id GROUP BY s.product_id) t ON t.product_id=p.id
        """;
    private static final RowMapper<Product> PRODUCT = (r, n) -> new Product(
            r.getLong("id"), r.getString("sku"), r.getString("name"), r.getString("barcode"),
            r.getString("category"), r.getString("specification"), r.getString("unit"), r.getString("image_url"),
            r.getBigDecimal("warning_level"), r.getBoolean("active"), r.getString("note"), r.getBigDecimal("total"),
            r.getLong("warehouse_id"), r.getString("variety"), decimal(r.getBigDecimal("head_count")), r.getBoolean("specification_locked"), r.getObject("total_pieces", Long.class), r.getBigDecimal("unit_price"));
    private static final RowMapper<Shelf> SHELF = (r, n) -> new Shelf(r.getLong("id"), r.getString("code"),
            r.getString("name"), r.getInt("layer_count"), r.getLong("warehouse_id"));

    private final WarehouseDb db;
    private final Warehouses warehouses;

    Catalog(WarehouseDb db, Warehouses warehouses) {
        this.db = db;
        this.warehouses = warehouses;
    }

    List<Product> products() {
        return products(1);
    }

    List<Product> products(long warehouseId) {
        warehouses.get(warehouseId);
        return db.jdbc.query(PRODUCT_VIEW + " WHERE p.warehouse_id=? AND p.deleted=FALSE ORDER BY p.sku", PRODUCT, warehouseId);
    }

    List<Shelf> shelves() {
        return shelves(1);
    }

    List<Shelf> shelves(long warehouseId) {
        warehouses.get(warehouseId);
        return db.jdbc.query("SELECT * FROM shelves WHERE warehouse_id=? ORDER BY code", SHELF, warehouseId);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Product saveProduct(Long id, ProductForm form, long actor) {
        db.lockActor(actor);
        long warehouseId = Warehouses.id(form.warehouseId());
        db.requireWarehouseAccess(actor, warehouseId);
        boolean fish = warehouses.get(warehouseId).fish();
        if (form.unitPrice() != null && (form.unitPrice().signum() < 0 || form.unitPrice().stripTrailingZeros().scale() > 2
                || form.unitPrice().compareTo(new BigDecimal("9999999999.99")) > 0))
            throw ApiError.bad("单价须为非负金额，最多支持两位小数且不超过9999999999.99元/斤（500g）");
        if (!fish && form.unitPrice() != null) throw ApiError.bad("仅鱼胶规格支持按斤设置单价");
        String variety = fish ? optional(form.variety()) : null;
        BigDecimal heads = fish ? decimal(form.headCount()) : null;
        if (heads != null) validateHeads(heads);
        if (fish && (variety == null || heads == null || heads.signum() <= 0)) throw ApiError.bad("鱼胶需要填写品种和头数");
        String unit = fish ? "斤" : form.unit().trim();
        if (!fish && form.warningLevel() != null && form.warningLevel().stripTrailingZeros().scale() > 0)
            throw ApiError.bad("货架仓库的预警值必须为整数");
        String image = optional(form.imageUrl());
        if (image != null) validateImage(image);
        String sku = form.sku().trim().toUpperCase(Locale.ROOT);
        if (sku.length() > 64) throw ApiError.bad("SKU 编号不能超过 64 个字符");
        Object[] fields = {sku, fish ? variety + " · " + heads + "头" : form.name().trim(), optional(form.barcode()),
                optional(form.category()), fish ? heads + "头" : optional(form.specification()), unit, image,
                form.warningLevel(), form.active(), optional(form.note()), warehouseId, variety, heads, form.unitPrice()};
        long productId;
        if (id == null) {
            productId = db.insert("""
                INSERT INTO products(sku,name,barcode,category,specification,unit,image_url,warning_level,active,note,warehouse_id,variety,head_count,unit_price)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, fields);
        } else {
            db.lockProduct(id);
            Product current = db.one(PRODUCT_VIEW + " WHERE p.id=?", PRODUCT, "商品不存在", id);
            if (current.warehouseId() != warehouseId) throw ApiError.conflict("商品不属于当前仓库");
            boolean coreChanged = !current.unit().equals(unit);
            if (coreChanged && current.specificationLocked())
                throw ApiError.conflict("已有库存流水的计量单位固定，品种和头数可直接修改");
            Object[] values = java.util.Arrays.copyOf(fields, fields.length + 1);
            values[fields.length] = id;
            db.jdbc.update("""
                UPDATE products SET sku=?,name=?,barcode=?,category=?,specification=?,unit=?,image_url=?,
                       warning_level=?,active=?,note=?,warehouse_id=?,variety=?,head_count=?,unit_price=? WHERE id=?
                """, values);
            productId = id;
        }
        db.audit(actor, id == null ? "PRODUCT_CREATE" : "PRODUCT_EDIT", productId);
        return db.one(PRODUCT_VIEW + " WHERE p.id=?", PRODUCT, "商品不存在", productId);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public void deleteProduct(long id, long actor, long warehouseId) {
        db.lockActor(actor);
        db.requireWarehouseAccess(actor, warehouseId);
        // Binding and stock changes also lock the product, so they cannot race this check.
        boolean deleted = db.one("SELECT deleted FROM products WHERE id=? FOR UPDATE", (r,n) -> r.getBoolean(1), "商品不存在", id);
        var current = db.one(PRODUCT_VIEW + " WHERE p.id=?", PRODUCT, "商品不存在", id);
        if (current.warehouseId() != warehouseId) throw ApiError.conflict("商品不属于当前仓库");
        if (deleted) return;
        if (db.jdbc.queryForObject("""
                SELECT COUNT(*) FROM shelf_slots s JOIN inventory i ON i.slot_id=s.id
                WHERE s.product_id=? AND (i.quantity<>0 OR COALESCE(i.piece_count,0)<>0)
                """, Integer.class, id) > 0) throw ApiError.conflict("请先清空商品的全部库存，再解绑货架后删除");
        if (db.jdbc.queryForObject("SELECT COUNT(*) FROM shelf_slots WHERE product_id=?", Integer.class, id) > 0)
            throw ApiError.conflict("商品仍绑定货架，请先解绑全部货架后删除");
        db.jdbc.update("UPDATE products SET deleted=TRUE,active=FALSE WHERE id=?", id);
        db.audit(actor, "PRODUCT_DELETE", id);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Shelf saveShelf(Long id, ShelfForm form, long actor) {
        db.lockActor(actor);
        String code = form.code().toUpperCase(Locale.ROOT);
        String name = form.name().trim();
        int layers = form.layerCount();
        long warehouseId = Warehouses.id(form.warehouseId());
        db.requireWarehouseAccess(actor, warehouseId);
        boolean fish = warehouses.get(warehouseId).fish();
        List<Integer> cells = form.cellCounts();
        if (fish && (cells == null || cells.size() != layers)) throw ApiError.bad("请设置每一层的格子数量");
        long shelfId;
        if (id == null) {
            shelfId = db.insert("INSERT INTO shelves(code,name,layer_count,warehouse_id) VALUES(?,?,?,?)", code, name, layers, warehouseId);
        } else {
            Shelf current = db.one("SELECT * FROM shelves WHERE id=? FOR UPDATE", SHELF, "货架不存在", id);
            if (current.warehouseId() != warehouseId) throw ApiError.conflict("货架不属于当前仓库");
            if (!current.code().equals(code)) throw ApiError.conflict("已建货架的编号固定");
            var locations = db.jdbc.queryForList("SELECT id FROM shelf_slots WHERE shelf_id=? AND deleted=FALSE ORDER BY id", Long.class, id);
            for (long slot : locations) db.lockSlot(slot);
            if (layers < current.layerCount()) {
                if (!fish) throw ApiError.conflict("可停用不再使用的库位");
                var removed = db.jdbc.queryForList("SELECT id FROM shelf_slots WHERE shelf_id=? AND layer_no>? AND deleted=FALSE ORDER BY id", Long.class, id, layers);
                for (long slot : removed) removeEmptySlot(slot, actor);
            }
            db.jdbc.update("UPDATE shelves SET name=?,layer_count=? WHERE id=?", name, layers, id);
            shelfId = id;
        }
        for (int layer = 1; layer <= layers; layer++) {
            int desired = fish ? cells.get(layer - 1) : 1;
            var existing = db.jdbc.queryForList("SELECT id FROM shelf_slots WHERE shelf_id=? AND layer_no=? AND deleted=FALSE ORDER BY id", Long.class, shelfId, layer);
            // Lock in stable order before deciding which empty cells may be removed.
            for (long slot : existing) db.lockSlot(slot);
            int excess = existing.size() - desired;
            if (excess > 0) {
                var empty = existing.stream().map(db::slot).filter(this::emptySlot)
                        .sorted(java.util.Comparator.comparingInt(WarehouseDb.Slot::cellNo).reversed()).toList();
                if (empty.size() < excess) throw ApiError.conflict("减少格子前请先解绑商品，只能删除未绑定且无库存的空格");
                for (int i = 0; i < excess; i++) removeEmptySlot(empty.get(i).id(), actor);
            }
            int maximumCell = db.jdbc.queryForObject("SELECT COALESCE(MAX(cell_no),0) FROM shelf_slots WHERE shelf_id=? AND layer_no=?", Integer.class, shelfId, layer);
            for (int added = existing.size(); added < desired; added++) {
                int cell = ++maximumCell;
                String slotCode = fish ? code + "-" + String.format(Locale.ROOT, "%02d-%02d", layer, cell) : code + "-" + layer;
                long slot = db.insert("INSERT INTO shelf_slots(shelf_id,code,layer_no,cell_no,qr_token) VALUES(?,?,?,?,?)",
                        shelfId, slotCode, layer, cell, UUID.randomUUID().toString());
                db.jdbc.update("INSERT INTO inventory(slot_id, quantity) VALUES(?,0)", slot);
            }
        }
        db.audit(actor, id == null ? "SHELF_CREATE" : "SHELF_EDIT", shelfId);
        return new Shelf(shelfId, code, name, layers, warehouseId);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public WarehouseDb.Slot saveSlot(long id, SlotForm form, long actor) {
        return saveSlot(id, form, actor, 1);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public WarehouseDb.Slot saveSlot(long id, SlotForm form, long actor, long warehouseId) {
        db.lockActor(actor);
        db.requireWarehouseAccess(actor, warehouseId);
        db.lockSlot(id);
        var current = db.slot(id);
        db.requireWarehouse(current, warehouseId);
        boolean bindingChanged = !java.util.Objects.equals(current.productId(), form.productId());
        if (warehouses.get(warehouseId).fish()) {
            if (!form.active()) throw ApiError.bad("鱼胶格子无需停用，请使用解绑商品或删除空格");
            if (bindingChanged && current.productId() != null)
                throw ApiError.conflict("请先解绑商品，剩余库存将自动全部出库，再绑定新规格");
        }
        if ((current.quantity().signum() > 0 || (current.pieceCount() != null && current.pieceCount() > 0)) && (bindingChanged || !form.active())) {
            throw ApiError.conflict("请先清空该库位的库存，再换绑或停用");
        }
        if (bindingChanged && form.productId() != null && !db.lockProduct(form.productId())) {
            throw ApiError.conflict("停用商品不能绑定");
        }
        if (form.productId() != null) {
            Long productWarehouse = db.jdbc.queryForObject("SELECT warehouse_id FROM products WHERE id=?", Long.class, form.productId());
            if (productWarehouse != warehouseId) throw ApiError.conflict("只能绑定当前仓库的商品");
        }
        db.jdbc.update("UPDATE shelf_slots SET product_id=?, active=? WHERE id=?", form.productId(), form.active(), id);
        db.audit(actor, "SLOT_EDIT", id);
        return db.slot(id);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public void deleteSlot(long id, long actor, long warehouseId) {
        db.lockActor(actor);
        db.requireWarehouseAccess(actor, warehouseId);
        var slot = db.historicalSlot(id);
        db.requireWarehouse(slot, warehouseId);
        if (!warehouses.get(warehouseId).fish()) throw ApiError.bad("仅鱼胶空格支持删除");
        // Share the shelf lock with resizing, so additions/deletions have a consistent cell count.
        db.one("SELECT id FROM shelves WHERE id=? FOR UPDATE", (r,n) -> r.getLong(1), "货架不存在", slot.shelfId());
        if (Boolean.TRUE.equals(db.jdbc.queryForObject("SELECT deleted FROM shelf_slots WHERE id=?", Boolean.class, id))) return;
        removeEmptySlot(id, actor);
    }

    private boolean emptySlot(WarehouseDb.Slot slot) {
        return slot.productId() == null && slot.quantity().signum() == 0
                && db.jdbc.queryForObject("SELECT COALESCE(piece_count,0) FROM inventory WHERE slot_id=?", Integer.class, slot.id()) == 0;
    }

    private void removeEmptySlot(long id, long actor) {
        db.lockSlot(id);
        var slot = db.slot(id);
        if (!emptySlot(slot)) throw ApiError.conflict("只能删除未绑定且无库存的空格，请先解绑商品");
        db.jdbc.update("UPDATE shelf_slots SET deleted=TRUE,active=FALSE WHERE id=?", id);
        db.audit(actor, "SLOT_DELETE", id);
    }

    static BigDecimal decimal(BigDecimal value) {
        if (value == null) return null;
        BigDecimal normalized = value.stripTrailingZeros();
        return normalized.scale() < 0 ? normalized.setScale(0) : normalized;
    }

    static void validateHeads(BigDecimal value) {
        if (value.signum() <= 0 || value.compareTo(new BigDecimal("100000")) > 0 || value.stripTrailingZeros().scale() > 3)
            throw ApiError.bad("头数须大于0且不超过100000，最多支持三位小数");
    }

    static String optional(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private void validateImage(String value) {
        try {
            URI uri = URI.create(value);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException ex) {
            throw ApiError.bad("商品图片需要有效的 HTTPS 地址");
        }
    }
}
