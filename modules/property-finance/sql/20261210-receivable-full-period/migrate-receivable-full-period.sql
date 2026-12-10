-- PostgreSQL 旧库在启动新版前执行，新库由 EasyORM 建表。
-- 取消已停用字段的写入约束，保留原值以便回退版本。
BEGIN;
ALTER TABLE IF EXISTS public.pm_fin_receivable
    ALTER COLUMN accrued_as_of_date DROP NOT NULL,
    ALTER COLUMN accrued_receivable_amount DROP NOT NULL;

DELETE FROM public.pm_fin_billing_task WHERE kind = 'ACCRUE';
COMMIT;
