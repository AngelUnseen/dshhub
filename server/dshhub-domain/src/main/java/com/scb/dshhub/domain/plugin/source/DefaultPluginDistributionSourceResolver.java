package com.scb.dshhub.domain.plugin.source;

import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;

import java.util.Map;
import java.util.Objects;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 分发来源判定的唯一实现（design §8.1.1 判定顺序表）。
 *
 * <p>判定顺序<b>固定</b>：
 * <ol>
 *   <li>registry 未配置 → {@code Unavailable("REGISTRY_NOT_CONFIGURED")}：不猜默认值、不静默
 *       降级到公网 npm；</li>
 *   <li>该版本在本地库中不是 {@code PUBLISHED} → {@code Unavailable("NOT_PUBLISHED")}；</li>
 *   <li>其余 → {@code Npm(registryUrl)}。</li>
 * </ol>
 *
 * <p>{@code registryUrl} 是公开读入口（Nexus {@code npm-group}，聚合托管包与公共 npm 代理），
 * 只用于生成安装提示与索引地址；平台代发走独立写入口 {@code publish-url}（{@code npm-hosted}），
 * 不参与分发来源判定。
 *
 * <p><b>判据只看本地库，不再读 registry</b>（2026-12-14 变更）。原实现向
 * {@code GET {registry}/{name}/{version}} 要一个"存在"的答案，但私服配了
 * {@code proxy: taobao}——本地没有的包会回源公共 npm，于是"上游有同名同版本"被当成
 * "平台可分发"：一个从未在本实例发布过的包也能进索引、详情页给出安装命令，而字节来自公网。
 * 判据被代理污染之后，外部可用性还会反过来决定详情页有没有安装入口（2s 预算、不许降级）。
 *
 * <p>本地库为什么够：能走到这里的版本已被调用方过滤为 {@code PUBLISHED}
 * （{@code PluginQueryService#assertVersionReadable}、{@code PluginIndexQueryRepository}），
 * 而 {@code PUBLISHED} 是代发 worker 成功之后写入的（409 那条路还额外比对过 integrity）。
 * 也就是说"本地已上架"本身就记录了"代发成功"这个事实，再问一次 registry 属于重复验证，
 * 而验证源恰好不可信。
 *
 * <p>已知代价：私服被清库或换环境时，索引与详情页仍会指向一个取不到的地址。这一点由
 * "代发失败即不上架"兜住；若要做落地巡检，应另起任务，不要把判据搬回读路径。
 */
@Component
public class DefaultPluginDistributionSourceResolver implements PluginDistributionSourceResolver {

    /**
     * 本地库里该版本还没到 {@code PUBLISHED}：代发未完成或已下架，不可分发。
     */
    public static final String NOT_PUBLISHED = "NOT_PUBLISHED";

    /**
     * registry 未配置时的原因码（fail closed，不猜公网 npm）。
     */
    public static final String REGISTRY_NOT_CONFIGURED = "REGISTRY_NOT_CONFIGURED";

    private final String registryUrl;

    public DefaultPluginDistributionSourceResolver(
            @Value("${dshhub.plugin.npm.registry-url:}") String registryUrl) {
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
        // 记忆化键：name@version。同一版本可能被索引与详情页同时问，单次构建内只算一次。
        String key = packageName + "@" + version.getVersion();
        return ctx.computeIfAbsent(key, ignored -> resolveLocally(packageName, version));
    }

    private DistributionSource resolveLocally(String packageName, PluginVersion version) {
        if (registryUrl.isBlank()) {
            // 未配置 registry 是确定性事实（不是"不确定"），但同样不能猜：没有 npm 来源可用。
            return new DistributionSource.Unavailable(REGISTRY_NOT_CONFIGURED);
        }
        if (version.getStatus() != PluginVersionStatus.PUBLISHED) {
            // 以本地库为准：没上架就没有可安装的东西，与 registry 上恰好有什么无关。
            return new DistributionSource.Unavailable(NOT_PUBLISHED);
        }
        return new DistributionSource.Npm(registryUrl, packageName, version.getVersion());
    }

    /**
     * 供告警 {@code detailJson} 使用的判定上下文（{@code name}/{@code version} 即可，不含凭据）。
     */
    public Map<String, Object> probeDetail(String packageName, PluginVersion version) {
        return Map.of(
                "name", packageName == null ? "" : packageName,
                "version", version == null || version.getVersion() == null ? "" : version.getVersion(),
                "registryHost", registryUrl.isBlank() ? "" : registryUrl);
    }
}
