-- 升级已有物业财务库。执行前备份，只有唯一根组织且每个项目科目的历史税目唯一时才自动迁移。
BEGIN;
SET LOCAL lock_timeout = '5s';
ALTER TABLE pm_fin_subject ADD COLUMN IF NOT EXISTS organization_id varchar(64);
ALTER TABLE pm_fin_subject_import ADD COLUMN IF NOT EXISTS organization_id varchar(64);
ALTER TABLE pm_fin_company ADD COLUMN IF NOT EXISTS organization_id varchar(64);
ALTER TABLE pm_fin_project_subject ADD COLUMN IF NOT EXISTS invoice_enabled boolean;
ALTER TABLE pm_fin_project_subject ADD COLUMN IF NOT EXISTS company_id varchar(64);
ALTER TABLE pm_fin_project_subject ADD COLUMN IF NOT EXISTS tax_item_id varchar(64);
ALTER TABLE pm_fin_project_subject ADD COLUMN IF NOT EXISTS tax_snapshot_json varchar(12000);
ALTER TABLE pm_fin_standard ALTER COLUMN company_id DROP NOT NULL, ALTER COLUMN tax_item_id DROP NOT NULL, ALTER COLUMN tax_snapshot_json DROP NOT NULL;
DO $$
DECLARE owner_id varchar;
BEGIN
  SELECT min(id) INTO owner_id FROM pm_organization WHERE not deleted AND coalesce(parent_id,'')='' HAVING count(*)=1;
  IF owner_id IS NULL THEN RAISE EXCEPTION '请核对唯一根组织后再迁移'; END IF;
  UPDATE pm_fin_subject master SET organization_id=src.owner_id
  FROM (SELECT p.subject_id AS id,min(b.organization_id) AS owner_id
        FROM pm_fin_project_subject p
        LEFT JOIN pm_space_binding b ON b.id=p.project_id AND NOT b.deleted
        LEFT JOIN pm_organization o ON o.id=b.organization_id AND NOT o.deleted
        WHERE NOT p.deleted GROUP BY p.subject_id
        HAVING count(*)=count(o.id) AND count(distinct b.organization_id)=1) src
  WHERE master.id=src.id AND master.organization_id IS NULL;
  UPDATE pm_fin_company master SET organization_id=src.owner_id
  FROM (SELECT p.company_id AS id,min(b.organization_id) AS owner_id
        FROM pm_fin_project_company p
        LEFT JOIN pm_space_binding b ON b.id=p.project_id AND NOT b.deleted
        LEFT JOIN pm_organization o ON o.id=b.organization_id AND NOT o.deleted
        WHERE NOT p.deleted GROUP BY p.company_id
        HAVING count(*)=count(o.id) AND count(distinct b.organization_id)=1) src
  WHERE master.id=src.id AND master.organization_id IS NULL;
  UPDATE pm_fin_subject SET organization_id=owner_id WHERE organization_id IS NULL;
  UPDATE pm_fin_company SET organization_id=owner_id WHERE organization_id IS NULL;
  UPDATE pm_fin_subject_import SET organization_id=owner_id WHERE organization_id IS NULL;
  IF EXISTS (
    SELECT 1 FROM pm_fin_standard s
    LEFT JOIN pm_fin_project_subject ps ON ps.project_id=s.project_id AND ps.subject_id=s.subject_id AND NOT ps.deleted
    LEFT JOIN pm_fin_project_company pc ON pc.project_id=s.project_id AND pc.company_id=s.company_id AND NOT pc.deleted
    LEFT JOIN pm_fin_tax_item t ON t.id=s.tax_item_id AND t.company_id=s.company_id AND NOT t.deleted AND t.enabled
    LEFT JOIN pm_fin_company c ON c.id=s.company_id AND NOT c.deleted
    WHERE NOT s.deleted AND ps.invoice_enabled IS NULL
    GROUP BY s.project_id,s.subject_id
    HAVING count(distinct (s.company_id,s.tax_item_id))>1 OR bool_or(ps.id IS NULL OR pc.id IS NULL OR t.id IS NULL OR c.id IS NULL OR
      s.tax_snapshot_json::jsonb->>'taxItemId' IS DISTINCT FROM s.tax_item_id OR s.tax_snapshot_json::jsonb->>'companyId' IS DISTINCT FROM s.company_id)
  ) THEN RAISE EXCEPTION '存在税目冲突或无效的项目科目、公司、税目，请核对后重试'; END IF;
  UPDATE pm_fin_project_subject ps SET invoice_enabled=true,company_id=s.company_id,tax_item_id=s.tax_item_id,tax_snapshot_json=s.tax_snapshot_json
  FROM (SELECT DISTINCT ON(project_id,subject_id) * FROM pm_fin_standard WHERE NOT deleted ORDER BY project_id,subject_id,modify_time DESC,id) s
  WHERE ps.project_id=s.project_id AND ps.subject_id=s.subject_id AND NOT ps.deleted AND ps.invoice_enabled IS NULL;
  UPDATE pm_fin_project_subject SET invoice_enabled=false WHERE invoice_enabled IS NULL;
END $$;
DROP INDEX IF EXISTS uk_pm_fin_subject_name;
CREATE UNIQUE INDEX uk_pm_fin_subject_name ON pm_fin_subject(organization_id,category_id,name_key);
ALTER TABLE pm_fin_subject DROP COLUMN IF EXISTS auto_invoice;
COMMIT;
