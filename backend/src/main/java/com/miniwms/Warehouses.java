package com.miniwms;

import java.util.List;
import java.io.Serializable;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

@Service
class Warehouses {
    static final long DEMO_ID = 9001;

    record Warehouse(long id, String name, String type) implements Serializable {
        boolean fish() { return type.equals("FISH_MAW"); }
    }
    private final WarehouseDb db;
    Warehouses(WarehouseDb db) { this.db = db; }
    @Cacheable(cacheNames = "warehouses", key = "'list:v3'")
    public List<Warehouse> list() {
        return db.jdbc.query("SELECT * FROM warehouses WHERE id<>? ORDER BY id", (r, n) ->
                new Warehouse(r.getLong("id"), r.getString("name"), r.getString("type")), DEMO_ID);
    }
    @Cacheable(cacheNames = "warehouses", key = "'v2:' + #id")
    public Warehouse get(long id) {
        return db.one("SELECT * FROM warehouses WHERE id=?", (r, n) ->
                new Warehouse(r.getLong("id"), r.getString("name"), r.getString("type")), "仓库不存在", id);
    }
    static long id(Long id) { return id == null ? 1 : id; }
}
