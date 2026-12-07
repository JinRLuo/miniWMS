package com.miniwms;

import jakarta.validation.constraints.*;
import java.io.Serializable;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class Warehouses {
    static final long DEMO_ID = 9001;

    enum StorageType { SHELF_LAYER, GRID_RACK, FLOOR_STACK, PALLET }
    enum MeasureType { COUNT, WEIGHT }
    enum DashboardUnit { WEIGHT, COUNT }

    record Warehouse(long id, String name, String type, StorageType defaultStorageType,
                     DashboardUnit dashboardUnit, boolean active) implements Serializable {
        boolean fish() { return "FISH_MAW".equals(type); }
    }

    record Form(@NotBlank @Size(max=100) String name,
                @NotBlank String type,
                @NotNull StorageType defaultStorageType,
                DashboardUnit dashboardUnit,
                Boolean active,
                @Size(max=1000) List<@NotNull @Positive Long> userIds) {
        Form(String name, String type, StorageType defaultStorageType) {
            this(name, type, defaultStorageType, DashboardUnit.WEIGHT, true, null);
        }
        Form(String name, String type, StorageType defaultStorageType, Boolean active, List<Long> userIds) {
            this(name, type, defaultStorageType, DashboardUnit.WEIGHT, active, userIds);
        }
    }

    private static final RowMapper<Warehouse> ROW = (r, n) -> new Warehouse(
            r.getLong("id"), r.getString("name"), r.getString("type"),
            StorageType.valueOf(r.getString("default_storage_type")),
            DashboardUnit.valueOf(r.getString("dashboard_unit")), r.getBoolean("active"));

    private final WarehouseDb db;
    Warehouses(WarehouseDb db) { this.db = db; }

    @Cacheable(cacheNames = "warehouses", key = "'list:v5'")
    public List<Warehouse> list() {
        return db.jdbc.query("SELECT * FROM warehouses WHERE id<>? AND active=TRUE ORDER BY id", ROW, DEMO_ID);
    }

    @Cacheable(cacheNames = "warehouses", key = "'all:v5'")
    public List<Warehouse> listAll() {
        return db.jdbc.query("SELECT * FROM warehouses WHERE id<>? ORDER BY active DESC, id", ROW, DEMO_ID);
    }

    @Cacheable(cacheNames = "warehouses", key = "'v5:' + #id")
    public Warehouse get(long id) {
        return db.one("SELECT * FROM warehouses WHERE id=?", ROW, "仓库不存在", id);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    @CacheEvict(cacheNames = "warehouses", allEntries = true)
    public Warehouse save(Long id, Form form, long actor) {
        db.lockActor(actor);
        String name = form.name().strip();
        if (name.isBlank() || name.length() > 100 || name.codePoints().anyMatch(Character::isISOControl)) {
            throw ApiError.bad("请填写有效的仓库名称，最多 100 个字符");
        }
        String type = form.type().trim().toUpperCase(java.util.Locale.ROOT);
        if (!Set.of("GENERAL", "FISH_MAW").contains(type)) {
            throw ApiError.bad("不支持的仓库业务类型");
        }
        if (form.defaultStorageType() == null) {
            throw ApiError.bad("请选择默认货架类型");
        }
        boolean fish = "FISH_MAW".equals(type);
        DashboardUnit dashboardUnit = fish ? DashboardUnit.WEIGHT
                : form.dashboardUnit() == null ? DashboardUnit.WEIGHT : form.dashboardUnit();
        if (fish && form.dashboardUnit() != null && form.dashboardUnit() != DashboardUnit.WEIGHT) {
            throw ApiError.bad("鱼胶专仓工作台单位固定为重量");
        }
        long warehouseId;
        if (id == null) {
            var existingIds = db.jdbc.query("SELECT id FROM warehouses ORDER BY id FOR UPDATE", (r, n) -> r.getLong(1));
            long nextId = existingIds.stream().filter(w -> w != DEMO_ID).mapToLong(Long::longValue).max().orElse(0L) + 1;
            if (nextId == DEMO_ID) nextId++;
            boolean active = form.active() == null || form.active();
            db.jdbc.update("INSERT INTO warehouses(id,name,type,default_storage_type,dashboard_unit,active) VALUES(?,?,?,?,?,?)",
                    nextId, name, type, form.defaultStorageType().name(), dashboardUnit.name(), active);
            Set<Long> grantees = new LinkedHashSet<>();
            grantees.add(actor);
            if (form.userIds() != null) {
                var validUsers = new LinkedHashSet<>(db.jdbc.query("SELECT id FROM users WHERE deleted=FALSE", (r, n) -> r.getLong(1)));
                for (Long userId : form.userIds()) {
                    if (!validUsers.contains(userId)) throw ApiError.bad("所选员工账号不存在");
                    grantees.add(userId);
                }
            }
            for (long userId : grantees) {
                db.jdbc.update("INSERT INTO user_warehouses(user_id,warehouse_id) VALUES(?,?)", userId, nextId);
            }
            warehouseId = nextId;
            db.audit(actor, "WAREHOUSE_CREATE", warehouseId);
        } else {
            if (id == DEMO_ID) throw ApiError.bad("演示仓库不可修改");
            Warehouse current = db.one("SELECT * FROM warehouses WHERE id=? FOR UPDATE", ROW, "仓库不存在", id);
            if (!current.type().equals(type)) {
                throw ApiError.conflict("已建仓库的业务模板固定，不可更改");
            }
            DashboardUnit nextDashboardUnit = form.dashboardUnit() == null ? current.dashboardUnit() : dashboardUnit;
            if (nextDashboardUnit != current.dashboardUnit()) {
                if (nextDashboardUnit == DashboardUnit.WEIGHT) {
                    Integer missing = db.jdbc.queryForObject("""
                            SELECT COUNT(*) FROM products
                            WHERE warehouse_id=? AND deleted=FALSE AND measure_type='COUNT' AND unit_weight IS NULL
                            """, Integer.class, id);
                    if (missing != null && missing > 0) {
                        throw ApiError.conflict("还有 " + missing + " 种按数量商品未填写单件重量，请先在商品管理中补全后再切换为「重量」汇总");
                    }
                } else {
                    Integer weighted = db.jdbc.queryForObject("""
                            SELECT COUNT(*) FROM products
                            WHERE warehouse_id=? AND deleted=FALSE AND measure_type='WEIGHT'
                            """, Integer.class, id);
                    if (weighted != null && weighted > 0) {
                        throw ApiError.conflict("该仓库存在按重量计量的商品，无法将工作台单位改为「件数」");
                    }
                }
            }
            boolean active = form.active() == null ? current.active() : form.active();
            if (current.active() && !active) {
                Integer stocked = db.jdbc.queryForObject("""
                        SELECT COUNT(*) FROM shelf_slots s
                        JOIN shelves h ON h.id=s.shelf_id
                        JOIN inventory i ON i.slot_id=s.id
                        WHERE h.warehouse_id=? AND (i.quantity<>0 OR COALESCE(i.piece_count,0)<>0)
                        """, Integer.class, id);
                if (stocked != null && stocked > 0) {
                    throw ApiError.conflict("请先清空该仓库的全部库存，再停用归档");
                }
            }
            db.jdbc.update("UPDATE warehouses SET name=?,default_storage_type=?,dashboard_unit=?,active=? WHERE id=?",
                    name, form.defaultStorageType().name(), nextDashboardUnit.name(), active, id);
            warehouseId = id;
            db.audit(actor, "WAREHOUSE_EDIT", warehouseId);
        }
        return db.one("SELECT * FROM warehouses WHERE id=?", ROW, "仓库不存在", warehouseId);
    }

    static long id(Long id) { return id == null ? 1 : id; }
}
