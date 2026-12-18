-- 先执行 01-migrate.sql。本脚本按项目拆分组织科目的原目录，保留多级目录与开票配置。
BEGIN;
SET LOCAL lock_timeout = '5s';
ALTER TABLE pm_fin_subject_category ADD COLUMN IF NOT EXISTS project_id varchar(64);
ALTER TABLE pm_fin_project_subject ADD COLUMN IF NOT EXISTS category_id varchar(64);
DO $$
BEGIN
  IF NOT EXISTS (SELECT FROM information_schema.columns WHERE table_schema=current_schema()
                 AND table_name='pm_fin_subject' AND column_name='category_id') THEN RETURN; END IF;
  IF EXISTS (SELECT organization_id,name_key FROM pm_fin_subject WHERE NOT deleted
             GROUP BY organization_id,name_key HAVING count(*)>1) THEN
    RAISE EXCEPTION '同一组织存在重名收费科目，请核对后重试';
  END IF;

  CREATE TEMP TABLE project_folders ON COMMIT DROP AS
  WITH RECURSIVE used(project_id,old_id) AS (
    SELECT p.project_id,s.category_id FROM pm_fin_project_subject p
      JOIN pm_fin_subject s ON s.id=p.subject_id AND NOT s.deleted WHERE NOT p.deleted
    UNION
    SELECT u.project_id,c.parent_id FROM used u
      JOIN pm_fin_subject_category c ON c.id=u.old_id AND NOT c.deleted
      WHERE c.parent_id<>'' AND NOT EXISTS (
        SELECT 1 FROM pm_fin_subject_category parent
        JOIN pm_space space ON space.id=u.project_id AND space.name=parent.name
        JOIN pm_organization org ON org.id=(SELECT b.organization_id FROM pm_space_binding b WHERE b.id=u.project_id)
        JOIN pm_fin_subject_category top_folder ON top_folder.id=parent.parent_id AND top_folder.name=org.name
        WHERE parent.id=c.parent_id AND top_folder.parent_id=''
      )
  )
  SELECT u.project_id,c.id old_id,md5(u.project_id || ':' || c.id) new_id
  FROM used u JOIN pm_fin_subject_category c ON c.id=u.old_id AND NOT c.deleted;

  DROP INDEX IF EXISTS uk_pm_fin_category_name;
  INSERT INTO pm_fin_subject_category
    (id,version,deleted,create_time,modify_time,modifier_id,modifier_name,project_id,parent_id,name,name_key,sort_index)
  SELECT f.new_id,0,false,c.create_time,c.modify_time,c.modifier_id,c.modifier_name,
         f.project_id,coalesce(parent.new_id,''),c.name,c.name_key,c.sort_index
  FROM project_folders f JOIN pm_fin_subject_category c ON c.id=f.old_id
  LEFT JOIN project_folders parent ON parent.project_id=f.project_id AND parent.old_id=c.parent_id;

  UPDATE pm_fin_project_subject p SET category_id=f.new_id
  FROM pm_fin_subject s JOIN project_folders f ON f.old_id=s.category_id
  WHERE p.subject_id=s.id AND p.project_id=f.project_id AND NOT p.deleted;
  IF EXISTS (SELECT FROM pm_fin_project_subject p LEFT JOIN pm_fin_subject_category c
             ON p.category_id=c.id AND p.project_id=c.project_id AND NOT c.deleted
             WHERE NOT p.deleted AND c.id IS NULL) THEN
    RAISE EXCEPTION '存在未匹配到项目目录的收费科目，已取消迁移';
  END IF;
  UPDATE pm_fin_standard st SET category_id=p.category_id FROM pm_fin_project_subject p
    WHERE NOT st.deleted AND NOT p.deleted AND st.subject_id=p.subject_id AND st.project_id=p.project_id;
  UPDATE pm_fin_subject_category SET deleted=true,deleted_time=(extract(epoch FROM now())*1000)::bigint,
    name_key=null WHERE project_id IS NULL AND NOT deleted;
  DROP INDEX IF EXISTS uk_pm_fin_subject_name;
  ALTER TABLE pm_fin_subject DROP COLUMN category_id;
  CREATE UNIQUE INDEX uk_pm_fin_subject_name ON pm_fin_subject(organization_id,name_key);
  CREATE UNIQUE INDEX uk_pm_fin_category_name ON pm_fin_subject_category(project_id,parent_id,name_key);
END $$;
COMMIT;
