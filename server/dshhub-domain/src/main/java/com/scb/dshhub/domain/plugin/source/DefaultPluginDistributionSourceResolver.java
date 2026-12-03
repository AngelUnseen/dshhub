package com.scb.dshhub.domain.plugin.source;

import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.PluginVersion;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 分发来源判定的唯一实现（design §8.1.1 判定顺序表）。
 *
 * <p>判定顺序<b>固定</b>：
 * <ol>
 *   <li>镜像里存在该 {@code name@version} → {@code Npm}；</li>
 *   <li>镜像返回<b>明确 404</b>（{@code PLUGIN_NPM_PACKAGE_NOT_FOUND}）→ {@code Git}；</li>
 *   <li>超时 / 5xx / 401 / 429 / 连接失败——任何"我不确定" → {@code Unavailable(reason)}，
 *       调用方必须让构建失败，<b>绝不降级</b>；</li>
 *   <li>404 且没有可用的 {@code git_url + git_commit} → {@code Unavailable("NO_ARTIFACT")}。</li>
 * </ol>
 *
 * <p>为什么抖动必须失败：降级会让同一个 {@code name@version} 在两次构建里给出两个不同的安装路径。
 * 第 41 代索引写 npm，第 42 代因为一次 502 改写成 git——用户装到的那份可能不是详情页承诺的那份，
 * 而 sha512 断言管不到"索引到底写了什么"这一层（{@code PRD §13} R13）。
 */
public class DefaultPluginDistributionSourceResolver implements PluginDistributionSourceResolver {

    /** 明确"包/版本不存在"的稳定码：只有它允许退到 git。 */
    public static final String NPM_PACKAGE_NOT_FOUND = "PLUGIN_NPM_PACKAGE_NOT_FOUND";

    /** 404 且无 git 落点。 */
    public static final String NO_ARTIFACT = "NO_ARTIFACT";

    /** registry 未配置时的原因码（fail closed，不猜公网 npm）。 */
    public static final String REGISTRY_NOT_CONFIGURED = "REGISTRY_NOT_CONFIGURED";

    private static final Pattern GIT_COMMIT = Pattern.compile("^[0-9a-f]{40}$");

    private final NpmRegistryPort npmRegistry;
    private final String registryUrl;

    public DefaultPluginDistributionSourceResolver(NpmRegistryPort npmRegistry, String registryUrl) {
        this.npmRegistry = Objects.requireNonNull(npmRegistry, "npmRegistry must not be null");
        String trimmed = registryUrl == null ? "" : registryUrl.trim();
        this.registryUrl = trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    @Override
    public DistributionSource resolve(String packageName, PluginVersion version, ProbeContext ctx) {
        Objects.requireNonNull(version, "version must not be null");
        Objects.requireNonNull(ctx, "probe context must not be null");
        if (packageName == null || packageName.isBlank()) {
            return new DistributionSource.Unavailable(ProbeContext.PACKAGE_NAME_MISSING);
        }
        // 记忆化键：name@version。同一版本可能被索引与详情页同时问，单次构建内只探一次。
        String key = packageName + "@" + version.getVersion();
        return ctx.computeIfAbsent(key, ignored -> probe(packageName, version));
    }

    private DistributionSource probe(String packageName, PluginVersion version) {
        if (registryUrl.isBlank()) {
            // 未配置 registry 是确定性事实（不是"不确定"），但同样不能猜：没有 npm 来源可用。
            return new DistributionSource.Unavailable(REGISTRY_NOT_CONFIGURED);
        }
        try {
            npmRegistry.resolveMetadata(packageName, version.getVersion());
            return new DistributionSource.Npm(registryUrl, packageName, version.getVersion());
        } catch (PluginApiException e) {
            if (NPM_PACKAGE_NOT_FOUND.equals(e.errorCode())) {
                return gitOrUnavailable(version);
            }
            // 超时 / 5xx / 401 / 429 / 连接失败 / 预发布-only：一律"不确定"，不许降级。
            return new DistributionSource.Unavailable(e.errorCode());
        } catch (RuntimeException e) {
            // 任何未归类的运行时异常（含 HTTP 客户端超时包装）同样是"我不确定"。
            return new DistributionSource.Unavailable(e.getClass().getSimpleName());
        }
    }

    private DistributionSource gitOrUnavailable(PluginVersion version) {
        String url = version.getGitUrl();
        String commit = version.getGitCommit();
        if (url != null && !url.isBlank() && commit != null && GIT_COMMIT.matcher(commit).matches()) {
            return new DistributionSource.Git(url.trim(), commit);
        }
        return new DistributionSource.Unavailable(NO_ARTIFACT);
    }

    /** 供告警 {@code detailJson} 使用的判定上下文（{@code name}/{@code version} 即可，不含凭据）。 */
    public Map<String, Object> probeDetail(String packageName, PluginVersion version) {
        return Map.of(
                "name", packageName == null ? "" : packageName,
                "version", version == null || version.getVersion() == null ? "" : version.getVersion(),
                "registryHost", registryUrl.isBlank() ? "" : registryUrl);
    }
}
