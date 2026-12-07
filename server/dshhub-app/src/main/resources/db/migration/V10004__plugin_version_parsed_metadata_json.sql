-- 列名与技能侧对齐：plugin_version.metadata_snapshot -> parsed_metadata_json。
-- 两侧存的是同一类数据（package.json / SKILL.md 解析后的规范化元数据），此前各叫一个名字，
-- 跨上下文阅读与排障都要额外记一次映射。列类型、默认值、非空约束均保持不变。

ALTER TABLE plugin_version RENAME COLUMN metadata_snapshot TO parsed_metadata_json;

COMMENT ON COLUMN plugin_version.parsed_metadata_json IS
    'package.json 解析后的规范化元数据快照；键序固定，与 skill_version.parsed_metadata_json 同构';
