-- 服务端构建下线的最后一步：删掉构建专用的列、表与索引。
--
-- 前置：V10006 已把 BUILDING / BUILD_FAILED 的滞留行归一化为 DRAFT 并清空 build_error，
-- 代码侧 PluginVersionStatus 早就不再有这两个值，PluginVersion 也不再映射 build_error。
-- 因此这里删的是「已无写入方、已无读取方」的纯遗留对象。
--
-- 不可逆：plugin_build_task 中若有历史构建任务行，随表删除且无法恢复。
-- 该表自构建链路下线后没有任何读写方，任务摘要已不再对外下发；如需留存运维记录，
-- 应在执行本迁移前单独导出该表。
--
-- 与 V10002 / V10003 / V10006 同理，这里新增迁移而不是回改已应用过的文件——
-- 改已应用的迁移会让 Flyway 校验和不匹配、应用起不来。

-- 1) 构建失败原因列：读接口（PluginLifecycleVersionResponse.buildError）已删除，列不再被任何代码映射。
ALTER TABLE plugin_version DROP COLUMN IF EXISTS build_error;

-- 2) 构建耐久队列：连同其唯一约束（plugin_version_id）与 ix_plugin_build_task_dispatch 索引一起删除。
DROP TABLE IF EXISTS plugin_build_task;
