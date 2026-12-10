-- 存量对齐：审核判据从「空间类型 + 成员数」改为技能侧的「可见范围」后的数据修正。
--
-- 旧判据（PluginSubmitRouting 原实现：TEAM 空间且成员 >= 2 即送审）会产出两类需要修正的行：
--   1) 所有历史待审版本缺 requested_visibility —— 新代码在审核通过时按该列写回 plugin.visibility，
--      缺列会让历史版本走「不改范围」分支。这些行当时请求的范围就是容器当次范围，可等价回填。
--   2) visibility = PRIVATE 却停在 PENDING_REVIEW 的版本 —— 新判据下 PRIVATE 免审、停 UPLOADED
--      等作者显式确认发布。若不修正，这些版本的作者点 confirm-publish 会因状态不是 UPLOADED 而失败，
--      同时审核队列里会残留一条永远不会被正确裁决的任务。
--
-- 刻意不动其它状态的版本：PUBLISHED / REJECTED / YANKED 是既定事实，改写状态等于篡改历史结论。
-- 审计：本迁移只做机械收敛，不写 audit_event —— 审计表要求真实操作者与请求上下文，
-- 迁移进程没有可信 actor，伪造一条反而污染审计链。收敛事实以本文件为记录。

-- 回填 1：历史待审版本补记请求范围（等价事实，非推测）。
-- 刻意排除 PRIVATE：该列的语义是「提审时请求的目标可见范围」，值域只有 PUBLIC / NAMESPACE_ONLY
-- （PluginSubmitReviewRequest 的 @Pattern 同样排除 PRIVATE）；PRIVATE 版本本就不该在审核队列里，
-- 由回填 2 收敛回 UPLOADED，若在这里写 PRIVATE 会污染一个不允许取该值的列。
UPDATE plugin_version v
SET requested_visibility = p.visibility
FROM plugin p
WHERE v.plugin_id = p.id
  AND v.status = 'PENDING_REVIEW'
  AND v.requested_visibility IS NULL
  AND p.visibility <> 'PRIVATE';

-- 回填 2a：先把误送审的待审任务置 SUPERSEDED（必须在改版本状态之前，
-- 否则下面的子查询已看不到这些行，任务会永久挂在 PENDING）。
UPDATE review_task
SET status = 'SUPERSEDED'
WHERE subject_type = 'PLUGIN_VERSION'
  AND status = 'PENDING'
  AND subject_version_id IN (
      SELECT v.id
      FROM plugin_version v
      JOIN plugin p ON p.id = v.plugin_id
      WHERE v.status = 'PENDING_REVIEW'
        AND p.visibility = 'PRIVATE');

-- 回填 2b：版本回到技能侧 PRIVATE 免审的停靠态 UPLOADED，等作者显式 confirm-publish。
-- next_attempt_at 必须清空：V10002 起的约束只允许 PUBLISHING 携带该列。
UPDATE plugin_version v
SET status = 'UPLOADED',
    next_attempt_at = NULL
FROM plugin p
WHERE v.plugin_id = p.id
  AND v.status = 'PENDING_REVIEW'
  AND p.visibility = 'PRIVATE';
