package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;

/**
 * 一次发布请求携带的包来源。
 *
 * <p>与技能侧的 multipart 入参同形：{@code zip} 读文件字节，{@code git} 读仓库地址，
 * 两者互斥。这里刻意<b>不</b>携带包坐标（包名 / 版本 / 指纹），它们由解析结果决定，
 * 客户端夹带也进不到命令对象里。
 *
 * @param source           提交来源，只可能是 {@link PluginSubmitSource#ZIP} 或 {@link PluginSubmitSource#GIT}
 * @param originalFilename 上传文件名，仅用于日志与错误上下文
 * @param bytes            上传的 tarball 字节（{@code npm pack} 产物）；git 来源为 {@code null}
 * @param gitUrl           仓库地址；上传来源为 {@code null}
 */
public record PluginPackageCommand(PluginSubmitSource source,
                                   String originalFilename,
                                   byte[] bytes,
                                   String gitUrl) {

    public static PluginPackageCommand zip(String originalFilename, byte[] bytes) {
        return new PluginPackageCommand(PluginSubmitSource.ZIP, originalFilename, bytes, null);
    }

    public static PluginPackageCommand git(String gitUrl) {
        return new PluginPackageCommand(PluginSubmitSource.GIT, null, null, gitUrl);
    }

    /** 空来源直接 400：不猜用户想传哪个。 */
    public boolean isBlank() {
        return switch (source) {
            case ZIP -> bytes == null || bytes.length == 0;
            case GIT -> gitUrl == null || gitUrl.isBlank();
            default -> true;
        };
    }

    public boolean isGit() {
        return source == PluginSubmitSource.GIT;
    }

    /**
     * 解析来源类型：只认 {@code zip} / {@code git}，其余一律 400。
     *
     * <p>{@code folder} 是历史值：插件页已不提供「选文件夹」（打包进去的 lockfile 会被判成
     * 源码树），上传来源只剩「传一个 tarball」，值仍叫 {@code zip}。
     * {@code npm} 是历史来源，不再由本入口受理。
     */
    public static PluginSubmitSource parseSourceType(String raw) {
        if (raw == null) {
            throw new DomainBadRequestException("error.badRequest");
        }
        String normalized = raw.trim();
        if ("zip".equalsIgnoreCase(normalized)) {
            return PluginSubmitSource.ZIP;
        }
        if ("git".equalsIgnoreCase(normalized)) {
            return PluginSubmitSource.GIT;
        }
        throw new DomainBadRequestException("error.badRequest");
    }
}
