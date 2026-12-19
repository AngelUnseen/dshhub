package com.scb.dshhub.infra.plugin.npm;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scb.dshhub.domain.shared.exception.DomainBadGatewayException;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Collections;
import java.util.Map;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;

/**
 * npm 发布文档（registry 只认这一种形状）：
 * {@code _id} + {@code dist-tags} + {@code versions[v]} + 内联 {@code _attachments}。
 *
 * <p>文档内容完全由暂存 tarball 本身决定：读取 tarball、解析包内清单、计算摘要与组装文档
 * 都在本类完成，{@link NpmRegistryHttpClient} 只负责发送与响应分类。
 */
final class NpmPublishDocument {

    private static final String PUBLISH_FAILED = "PLUGIN_NPM_REGISTRY_PUBLISH_FAILED";
    private static final int MAX_PACKAGE_JSON_BYTES = 4 * 1024 * 1024;
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final NpmDocument document;

    private NpmPublishDocument(NpmDocument document) {
        this.document = document;
    }

    /**
     * 从暂存 tarball 构造发布文档。
     */
    static NpmPublishDocument fromStagedTarball(
            Path tarball, String packageName, String version, String registryUrl) {
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(tarball);
        } catch (IOException e) {
            throw publishFailed("staged tarball is unreadable");
        }
        JsonNode packageJson = readPackageJson(bytes);
        String fileName = tarballFileName(packageName, version);
        // 发布文档里的 dist.tarball 固定指向公开读入口（group）：消费端始终经 group 拉包，
        // 即使本次 PUT 落在 hosted 仓库，也不必把 hosted 地址暴露给安装方。
        String tarballUrl = registryUrl + "/" + encodePackageName(packageName) + "/-/" + fileName;
        NpmDist dist = new NpmDist(sha1Hex(bytes), "sha512-" + sha512Base64(bytes), tarballUrl);
        NpmDocument document = new NpmDocument(
                packageName,
                packageName,
                packageJson == null ? "" : packageJson.path("description").asText(""),
                Collections.singletonMap("latest", version),
                Collections.singletonMap(version,
                        new NpmPackageVersion(packageJson, packageName, version, packageName + "@" + version, dist)),
                Collections.singletonMap(fileName,
                        new NpmAttachment("application/octet-stream",
                                Base64.getEncoder().encodeToString(bytes), bytes.length)));
        return new NpmPublishDocument(document);
    }

    String toJson() {
        try {
            return OBJECT_MAPPER.writeValueAsString(document);
        } catch (IOException e) {
            throw new IllegalStateException("failed to serialize the publish document", e);
        }
    }

    /**
     * 读包内根 {@code package.json}（tarball 顶层目录固定为 {@code package/}）。
     * 只读这一条条目：代发元数据必须以包内清单为准，不接受任何外部传入的版本描述。
     */
    private static JsonNode readPackageJson(byte[] tarballBytes) {
        try (InputStream raw = new ByteArrayInputStream(tarballBytes);
             GzipCompressorInputStream gzip = new GzipCompressorInputStream(raw);
             TarArchiveInputStream tar = new TarArchiveInputStream(gzip)) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextEntry()) != null) {
                String name = entry.getName();
                if (entry.isDirectory() || !name.startsWith("package/")) {
                    continue;
                }
                String relative = name.substring("package/".length());
                if (!"package.json".equals(relative)) {
                    continue;
                }
                if (entry.getSize() > MAX_PACKAGE_JSON_BYTES) {
                    throw publishFailed("package.json in the tarball is too large");
                }
                byte[] content = tar.readNBytes((int) Math.max(entry.getSize(), 0));
                return OBJECT_MAPPER.readTree(new String(content, StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            throw publishFailed("package.json in the tarball is unreadable");
        }
        throw publishFailed("package.json is missing from the tarball");
    }

    /**
     * npm 的 tarball 文件名去作用域前缀：{@code @scope/pkg} → {@code pkg-1.0.0.tgz}。
     */
    private static String tarballFileName(String packageName, String version) {
        String unscoped = packageName.startsWith("@") && packageName.indexOf('/') > 0
                ? packageName.substring(packageName.indexOf('/') + 1)
                : packageName;
        return unscoped + "-" + version + ".tgz";
    }

    private static String encodePackageName(String packageName) {
        return URLEncoder.encode(packageName, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String sha1Hex(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] hash = digest.digest(bytes);
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte value : hash) {
                hex.append(String.format("%02x", value & 0xff));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 is required for npm shasum verification", e);
        }
    }

    private static String sha512Base64(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-512");
            return Base64.getEncoder().encodeToString(digest.digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-512 is required for npm integrity", e);
        }
    }

    private static LocalizedDomainException publishFailed(String reason) {
        return new DomainBadGatewayException("plugin.error.registryPublishFailed", PUBLISH_FAILED, Map.of(
                "status", 0,
                "retryable", false,
                "reason", reason));
    }

    /**
     * 发布文档顶层形状；{@code versions} 与 {@code _attachments} 是按版本号/文件名索引的动态键。
     */
    private record NpmDocument(
            @JsonProperty("_id") String id,
            String name,
            String description,
            @JsonProperty("dist-tags") Map<String, String> distTags,
            Map<String, NpmPackageVersion> versions,
            @JsonProperty("_attachments") Map<String, NpmAttachment> attachments) {
    }

    /**
     * 单个版本的发布元数据。包内 {@code package.json} 的任意字段须原样透传，
     * 因此在序列化时才把清单展开并覆盖平台生成字段。
     */
    private record NpmPackageVersion(
            JsonNode packageJson,
            String name,
            String version,
            @JsonProperty("_id") String id,
            NpmDist dist) {

        @JsonValue
        JsonNode toJsonNode() {
            ObjectNode node = packageJson != null && packageJson.isObject()
                    ? ((ObjectNode) packageJson).deepCopy()
                    : OBJECT_MAPPER.createObjectNode();
            node.put("name", name);
            node.put("version", version);
            node.put("_id", id);
            node.set("dist", OBJECT_MAPPER.valueToTree(dist));
            return node;
        }
    }

    private record NpmDist(String shasum, String integrity, String tarball) {
    }

    private record NpmAttachment(
            @JsonProperty("content_type") String contentType,
            String data,
            long length) {
    }
}
