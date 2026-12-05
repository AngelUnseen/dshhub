package com.scb.dshhub.domain.plugin.archive;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * 以已发布制品为模板、只改写包内版本号后重新装配（技能侧
 * {@code SkillPublishService.rebuildEntriesForRerelease} 的同构能力）。
 *
 * <p>放在领域层而不是应用层：这条链路的规则全是领域规则——「模板的 {@code package.json} 必须在包根」
 * 「改写只动 {@code version} 一个字段」「产出必须可复现同一份 sha512」。旧实现因为直接持有
 * {@code TarGzPackageReader} / {@code NpmTarballNormalizer} 被钉在应用层，
 * 归档库选型一旦变化就要穿过一整层编排代码；现在归档格式只出现在
 * {@link PluginTarballAssembler} 的实现里。
 *
 * <p>没有 {@code @Transactional}：本服务不碰仓储，也不发事件，纯粹是字节进字节出。
 */
@Service
public class PluginPackageRebuildService {

    private static final String MANIFEST = "package.json";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final PluginTarballAssembler assembler;

    public PluginPackageRebuildService(PluginTarballAssembler assembler) {
        this.assembler = assembler;
    }

    /**
     * 从制品字节重建：解包 → 改写 {@code package.json.version} → 重新装配。
     *
     * @param tarball   已发布制品的字节流（调用方负责关闭）
     * @param sourceType 仅用于错误明细，让「模板包损坏」能指向具体来源类型
     */
    public AssembledTarball rebuildWithVersion(InputStream tarball, String targetVersion,
                                               ArchiveLimits limits, PluginSourceType sourceType) {
        if (tarball == null) {
            throw new IllegalArgumentException("tarball must not be null");
        }
        return rebuildWithVersion(assembler.unpack(tarball, limits), targetVersion, sourceType);
    }

    /**
     * 从已解包的文件清单重建。清单必须来自可信的 {@link PluginTarballAssembler#unpack}，
     * 本方法不再重复路径安全校验（越界条目在上一步就已整包拒绝）。
     */
    public AssembledTarball rebuildWithVersion(List<PackageArchiveFile> files, String targetVersion,
                                               PluginSourceType sourceType) {
        String target = targetVersion == null ? "" : targetVersion.trim();
        if (target.isEmpty()) {
            throw new DomainBadRequestException("error.badRequest");
        }
        if (files == null || files.isEmpty()) {
            throw invalidPackage(sourceType);
        }
        PackageArchiveFile manifest = PackageArchiveFiles.findRootFile(files, MANIFEST)
                .orElseThrow(() -> invalidPackage(sourceType));
        byte[] rewritten = rewriteVersion(manifest.bytes(), target, sourceType);
        List<PackageArchiveFile> rebuilt = new ArrayList<>(files.size());
        for (PackageArchiveFile file : files) {
            rebuilt.add(file.path().equals(manifest.path())
                    ? new PackageArchiveFile(file.path(), rewritten)
                    : file);
        }
        return assembler.assemble(rebuilt);
    }

    /** 只动 {@code version} 一个字段，其余键原样保留（含未知字段与键序）。 */
    private byte[] rewriteVersion(byte[] manifestBytes, String targetVersion, PluginSourceType sourceType) {
        ObjectNode json;
        try {
            if (!(MAPPER.readTree(manifestBytes) instanceof ObjectNode objectNode)) {
                throw invalidPackage(sourceType);
            }
            json = objectNode;
        } catch (java.io.IOException e) {
            // 非法 JSON 与非对象根（数组 / 标量）同一条口径：模板包不可用。
            throw invalidPackage(sourceType);
        }
        json.put("version", targetVersion);
        try {
            return MAPPER.writeValueAsBytes(json);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("failed to rewrite the package manifest", e);
        }
    }

    private static PluginApiException invalidPackage(PluginSourceType sourceType) {
        return new PluginApiException("PLUGIN_VALIDATION_PACKAGE_JSON_MISSING",
                "plugin.error.invalidPackage",
                Map.of("sourceType", sourceType == null ? "" : sourceType.dbValue()));
    }
}
