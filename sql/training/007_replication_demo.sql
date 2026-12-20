-- Only apply on the training primary. MySQL replicates the table and inserts.
CREATE TABLE IF NOT EXISTS mes_training.mes_replication_demo (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    probe_id CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    written_utc DATETIME(3) NOT NULL
) ENGINE=InnoDB;
