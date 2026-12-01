package db.migration;

import java.sql.Connection;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Keep locations referenced by history while removing them from the live warehouse. */
public class V9__fish_slot_lifecycle extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws Exception {
        var c = context.getConnection();
        addColumn(c, "shelf_slots", "deleted", "BOOLEAN NOT NULL DEFAULT FALSE");
        addColumn(c, "stock_requests", "result_document_no", "VARCHAR(80)");
    }

    private static void addColumn(Connection c, String table, String column, String definition) throws Exception {
        boolean h2 = c.getMetaData().getDatabaseProductName().equals("H2");
        try (var existing = c.getMetaData().getColumns(c.getCatalog(), h2 ? c.getSchema() : null, table, column)) {
            if (existing.next()) return;
        }
        try (var statement = c.createStatement()) {
            statement.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
        }
    }
}
