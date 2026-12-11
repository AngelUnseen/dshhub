-- 预检存储下线：预检变成纯解析（不写对象、不写表），版本在受理时就把自己的制品写全。
--
-- 语义变化：
--   1. plugin_version.tarball_key 现在是「版本自有的整包键」plugin-packages/{versionId}/package.tgz，
--      受理时写入、扫描与代发直接读它，不再有「先 staged 再转正」的两段键；
--   2. 预检不再产生任何行，plugin_preview 表与它的 TTL 清理任务一并删除；
--   3. 逐文件对象落在 plugin_file（V10013），删除路径按 storage_key 收集，不做前缀扫描。

DROP TABLE IF EXISTS plugin_preview;

ALTER TABLE plugin_version DROP COLUMN IF EXISTS staged_tarball_key;

COMMENT ON COLUMN plugin_version.tarball_key IS
    '版本自有的整包对象键 plugin-packages/{versionId}/package.tgz；受理时写入，扫描与代发读它';
