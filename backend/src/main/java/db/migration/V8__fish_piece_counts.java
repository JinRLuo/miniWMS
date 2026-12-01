package db.migration;

import java.sql.Connection;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Historical counts are unknown: never derive physical stock from weight or specification. */
public class V8__fish_piece_counts extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws Exception {
        var c = context.getConnection();
        execute(c, "ALTER TABLE products MODIFY COLUMN head_count DECIMAL(9,3)");
        addColumn(c, "inventory", "piece_count", "INT DEFAULT 0 CHECK (piece_count >= 0)");
        // Safe to repeat after MySQL DDL interruption; the app cannot run before migration succeeds.
        execute(c, """
            UPDATE inventory SET piece_count=NULL WHERE quantity>0 AND slot_id IN (
                SELECT s.id FROM shelf_slots s JOIN products p ON p.id=s.product_id WHERE p.head_count IS NOT NULL)
            """);
        addColumn(c, "stock_movements", "piece_count", "INT CHECK (piece_count > 0)");
        addColumn(c, "stock_movements", "before_pieces", "INT CHECK (before_pieces >= 0)");
        addColumn(c, "stock_movements", "after_pieces", "INT CHECK (after_pieces >= 0)");
        addColumn(c, "stock_transfers", "piece_count", "INT CHECK (piece_count > 0)");
        execute(c, """
            CREATE TABLE IF NOT EXISTS inventory_counts (
                id BIGINT AUTO_INCREMENT PRIMARY KEY,
                slot_id BIGINT NOT NULL,
                product_id BIGINT NOT NULL,
                operator_id BIGINT NOT NULL,
                quantity DECIMAL(18,3) NOT NULL,
                before_pieces INT,
                after_pieces INT NOT NULL CHECK (after_pieces >= 0),
                note VARCHAR(500) NOT NULL,
                created_at BIGINT NOT NULL,
                FOREIGN KEY (slot_id) REFERENCES shelf_slots(id),
                FOREIGN KEY (product_id) REFERENCES products(id),
                FOREIGN KEY (operator_id) REFERENCES users(id)
            )
            """);
    }

    private static void addColumn(Connection c, String table, String column, String definition) throws Exception {
        boolean h2 = c.getMetaData().getDatabaseProductName().equals("H2");
        try (var existing = c.getMetaData().getColumns(c.getCatalog(), h2 ? c.getSchema() : null, table, column)) {
            if (existing.next()) return;
        }
        execute(c, "ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
    }

    private static void execute(Connection c, String sql) throws Exception {
        try (var statement = c.createStatement()) { statement.execute(sql); }
    }
}
