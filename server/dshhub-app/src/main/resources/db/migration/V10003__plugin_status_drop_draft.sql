-- V10003: 插件目录状态机去掉不可观测的 DRAFT
--
-- 目录行只在扫描通过、版本落库时创建（PluginSubmitStateService#ensurePlugin），并在同一事务内
-- 立即进入 PENDING（待审 / 待代发）或 LISTED（免审且制品已在可分发位置），因此已提交数据里
-- 不存在 status='DRAFT' 的行。下面的 UPDATE 是幂等的防御性收口：若存在历史或运维手工写入的
-- DRAFT，一律归并为 PENDING（语义等价：目录已建、尚无已上架版本）。
--
-- 状态集合缩小不改变任何迁移边：PENDING 本来就是 DRAFT 的唯一后继。

UPDATE plugin SET status = 'PENDING' WHERE status = 'DRAFT';

ALTER TABLE plugin ALTER COLUMN status SET DEFAULT 'PENDING';

ALTER TABLE plugin DROP CONSTRAINT ck_plugin_status;
ALTER TABLE plugin ADD CONSTRAINT ck_plugin_status
    CHECK (status IN ('PENDING', 'LISTED', 'HIDDEN', 'BLOCKED', 'REMOVED'));

COMMENT ON COLUMN plugin.status IS '插件目录生命周期状态；无草稿态——新建即 PENDING，首个版本上架才转 LISTED';
