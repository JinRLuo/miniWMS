package com.miniwms;

import java.sql.DriverManager;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class ProductMigrationTest {
    @Test
    void oldProductsBindingsInventoryAndHistorySurviveWithNoInventedPrice() throws Exception {
        String url = "jdbc:h2:mem:product-upgrade-" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        Flyway.configure().dataSource(url, "sa", "").target("10").load().migrate();
        try (var c = DriverManager.getConnection(url, "sa", ""); var s = c.createStatement()) {
            s.execute("INSERT INTO users(id,username,display_name,password_hash,role) VALUES(1,'legacy','旧员工','hash','ADMIN')");
            s.execute("INSERT INTO products(id,sku,name,unit,warehouse_id,variety,head_count) VALUES(1,'OLD','旧鱼胶','斤',2,'白花',33)");
            s.execute("INSERT INTO shelves(id,code,name,layer_count,warehouse_id) VALUES(1,'OLD','旧货架',1,2)");
            s.execute("INSERT INTO shelf_slots(id,shelf_id,code,layer_no,cell_no,product_id,qr_token) VALUES(1,1,'OLD-01-01',1,1,1,'original-token')");
            s.execute("INSERT INTO inventory(slot_id,quantity,piece_count) VALUES(1,3.75,120)");
            s.execute("INSERT INTO stock_requests(id,operator_id,request_id,fingerprint) VALUES(1,1,'old-request','old-fingerprint')");
            s.execute("INSERT INTO stock_movements(request_id,product_id,slot_id,type,quantity,before_qty,after_qty,operator_id,document_no,created_at) VALUES(1,1,1,'IN',3.75,0,3.75,1,'OLD-IN',0)");
        }
        Flyway.configure().dataSource(url, "sa", "").load().migrate();
        try (var c = DriverManager.getConnection(url, "sa", ""); var s = c.createStatement()) {
            try (var r = s.executeQuery("SELECT p.deleted,p.unit_price,p.variety,s.product_id,s.qr_token,i.quantity,i.piece_count FROM products p JOIN shelf_slots s ON s.product_id=p.id JOIN inventory i ON i.slot_id=s.id WHERE s.id=1")) {
                assertThat(r.next()).isTrue(); assertThat(r.getBoolean(1)).isFalse(); assertThat(r.getBigDecimal(2)).isNull();
                assertThat(r.getString(3)).isEqualTo("白花"); assertThat(r.getLong(4)).isEqualTo(1);
                assertThat(r.getString(5)).isEqualTo("original-token"); assertThat(r.getBigDecimal(6)).isEqualByComparingTo("3.75");
                assertThat(r.getInt(7)).isEqualTo(120);
            }
            try (var r = s.executeQuery("SELECT quantity,document_no FROM stock_movements")) {
                assertThat(r.next()).isTrue(); assertThat(r.getBigDecimal(1)).isEqualByComparingTo("3.75");
                assertThat(r.getString(2)).isEqualTo("OLD-IN"); assertThat(r.next()).isFalse();
            }
            assertThatThrownBy(() -> s.execute("UPDATE products SET unit_price=-1 WHERE id=1")).isInstanceOf(java.sql.SQLException.class);
        }
    }
}
