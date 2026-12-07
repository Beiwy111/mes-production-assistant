-- Select the intended MES database before running this migration.
CREATE TABLE IF NOT EXISTS mes_dispatch_work_event (
    event_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    dispatch_id BIGINT UNSIGNED NOT NULL,
    dispatch_no VARCHAR(64) NOT NULL,
    kind ENUM('START','STOP','RESUME','REPORT') NOT NULL,
    occurred_at DATETIME NOT NULL,
    actor VARCHAR(100) NOT NULL,
    equipment_id BIGINT UNSIGNED,
    category VARCHAR(24),
    reason VARCHAR(500),
    alarm_no VARCHAR(50),
    stop_id BIGINT UNSIGNED,
    request_key VARCHAR(100),
    report_no VARCHAR(50),
    productive_seconds BIGINT UNSIGNED,
    KEY ix_dispatch_work_event (dispatch_id, dispatch_no, event_id),
    UNIQUE KEY uq_dispatch_work_request (dispatch_id, dispatch_no, request_key),
    UNIQUE KEY uq_dispatch_work_resume (stop_id),
    UNIQUE KEY uq_dispatch_work_report (report_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='操作员生产停复工及有效工时记录';
