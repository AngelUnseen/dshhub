package com.iflytek.dshhub.service.plugin;

import com.iflytek.dshhub.domain.plugin.PluginIndexEntry;
import com.iflytek.dshhub.domain.plugin.PluginIndexVersionRow;
import com.iflytek.dshhub.domain.plugin.PluginInstallDocRenderer;
import com.iflytek.dshhub.domain.plugin.PluginPublicUrlBuilder;
import com.iflytek.dshhub.repository.PluginIndexQueryRepository;
import com.iflytek.dshhub.service.SitePresentationService;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 安装文档渲染（design §4.5）。
 *
 * <p>两条实现选择及其理由：
 * <ol>
 *   <li><b>实时渲染、不物化</b>：物化会引入第二份需要重建的产物，重建失败时会出现
 *       "索引指向 A 版本、文档说 B 版本"的不一致；</li>
 *   <li><b>版本解析与可见性都委派给 {@link PluginQueryService}</b>：唯一判定入口已经在那里，
 *       本类只做"取模板 + 填值"，不重新判状态、不重新判可见性。</li>
 * </ol>
 *
 * <p>{@code /dsh/install/index.md} 只列前 50 个插件（超出指向站点 URL）——文档不能随索引线性膨胀。
 */
@Service
public class PluginInstallDocService {

    /** 索引文档最多列出的插件数（design §4.5）。 */
    public static final int INDEX_DOC_LIMIT = 50;

    private final PluginQueryService queryService;
    private final PluginIndexQueryRepository queryRepository;
    private final PluginInstallDocRenderer renderer;
    private final PluginPublicUrlBuilder urls;
    private final SitePresentationService sitePresentation;

    public PluginInstallDocService(PluginQueryService queryService,
                                   PluginIndexQueryRepository queryRepository,
                                   PluginInstallDocRenderer renderer,
                                   PluginPublicUrlBuilder urls,
                                   SitePresentationService sitePresentation) {
        this.queryService = Objects.requireNonNull(queryService, "queryService must not be null");
        this.queryRepository = Objects.requireNonNull(queryRepository, "queryRepository must not be null");
        this.renderer = Objects.requireNonNull(renderer, "renderer must not be null");
        this.urls = Objects.requireNonNull(urls, "urls must not be null");
        this.sitePresentation = Objects.requireNonNull(sitePresentation, "sitePresentation must not be null");
    }

    /**
     * 单个插件的安装文档。
     *
     * @param namespaceSlug 空间 slug
     * @param pluginSlug 插件 slug
     * @param version 精确版本；为空表示"最新 {@code LISTED}"（旧路径别名，直接 200 不重定向）
     * @return 文档；不存在 / 未上架 / 私有空间 / 来源不可判定一律为空（调用方 404）
     */
    @Transactional(readOnly = true)
    public Optional<String> renderInstallDoc(String namespaceSlug, String pluginSlug, String version) {
        PluginQueryService.Lookup<PluginQueryService.InstallTarget> lookup =
                queryService.findInstallTarget(namespaceSlug, pluginSlug, version);
        if (!lookup.isFound()) {
            // 不存在 / 未上架 / 私有空间 / 来源不可判定：统一 404，且绝不重定向。
            return Optional.empty();
        }
        PluginQueryService.InstallTarget target = lookup.value();
        PluginInstallDocRenderer.InstallDoc doc = new PluginInstallDocRenderer.InstallDoc(
                siteName(),
                target.namespaceSlug(),
                target.plugin().getSlug(),
                target.plugin().getPackageName(),
                target.version().getVersion(),
                target.version().getEnginesDsh(),
                target.source(),
                urls.installDocUrl(target.namespaceSlug(), target.plugin().getSlug(),
                        target.version().getVersion()),
                urls.detailUrl(target.namespaceSlug(), target.plugin().getSlug()));
        return Optional.of(renderer.render(doc));
    }

    @Transactional(readOnly = true)
    public boolean isPublicIcon(String objectKey) {
        return queryRepository.isPublicIcon(objectKey);
    }

    /** {@code /dsh/install/index.md}：全站安装索引（前 50 个插件）。 */
    @Transactional(readOnly = true)
    public String renderIndexDoc() {
        PluginIndexQueryRepository.IndexRows rows = queryRepository.loadIndexablePlugins(INDEX_DOC_LIMIT);
        List<PluginInstallDocRenderer.InstallDocEntry> entries = new ArrayList<>(rows.entries().size());
        for (PluginIndexEntry entry : rows.entries()) {
            if (entry.versions().isEmpty()) {
                continue;
            }
            PluginIndexVersionRow latest = entry.versions().get(0);
            entries.add(new PluginInstallDocRenderer.InstallDocEntry(
                    entry.packageName(),
                    latest.version().getVersion(),
                    urls.detailUrl(entry.namespaceSlug(), entry.plugin().getSlug())));
        }
        return renderer.renderIndex(siteName(), urls.marketUrl(), entries, INDEX_DOC_LIMIT);
    }

    private String siteName() {
        String configured = sitePresentation.current().settings().siteName();
        return configured == null || configured.isBlank() ? "DSHHub" : configured.trim();
    }
}
