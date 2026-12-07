package com.miniwms;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.*;

@Service
class StockWorkspace {
    record ProductChoice(long id, String sku, String name, boolean active, String variety, BigDecimal headCount,
                         boolean deleted, Warehouses.MeasureType measureType, String unit) {}
    record SlotChoice(long id, String code, boolean active) {}
    record OperatorChoice(long id, String displayName, boolean active, boolean deleted) {}
    record Context(List<WarehouseDb.Slot> locations, List<ProductChoice> historyProducts,
                   List<SlotChoice> historySlots, List<OperatorChoice> historyOperators, String zone, LocalDate today) {}
    private final WarehouseDb db;
    private final Warehouses warehouses;
    private final ZoneId zone;

    StockWorkspace(WarehouseDb db, Warehouses warehouses, @Value("${wms.zone}") String zone) {
        this.db = db; this.warehouses = warehouses; this.zone = ZoneId.of(zone);
    }

    Context get(long warehouseId, Accounts.Principal actor) {
        warehouses.get(warehouseId);
        var locations = db.slots(warehouseId).stream().filter(slot -> slot.active() && slot.productId() != null).toList();
        boolean ownOnly = actor.role() != Accounts.Role.ADMIN;
        String scope = ownOnly ? " AND m.operator_id=?" : "";
        Object[] args = ownOnly ? new Object[]{warehouseId, actor.id()} : new Object[]{warehouseId};
        var products = db.jdbc.query("""
                SELECT DISTINCT p.id,p.sku,p.name,p.active,p.variety,p.head_count,p.deleted,p.measure_type,p.unit
                FROM stock_movements m JOIN products p ON p.id=m.product_id
                WHERE p.warehouse_id=?
                """ + scope + " ORDER BY p.sku", (r, n) -> new ProductChoice(
                r.getLong("id"), r.getString("sku"), r.getString("name"), r.getBoolean("active"),
                r.getString("variety"), Catalog.decimal(r.getBigDecimal("head_count")), r.getBoolean("deleted"),
                Warehouses.MeasureType.valueOf(r.getString("measure_type")), r.getString("unit")), args);
        var slots = db.jdbc.query("""
                SELECT DISTINCT s.id,s.code,s.active FROM stock_movements m
                JOIN shelf_slots s ON s.id=m.slot_id JOIN shelves h ON h.id=s.shelf_id
                WHERE h.warehouse_id=?
                """ + scope + " ORDER BY s.code", (r, n) -> new SlotChoice(r.getLong("id"), r.getString("code"), r.getBoolean("active")), args);
        var operators = db.jdbc.query("""
                SELECT DISTINCT u.id,u.display_name,u.active,u.deleted FROM stock_movements m
                JOIN products p ON p.id=m.product_id JOIN users u ON u.id=m.operator_id
                WHERE p.warehouse_id=?
                """ + scope + " ORDER BY u.display_name,u.id", (r, n) ->
                new OperatorChoice(r.getLong("id"), r.getString("display_name"), r.getBoolean("active"), r.getBoolean("deleted")), args);
        return new Context(locations, products, slots, operators, zone.getId(), LocalDate.now(zone));
    }
}

@RestController
@RequestMapping("/api/stock/context")
class StockWorkspaceApi {
    private final StockWorkspace workspace;
    StockWorkspaceApi(StockWorkspace workspace) { this.workspace = workspace; }
    @GetMapping
    StockWorkspace.Context get(@RequestParam(defaultValue="1") long warehouseId,
                               @AuthenticationPrincipal Accounts.Principal actor) {
        return workspace.get(warehouseId, actor);
    }
}
