package com.miniwms;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.sql.DriverManager;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:custom-warehouse-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
        "wms.admin-password=test-admin-password",
        "wms.public-url=https://warehouse.example"
})
@AutoConfigureMockMvc
class CustomWarehouseTest {
    @Autowired Warehouses warehouses;
    @Autowired Catalog catalog;
    @Autowired Stock stock;
    @Autowired Reports reports;
    @Autowired Accounts accounts;
    @Autowired UserPreferences preferences;
    @Autowired WarehouseDb db;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @Test
    void adminCanCreateEditArchiveDryGoodsWarehouseWithMixedStorageAndMixedMeasurement() throws Exception {
        long admin = admin();
        var session = session("admin");
        var operator = accounts.save(null, new Accounts.Form("dry-op-" + UUID.randomUUID(), "干货员工",
                Accounts.Role.OPERATOR, true, "test-password", true, List.of(1L)), admin);

        // Operator cannot create warehouses
        mvc.perform(post("/api/admin/warehouses").session(session(operator.username())).with(csrf())
                .contentType(APPLICATION_JSON).content(json.writeValueAsBytes(
                        new Warehouses.Form("干货仓库", "GENERAL", Warehouses.StorageType.FLOOR_STACK, true, null))))
                .andExpect(status().isForbidden());

        // Admin creates "干货仓库" with default FLOOR_STACK and default dashboardUnit=WEIGHT, granting operator
        var createdBytes = mvc.perform(post("/api/admin/warehouses").session(session).with(csrf())
                .contentType(APPLICATION_JSON).content(json.writeValueAsBytes(
                        new Warehouses.Form("干货仓库", "GENERAL", Warehouses.StorageType.FLOOR_STACK, true, List.of(operator.id())))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("干货仓库"))
                .andExpect(jsonPath("$.type").value("GENERAL"))
                .andExpect(jsonPath("$.defaultStorageType").value("FLOOR_STACK"))
                .andExpect(jsonPath("$.dashboardUnit").value("WEIGHT"))
                .andExpect(jsonPath("$.active").value(true))
                .andReturn().getResponse().getContentAsByteArray();
        long dryId = json.readTree(createdBytes).get("id").asLong();
        assertThat(dryId).isGreaterThan(2).isNotEqualTo(Warehouses.DEMO_ID);

        // Creator and granted operator both see the new warehouse immediately
        mvc.perform(get("/api/warehouses").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + dryId + ")].name").value(org.hamcrest.Matchers.contains("干货仓库")));
        mvc.perform(get("/api/warehouses").session(session(operator.username())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + dryId + ")].name").value(org.hamcrest.Matchers.contains("干货仓库")));

        // Mix all 4 storage types inside the same warehouse
        var floor = catalog.saveShelf(null, new Catalog.ShelfForm("D01", "干货地堆A区", 1, dryId, List.of(3), Warehouses.StorageType.FLOOR_STACK), admin);
        var pallet = catalog.saveShelf(null, new Catalog.ShelfForm("P01", "托盘区", 2, dryId, List.of(2, 2), Warehouses.StorageType.PALLET), admin);
        var layer = catalog.saveShelf(null, new Catalog.ShelfForm("S01", "瓶装隔板架", 2, dryId, null, Warehouses.StorageType.SHELF_LAYER), admin);
        var grid = catalog.saveShelf(null, new Catalog.ShelfForm("G01", "小料格口架", 2, dryId, List.of(2, 1), Warehouses.StorageType.GRID_RACK), admin);

        var drySlots = db.slots(dryId);
        assertThat(drySlots.stream().filter(s -> s.shelfId() == floor.id()).map(WarehouseDb.Slot::code))
                .containsExactly("D01-01", "D01-02", "D01-03");
        assertThat(drySlots.stream().filter(s -> s.shelfId() == pallet.id()).map(WarehouseDb.Slot::code))
                .containsExactly("P01-01-01", "P01-01-02", "P01-02-01", "P01-02-02");
        assertThat(drySlots.stream().filter(s -> s.shelfId() == layer.id()).map(WarehouseDb.Slot::code))
                .containsExactly("S01-1", "S01-2");
        assertThat(drySlots.stream().filter(s -> s.shelfId() == grid.id()).map(WarehouseDb.Slot::code))
                .containsExactly("G01-01-01", "G01-01-02", "G01-02-01");

        // Different warehouse can reuse the same shelf code S01 and SKU without conflict
        var snackShelf = catalog.saveShelf(null, new Catalog.ShelfForm("S01", "零食A架", 2, 1L, null, Warehouses.StorageType.SHELF_LAYER), admin);
        assertThat(snackShelf.code()).isEqualTo("S01");

        // Reject weight unit alias under COUNT
        assertThatThrownBy(() -> catalog.saveProduct(null, new Catalog.ProductForm(
                "BAD-W", "错误干货", null, "干货", "散装", "kg", null, null, true, null, dryId, null, null, null, Warehouses.MeasureType.COUNT, BigDecimal.ONE), admin))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("按重量");

        // Reject COUNT product without unitWeight when warehouse dashboardUnit is WEIGHT
        assertThatThrownBy(() -> catalog.saveProduct(null, new Catalog.ProductForm(
                "NO-WT", "缺重酱油", null, "调料", "500g", "瓶", null, null, true, null, dryId, null, null, null, Warehouses.MeasureType.COUNT, null), admin))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("单件重量");

        // Create WEIGHT product (decimal warning, optional price, no headCount/pieces) and COUNT product (瓶, mandatory unitWeight=1斤=500g)
        var bulkDate = catalog.saveProduct(null, new Catalog.ProductForm(
                "GH-001", "新疆红枣", null, "半成品", "一级大枣", "斤", null, new BigDecimal("2.5"),
                true, null, dryId, null, null, new BigDecimal("28.50"), Warehouses.MeasureType.WEIGHT, null), admin);
        var sauceBottle = catalog.saveProduct(null, new Catalog.ProductForm(
                "GH-002", "老抽酱油", null, "调料", "500g/瓶", "瓶", null, new BigDecimal("10"),
                true, null, dryId, null, null, new BigDecimal("12.00"), Warehouses.MeasureType.COUNT, BigDecimal.ONE), admin);
        assertThat(bulkDate.measureType()).isEqualTo(Warehouses.MeasureType.WEIGHT);
        assertThat(bulkDate.unit()).isEqualTo("斤");
        assertThat(bulkDate.unitWeight()).isEqualByComparingTo("1");
        assertThat(bulkDate.unitPrice()).isEqualByComparingTo("28.50");
        assertThat(sauceBottle.measureType()).isEqualTo(Warehouses.MeasureType.COUNT);
        assertThat(sauceBottle.unit()).isEqualTo("瓶");
        assertThat(sauceBottle.unitWeight()).isEqualByComparingTo("1");
        assertThat(sauceBottle.unitPrice()).isEqualByComparingTo("12.00");

        // Same SKU in warehouse 1 (COUNT dashboard) is allowed without unitWeight, while WEIGHT products are blocked in COUNT warehouse
        var snackSameSku = catalog.saveProduct(null, new Catalog.ProductForm(
                "GH-001", "零食同名SKU", null, null, null, "袋", null, null, true, null, 1L, null, null, new BigDecimal("9.90"), Warehouses.MeasureType.COUNT, null), admin);
        assertThat(snackSameSku.sku()).isEqualTo("GH-001");
        assertThatThrownBy(() -> catalog.saveProduct(null, new Catalog.ProductForm(
                "SNK-W", "零食称重", null, null, null, "斤", null, null, true, null, 1L, null, null, null, Warehouses.MeasureType.WEIGHT, null), admin))
                .hasMessageContaining("件数");

        long floorSlot1 = drySlots.stream().filter(s -> s.code().equals("D01-01")).findFirst().orElseThrow().id();
        long layerSlot1 = drySlots.stream().filter(s -> s.code().equals("S01-1")).findFirst().orElseThrow().id();
        catalog.saveSlot(floorSlot1, new Catalog.SlotForm(bulkDate.id(), true), admin, dryId);
        catalog.saveSlot(layerSlot1, new Catalog.SlotForm(sauceBottle.id(), true), admin, dryId);

        // Weight product accepts decimal quantity without pieceCount, and rejects pieceCount
        stock.adjust(admin, Stock.Type.IN, new Stock.Adjust(UUID.randomUUID(), floorSlot1, bulkDate.id(), new BigDecimal("3.25"), "DRY-IN-W", "称重入库"), dryId);
        assertThatThrownBy(() -> stock.adjust(admin, Stock.Type.IN,
                new Stock.Adjust(UUID.randomUUID(), floorSlot1, bulkDate.id(), new BigDecimal("1"), null, null, 5), dryId))
                .hasMessageContaining("无需填写个数");

        // Count product accepts integer and rejects decimal
        stock.adjust(admin, Stock.Type.IN, new Stock.Adjust(UUID.randomUUID(), layerSlot1, sauceBottle.id(), 24, "DRY-IN-C", "整箱拆瓶"), dryId);
        assertThatThrownBy(() -> stock.adjust(admin, Stock.Type.IN,
                new Stock.Adjust(UUID.randomUUID(), layerSlot1, sauceBottle.id(), new BigDecimal("1.5"), null, null), dryId))
                .hasMessageContaining("整数");

        // Once movements exist, a count unit can be renamed without changing stock or the measure type.
        mvc.perform(put("/api/products/" + sauceBottle.id()).session(session).with(csrf())
                .param("warehouseId", Long.toString(dryId))
                .contentType(APPLICATION_JSON).content(json.writeValueAsBytes(new Catalog.ProductForm(
                        sauceBottle.sku(), sauceBottle.name(), null, sauceBottle.category(), sauceBottle.specification(), "份",
                        null, sauceBottle.warningLevel(), true, null, dryId, null, null, sauceBottle.unitPrice(),
                        Warehouses.MeasureType.COUNT, sauceBottle.unitWeight()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unit").value("份"))
                .andExpect(jsonPath("$.measureType").value("COUNT"))
                .andExpect(jsonPath("$.quantity").value(24))
                .andExpect(jsonPath("$.specificationLocked").value(true));
        assertThat(db.slot(layerSlot1).unit()).isEqualTo("份");
        assertThat(db.slot(layerSlot1).quantity()).isEqualByComparingTo("24");

        assertThatThrownBy(() -> catalog.saveProduct(bulkDate.id(), new Catalog.ProductForm(
                bulkDate.sku(), bulkDate.name(), null, "半成品", "一级大枣", "盒", null, new BigDecimal("2"),
                true, null, dryId, null, null, new BigDecimal("28.50"), Warehouses.MeasureType.COUNT, BigDecimal.ONE), admin))
                .hasMessageContaining("计量方式固定");

        // Unified dashboard summary converts COUNT (24 bottles * 1 jin) + WEIGHT (3.25 jin) = 27.25 jin
        var summary = reports.summary(dryId);
        assertThat(summary.units()).hasSize(1);
        assertThat(summary.units().get(0).unit()).isEqualTo("斤");
        assertThat(summary.units().get(0).measureType()).isEqualTo(Warehouses.MeasureType.WEIGHT);
        assertThat(summary.units().get(0).quantity()).isEqualByComparingTo("27.25");
        assertThat(summary.units().get(0).inbound()).isEqualByComparingTo("27.25");

        var trend = reports.trend(summary.today(), summary.today(), Reports.Period.DAY, dryId, null);
        assertThat(trend).hasSize(1);
        assertThat(trend.get(0).inbound()).isEqualByComparingTo("27.25");

        var stats = reports.products(summary.today(), summary.today(), dryId);
        assertThat(stats).filteredOn(p -> p.id() == sauceBottle.id()).singleElement().satisfies(p -> {
            assertThat(p.quantity()).isEqualByComparingTo("24");
            assertThat(p.dashboardQuantity()).isEqualByComparingTo("24");
        });

        // Cannot switch WEIGHT warehouse to COUNT while WEIGHT products exist
        assertThatThrownBy(() -> warehouses.save(dryId, new Warehouses.Form("干货仓库", "GENERAL", Warehouses.StorageType.FLOOR_STACK, Warehouses.DashboardUnit.COUNT, true, null), admin))
                .hasMessageContaining("按重量计量的商品");
        // Cannot switch COUNT warehouse (id=1) to WEIGHT while products lack unitWeight
        assertThatThrownBy(() -> warehouses.save(1L, new Warehouses.Form("零食仓库", "GENERAL", Warehouses.StorageType.SHELF_LAYER, Warehouses.DashboardUnit.WEIGHT, true, null), admin))
                .hasMessageContaining("未填写单件重量");

        // CSV converts weight products and uses the renamed count unit with the original quantities.
        preferences.save(admin, new UserPreferences.Settings(UserPreferences.WeightUnit.GRAM));
        try {
            var export = mvc.perform(get("/api/stock/movements.csv").session(session).param("warehouseId", "" + dryId))
                    .andExpect(request().asyncStarted()).andReturn();
            String csv = mvc.perform(asyncDispatch(export)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            assertThat(csv).contains("\"1.625\",\"0\",\"1.625\"").contains("\"kg\"");
            assertThat(csv.lines()).anySatisfy(line ->
                    assertThat(line).contains("\"DRY-IN-C\"", "\"24\",\"0\",\"24\"", "\"份\""));
        } finally {
            preferences.save(admin, new UserPreferences.Settings(UserPreferences.WeightUnit.JIN));
        }

        // Cannot archive warehouse while stock remains
        assertThatThrownBy(() -> warehouses.save(dryId, new Warehouses.Form("干货仓库", "GENERAL", Warehouses.StorageType.FLOOR_STACK, false, null), admin))
                .hasMessageContaining("清空该仓库的全部库存");

        // Unified Option B unbind on dry goods warehouse auto-ships remaining stock and clears binding
        var beforeUnbindW = db.slot(floorSlot1);
        var unbindRes = stock.unbind(admin, floorSlot1, new Stock.Unbind(UUID.randomUUID(), bulkDate.id(), beforeUnbindW.quantity(), null, null, "换货清位"), dryId);
        assertThat(unbindRes.changes()).hasSize(1);
        assertThat(db.slot(floorSlot1).quantity()).isZero();
        assertThat(db.slot(floorSlot1).productId()).isNull();

        var beforeUnbindC = db.slot(layerSlot1);
        stock.unbind(admin, layerSlot1, new Stock.Unbind(UUID.randomUUID(), sauceBottle.id(), beforeUnbindC.quantity(), null, null, null), dryId);
        assertThat(db.slot(layerSlot1).quantity()).isZero();
        assertThat(db.slot(layerSlot1).productId()).isNull();

        // Deleting empty slot works on FLOOR_STACK and SHELF_LAYER; reducing and re-adding SHELF_LAYER never collides
        catalog.deleteSlot(floorSlot1, admin, dryId);
        assertThat(db.slots(dryId).stream().filter(s -> s.shelfId() == floor.id())).hasSize(2);
        catalog.saveShelf(layer.id(), new Catalog.ShelfForm("S01", "瓶装隔板架", 1, dryId, null, Warehouses.StorageType.SHELF_LAYER), admin);
        assertThat(db.slots(dryId).stream().filter(s -> s.shelfId() == layer.id()).map(WarehouseDb.Slot::code)).containsExactly("S01-1");
        catalog.saveShelf(layer.id(), new Catalog.ShelfForm("S01", "瓶装隔板架", 2, dryId, null, Warehouses.StorageType.SHELF_LAYER), admin);
        assertThat(db.slots(dryId).stream().filter(s -> s.shelfId() == layer.id()).map(WarehouseDb.Slot::code)).containsExactly("S01-1", "S01-2-2");

        // Now warehouse has 0 stock and can be archived and re-enabled
        var archived = warehouses.save(dryId, new Warehouses.Form("干货半成品仓", "GENERAL", Warehouses.StorageType.PALLET, false, null), admin);
        assertThat(archived.active()).isFalse();
        assertThat(archived.name()).isEqualTo("干货半成品仓");
        assertThat(archived.defaultStorageType()).isEqualTo(Warehouses.StorageType.PALLET);
        mvc.perform(get("/api/warehouses").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + dryId + ")]").isEmpty());
        mvc.perform(get("/api/products").session(session).param("warehouseId", "" + dryId))
                .andExpect(status().isForbidden());
        var reactivated = warehouses.save(dryId, new Warehouses.Form("干货半成品仓", "GENERAL", Warehouses.StorageType.FLOOR_STACK, true, null), admin);
        assertThat(reactivated.active()).isTrue();
        mvc.perform(get("/api/warehouses").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + dryId + ")].name").value(org.hamcrest.Matchers.contains("干货半成品仓")));
    }

    @Test
    void snackWarehouseFollowsUnifiedOptionBLifecycleAndRejectsSlotDeactivation() {
        long admin = admin();
        var product = catalog.saveProduct(null, new Catalog.ProductForm("SNK-" + UUID.randomUUID(), "海苔脆", null,
                "零食", "50g", "袋", null, 5, true, null), admin);
        var shelf = catalog.saveShelf(null, new Catalog.ShelfForm("SN" + UUID.randomUUID().toString().substring(0, 6), "零食统一架", 2), admin);
        var slots = db.slots(1).stream().filter(s -> s.shelfId() == shelf.id()).toList();
        long s1 = slots.get(0).id(), s2 = slots.get(1).id();
        catalog.saveSlot(s1, new Catalog.SlotForm(product.id(), true), admin, 1);
        stock.adjust(admin, Stock.Type.IN, new Stock.Adjust(UUID.randomUUID(), s1, product.id(), 10, null, null), 1);

        // Option A deactivation is rejected on snack warehouse too
        assertThatThrownBy(() -> catalog.saveSlot(s2, new Catalog.SlotForm(null, false), admin, 1))
                .hasMessageContaining("无需停用");
        // Direct rebind without unbind is rejected
        assertThatThrownBy(() -> catalog.saveSlot(s1, new Catalog.SlotForm(null, true), admin, 1))
                .hasMessageContaining("请先解绑");

        // Option B unbind ships remaining 10 bags and clears slot
        var form = new Stock.Unbind(UUID.randomUUID(), product.id(), new BigDecimal("10"), null, null, "零食下架");
        var result = stock.unbind(admin, s1, form, 1);
        assertThat(result.changes()).hasSize(1);
        assertThat(result.changes().get(0).type()).isEqualTo(Stock.Type.OUT);
        assertThat(stock.unbind(admin, s1, form, 1)).isEqualTo(result);
        assertThat(db.slot(s1).quantity()).isZero();
        assertThat(db.slot(s1).productId()).isNull();

        // Empty slot deletion works on snack warehouse
        catalog.deleteSlot(s2, admin, 1);
        assertThat(db.slots(1).stream().filter(s -> s.shelfId() == shelf.id())).hasSize(1);
    }

    @Test
    void v14MigrationBackfillsTypesConvertsDisabledEmptySlotsAndScopesUniqueness() throws Exception {
        String url = "jdbc:h2:mem:v14-upgrade-" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        Flyway.configure().dataSource(url, "sa", "").target("13").load().migrate();
        try (var c = DriverManager.getConnection(url, "sa", ""); var s = c.createStatement()) {
            s.execute("INSERT INTO products(id,sku,name,unit,warehouse_id) VALUES(10,'SNACK-1','薯片','袋',1)");
            s.execute("INSERT INTO products(id,sku,name,unit,warehouse_id,variety,head_count) VALUES(11,'FISH-1','白花 · 20头','斤',2,'白花',20)");
            s.execute("INSERT INTO shelves(id,code,name,layer_count,warehouse_id) VALUES(10,'A01','零食A架',2,1)");
            s.execute("INSERT INTO shelves(id,code,name,layer_count,warehouse_id) VALUES(11,'F01','鱼胶架',1,2)");
            s.execute("INSERT INTO shelf_slots(id,shelf_id,code,layer_no,cell_no,product_id,qr_token,active) VALUES(10,10,'A01-1',1,1,10,'qr-10',TRUE)");
            s.execute("INSERT INTO shelf_slots(id,shelf_id,code,layer_no,cell_no,product_id,qr_token,active) VALUES(11,10,'A01-2',2,1,NULL,'qr-11',FALSE)");
            s.execute("INSERT INTO inventory(slot_id,quantity) VALUES(10,5),(11,0)");
        }
        Flyway.configure().dataSource(url, "sa", "").load().migrate();
        try (var c = DriverManager.getConnection(url, "sa", ""); var s = c.createStatement()) {
            try (var r = s.executeQuery("SELECT default_storage_type, dashboard_unit, active FROM warehouses WHERE id=1")) {
                assertThat(r.next()).isTrue();
                assertThat(r.getString(1)).isEqualTo("SHELF_LAYER");
                assertThat(r.getString(2)).isEqualTo("COUNT");
                assertThat(r.getBoolean(3)).isTrue();
            }
            try (var r = s.executeQuery("SELECT default_storage_type, dashboard_unit FROM warehouses WHERE id=2")) {
                assertThat(r.next()).isTrue();
                assertThat(r.getString(1)).isEqualTo("GRID_RACK");
                assertThat(r.getString(2)).isEqualTo("WEIGHT");
            }
            try (var r = s.executeQuery("SELECT measure_type FROM products WHERE id=10")) {
                assertThat(r.next()).isTrue();
                assertThat(r.getString(1)).isEqualTo("COUNT");
            }
            try (var r = s.executeQuery("SELECT measure_type FROM products WHERE id=11")) {
                assertThat(r.next()).isTrue();
                assertThat(r.getString(1)).isEqualTo("WEIGHT");
            }
            try (var r = s.executeQuery("SELECT deleted FROM shelf_slots WHERE id=11")) {
                assertThat(r.next()).isTrue();
                assertThat(r.getBoolean(1)).isTrue();
            }
            // Same shelf code A01 and SKU SNACK-1 can now exist in warehouse 2 without conflict
            s.execute("INSERT INTO shelves(id,code,name,layer_count,warehouse_id,storage_type) VALUES(12,'A01','鱼胶A架',1,2,'GRID_RACK')");
            s.execute("INSERT INTO products(id,sku,name,unit,warehouse_id,measure_type) VALUES(12,'SNACK-1','跨仓同SKU','斤',2,'WEIGHT')");
        }
    }

    private long admin() { return accounts.findByUsername("admin").id(); }
    private MockHttpSession session(String username) { return TestSessions.wechat(accounts, db, username); }
}
