INSERT INTO warehouses(id, name, type) VALUES (9001, '零食演示仓库', 'GENERAL');

INSERT INTO products(warehouse_id, sku, name, category, specification, unit, warning_level) VALUES
    (9001, 'DEMO-SNACK-001', '海盐薯片', '膨化零食', '75 g / 袋', '袋', 20),
    (9001, 'DEMO-SNACK-002', '巧克力曲奇', '饼干糕点', '120 g / 盒', '盒', 10),
    (9001, 'DEMO-SNACK-003', '草莓酸奶软糖', '糖果', '60 g / 袋', '袋', 12),
    (9001, 'DEMO-SNACK-004', '每日混合坚果', '坚果果干', '150 g / 罐', '罐', 8),
    (9001, 'DEMO-SNACK-005', '芒果干', '坚果果干', '80 g / 袋', '袋', 10),
    (9001, 'DEMO-SNACK-006', '蜜桃气泡水', '饮品', '330 mL / 瓶', '瓶', 18);

INSERT INTO shelves(warehouse_id, code, name, layer_count) VALUES
    (9001, 'DEMOA01', '休闲零食架', 4),
    (9001, 'DEMOB01', '饮品与坚果架', 4);

INSERT INTO shelf_slots(shelf_id, code, layer_no, product_id, qr_token)
SELECT h.id, CONCAT(h.code, '-', seed.layer_no), seed.layer_no, p.id, seed.qr_token
FROM (
    SELECT 'DEMOA01' AS shelf_code, 1 AS layer_no, 'DEMO-SNACK-001' AS sku, 'ed6a1304-5dac-4ac3-95bd-000000000001' AS qr_token
    UNION ALL SELECT 'DEMOA01', 2, 'DEMO-SNACK-002', 'ed6a1304-5dac-4ac3-95bd-000000000002'
    UNION ALL SELECT 'DEMOA01', 3, 'DEMO-SNACK-003', 'ed6a1304-5dac-4ac3-95bd-000000000003'
    UNION ALL SELECT 'DEMOA01', 4, 'DEMO-SNACK-005', 'ed6a1304-5dac-4ac3-95bd-000000000004'
    UNION ALL SELECT 'DEMOB01', 1, 'DEMO-SNACK-006', 'ed6a1304-5dac-4ac3-95bd-000000000005'
    UNION ALL SELECT 'DEMOB01', 2, 'DEMO-SNACK-004', 'ed6a1304-5dac-4ac3-95bd-000000000006'
    UNION ALL SELECT 'DEMOB01', 3, 'DEMO-SNACK-001', 'ed6a1304-5dac-4ac3-95bd-000000000007'
    UNION ALL SELECT 'DEMOB01', 4, NULL,             'ed6a1304-5dac-4ac3-95bd-000000000008'
) seed
JOIN shelves h ON h.code=seed.shelf_code AND h.warehouse_id=9001
LEFT JOIN products p ON p.sku=seed.sku AND p.warehouse_id=9001;

INSERT INTO inventory(slot_id, quantity)
SELECT s.id, CASE s.code
    WHEN 'DEMOA01-1' THEN 32
    WHEN 'DEMOA01-2' THEN 24
    WHEN 'DEMOA01-3' THEN 7
    WHEN 'DEMOB01-1' THEN 48
    WHEN 'DEMOB01-2' THEN 16
    WHEN 'DEMOB01-3' THEN 16
    ELSE 0
END
FROM shelf_slots s JOIN shelves h ON h.id=s.shelf_id
WHERE h.warehouse_id=9001;
