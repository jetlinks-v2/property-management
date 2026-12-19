BEGIN;
SET LOCAL lock_timeout = '5s';

ALTER TABLE pt_execution
    ADD COLUMN IF NOT EXISTS repair_order_id varchar(64),
    ADD COLUMN IF NOT EXISTS repair_order_number varchar(128),
    ADD COLUMN IF NOT EXISTS repair_application_id varchar(128);

CREATE TABLE IF NOT EXISTS sp_repair_patrol_link (
    id varchar(64) PRIMARY KEY,
    target_application_id varchar(64) NOT NULL,
    order_id varchar(64),
    note varchar(500)
);

COMMIT;
