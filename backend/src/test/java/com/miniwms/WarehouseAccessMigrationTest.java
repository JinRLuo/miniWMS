package com.miniwms;

import java.sql.DriverManager;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class WarehouseAccessMigrationTest {
    @Test
    void onlyPreviouslyApprovedAccountsKeepTheirExistingWarehouseScope() throws Exception {
        String url = "jdbc:h2:mem:warehouse-grants-" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        Flyway.configure().dataSource(url, "sa", "").target("9").load().migrate();
        try (var c = DriverManager.getConnection(url, "sa", ""); var s = c.createStatement()) {
            s.execute("INSERT INTO users(id,username,display_name,password_hash,role,approved) VALUES(1,'approved','旧员工','hash','OPERATOR',TRUE),(2,'pending','待授权','hash','OPERATOR',FALSE)");
        }
        Flyway.configure().dataSource(url, "sa", "").load().migrate();
        try (var c = DriverManager.getConnection(url, "sa", ""); var s = c.createStatement()) {
            s.execute("INSERT INTO users(id,username,display_name,password_hash,role,approved) VALUES(3,'new','新员工','hash','OPERATOR',TRUE)");
            try (var r = s.executeQuery("SELECT user_id,warehouse_id FROM user_warehouses ORDER BY user_id,warehouse_id")) {
                assertThat(r.next()).isTrue(); assertThat(r.getLong(1)).isEqualTo(1); assertThat(r.getLong(2)).isEqualTo(1);
                assertThat(r.next()).isTrue(); assertThat(r.getLong(1)).isEqualTo(1); assertThat(r.getLong(2)).isEqualTo(2);
                assertThat(r.next()).isFalse();
            }
        }
    }
}
