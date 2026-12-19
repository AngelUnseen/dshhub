-- 申请事项（review_kind）随任务落库。
--
-- 此前审核中心按提交时点临时推导：主体是插件就恒为 PLUGIN_VERSION，技能再看是否有已发布基线。
-- 推导结果会随发布、撤回、补录而漂移，且插件与技能无法共用一套事项口径。现在改为提交时确定、
-- 随任务保存；读取端直接过滤和展示该列，不再回查 skill_version / plugin_version。
--
-- 事项与主体类型正交：
--   FIRST_PUBLISH      技能或插件的首次发布（提交时无已发布版本）
--   VERSION_UPDATE     技能或插件的版本更新（提交时已有已发布版本）
--   VISIBILITY_CHANGE  独立的可见范围变更申请（技能 requested_visibility / 插件 plugin_requested_visibility）
--   AVATAR_CHANGE      技能头像替换或移除
--   SUITE_PUBLISH      套装版本发布
ALTER TABLE review_task ADD COLUMN review_kind VARCHAR(32);

-- 存量回填沿用旧推导规则，但把插件也纳入首次发布/版本更新，并把插件的可见范围申请识别出来。
UPDATE review_task task
SET review_kind = CASE
    WHEN task.requested_visibility IS NOT NULL
        OR task.plugin_requested_visibility IS NOT NULL THEN 'VISIBILITY_CHANGE'
    WHEN task.subject_type = 'SUITE_VERSION' THEN 'SUITE_PUBLISH'
    WHEN task.subject_type = 'SKILL_METADATA' THEN 'AVATAR_CHANGE'
    WHEN task.subject_type = 'SKILL_VERSION' AND EXISTS (
        SELECT 1 FROM skill_version previous
        WHERE previous.skill_id = task.subject_id
          AND previous.id <> task.subject_version_id
          AND previous.published_at IS NOT NULL
          AND previous.published_at <= task.submitted_at
    ) THEN 'VERSION_UPDATE'
    WHEN task.subject_type = 'PLUGIN_VERSION' AND EXISTS (
        SELECT 1 FROM plugin_version previous
        WHERE previous.plugin_id = task.subject_id
          AND previous.id <> task.subject_version_id
          AND previous.published_at IS NOT NULL
          AND previous.published_at <= task.submitted_at
    ) THEN 'VERSION_UPDATE'
    ELSE 'FIRST_PUBLISH'
END;

ALTER TABLE review_task ALTER COLUMN review_kind SET NOT NULL;

-- 稳定的事项集合：新增事项必须走迁移，不在应用侧静默扩展。业务规则（如何判定首次发布）仍留在服务端。
ALTER TABLE review_task
    ADD CONSTRAINT ck_review_task_review_kind
        CHECK (review_kind IN ('FIRST_PUBLISH', 'VERSION_UPDATE', 'VISIBILITY_CHANGE',
                               'AVATAR_CHANGE', 'SUITE_PUBLISH'));

-- 滚动升级兼容：旧实例的 INSERT 只带 Legacy Skill 列，不会提供 review_kind。
-- 与 V50 补齐 subject_type 的触发器同一策略——新实例全部接管前由数据库按提交时点补齐；
-- 接管后应用写入总是显式赋值，触发器只兜底。触发器名按字母序排在 legacy_subject 之后执行。
CREATE OR REPLACE FUNCTION populate_review_task_kind_from_legacy()
RETURNS TRIGGER AS $$
BEGIN
    IF NEW.review_kind IS NULL THEN
        NEW.review_kind := CASE
            WHEN NEW.requested_visibility IS NOT NULL
                OR NEW.plugin_requested_visibility IS NOT NULL THEN 'VISIBILITY_CHANGE'
            WHEN NEW.subject_type = 'SUITE_VERSION' THEN 'SUITE_PUBLISH'
            WHEN NEW.subject_type = 'SKILL_METADATA' THEN 'AVATAR_CHANGE'
            WHEN COALESCE(NEW.subject_type, 'SKILL_VERSION') = 'SKILL_VERSION' AND EXISTS (
                SELECT 1 FROM skill_version previous
                WHERE previous.skill_id = COALESCE(NEW.subject_id, NEW.skill_id)
                  AND previous.id <> NEW.subject_version_id
                  AND previous.published_at IS NOT NULL
                  AND previous.published_at <= NEW.submitted_at
            ) THEN 'VERSION_UPDATE'
            WHEN NEW.subject_type = 'PLUGIN_VERSION' AND EXISTS (
                SELECT 1 FROM plugin_version previous
                WHERE previous.plugin_id = NEW.subject_id
                  AND previous.id <> NEW.subject_version_id
                  AND previous.published_at IS NOT NULL
                  AND previous.published_at <= NEW.submitted_at
            ) THEN 'VERSION_UPDATE'
            ELSE 'FIRST_PUBLISH'
        END;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_review_task_review_kind
    BEFORE INSERT ON review_task
    FOR EACH ROW
    EXECUTE FUNCTION populate_review_task_kind_from_legacy();

-- 审核中心按事项 + 状态筛选、按提交时间排序。
CREATE INDEX idx_review_task_kind_status
    ON review_task (review_kind, status, submitted_at DESC, id DESC);
