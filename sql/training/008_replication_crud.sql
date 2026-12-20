-- Run once on the training primary after 007. Existing rows stay read-only.
ALTER TABLE mes_training.mes_replication_demo
    ADD COLUMN quantity INT UNSIGNED NULL,
    ADD COLUMN edit_key CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ALGORITHM=INSTANT;
