package db.migration;

import java.util.*;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Keep warehouse IDs and inventory intact; multiple warehouses may share a storage model. */
public class V5__restore_snack_warehouse extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws Exception {
        var c = context.getConnection();
        boolean h2 = c.getMetaData().getDatabaseProductName().equals("H2");
        try (var rename = c.prepareStatement("UPDATE warehouses SET name='零食仓库' WHERE id=1 AND type='GENERAL'")) {
            rename.executeUpdate();
        }
        Map<String, Set<String>> keys = new HashMap<>();
        try (var query = c.prepareStatement("""
                SELECT k.CONSTRAINT_NAME,k.COLUMN_NAME FROM INFORMATION_SCHEMA.KEY_COLUMN_USAGE k
                JOIN INFORMATION_SCHEMA.TABLE_CONSTRAINTS t ON t.CONSTRAINT_NAME=k.CONSTRAINT_NAME
                    AND t.CONSTRAINT_SCHEMA=k.CONSTRAINT_SCHEMA AND t.TABLE_NAME=k.TABLE_NAME
                WHERE k.CONSTRAINT_SCHEMA=? AND LOWER(k.TABLE_NAME)='warehouses' AND t.CONSTRAINT_TYPE='UNIQUE'
                """)) {
            query.setString(1, h2 ? c.getSchema() : c.getCatalog());
            try (var rows = query.executeQuery()) {
                while (rows.next()) keys.computeIfAbsent(rows.getString(1), ignored -> new HashSet<>())
                        .add(rows.getString(2).toLowerCase(Locale.ROOT));
            }
        }
        for (var key : keys.entrySet()) {
            if (!key.getValue().equals(Set.of("type"))) continue;
            String quoted = h2 ? "\"" + key.getKey().replace("\"", "\"\"") + "\"" : "`" + key.getKey().replace("`", "``") + "`";
            try (var statement = c.createStatement()) {
                statement.execute("ALTER TABLE warehouses DROP " + (h2 ? "CONSTRAINT " : "INDEX ") + quoted);
            }
        }
    }
}
