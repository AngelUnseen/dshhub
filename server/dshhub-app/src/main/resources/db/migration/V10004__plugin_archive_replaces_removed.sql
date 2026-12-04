-- V10004: 插件容器状态收敛为 ACTIVE / ARCHIVED，删除黑名单与软删
--
-- 模型对齐技能侧：
--   * status 只表达「在用 / 已归档」，上架进度不再落库（由 latest_version_id 与版本状态派生）；
--   * 下架与治理隐藏合并为同一个 hidden 布尔（技能侧同构）；
--   * 归档取代软删：禁止新版本与分发、元数据保留、包名继续占用（不再有「释放包名」）；
--   * 黑名单整体移除——封禁对象是包名而不是插件行，本期不再提供该能力。
--
-- 存量归并（幂等）：PENDING / LISTED → ACTIVE；HIDDEN / BLOCKED → ACTIVE + hidden=TRUE；
-- REMOVED → ARCHIVED（archived_* 承接 removed_*）。
--
-- 顺序要求：**必须先摘旧约束再改数据**。旧 ck_plugin_status 只允许
-- ('PENDING','LISTED','HIDDEN','BLOCKED','REMOVED')，先写 'ARCHIVED' 会被它当场拒绝。

-- 1. 归档字段
ALTER TABLE plugin ADD COLUMN archived_at TIMESTAMPTZ;
ALTER TABLE plugin ADD COLUMN archived_by VARCHAR(255);
ALTER TABLE plugin ADD COLUMN archive_reason VARCHAR(1000);

-- 2. 先摘旧约束（它们既引用即将删除的列，也锁死了旧的 status 取值域）
ALTER TABLE plugin DROP CONSTRAINT ck_plugin_status;
ALTER TABLE plugin DROP CONSTRAINT ck_plugin_block;
ALTER TABLE plugin DROP CONSTRAINT ck_plugin_blocked_status;
ALTER TABLE plugin DROP CONSTRAINT ck_plugin_removed_status;
ALTER TABLE plugin DROP CONSTRAINT ck_plugin_removed_fields;
ALTER TABLE plugin DROP CONSTRAINT ck_plugin_released_status;
ALTER TABLE plugin DROP CONSTRAINT ck_plugin_released_fields;

-- 3. 存量归并（约束已摘，此处可自由改 status）
-- COALESCE 兜底：万一历史行缺 removed_* 三件套，也要让 ck_plugin_archived_fields 成立，
-- 否则迁移会在第 4 步加约束时失败，把整个升级卡死在半途。
UPDATE plugin
   SET archived_at = COALESCE(removed_at, now()),
       archived_by = COALESCE(removed_by, 'system:migration'),
       archive_reason = COALESCE(remove_reason, 'migrated from status=REMOVED')
 WHERE status = 'REMOVED';

UPDATE plugin SET hidden = TRUE
 WHERE status IN ('HIDDEN', 'BLOCKED') AND hidden = FALSE;

UPDATE plugin SET status = 'ARCHIVED' WHERE status = 'REMOVED';
UPDATE plugin SET status = 'ACTIVE' WHERE status IN ('PENDING', 'LISTED', 'HIDDEN', 'BLOCKED');

-- 4. 新约束（放在归并之后：否则存量行会先撞上 ck_plugin_status）
ALTER TABLE plugin ADD CONSTRAINT ck_plugin_status CHECK (status IN ('ACTIVE', 'ARCHIVED'));
ALTER TABLE plugin ADD CONSTRAINT ck_plugin_archived_status
    CHECK (status <> 'ARCHIVED' OR archived_at IS NOT NULL);
ALTER TABLE plugin ADD CONSTRAINT ck_plugin_archived_fields CHECK (
    (archived_at IS NULL AND archived_by IS NULL AND archive_reason IS NULL)
    OR (archived_at IS NOT NULL AND archived_by IS NOT NULL AND archive_reason IS NOT NULL));

-- 5. 索引：包名/空间内 slug 永久唯一（归档行继续占位，不再有部分索引）
--
-- 前置校验（重要）：旧的部分唯一索引只约束 name_released_at IS NULL 的行，
-- 因此"墓碑行 + 被重新占用的同名行"可以并存；直接建全量唯一索引会以
-- "could not create unique index" 失败，错误信息还指不到是哪几行。
-- 这里先显式报出冲突清单，让运维合并/改名后重跑，而不是留下半截迁移。
DO $$
DECLARE
    duplicate_packages TEXT;
    duplicate_slugs    TEXT;
BEGIN
    SELECT string_agg(package_name || '×' || n, ', ')
      INTO duplicate_packages
      FROM (SELECT package_name, count(*) AS n FROM plugin GROUP BY package_name HAVING count(*) > 1) d;

    SELECT string_agg(namespace_id || '/' || slug || '×' || n, ', ')
      INTO duplicate_slugs
      FROM (SELECT namespace_id, slug, count(*) AS n
              FROM plugin GROUP BY namespace_id, slug HAVING count(*) > 1) d;

    IF duplicate_packages IS NOT NULL OR duplicate_slugs IS NOT NULL THEN
        RAISE EXCEPTION
            'V10004 中止：归档模型要求 package_name 与 (namespace_id, slug) 全量唯一，但存在历史墓碑重复。'
            '重复 package_name: %；重复 namespace/slug: %。'
            '请先人工决定保留哪一行（通常保留在用行、删除或改名墓碑行）后重跑迁移。',
            coalesce(duplicate_packages, '无'), coalesce(duplicate_slugs, '无');
    END IF;
END $$;

DROP INDEX uq_plugin_package_name_active;
CREATE UNIQUE INDEX uq_plugin_package_name ON plugin (package_name);

DROP INDEX uq_plugin_namespace_slug_active;
CREATE UNIQUE INDEX uq_plugin_namespace_slug ON plugin (namespace_id, slug);

DROP INDEX idx_plugin_owner_visible;
CREATE INDEX idx_plugin_owner_visible ON plugin (owner_id, updated_at DESC, id DESC)
    WHERE hidden = FALSE AND status <> 'ARCHIVED';

DROP INDEX idx_plugin_listed;
CREATE INDEX idx_plugin_listed ON plugin (updated_at DESC) WHERE latest_version_id IS NOT NULL;

-- 6. 删除列
ALTER TABLE plugin
    DROP COLUMN blocked_at,
    DROP COLUMN blocked_by,
    DROP COLUMN block_reason,
    DROP COLUMN removed_at,
    DROP COLUMN removed_by,
    DROP COLUMN remove_reason,
    DROP COLUMN name_released_at,
    DROP COLUMN name_released_by;

ALTER TABLE plugin ALTER COLUMN status SET DEFAULT 'ACTIVE';

COMMENT ON COLUMN plugin.status IS '容器治理状态：ACTIVE 在用 / ARCHIVED 归档；上架进度由 latest_version_id 派生，不落库';
COMMENT ON COLUMN plugin.hidden IS '隐藏（下架与治理隐藏同档）；true 时退出市场、索引与安装文档，status 保持 ACTIVE';
COMMENT ON COLUMN plugin.archived_at IS '归档时间；归档禁止新版本与分发，包名继续占用，可取消归档';
COMMENT ON COLUMN plugin.archive_reason IS '归档理由；status=ARCHIVED 时必填，与 archived_at/archived_by 三列同生同灭';
