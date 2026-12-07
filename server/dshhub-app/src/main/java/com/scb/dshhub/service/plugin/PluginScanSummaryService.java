package com.scb.dshhub.service.plugin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.service.PluginNamespaceContext;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanReport;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportAccessPolicy;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityPolicy;
import com.scb.dshhub.dto.PluginScanReportResponse;
import com.scb.dshhub.dto.PluginScanSummaryResponse;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 扫描结论的两个读取面：匿名摘要（无披露）与治理侧完整报告（design §7.1、§7.2）。
 *
 * <p>为什么两面放在同一个服务里：
 * <ol>
 *   <li><b>"同一次扫描"</b>：两面读的是同一张 {@code plugin_scan_report} 表、同一套
 *       "最近一次成功"的挑选规则。分到两个服务里，规则迟早分叉——典型事故是
 *       匿名面挑了最近一次尝试（可能是 {@code FAILED}），治理面挑了最近一次成功，
 *       于是"用户看到能装、审核看到有红线"；</li>
 *   <li><b>判定规则一概不动</b>（{@code design §16} S26 尾句）：本类只做读取与投影，
 *       不重算裁决、不重算能力、不改 {@code PluginScanDecision} 的任何分支。</li>
 * </ol>
 *
 * <p>可见性口径与 {@code /dsh/*} 同侧：不可见一律 404，<b>不</b>泄漏"这个插件存在但你无权看"。
 * 这与详情页的 403 是两套语义（{@code PRD §8.4}、{@code design §13} #18），
 * 且 design 对该端点只声明了 200 / 404。
 */
@Service
public class PluginScanSummaryService {

    private static final Logger log = LoggerFactory.getLogger(PluginScanSummaryService.class);

    private final PluginRepository plugins;
    private final PluginVersionRepository versions;
    private final NamespaceRepository namespaces;
    private final PluginScanReportRepository scanReports;
    private final PluginNamespaceContexts namespaceContexts;
    private final ObjectMapper objectMapper;

    public PluginScanSummaryService(PluginRepository plugins,
                                    PluginVersionRepository versions,
                                    NamespaceRepository namespaces,
                                    PluginScanReportRepository scanReports,
                                    PluginNamespaceContexts namespaceContexts,
                                    ObjectMapper objectMapper) {
        this.plugins = Objects.requireNonNull(plugins, "plugins must not be null");
        this.versions = Objects.requireNonNull(versions, "versions must not be null");
        this.namespaces = Objects.requireNonNull(namespaces, "namespaces must not be null");
        this.scanReports = Objects.requireNonNull(scanReports, "scanReports must not be null");
        this.namespaceContexts = Objects.requireNonNull(namespaceContexts,
                "namespaceContexts must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
    }

    /**
     * 匿名面：某版本是否已有一次成功的扫描（{@code design §7.1}）。
     *
     * <p>四种失败全部收敛为 {@code NOT_FOUND}，一个字节都不区分：
     * 空间不存在 / 插件未上架 / 范围外用户 / 该版本不在可见历史里 / 没有成功报告。
     * 分开报错会让匿名调用方把 404 当成"存在但无报告"的探测信号。
     *
     * @param namespaceSlug 空间 slug
     * @param pluginSlug 插件 slug
     * @param version 精确版本号
     * @param userId 调用方用户 id；匿名传 {@code null}
     * @param namespaceRoles 调用方的 {@code namespaceId → role} 表
     * @param platformRoles 调用方的平台角色码
     * @return 命中即有 {@code SUCCEEDED}；未命中与不可见都是 {@code NOT_FOUND}
     */
    @Transactional(readOnly = true)
    public PluginQueryService.Lookup<PluginScanSummaryResponse> userSummary(String namespaceSlug,
                                                                          String pluginSlug,
                                                                          String version,
                                                                          String userId,
                                                                          Map<Long, NamespaceRole> namespaceRoles,
                                                                          Set<String> platformRoles) {
        Optional<Namespace> namespace = namespaces.findBySlug(namespaceSlug);
        if (namespace.isEmpty()) {
            return PluginQueryService.Lookup.notFound();
        }
        Optional<Plugin> plugin = findPublishedPlugin(namespace.get().getId(), pluginSlug);
        if (plugin.isEmpty()) {
            return PluginQueryService.Lookup.notFound();
        }
        PluginNamespaceContext context = namespaceContexts.contextOf(namespace.get());
        boolean canView = PluginVisibilityPolicy.evaluate(plugin.get(), context,
                userId, namespaceRoles, platformRoles).canView();
        if (!canView) {
            return PluginQueryService.Lookup.notFound();
        }
        Optional<PluginVersion> target = findVisibleVersion(plugin.get().getId(), version);
        if (target.isEmpty()) {
            // 待审 / 上架中 / 已删除的版本对用户不存在：不能借这个端点探测"这个版本在流程里的位置"。
            return PluginQueryService.Lookup.notFound();
        }
        if (scanReports.findLatestSucceededByVersionId(target.get().getId()).isEmpty()) {
            return PluginQueryService.Lookup.notFound();
        }
        return PluginQueryService.Lookup.found(PluginScanSummaryResponse.succeeded());
    }

    /**
     * 治理面：完整报告与证据（{@code design §7.2}）。
     *
     * <p>三态显式返回而不是抛异常：404（不存在）与 403（存在但无权）在治理页是两个不同的引导，
     * 合并成一个"错误"会让审核人以为是报告丢了。
     *
     * @param reportId 报告 id
     * @param userId 当前用户 id
     * @param namespaceRoles 当前用户的 {@code namespaceId → role} 表
     * @param platformRoles 当前用户平台角色集合
     * @return 完整证据；不存在 {@code NOT_FOUND}、无权 {@code FORBIDDEN}
     */
    @Transactional(readOnly = true)
    public PluginQueryService.Lookup<PluginScanReportResponse> governanceReport(Long reportId,
                                                                               String userId,
                                                                               Map<Long, NamespaceRole> namespaceRoles,
                                                                               Set<String> platformRoles) {
        if (reportId == null) {
            return PluginQueryService.Lookup.notFound();
        }
        Optional<PluginScanReport> report = scanReports.findById(reportId);
        if (report.isEmpty()) {
            return PluginQueryService.Lookup.notFound();
        }
        PluginScanReport row = report.get();
        PluginVersion version = row.getPluginVersionId() == null ? null
                : versions.findById(row.getPluginVersionId()).orElse(null);
        Plugin plugin = version == null ? null : plugins.findById(version.getPluginId()).orElse(null);
        if (plugin == null) {
            return PluginQueryService.Lookup.notFound();
        }
        // 报告可读性只关心「是不是某个空间的成员」，与角色名无关，所以这里摊平成 id 集合。
        if (!PluginScanReportAccessPolicy.canRead(plugin.getNamespaceId(), version.getCreatedBy(), userId,
                namespaceRoles == null ? Set.of() : namespaceRoles.keySet(), platformRoles)) {
            return PluginQueryService.Lookup.forbidden();
        }
        return PluginQueryService.Lookup.found(toResponse(row));
    }

    /** Reads a version's latest successful report for its current owner or namespace administrators. */
    @Transactional(readOnly = true)
    public PluginQueryService.Lookup<PluginScanReportResponse> managementReport(
            String namespaceSlug, String slug, String version,
            String userId, Map<Long, NamespaceRole> namespaceRoles, Set<String> platformRoles) {
        var namespace = namespaces.findBySlug(namespaceSlug);
        if (namespace.isEmpty()) return PluginQueryService.Lookup.notFound();
        var plugin = plugins.findByNamespaceIdAndSlug(namespace.get().getId(), slug);
        if (plugin.isEmpty()) return PluginQueryService.Lookup.notFound();
        if (!com.scb.dshhub.domain.plugin.service.PluginLabelService.canManage(
                plugin.get(), userId, namespaceRoles, platformRoles)) {
            return PluginQueryService.Lookup.forbidden();
        }
        return versions.findByPluginIdAndVersion(plugin.get().getId(), version)
                .flatMap(row -> scanReports.findLatestSucceededByVersionId(row.getId()))
                .map(report -> PluginQueryService.Lookup.found(toResponse(report)))
                .orElseGet(PluginQueryService.Lookup::notFound);
    }

    /**
     * 该插件下用户可见的版本：{@code PUBLISHED}（可安装）与 {@code YANKED}（版本历史里仍在）。
     *
     * <p>不含未上架版本（{@code UPLOADED} / 待审 / 上架中）：这些状态的存在与否是治理信息，
     * 让匿名端点能区分就等于泄漏审核进度。
     */
    private Optional<PluginVersion> findVisibleVersion(Long pluginId, String version) {
        if (version == null || version.isBlank()) {
            return Optional.empty();
        }
        List<PluginVersion> history = versions.findByPluginId(pluginId);
        return history.stream()
                .filter(candidate -> candidate.getStatus() == PluginVersionStatus.PUBLISHED
                        || candidate.getStatus() == PluginVersionStatus.YANKED)
                .filter(candidate -> version.equals(candidate.getVersion()))
                .findFirst();
    }

    private Optional<Plugin> findPublishedPlugin(Long namespaceId, String pluginSlug) {
        return plugins.findByNamespaceIdAndSlug(namespaceId, pluginSlug)
                .filter(Plugin::isPublished);
    }

    private PluginScanReportResponse toResponse(PluginScanReport report) {
        PluginScanVerdict verdict = report.getVerdict();
        return new PluginScanReportResponse(
                report.getId(),
                report.getPluginVersionId(),
                report.getAttemptNo(),
                report.getStatus().name(),
                verdict == null ? null : verdict.dbValue(),
                readJson(report.getCapabilities(), report.getId(), "capabilities"),
                readJson(report.getRedLineCodes(), report.getId(), "red_line_codes"),
                readJson(report.getSummary(), report.getId(), "summary"),
                readJson(report.getReport(), report.getId(), "report"),
                report.isReportTruncated(),
                report.getToolVersion(),
                report.getSchemaVersion(),
                report.getFingerprint(),
                report.getTarballSha512(),
                report.getDurationMs(),
                report.getErrorMessage(),
                report.getCreatedAt());
    }

    /**
     * JSON 列转节点；坏数据只降级该字段，不让整份报告 500。
     *
     * <p>为什么降级而不是抛错：这份报告是审核人的证据面，一个列解析不出来就整页 500，
     * 会让"复核一个可疑包"变成"去数据库里翻"。降级成 {@code null} 并记 warn，
     * 审核人至少还能看到其余证据与失败原因。
     */
    private JsonNode readJson(String raw, Long reportId, String column) {
        if (raw == null || raw.isBlank()) {
            return NullNode.getInstance();
        }
        try {
            return objectMapper.readTree(raw);
        } catch (Exception e) {
            log.warn("Plugin scan report {} has unparsable {} column; returning null node",
                    reportId, column);
            return NullNode.getInstance();
        }
    }
}
