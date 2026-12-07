-- 空值口径与技能侧对齐：skill_version.parsed_metadata_json 可空、无默认值。
--
-- 插件此前是 NOT NULL DEFAULT '{}'，于是"尚未物化"与"元数据解析结果为空"在库里长得完全一样，
-- 草稿版本被迫携带一份假快照，读取方也无法区分"没有元数据"和"元数据是空的"。
-- 物化前后由状态机区分，快照本身就该只有"有内容"和"还没写"两种状态。
--
-- 读取侧此前已按 null 处理：投影判空，展示名回落包名，历史上带 '{}' 的行照旧可读。

ALTER TABLE plugin_version ALTER COLUMN parsed_metadata_json DROP DEFAULT;
ALTER TABLE plugin_version ALTER COLUMN parsed_metadata_json DROP NOT NULL;

COMMENT ON COLUMN plugin_version.parsed_metadata_json IS
    'package.json 解析后的规范化元数据快照；键序固定，与 skill_version.parsed_metadata_json 同构；物化前为 NULL';
