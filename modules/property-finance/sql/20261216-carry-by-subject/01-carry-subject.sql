-- PostgreSQL，停服后执行。保留计划历史及资金流水，旧标准计划转为停用，确认新范围后再启用。
BEGIN;
SET LOCAL lock_timeout = '5s';
LOCK TABLE public.pm_fin_carry_plan, public.pm_fin_carry_subject IN ACCESS EXCLUSIVE MODE;

DO $$
DECLARE conflicts text;
BEGIN
    SELECT string_agg(project_id || '/' || subject_id || ': ' || plan_ids, ', ')
      INTO conflicts
      FROM (SELECT project_id, subject_id, string_agg(plan_id, ',') AS plan_ids
              FROM public.pm_fin_carry_subject
             WHERE NOT deleted AND active_key IS NOT NULL
             GROUP BY project_id, subject_id HAVING count(*) > 1) duplicates;
    IF conflicts IS NOT NULL THEN
        RAISE EXCEPTION '重复结转计划（项目/科目及计划ID），请先处理: %', conflicts;
    END IF;
    IF EXISTS (
        SELECT 1 FROM public.pm_fin_carry_plan p
        LEFT JOIN public.pm_fin_carry_subject c
          ON c.plan_id=p.id AND c.project_id=p.project_id AND NOT c.deleted AND c.active_key='ACTIVE'
        WHERE NOT p.deleted AND (c.id IS NULL OR
          (p.config_json::jsonb -> 'subjectIds') IS DISTINCT FROM jsonb_build_array(c.subject_id))
    ) THEN
        RAISE EXCEPTION '存在科目占用与计划不一致的记录，请先修正';
    END IF;
END $$;

CREATE UNIQUE INDEX IF NOT EXISTS uk_pm_fin_carry_subject
    ON public.pm_fin_carry_subject (project_id, subject_id, active_key);
ALTER TABLE public.pm_fin_carry_subject DROP CONSTRAINT IF EXISTS ck_pm_fin_carry_scope_standard;
ALTER TABLE public.pm_fin_carry_subject DROP CONSTRAINT IF EXISTS uk_pm_fin_carry_scope;
DROP INDEX IF EXISTS public.uk_pm_fin_carry_scope;
UPDATE public.pm_fin_carry_plan
   SET config_json = jsonb_set(config_json::jsonb - 'standardIds', '{enabled}', 'false'::jsonb)::text,
       enabled = false, version = version + 1
 WHERE NOT deleted AND jsonb_exists(config_json::jsonb,'standardIds');
COMMIT;
