package com.miniwms;

import java.sql.DriverManager;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class FishPieceMigrationTest {
    @Test
    void slotLifecycleMigrationPreservesAlreadyCountedV8Inventory() throws Exception {
        String url = "jdbc:h2:mem:lifecycle-" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        Flyway.configure().dataSource(url, "sa", "").target("8").load().migrate();
        try (var c = DriverManager.getConnection(url, "sa", ""); var s = c.createStatement()) {
            s.execute("INSERT INTO products(id,sku,name,unit,warehouse_id,variety,head_count) VALUES(1,'FISH','白花33.5头','斤',2,'白花',33.5)");
            s.execute("INSERT INTO shelves(id,code,name,layer_count,warehouse_id) VALUES(1,'FISH','鱼胶',1,2)");
            s.execute("INSERT INTO shelf_slots(id,shelf_id,code,layer_no,cell_no,product_id,qr_token) VALUES(1,1,'FISH-01-01',1,1,1,'same-qr')");
            s.execute("INSERT INTO inventory(slot_id,quantity,piece_count) VALUES(1,5.125,143)");
        }
        Flyway.configure().dataSource(url, "sa", "").load().migrate();
        try (var c = DriverManager.getConnection(url, "sa", ""); var s = c.createStatement();
             var rows = s.executeQuery("SELECT i.quantity,i.piece_count,s.deleted,s.qr_token,p.head_count FROM inventory i JOIN shelf_slots s ON s.id=i.slot_id JOIN products p ON p.id=s.product_id")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getBigDecimal(1)).isEqualByComparingTo("5.125");
            assertThat(rows.getInt(2)).isEqualTo(143);
            assertThat(rows.getBoolean(3)).isFalse();
            assertThat(rows.getString(4)).isEqualTo("same-qr");
            assertThat(rows.getBigDecimal(5)).isEqualByComparingTo("33.5");
        }
    }

    @Test
    void historicalWeightsAndMovementsSurviveAndCountsRemainUnknownUntilAPhysicalCount() throws Exception {
        String url = "jdbc:h2:mem:pieces-" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        Flyway.configure().dataSource(url, "sa", "").target("7").load().migrate();
        try (var c = DriverManager.getConnection(url, "sa", ""); var s = c.createStatement()) {
            s.execute("INSERT INTO users(id,username,display_name,password_hash,role) VALUES(1,'legacy','员工','hash','ADMIN')");
            s.execute("INSERT INTO products(id,sku,name,unit,warehouse_id,variety,head_count) VALUES(1,'FISH','白花33头','斤',2,'白花',33)");
            s.execute("INSERT INTO shelves(id,code,name,layer_count,warehouse_id) VALUES(1,'FISH','鱼胶',1,2)");
            s.execute("INSERT INTO shelf_slots(id,shelf_id,code,layer_no,cell_no,product_id,qr_token) VALUES(1,1,'FISH-01-01',1,1,1,'same-qr'),(2,1,'FISH-01-02',1,2,1,'empty-qr')");
            s.execute("INSERT INTO inventory(slot_id,quantity) VALUES(1,5.125),(2,0)");
            s.execute("INSERT INTO stock_requests(id,operator_id,request_id,fingerprint) VALUES(1,1,'old-request','same-fingerprint')");
            s.execute("INSERT INTO stock_movements(request_id,product_id,slot_id,type,quantity,before_qty,after_qty,operator_id,document_no,created_at) VALUES(1,1,1,'IN',5.125,0,5.125,1,'OLD',0)");
        }
        Flyway.configure().dataSource(url, "sa", "").load().migrate();
        try (var c = DriverManager.getConnection(url, "sa", ""); var s = c.createStatement()) {
            try (var rows = s.executeQuery("SELECT quantity,piece_count FROM inventory WHERE slot_id=1")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getBigDecimal(1)).isEqualByComparingTo("5.125");
                assertThat(rows.getObject(2)).isNull();
            }
            try (var rows = s.executeQuery("SELECT piece_count FROM inventory WHERE slot_id=2")) {
                assertThat(rows.next()).isTrue(); assertThat(rows.getInt(1)).isZero();
            }
            try (var rows = s.executeQuery("SELECT quantity,piece_count,before_pieces,after_pieces FROM stock_movements WHERE document_no='OLD'")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getBigDecimal(1)).isEqualByComparingTo("5.125");
                for (int column = 2; column <= 4; column++) assertThat(rows.getObject(column)).isNull();
            }
            try (var rows = s.executeQuery("SELECT head_count FROM products WHERE id=1")) {
                assertThat(rows.next()).isTrue(); assertThat(rows.getBigDecimal(1)).isEqualByComparingTo("33");
            }
            s.execute("UPDATE products SET head_count=33.125 WHERE id=1");
            try (var rows = s.executeQuery("SELECT head_count FROM products WHERE id=1")) {
                assertThat(rows.next()).isTrue(); assertThat(rows.getBigDecimal(1)).isEqualByComparingTo("33.125");
            }
            try (var rows = s.executeQuery("SELECT qr_token FROM shelf_slots WHERE id=1")) {
                assertThat(rows.next()).isTrue(); assertThat(rows.getString(1)).isEqualTo("same-qr");
            }
        }
    }
}
