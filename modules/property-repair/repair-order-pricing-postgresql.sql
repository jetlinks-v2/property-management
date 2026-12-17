-- 仅在物业应用的目标 schema 下检查并执行。自动建表已同步时可跳过。
-- 历史有偿、已签字工单不反推收款状态。
ALTER TABLE sp_repair_order
  ADD COLUMN IF NOT EXISTS repair_item_name varchar(128),
  ADD COLUMN IF NOT EXISTS repair_unit varchar(16),
  ADD COLUMN IF NOT EXISTS repair_kind varchar(64),
  ADD COLUMN IF NOT EXISTS cash_amount numeric(16,2),
  ADD COLUMN IF NOT EXISTS cash_user_id varchar(64),
  ADD COLUMN IF NOT EXISTS cash_user_name varchar(128),
  ADD COLUMN IF NOT EXISTS cash_time bigint;
