-- Run in the selected MES schema. Existing inspection facts and stock receipts are preserved.
CREATE TABLE IF NOT EXISTS quality_inspection_lot (
    inspection_id BIGINT UNSIGNED NOT NULL PRIMARY KEY,
    inspection_no VARCHAR(50) NOT NULL,
    lot_quantity DECIMAL(18,4) NOT NULL,
    source_type VARCHAR(24) NOT NULL,
    recorded_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CHECK (lot_quantity > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS quality_repair_link (
    repair_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    defect_id BIGINT UNSIGNED NOT NULL,
    defect_no VARCHAR(50) NOT NULL,
    source_id BIGINT UNSIGNED NOT NULL,
    source_no VARCHAR(50) NOT NULL,
    before_round_id BIGINT UNSIGNED,
    dispatch_id BIGINT UNSIGNED,
    dispatch_no VARCHAR(50),
    target_id BIGINT UNSIGNED,
    target_no VARCHAR(50),
    after_round_id BIGINT UNSIGNED,
    operator_name VARCHAR(100) NOT NULL,
    repair_note VARCHAR(500),
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uq_quality_repair_dispatch (dispatch_id),
    KEY ix_quality_repair_source (source_id,source_no),
    KEY ix_quality_repair_target (target_id,target_no,after_round_id),
    KEY ix_quality_repair_defect (defect_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
