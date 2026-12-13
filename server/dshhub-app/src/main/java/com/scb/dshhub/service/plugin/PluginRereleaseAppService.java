package com.scb.dshhub.service.plugin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginFile;
import com.scb.dshhub.domain.plugin.PluginFileRepository;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.service.PluginGovernanceService;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.validation.PluginPackageValidator;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 重新发布的编排：校验 → 按文件行重建包 → 改清单版本 → 走与首次发布同一条受理流水线 → 审计。
 *
 * <p>与技能侧 {@code SkillPublishService#rereleasePublishedVersion} 逐行同构：
 * 从<b>成员文件行</b>读回内容（不是从整包 tarball 解包），只改写清单里的版本号，然后交给
 * {@link PluginPackageIntakeService} + {@link PluginVersionAcceptService}——即 {@code POST /publish}
 * 走的那条路径。因此重发不会得到与首次发布不同的校验、警告确认、状态机与扫描结论。
 *
 * <p>为什么重建要产出一条新的版本：内容变了（版本号是包内容的一部分），已扫过的字节不再是被分发
 * 的字节，必须按新版本重扫、重审。创建 {@code DRAFT} 版本即是派发：版本扫描 worker 只认
 * {@code plugin_version} 的到期行，不需要、也不允许再写一条提交单。
 */
@Service
public class PluginRereleaseAppService {

    private static final String PACKAGE_JSON = "package.json";

    private final PluginGovernanceService pluginGovernanceService;
    private final PluginVersionRepository pluginVersionRepository;
    private final PluginFileRepository pluginFileRepository;
    private final NamespaceRepository namespaceRepository;
    private final ObjectStorageService objectStorageService;
    private final PluginPackageIntakeService intake;
    private final PluginVersionAcceptService acceptService;
    private final PluginPackageValidator packageValidator;
    private final ObjectMapper objectMapper;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;
    private final com.scb.dshhub.infra.plugin.archive.TarGzPackageReader tarballReader;
    private final com.scb.dshhub.domain.plugin.validation.ArchiveLimits archiveLimits;

    public PluginRereleaseAppService(PluginGovernanceService pluginGovernanceService,
                                     PluginVersionRepository pluginVersionRepository,
                                     PluginFileRepository pluginFileRepository,
                                     NamespaceRepository namespaceRepository,
                                     ObjectStorageService objectStorageService,
                                     PluginPackageIntakeService intake,
                                     PluginVersionAcceptService acceptService,
                                     PluginPackageValidator packageValidator,
                                     ObjectMapper objectMapper,
                                     AuditLogService auditLogService,
                                     RequestIdAccessor requestIdAccessor,
                                     com.scb.dshhub.infra.plugin.archive.TarGzPackageReader tarballReader,
                                     com.scb.dshhub.domain.plugin.validation.ArchiveLimits archiveLimits) {
        this.pluginGovernanceService = pluginGovernanceService;
        this.pluginVersionRepository = pluginVersionRepository;
        this.pluginFileRepository = pluginFileRepository;
        this.namespaceRepository = namespaceRepository;
        this.objectStorageService = objectStorageService;
        this.intake = intake;
        this.acceptService = acceptService;
        this.packageValidator = packageValidator;
        this.objectMapper = objectMapper;
        this.auditLogService = auditLogService;
        this.requestIdAccessor = requestIdAccessor;
        this.tarballReader = tarballReader;
        this.archiveLimits = archiveLimits;
    }

    /**
     * 复制已上架版本的内容，生成一条待扫描的新版本。
     *
     * @param confirmWarnings 用户已确认的警告码；未确认的警告与发布接口同一套 400 协议
     * @return 新建的版本行：调用方据它给出 {@code versionId} 与状态
     */
    @Transactional
    public PluginVersion rerelease(Plugin plugin,
                                   PluginVersion source,
                                   String targetVersion,
                                   String actorUserId,
                                   Map<Long, NamespaceRole> userNamespaceRoles,
                                   boolean confirmWarnings,
                                   AuditRequestContext auditContext) {
        pluginGovernanceService.assertCanManageLifecycle(plugin, actorUserId, userNamespaceRoles);
        if (plugin.getStatus() == PluginStatus.ARCHIVED) {
            throw new DomainConflictException("PLUGIN_STATUS_CONFLICT", plugin.getStatus());
        }
        String target = targetVersion == null ? "" : targetVersion.trim();
        if (target.isEmpty()) {
            throw new DomainBadRequestException("error.badRequest");
        }
        if (source.getStatus() != PluginVersionStatus.PUBLISHED) {
            throw new DomainBadRequestException("plugin.error.versionNotPublished", source.getVersion());
        }
        if (!source.getSubmissionSource().requiresPublication()) {
            throw new DomainBadRequestException("plugin.error.rereleaseUnsupportedSource",
                    source.getSourceType().dbValue());
        }
        if (target.equals(source.getVersion())
                || pluginVersionRepository.findByPluginIdAndVersion(plugin.getId(), target).isPresent()) {
            throw new DomainBadRequestException("plugin.error.versionExists", target);
        }

        // 1. 与技能侧 rebuildEntriesForRerelease 同形：逐文件读回、只改清单版本号。
        List<PackageEntry> entries = rebuildEntries(source, target);

        // 2. 与首次受理同一条解析：清单 → 图标 → README → 规范化 tarball → sha512。
        //    submissionSource 继承源版本（「最初从哪来」），source 恒为 ZIP（字节已在本站，走代发）。
        PluginPackageIntakeService.Prepared prepared =
                intake.prepare(entries, PluginSubmitSource.ZIP, source.getSubmissionSource());

        // 3. 与发布接口同一套内容校验与警告确认：预览能过的东西重发也不会被另一套规则拒绝。
        packageValidator.requireValid(prepared.entries(), prepared.metadata());
        assertWarningsConfirmed(prepared.warnings(), confirmWarnings);

        // 4. 与首次发布同一条受理流水线：建版本 → 写整包与逐文件 → 审核/直发 → 触发扫描。
        //    来源明确声明为 RERELEASE：读回的是本站已有版本的制品，永远不重建。
        Namespace namespace = namespaceOf(plugin);
        PluginSubmitAccepted accepted = acceptService.accept(
                prepared, command(prepared, plugin, namespace, target, source), namespace,
                plugin.getVisibility(), actorUserId, false, null, auditContext,
                com.scb.dshhub.domain.plugin.build.PluginBuildDecision.decide(
                        com.scb.dshhub.domain.plugin.build.PackageOrigin.RERELEASE,
                        prepared.entries(), prepared.metadata(), false, packageValidator));
        PluginVersion rereleased = pluginVersionRepository.findById(accepted.versionId())
                .orElseThrow(() -> new DomainNotFoundException("plugin.error.versionNotFound"));
        // 重新发布是同一份内容的再次上架，说明跟随源版本——与技能侧复制 changelog 同口径。
        rereleased.setChangelog(source.getChangelog());
        pluginVersionRepository.save(rereleased);

        auditLogService.record(actorUserId, "RERELEASE_PLUGIN_VERSION", "PLUGIN_VERSION", rereleased.getId(),
                requestIdAccessor.current(), auditContext.clientIp(), auditContext.userAgent(),
                AuditDetail.builder().put("sourceVersion", source.getVersion()).put("targetVersion", target)
                        .put("sourceVersionId", source.getId()).build());
        return rereleased;
    }

    /**
     * 读回源版本的包内容，只改写清单里的 {@code version}。
     *
     * <p><b>优先读整包，不读逐文件行</b>：服务端构建后，{@code plugin_file} 里存的是作者的<b>源码</b>，
     * 真正的产物只在 {@code tarball_key} 指向的整包里。按行重建会把源码树当成产物重发，
     * 装出来的包没有 {@code lib/index.js}。只有整包已被清理（保留期到期）的历史版本才回退到行。
     *
     * <p>清单定位走 {@link PackageEntries#findRootFile}：兼容「根目录直放」与「多一层顶层目录」，
     * 与受理、预览、物化三处同一套规则，不会因为存量包的打包习惯不同而报清单缺失。
     */
    private List<PackageEntry> rebuildEntries(PluginVersion source, String targetVersion) {
        List<PackageEntry> entries = source.getTarballKey() != null
                ? readTarballEntries(source)
                : readStoredEntries(source.getId());
        PackageEntry manifest = PackageEntries.findRootFile(entries, PACKAGE_JSON)
                .orElseThrow(() -> new DomainConflictException("plugin.error.stagedPackagePurged"));
        byte[] rewritten = rewriteVersion(manifest.content(), targetVersion);
        for (int index = 0; index < entries.size(); index++) {
            PackageEntry entry = entries.get(index);
            if (entry.path().equals(manifest.path())) {
                entries.set(index, new PackageEntry(entry.path(), rewritten, rewritten.length,
                        entry.contentType()));
                break;
            }
        }
        return entries;
    }

    /** 整包读取：字节与 {@code plugin_version.sha512} 同源，也就是真正会被分发的那些字节。 */
    private List<PackageEntry> readTarballEntries(PluginVersion source) {
        try (InputStream stream = objectStorageService.getObject(source.getTarballKey())) {
            return tarballReader.read(stream, archiveLimits);
        } catch (IOException failure) {
            throw new IllegalStateException("failed to read the stored plugin package", failure);
        }
    }

    /** 行内回退：只有 {@code tarball_key} 已被清理的版本才会走到这里。 */
    private List<PackageEntry> readStoredEntries(Long versionId) {
        List<PluginFile> files = pluginFileRepository.findByVersionId(versionId).stream()
                .sorted(Comparator.comparing(PluginFile::getFilePath))
                .toList();
        if (files.isEmpty()) {
            throw new DomainConflictException("plugin.error.stagedPackagePurged");
        }
        List<PackageEntry> entries = new ArrayList<>(files.size());
        for (PluginFile file : files) {
            byte[] content = readObject(file);
            entries.add(new PackageEntry(file.getFilePath(), content, content.length,
                    file.getContentType() == null
                            ? PackageEntries.contentTypeOf(file.getFilePath())
                            : file.getContentType()));
        }
        return entries;
    }

    /** 只动 {@code version} 一个字段：其余键与取值保持包内原样。 */
    private byte[] rewriteVersion(byte[] manifest, String targetVersion) {
        try {
            if (!(objectMapper.readTree(manifest) instanceof ObjectNode manifestObject)) {
                throw new DomainBadRequestException("error.plugin.publish.package.invalid",
                        "package.json must be a JSON object");
            }
            manifestObject.put("version", targetVersion);
            return objectMapper.writeValueAsBytes(manifestObject);
        } catch (IOException invalid) {
            throw new DomainBadRequestException("error.plugin.publish.package.invalid",
                    "package.json is not valid JSON");
        }
    }

    private byte[] readObject(PluginFile file) {
        try (InputStream stream = objectStorageService.getObject(file.getStorageKey())) {
            return stream.readAllBytes();
        } catch (IOException e) {
            throw new IllegalStateException("failed to read the stored package file", e);
        }
    }

    /** 展示三项继承源版本快照：重发是「同一份内容再上一次架」，不该把后来改的标题叠进去。 */
    private PluginPublishCommand command(PluginPackageIntakeService.Prepared prepared, Plugin plugin,
                                         Namespace namespace, String targetVersion, PluginVersion source) {
        JsonNode snapshot = snapshotOf(source);
        return new PluginPublishCommand(
                namespace.getSlug(), "zip", targetVersion + ".tgz", prepared.tarball(), null,
                plugin.getVisibility().name(), List.of(),
                text(snapshot, "displayNameOverride", PluginMetadata.MAX_DISPLAY_NAME_LENGTH),
                text(snapshot, "shortDescriptionOverride", PluginMetadata.MAX_SHORT_DESCRIPTION_LENGTH),
                text(snapshot, "overviewOverride", PluginMetadata.MAX_OVERVIEW_LENGTH),
                PluginPublishCommand.AvatarAction.KEEP, null);
    }

    private JsonNode snapshotOf(PluginVersion source) {
        String json = source.getParsedMetadataJson();
        if (json == null || json.isBlank()) {
            return objectMapper.createObjectNode();
        }
        try {
            return objectMapper.readTree(json);
        } catch (IOException invalid) {
            return objectMapper.createObjectNode();
        }
    }

    /**
     * 取快照里的展示字段；超长的丢弃而不是让整个重发失败——与技能侧
     * {@code displayNameOverrideForRerelease} 同一条「历史快照不该阻塞重发」的取舍。
     */
    private static String text(JsonNode node, String field, int limit) {
        JsonNode value = node.path(field);
        if (!value.isTextual()) {
            return null;
        }
        String text = value.textValue();
        return text.isBlank() || text.strip().length() > limit ? null : text;
    }

    private Namespace namespaceOf(Plugin plugin) {
        return namespaceRepository.findById(plugin.getNamespaceId())
                .orElseThrow(() -> new DomainNotFoundException("error.namespace.notFound"));
    }

    /** 与发布接口同一条协议：存在未确认的警告就 400，由前端弹出确认清单。 */
    private static void assertWarningsConfirmed(List<String> warnings, boolean confirmed) {
        if (warnings.isEmpty() || confirmed) {
            return;
        }
        throw new DomainBadRequestException("error.plugin.publish.precheck.confirmRequired",
                "PLUGIN_PREVIEW_WARNINGS_UNCONFIRMED", Map.of("unconfirmed", warnings));
    }
}
