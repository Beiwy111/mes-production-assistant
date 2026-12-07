-- Apply on the selected MES schema. The first activation captures the existing book and posted flows together.
CREATE TABLE IF NOT EXISTS mes_wh_reconciliation_start (
    id TINYINT PRIMARY KEY, started_at DATETIME(6) NOT NULL
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS mes_wh_opening (
    material_id BIGINT UNSIGNED NOT NULL, warehouse_code VARCHAR(50) NOT NULL,
    location_code VARCHAR(50) NOT NULL, batch_no VARCHAR(80) NOT NULL,
    opening_book DECIMAL(28,4), opening_in DECIMAL(28,4) NOT NULL, opening_out DECIMAL(28,4) NOT NULL,
    existing_at_start BOOLEAN NOT NULL, PRIMARY KEY(material_id,warehouse_code,location_code,batch_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_wh_physical_count (
    count_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY, request_id CHAR(36) NOT NULL UNIQUE,
    material_id BIGINT UNSIGNED NOT NULL, warehouse_code VARCHAR(50) NOT NULL,
    location_code VARCHAR(50) NOT NULL, batch_no VARCHAR(80) NOT NULL,
    book_quantity DECIMAL(28,4) NOT NULL, physical_quantity DECIMAL(18,4) NOT NULL,
    ledger_expected DECIMAL(28,4), incoming DECIMAL(28,4) NOT NULL, outgoing DECIMAL(28,4) NOT NULL,
    ledger_tail BIGINT UNSIGNED NOT NULL, view_version CHAR(64) NOT NULL,
    reason_code VARCHAR(24) NOT NULL, note VARCHAR(500) NOT NULL, related_transaction VARCHAR(50),
    actor_id BIGINT UNSIGNED NOT NULL, actor_name VARCHAR(100) NOT NULL, counted_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    KEY ix_wh_count_scope(material_id,warehouse_code,location_code,batch_no,count_id),
    CHECK(physical_quantity>=0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE OR REPLACE SQL SECURITY INVOKER VIEW mes_wh_ledger AS
SELECT t.transaction_id,t.transaction_no,t.inventory_id,t.material_id,t.warehouse_code,
       COALESCE(t.location_code,'') AS location_code,COALESCE(t.batch_no,'') AS batch_no,t.transaction_type,t.quantity,
       t.related_purchase_order_id,t.related_work_order_id,t.handled_by,t.handled_at,t.remark,
       CASE WHEN t.transaction_type IN ('PURCHASE_IN','PRODUCT_IN','ADJUST_IN','ISOLATE_IN') THEN 1
            WHEN t.transaction_type IN ('MATERIAL_OUT','SALE_OUT','ADJUST_OUT','ISOLATE_OUT') THEN -1 ELSE 0 END AS direction,
       CASE WHEN t.inventory_id IS NULL THEN
                 CASE WHEN NULLIF(t.batch_no,'') IS NOT NULL AND NULLIF(t.location_code,'') IS NOT NULL
                           AND NULLIF(t.warehouse_code,'') IS NOT NULL THEN 'DIMENSIONS' ELSE 'INCOMPLETE' END
            WHEN i.inventory_id IS NOT NULL AND i.material_id=t.material_id AND i.warehouse_code=t.warehouse_code
                 AND COALESCE(i.location_code,'')=COALESCE(t.location_code,'') AND COALESCE(i.batch_no,'')=COALESCE(t.batch_no,'')
                 THEN 'INVENTORY' ELSE 'CONFLICT' END AS basis
FROM inventory_transaction t LEFT JOIN inventory i ON i.inventory_id=t.inventory_id;

-- At READ COMMITTED the SELECT of this single baseline insert uses one statement snapshot.
-- Deltas compare totals rather than AUTO_INCREMENT order, including concurrent, later-committing writes.
SET TRANSACTION ISOLATION LEVEL READ COMMITTED;
START TRANSACTION;
INSERT IGNORE INTO mes_wh_reconciliation_start(id,started_at) VALUES(1,NOW(6));
SET @wh_first_activation=ROW_COUNT();
INSERT INTO mes_wh_opening(material_id,warehouse_code,location_code,batch_no,opening_book,opening_in,opening_out,existing_at_start)
SELECT material_id,warehouse_code,location_code,batch_no,SUM(book_qty),SUM(in_qty),SUM(out_qty),1
FROM (
    SELECT material_id,warehouse_code,COALESCE(location_code,'') AS location_code,COALESCE(batch_no,'') AS batch_no,
           quantity_on_hand AS book_qty,0 AS in_qty,0 AS out_qty FROM inventory
    UNION ALL
    SELECT material_id,warehouse_code,location_code,batch_no,NULL,
           CASE WHEN basis IN ('INVENTORY','DIMENSIONS') AND direction=1 THEN quantity ELSE 0 END,
           CASE WHEN basis IN ('INVENTORY','DIMENSIONS') AND direction=-1 THEN quantity ELSE 0 END FROM mes_wh_ledger
) src WHERE @wh_first_activation=1 GROUP BY material_id,warehouse_code,location_code,batch_no;
COMMIT;
