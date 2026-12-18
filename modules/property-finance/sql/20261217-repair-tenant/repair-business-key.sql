-- PostgreSQL，停用旧版报事出账入口后执行。仅修复已有明确归属、仍使用空租户键的报事单。
-- 运行两次不会重复变更。唯一键冲突会中止事务，需人工核对重复工单。
BEGIN;
SET LOCAL lock_timeout = '5s';
WITH source AS (
    SELECT id, tenant_id, project_id, bill_key,
           snapshot_json::jsonb ->> 'businessId' AS work_id,
           snapshot_json::jsonb ->> 'requestId' AS request_id
    FROM public.pm_fin_receivable
    WHERE source_type = 'REPAIR' AND nullif(btrim(tenant_id), '') IS NOT NULL
), keys AS (
    SELECT id, tenant_id, project_id,
           'REPAIR:' || encode(sha256(convert_to(
               '["",' || to_json(project_id)::text || ',"REPAIR",' || to_json(work_id)::text || ']',
               'UTF8')), 'hex') || ':' || request_hash AS old_key,
           'REPAIR:' || encode(sha256(convert_to(
               '[' || to_json(tenant_id)::text || ',' || to_json(project_id)::text ||
               ',"REPAIR",' || to_json(work_id)::text || ']', 'UTF8')), 'hex') ||
               ':' || request_hash AS new_key
    FROM source
    CROSS JOIN LATERAL (
        SELECT encode(sha256(convert_to('[' || to_json(request_id)::text || ']', 'UTF8')), 'hex') AS request_hash
    ) h
    WHERE nullif(work_id, '') IS NOT NULL AND nullif(request_id, '') IS NOT NULL
)
UPDATE public.pm_fin_receivable r SET bill_key = k.new_key
FROM keys k
WHERE r.id = k.id AND r.source_type = 'REPAIR' AND r.tenant_id = k.tenant_id
  AND r.project_id = k.project_id AND r.bill_key = k.old_key
RETURNING r.bill_no, r.paid_amount, r.arrears;
COMMIT;
