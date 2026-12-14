-- 服务端构建下线：删掉 BUILDING / BUILD_FAILED 两个版本状态。
--
-- 与 V10002 / V10003 同样采取幂等 ALTER 而不是改已应用的迁移——改已应用的迁移会让 Flyway
-- 校验和不匹配、应用起不来。代码侧 PluginVersionStatus 已移除这两个常量，所以库里若还有滞留行，
-- 必须先归一化再收窄约束：否则这些行一旦被读成枚举，Hibernate 会直接抛
-- IllegalArgumentException（No enum constant），整个版本列表都读不出来。
--
-- 语义选择：构建链路已不存在，这些版本既没有产物也没有后续步骤，落到 DRAFT（已受理待扫描、
-- 坐标允许同坐标重传原地替换），作者重新上传即可推进。build_error 一并清空，避免一条 DRAFT
-- 版本上挂着上一轮的构建失败原因。

-- 1) 滞留行归一化。
UPDATE plugin_version
   SET status = 'DRAFT',
       build_error = NULL
 WHERE status IN ('BUILDING', 'BUILD_FAILED');

-- 2) 收窄状态约束：10 个状态，与 PluginVersionStatus 一一对应。
ALTER TABLE plugin_version DROP CONSTRAINT IF EXISTS ck_plugin_version_status;
ALTER TABLE plugin_version ADD CONSTRAINT ck_plugin_version_status CHECK (status IN (
    'DRAFT', 'SCANNING', 'SCAN_FAILED', 'UPLOADED', 'PENDING_REVIEW',
    'PUBLISHING', 'PUBLISH_FAILED', 'PUBLISHED', 'REJECTED', 'YANKED'));
COMMENT ON COLUMN plugin_version.status IS
    'DRAFT=已受理待扫描；SCANNING=扫描中；SCAN_FAILED=扫描执行失败可重试；UPLOADED=扫描完成但不可分发（红线未放行、免审待代发、撤回审核）；PENDING_REVIEW=等待人工审核；PUBLISHING=内部代发中；PUBLISH_FAILED=代发停机待手动重试；PUBLISHED=已上架（可安装）；REJECTED=审核拒绝终态；YANKED=人工撤下';

-- 3) 构建失败原因列降级为历史遗留：不再有写入方，恒为 NULL。
--    列本身不删——它还挂在已冻结的响应字段上（buildError），删列等于顺带改接口形态。
COMMENT ON COLUMN plugin_version.build_error IS
    '历史遗留：服务端构建下线前的失败原因，已无写入方，恒为 NULL；保留只为不动已冻结的响应形态';

-- 未处理：plugin_build_task 表与其中已有的行。表已无读写方，删它属于独立的数据清理，
-- 需要先确认没有环境还依赖它的历史记录；留着不影响任何读写路径。
