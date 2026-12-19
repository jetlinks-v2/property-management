-- 在平台 PostgreSQL 库初始化一次。已有分类由平台维护，重复执行不补回用户删除的选项。
WITH added AS (
    INSERT INTO s_dictionary(id, name, status, create_time)
    VALUES ('property-customer-industry', '物业行业 / 经营业态', 1,
            (extract(epoch from clock_timestamp()) * 1000)::bigint)
    ON CONFLICT (id) DO NOTHING
    RETURNING id
)
INSERT INTO s_dictionary_item(id, dict_id, name, value, text, status, ordinal, search_code)
SELECT md5(added.id || ':' || options.code), added.id, options.code, options.code, options.label,
       1, options.position, options.code || ':' || options.code || ':' || options.label
FROM added CROSS JOIN (VALUES
    ('retail', '零售便利', 1),
    ('dining', '餐饮美食', 2),
    ('office', '办公企业', 3),
    ('education', '教育培训', 4),
    ('lifeServices', '生活服务', 5),
    ('health', '医疗健康', 6),
    ('otherIndustry', '其他', 7)
) AS options(code, label, position);
