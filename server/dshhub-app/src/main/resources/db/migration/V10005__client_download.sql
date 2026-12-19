-- DSH 客户端下载：平台表 + 安装包表。
--
-- 平台是数据而不是前端枚举：后台可以新建「Windows 7」「方德」这类条目，首页下拉直接渲染。
-- 排序由服务端独占（新建追加到末尾，上下移动整表重排成 0..n-1），所以这里只有 sort_order
-- 一列、不建唯一索引——交换相邻两行时中间态必然重复，唯一约束会把正常操作判成冲突。
--
-- 页面只暴露「每个平台当前上架的那一个包」，这条规则由部分唯一索引在数据库里兜底：
-- 服务层上架新版本时先下架旧版本，并发写入若绕过服务层也会被索引拦住，不会出现一个平台
-- 两个可下载版本。历史版本保留在表里（published = false），供后台审计与回滚。
CREATE TABLE client_platform (
    id           VARCHAR(32) PRIMARY KEY,
    label        VARCHAR(64)  NOT NULL,
    requirement  VARCHAR(128) NOT NULL,
    sort_order   INT          NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    created_by   VARCHAR(128),
    updated_by   VARCHAR(128)
);

COMMENT ON TABLE client_platform IS 'DSH 客户端平台（Windows / Windows 7 / 方德等），首页下载下拉的数据源';
COMMENT ON COLUMN client_platform.id IS '稳定标识，后台创建后不可改；参与对象存储路径与前端 key';
COMMENT ON COLUMN client_platform.requirement IS '下拉第二行的系统要求灰字，例如「Windows 7 或更高版本」';
COMMENT ON COLUMN client_platform.sort_order IS '展示顺序，服务端整表维护为 0..n-1';

CREATE INDEX idx_client_platform_sort_order ON client_platform (sort_order, id);

CREATE TABLE client_download (
    id             BIGSERIAL PRIMARY KEY,
    platform_id    VARCHAR(32)  NOT NULL REFERENCES client_platform (id) ON DELETE RESTRICT,
    version        VARCHAR(64)  NOT NULL,
    file_name      VARCHAR(255) NOT NULL,
    object_key     VARCHAR(512) NOT NULL,
    content_type   VARCHAR(128) NOT NULL DEFAULT 'application/octet-stream',
    size_bytes     BIGINT       NOT NULL,
    sha256         VARCHAR(64),
    release_notes  TEXT,
    published      BOOLEAN      NOT NULL DEFAULT FALSE,
    download_count BIGINT       NOT NULL DEFAULT 0,
    released_at    DATE         NOT NULL,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    created_by     VARCHAR(128),
    CONSTRAINT uq_client_download_version UNIQUE (platform_id, version),
    CONSTRAINT ck_client_download_size CHECK (size_bytes > 0)
);

COMMENT ON TABLE client_download IS 'DSH 客户端安装包；published = true 的那一条即首页对外提供的最新版本';
COMMENT ON COLUMN client_download.object_key IS '对象存储 key，下载时走预签名或流式回退';
COMMENT ON COLUMN client_download.released_at IS '发布日期，与上架状态正交：可以先上传后择日上架';
COMMENT ON COLUMN client_download.download_count IS '公共下载端点命中次数，只增不减';

-- 一个平台最多一个上架版本。删除平台被外键 RESTRICT 拦住（先清包再删平台）。
CREATE UNIQUE INDEX uq_client_download_live ON client_download (platform_id) WHERE published;

CREATE INDEX idx_client_download_platform ON client_download (platform_id, released_at DESC, id DESC);
