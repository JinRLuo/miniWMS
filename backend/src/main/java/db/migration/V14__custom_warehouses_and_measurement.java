package db.migration;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Decouple warehouse configuration (default storage type, unified dashboard unit),
 * shelf storage types, and product measurement modes (including per-unit weight conversion).
 * Also scope SKU, shelf code, and slot code uniqueness to each warehouse/shelf, and convert
 * legacy disabled empty slots into soft-deleted slots to unify the slot lifecycle.
 */
public class V14__custom_warehouses_and_measurement extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        boolean h2 = c.getMetaData().getDatabaseProductName().equals("H2");

        addColumn(c, h2, "warehouses", "default_storage_type", "VARCHAR(16) NOT NULL DEFAULT 'SHELF_LAYER'");
        addColumn(c, h2, "warehouses", "dashboard_unit", "VARCHAR(16) NOT NULL DEFAULT 'WEIGHT'");
        addColumn(c, h2, "warehouses", "active", "BOOLEAN NOT NULL DEFAULT TRUE");
        execute(c, "UPDATE warehouses SET default_storage_type='GRID_RACK', dashboard_unit='WEIGHT' WHERE type='FISH_MAW'");
        execute(c, "UPDATE warehouses SET dashboard_unit='COUNT' WHERE type<>'FISH_MAW'");
        execute(c, "UPDATE warehouses SET default_storage_type='SHELF_LAYER' WHERE type<>'FISH_MAW' AND default_storage_type NOT IN ('SHELF_LAYER','GRID_RACK','FLOOR_STACK','PALLET')");
        addConstraint(c, h2, "warehouses", "warehouse_storage_type_check",
                "CHECK (default_storage_type IN ('SHELF_LAYER','GRID_RACK','FLOOR_STACK','PALLET'))");
        addConstraint(c, h2, "warehouses", "warehouse_dashboard_unit_check",
                "CHECK (dashboard_unit IN ('WEIGHT','COUNT'))");
        addConstraint(c, h2, "warehouses", "warehouse_type_check",
                "CHECK (type IN ('GENERAL','FISH_MAW'))");

        addColumn(c, h2, "shelves", "storage_type", "VARCHAR(16) NOT NULL DEFAULT 'SHELF_LAYER'");
        execute(c, """
            UPDATE shelves SET storage_type=(
                SELECT w.default_storage_type FROM warehouses w WHERE w.id=shelves.warehouse_id
            ) WHERE storage_type='SHELF_LAYER'
            """);
        addConstraint(c, h2, "shelves", "shelf_storage_type_check",
                "CHECK (storage_type IN ('SHELF_LAYER','GRID_RACK','FLOOR_STACK','PALLET'))");

        addColumn(c, h2, "products", "measure_type", "VARCHAR(16) NOT NULL DEFAULT 'COUNT'");
        addColumn(c, h2, "products", "unit_weight", "DECIMAL(18,3)");
        execute(c, """
            UPDATE products SET measure_type='WEIGHT', unit_weight=1
            WHERE head_count IS NOT NULL OR warehouse_id IN (SELECT id FROM warehouses WHERE type='FISH_MAW')
            """);
        addConstraint(c, h2, "products", "product_measure_type_check",
                "CHECK (measure_type IN ('COUNT','WEIGHT'))");
        addConstraint(c, h2, "products", "product_unit_weight_positive",
                "CHECK (unit_weight IS NULL OR unit_weight > 0)");

        // Replace global unique keys on products.sku, shelves.code, and shelf_slots.code
        // with warehouse/shelf-scoped keys so custom warehouses can reuse codes independently.
        addConstraint(c, h2, "products", "product_warehouse_sku_unique", "UNIQUE (warehouse_id, sku)");
        dropUniqueKeys(c, h2, "products", Set.of("sku"));

        addConstraint(c, h2, "shelves", "shelf_warehouse_code_unique", "UNIQUE (warehouse_id, code)");
        dropUniqueKeys(c, h2, "shelves", Set.of("code"));

        addConstraint(c, h2, "shelf_slots", "slot_shelf_code_unique", "UNIQUE (shelf_id, code)");
        dropUniqueKeys(c, h2, "shelf_slots", Set.of("code"));

        // Convert legacy disabled empty slots into soft-deleted slots to unify the slot lifecycle.
        execute(c, """
            UPDATE shelf_slots SET deleted=TRUE
            WHERE active=FALSE AND deleted=FALSE AND product_id IS NULL
              AND id IN (SELECT slot_id FROM inventory WHERE quantity=0 AND COALESCE(piece_count,0)=0)
            """);
    }

    private static String schema(Connection c, boolean h2) throws SQLException {
        return h2 ? c.getSchema() : null;
    }

    private static void execute(Connection c, String sql) throws SQLException {
        try (var statement = c.createStatement()) { statement.execute(sql); }
    }

    private static void addColumn(Connection c, boolean h2, String table, String column, String definition) throws SQLException {
        try (var existing = c.getMetaData().getColumns(c.getCatalog(), schema(c, h2), table, column)) {
            if (existing.next()) return;
        }
        execute(c, "ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
    }

    private static void addConstraint(Connection c, boolean h2, String table, String name, String definition) throws SQLException {
        try (var query = c.prepareStatement("""
                SELECT 1 FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS
                WHERE CONSTRAINT_SCHEMA=? AND LOWER(TABLE_NAME)=? AND LOWER(CONSTRAINT_NAME)=?
                """)) {
            query.setString(1, h2 ? c.getSchema() : c.getCatalog());
            query.setString(2, table);
            query.setString(3, name);
            try (var existing = query.executeQuery()) { if (existing.next()) return; }
        }
        execute(c, "ALTER TABLE " + table + " ADD CONSTRAINT " + name + " " + definition);
    }

    private static void dropUniqueKeys(Connection c, boolean h2, String table, Set<String> targetColumns) throws SQLException {
        Map<String, Set<String>> keys = uniqueKeys(c, h2, table);
        for (var key : keys.entrySet()) {
            if (!key.getValue().equals(targetColumns)) continue;
            String quoted = h2
                    ? "\"" + key.getKey().replace("\"", "\"\"") + "\""
                    : "`" + key.getKey().replace("`", "``") + "`";
            execute(c, "ALTER TABLE " + table + " DROP " + (h2 ? "CONSTRAINT " : "INDEX ") + quoted);
        }
    }

    private static Map<String, Set<String>> uniqueKeys(Connection c, boolean h2, String table) throws SQLException {
        Map<String, Set<String>> keys = new HashMap<>();
        if (h2) {
            try (var query = c.prepareStatement("""
                    SELECT k.CONSTRAINT_NAME, k.COLUMN_NAME FROM INFORMATION_SCHEMA.KEY_COLUMN_USAGE k
                    JOIN INFORMATION_SCHEMA.TABLE_CONSTRAINTS t ON t.CONSTRAINT_NAME=k.CONSTRAINT_NAME
                        AND t.CONSTRAINT_SCHEMA=k.CONSTRAINT_SCHEMA AND t.TABLE_NAME=k.TABLE_NAME
                    WHERE k.CONSTRAINT_SCHEMA=? AND LOWER(k.TABLE_NAME)=? AND t.CONSTRAINT_TYPE='UNIQUE'
                    """)) {
                query.setString(1, c.getSchema());
                query.setString(2, table);
                try (var rows = query.executeQuery()) {
                    while (rows.next()) keys.computeIfAbsent(rows.getString(1), ignored -> new HashSet<>())
                            .add(rows.getString(2).toLowerCase(Locale.ROOT));
                }
            }
        } else {
            try (var rows = c.getMetaData().getIndexInfo(c.getCatalog(), null, table, true, false)) {
                while (rows.next()) {
                    String indexName = rows.getString("INDEX_NAME");
                    String columnName = rows.getString("COLUMN_NAME");
                    if (indexName != null && !"PRIMARY".equalsIgnoreCase(indexName) && columnName != null) {
                        keys.computeIfAbsent(indexName, ignored -> new HashSet<>())
                                .add(columnName.toLowerCase(Locale.ROOT));
                    }
                }
            }
        }
        return keys;
    }
}
