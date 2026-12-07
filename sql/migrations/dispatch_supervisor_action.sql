-- Apply on the selected MES schema. All rows are written by the supervisor dispatch workflow.
CREATE TABLE IF NOT EXISTS mes_dispatch_supervisor_action (
    action_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    dispatch_id BIGINT UNSIGNED NOT NULL,
    dispatch_no VARCHAR(64) NOT NULL,
    action_type VARCHAR(32) NOT NULL,
    actor_id BIGINT UNSIGNED NOT NULL,
    actor_username VARCHAR(100) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    target_user_id BIGINT UNSIGNED NOT NULL,
    from_operator VARCHAR(100),
    to_operator VARCHAR(100) NOT NULL,
    from_equipment VARCHAR(100),
    to_equipment VARCHAR(100),
    from_status VARCHAR(32) NOT NULL,
    to_status VARCHAR(32) NOT NULL,
    assigned_quantity DECIMAL(18,4) NOT NULL,
    reported_quantity DECIMAL(18,4) NOT NULL,
    operated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (action_id),
    KEY idx_dispatch_supervisor_task (dispatch_id,dispatch_no,action_id),
    KEY idx_dispatch_supervisor_recipient (target_user_id,action_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='主管派工异常处置回执';
