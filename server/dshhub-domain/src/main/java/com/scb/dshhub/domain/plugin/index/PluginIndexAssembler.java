package com.scb.dshhub.domain.plugin.index;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.metadata.LocalizedText;
import com.scb.dshhub.domain.plugin.source.DistributionSource;
import com.scb.dshhub.domain.plugin.source.PluginDistributionSourceResolver;
import com.scb.dshhub.domain.plugin.source.ProbeContext;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 索引装配 + 序列化 + 18 条强校验（design §8.1 字段映射表、§8.4 强校验清单）。
 *
 * <p>三条不变量：
 * <ol>
 *   <li>字段取值只有本类一处决定；调用方不得"先装配再补字段"；</li>
 *   <li>{@code versions[].source} <b>只由</b> {@link PluginDistributionSourceResolver} 的结果填充，
 *       任何 {@code Unavailable} 都抛 {@link IndexValidationError#buildFailure}（不降级、不写占位）；</li>
 *   <li>序列化只走 {@link IndexDocumentWriter}，校验对"序列化后的字节"再跑一遍
 *       （{@code null} 与上传方式只能在字节层面被证明不存在）。</li>
 * </ol>
 *
 * <p>注意：收录前置条件（可见范围、空间公开性、状态、下架）不是本类的职责——那是
 * {@code PluginIndexQueryRepository} 的过滤，18 条校验里刻意<b>不含</b>可见范围
 * （§16 S23：过滤 ≠ 构建失败）。
 */
@Component
public final class PluginIndexAssembler {

    /** 严格 SemVer：不接受 range、不接受 {@code v} 前缀（§8.4 第 6 条）。 */
    static final Pattern SEMVER = Pattern.compile(
            "^(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)"
                    + "(?:-((?:0|[1-9]\\d*|\\d*[a-zA-Z-][0-9a-zA-Z-]*)"
                    + "(?:\\.(?:0|[1-9]\\d*|\\d*[a-zA-Z-][0-9a-zA-Z-]*))*))?"
                    + "(?:\\+([0-9a-zA-Z-]+(?:\\.[0-9a-zA-Z-]+)*))?$");

    /** npm 包名（含 scoped）。 */
    static final Pattern PACKAGE_NAME = Pattern.compile(
            "^(?:@[a-z0-9-~][a-z0-9-._~]*/)?[a-z0-9-~][a-z0-9-._~]*$");

    /** 图标相对路径：{@code icons/{pluginKey}.{ext}}（§8.4 第 10 条）。 */
    static final Pattern ICON_PATH = Pattern.compile(
            "^icons/[a-f0-9]{16}(\\.(svg|png|jpg|webp))?$");

    /** 标签 slug（§8.4 第 18 条）：与 {@link DshIndexCategory} 的 javadoc 保持一致。 */
    static final Pattern CATEGORY_ID = Pattern.compile("^[a-z0-9][a-z0-9-]{0,63}$");

    private static final JsonFactory STRICT_FACTORY = JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();

    private final PluginDistributionSourceResolver resolver;
    private final PluginPublicUrlBuilder urls;
    private final Clock clock;
    private final IndexDocumentWriter writer;

    public PluginIndexAssembler(PluginDistributionSourceResolver resolver,
                                PluginPublicUrlBuilder urls,
                                Clock clock) {
        this.resolver = Objects.requireNonNull(resolver, "resolver must not be null");
        this.urls = Objects.requireNonNull(urls, "urls must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.writer = new IndexDocumentWriter();
    }

    /**
     * 装配索引文档。
     *
     * @param input 站点文案 + 标签词表 + 已过滤的插件
     * @param ctx 本次构建的探测上下文
     * @return 待序列化的文档
     * @throws IndexValidationError#buildFailure 版本级致命问题（来源不可判定 / 上架时间缺失 / 指纹不符）
     */
    public DshIndexDocument assemble(PluginIndexInput input, ProbeContext ctx) {
        Objects.requireNonNull(input, "input must not be null");
        Objects.requireNonNull(ctx, "probe context must not be null");

        List<IndexValidationError> errors = new ArrayList<>();
        List<DshIndexPlugin> plugins = new ArrayList<>(input.plugins().size());
        for (PluginIndexEntry entry : input.plugins()) {
            plugins.add(toPlugin(entry, ctx, errors));
        }
        if (!errors.isEmpty()) {
            throw IndexValidationError.buildFailure(errors);
        }
        return new DshIndexDocument(PluginMarketContract.PLUGIN_INDEX_FORMAT,
                input.title(), input.description(), input.categories(), plugins);
    }

    private DshIndexPlugin toPlugin(PluginIndexEntry entry,
                                    ProbeContext ctx,
                                    List<IndexValidationError> errors) {
        Plugin plugin = entry.plugin();
        String packageName = plugin.getPackageName();
        List<DshIndexVersion> versions = new ArrayList<>(entry.versions().size());

        for (PluginIndexVersionRow row : entry.versions()) {
            PluginVersion version = row.version();
            if (version.getPublishedAt() == null) {
                // 上架时间为 NULL 的 PUBLISHED 版本是缺陷，不是可跳过的条目（§8.1 versions[].publishTimestamp）。
                errors.add(IndexValidationError.of(IndexValidationError.RULE_PUBLISH_TIMESTAMP,
                        "MISSING_PUBLISH_TIMESTAMP", packageName + "@" + version.getVersion()));
                continue;
            }
            DistributionSource resolved = resolver.resolve(packageName, version, ctx);
            DshIndexSource source = toIndexSource(resolved, packageName, version, errors);
            if (source == null) {
                continue;
            }
            if (fingerprintMismatch(version, row.reportTarballSha512())) {
                errors.add(IndexValidationError.of(IndexValidationError.RULE_SHA512_MATCH,
                        "SHA512_MISMATCH", packageName + "@" + version.getVersion()));
                continue;
            }
            // 领域层是 Instant，索引契约（versions[].publishTimestamp）仍是 Unix 秒：只在这一层折算。
            versions.add(new DshIndexVersion(version.getVersion(), version.getPublishedAt().getEpochSecond(),
                    blankToNull(version.getEnginesDsh()), source));
        }
        versions.sort(Comparator
                .comparing(DshIndexVersion::publishTimestamp, Comparator.reverseOrder())
                .thenComparing(DshIndexVersion::version, Comparator.reverseOrder()));

        String homepage;
        try {
            homepage = urls.detailUrl(entry.namespaceSlug(), plugin.getSlug());
        } catch (RuntimeException e) {
            // 不能产出相对 homepage：DSH 不接受，索引校验第 13 条也会失败。
            // 而且这里**不能**把 homepage 置 null 继续装配：DshIndexPlugin 是非空记录，
            // 走到那儿只会抛裸 NPE，把可定位的条号（V13）丢成 worker 的兜底文案。
            throw IndexValidationError.buildFailure(List.of(IndexValidationError.of(
                    IndexValidationError.RULE_HOMEPAGE,
                    "PUBLIC_BASE_URL_MISSING",
                    "未配置 dshhub.public.base-url，无法生成绝对 homepage（" + packageName + "）")));
        }

        return new DshIndexPlugin(
                PluginMarketContract.pluginKey(packageName),
                packageName,
                titleOf(plugin),
                descriptionOf(plugin),
                iconRelativePath(entry.iconObjectKey()),
                firstNonBlank(entry.ownerDisplayName(), entry.namespaceDisplayName()),
                homepage,
                repositoryOf(entry),
                blankToNull(entry.primaryCategorySlug()),
                versions);
    }

    /** {@code Npm} 转协议值；{@code Unavailable} 与不自洽的字段都记一条失败。 */
    private DshIndexSource toIndexSource(DistributionSource resolved,
                                         String packageName,
                                         PluginVersion version,
                                         List<IndexValidationError> errors) {
        if (resolved instanceof DistributionSource.Npm npm) {
            if (npm.registryUrl() == null || npm.registryUrl().isBlank()) {
                errors.add(IndexValidationError.of(IndexValidationError.RULE_SOURCE_COHERENT,
                        "NPM_REGISTRY_MISSING", packageName + "@" + version.getVersion()));
                return null;
            }
            return DshIndexSource.npm(npm.registryUrl());
        }
        if (resolved instanceof DistributionSource.Unavailable unavailable) {
            // 探测不确定 / 镜像里没有（代发未完成） → 构建失败，绝不降级（§8.4 第 16 条）。
            // 四种提交来源都收敛为 npm，所以这里没有"退到 git 地址"这一支。
            errors.add(IndexValidationError.of(IndexValidationError.RULE_SOURCE_RESOLVED,
                    "SOURCE_UNAVAILABLE_" + unavailable.reasonCode(),
                    packageName + "@" + version.getVersion()));
            return null;
        }
        errors.add(IndexValidationError.of(IndexValidationError.RULE_SOURCE_RESOLVED,
                "SOURCE_UNKNOWN", packageName + "@" + version.getVersion()));
        return null;
    }

    private boolean fingerprintMismatch(PluginVersion version, String reportTarballSha512) {
        String recorded = version.getSha512();
        if (recorded == null || recorded.isBlank()
                || reportTarballSha512 == null || reportTarballSha512.isBlank()) {
            return false;
        }
        return !recorded.equals(reportTarballSha512);
    }

    /**
     * 标题：单语展示名，同时填 {@code zh} 与 {@code en}。
     *
     * <p>索引协议（第 3 条强校验）要求 {@code title.en} 必填，而插件的展示名已经是单语字段——
     * 没有"哪一版是英文"的信息，因此同一个值同时占两格：任何 locale 读到它都能拿到文案。
     * 展示名为空时 {@code en} 回落包名（否则整条索引会因第 3 条失败）。
     */
    private LocalizedText titleOf(Plugin plugin) {
        String name = blankToNull(plugin.getDisplayName());
        String english = firstNonBlank(name, plugin.getPackageName());
        return new LocalizedText(name, english, null, null);
    }

    /** 简介：单语值同填 {@code zh}/{@code en}；为空则整个键省略（返回 {@code null}）。 */
    private LocalizedText descriptionOf(Plugin plugin) {
        String summary = blankToNull(plugin.getSummary());
        if (summary == null) {
            return null;
        }
        return new LocalizedText(summary, summary, null, null);
    }

    /**
     * 仓库地址：插件表不再存该列，取自已上架版本（最近的非空 {@code git_url}）。
     *
     * <p>仓库属于版本而不是插件：同一插件换源或换地址后，旧版本仍能追溯到它自己的仓库。
     */
    private String repositoryOf(PluginIndexEntry entry) {
        return entry.versions().stream()
                .map(row -> blankToNull(row.version().getGitUrl()))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    /** 对象键 {@code dsh/icons/{key}.{ext}} → 索引相对路径 {@code icons/{key}.{ext}}。 */
    static String iconRelativePath(String iconObjectKey) {
        if (iconObjectKey == null || iconObjectKey.isBlank()) {
            return null;
        }
        String key = iconObjectKey.trim();
        if (key.startsWith(PluginMarketContract.ICON_OBJECT_KEY_ROOT)) {
            key = key.substring(PluginMarketContract.ICON_OBJECT_KEY_ROOT.length());
        }
        return key.startsWith(PluginMarketContract.ICON_RELATIVE_PREFIX)
                ? key
                : PluginMarketContract.ICON_RELATIVE_PREFIX + key;
    }

    /**
     * 18 条强校验中的语义部分（第 1/11/12/17 条在 {@link #validateSerialized} 里对字节断言）。
     *
     * @param document 待发布的文档
     * @return 失败清单；空表示通过
     */
    public List<IndexValidationError> validate(DshIndexDocument document) {
        Objects.requireNonNull(document, "document must not be null");
        List<IndexValidationError> errors = new ArrayList<>();

        // 第 2 条
        if (document.format() != PluginMarketContract.PLUGIN_INDEX_FORMAT) {
            errors.add(IndexValidationError.of(IndexValidationError.RULE_FORMAT,
                    "FORMAT_NOT_1", String.valueOf(document.format())));
        }
        // 第 3 条
        if (document.title() == null || !document.title().hasEnglish()) {
            errors.add(IndexValidationError.of(IndexValidationError.RULE_TITLE_EN,
                    "TITLE_EN_MISSING", null));
        }
        // 第 9 条：描述与标签标题同样要求结构合法（有值就必须有 en）
        validateLocalized(document.description(), "description", errors);
        // 第 18 条：词表 id 格式与唯一性（重复键在字节层只会表现为 JSON_PARSE_FAILED，定位不到根因）
        Set<String> categoryIds = new HashSet<>();
        for (DshIndexCategory category : document.categories()) {
            validateLocalized(category.title(), "category:" + category.id(), errors);
            if (!CATEGORY_ID.matcher(category.id()).matches()) {
                errors.add(IndexValidationError.of(IndexValidationError.RULE_CATEGORY_COHERENT,
                        "CATEGORY_ID_INVALID", category.id()));
            }
            if (!categoryIds.add(category.id())) {
                errors.add(IndexValidationError.of(IndexValidationError.RULE_CATEGORY_COHERENT,
                        "DUPLICATE_CATEGORY_ID", category.id()));
            }
        }

        Set<String> names = new HashSet<>();
        Set<String> pluginKeys = new HashSet<>();
        Instant now = Instant.now(clock);
        for (DshIndexPlugin plugin : document.plugins()) {
            // 第 5 条
            if (!PACKAGE_NAME.matcher(plugin.name()).matches()) {
                errors.add(IndexValidationError.of(IndexValidationError.RULE_NAME_PATTERN,
                        "PACKAGE_NAME_INVALID", plugin.name()));
            }
            // 第 4 条：包名全索引唯一（冲突是断言失败，不取最早者降级）
            if (!names.add(plugin.name())) {
                errors.add(IndexValidationError.of(IndexValidationError.RULE_NAME_UNIQUE,
                        "DUPLICATE_PACKAGE_NAME", plugin.name()));
            }
            // 第 14 条
            if (!pluginKeys.add(plugin.pluginKey())) {
                errors.add(IndexValidationError.of(IndexValidationError.RULE_PLUGIN_KEY_UNIQUE,
                        "DUPLICATE_PLUGIN_KEY", plugin.pluginKey()));
            }
            // 第 6 条：versions 非空
            if (plugin.versions().isEmpty()) {
                errors.add(IndexValidationError.of(IndexValidationError.RULE_VERSION_SEMVER,
                        "VERSIONS_EMPTY", plugin.name()));
            }
            validateLocalized(plugin.title(), "title:" + plugin.name(), errors);
            validateLocalized(plugin.description(), "description:" + plugin.name(), errors);
            // 第 18 条：主标签必须命中词表（官方 parser 对未声明的 id 是整份索引拒绝）
            if (plugin.category() != null && !plugin.category().isBlank()
                    && !categoryIds.contains(plugin.category())) {
                errors.add(IndexValidationError.of(IndexValidationError.RULE_CATEGORY_COHERENT,
                        "CATEGORY_UNDECLARED", plugin.name() + ":" + plugin.category()));
            }
            // 第 10 条
            if (plugin.icon() != null && !ICON_PATH.matcher(plugin.icon()).matches()) {
                errors.add(IndexValidationError.of(IndexValidationError.RULE_ICON_PATH,
                        "ICON_PATH_INVALID", plugin.name() + ":" + plugin.icon()));
            }
            // 第 13 条
            if (!homepageWithinBaseUrl(plugin.homepage())) {
                errors.add(IndexValidationError.of(IndexValidationError.RULE_HOMEPAGE,
                        "HOMEPAGE_INVALID", plugin.name()));
            }
            for (DshIndexVersion version : plugin.versions()) {
                String ref = plugin.name() + "@" + version.version();
                // 第 6 条
                if (!SEMVER.matcher(version.version()).matches()) {
                    errors.add(IndexValidationError.of(IndexValidationError.RULE_VERSION_SEMVER,
                            "SEMVER_INVALID", ref));
                }
                // 第 7 条
                validateSource(version.source(), ref, errors);
                // 第 8 条
                if (version.publishTimestamp() == null || version.publishTimestamp() <= 0
                        || version.publishTimestamp() > now.getEpochSecond() + 300) {
                    errors.add(IndexValidationError.of(IndexValidationError.RULE_PUBLISH_TIMESTAMP,
                            "PUBLISH_TIMESTAMP_INVALID", ref));
                }
            }
        }
        return errors;
    }

    /**
     * 对序列化后的字节再跑 4 条（第 1/11/12/17 条）。
     *
     * @param json 序列化结果
     * @param maxBytes 体积上限
     * @return 失败清单；空表示通过
     */
    public List<IndexValidationError> validateSerialized(byte[] json, long maxBytes) {
        List<IndexValidationError> errors = new ArrayList<>();
        if (json == null || json.length == 0) {
            errors.add(IndexValidationError.of(IndexValidationError.RULE_JSON_PARSE, "EMPTY_BODY", null));
            return errors;
        }
        String text = new String(json, StandardCharsets.UTF_8);
        // 第 1 条：无 BOM、无重复 key、无尾逗号（严格解析一次即可全部发现）
        if (text.startsWith("\uFEFF")) {
            errors.add(IndexValidationError.of(IndexValidationError.RULE_JSON_PARSE, "BOM_PRESENT", null));
        }
        try (JsonParser parser = STRICT_FACTORY.createParser(json)) {
            while (parser.nextToken() != null) {
                // 第 11 条：任何 null 值都失败（索引协议要求"缺省即整键省略"）
                if (parser.currentToken() == JsonToken.VALUE_NULL) {
                    errors.add(IndexValidationError.of(IndexValidationError.RULE_NO_NULL,
                            "NULL_VALUE", null));
                }
            }
        } catch (IOException e) {
            errors.add(IndexValidationError.of(IndexValidationError.RULE_JSON_PARSE,
                    "JSON_PARSE_FAILED", e.getClass().getSimpleName()));
        }
        if (text.contains("\"undefined\"")) {
            errors.add(IndexValidationError.of(IndexValidationError.RULE_NO_NULL,
                    "UNDEFINED_VALUE", null));
        }
        // 第 17 条：上传方式不得泄漏
        if (text.contains("\"zip\"") || text.contains("\"folder\"")) {
            errors.add(IndexValidationError.of(IndexValidationError.RULE_NO_UPLOAD_SOURCE,
                    "UPLOAD_SOURCE_LEAKED", null));
        }
        // 第 12 条
        if (maxBytes > 0 && json.length > maxBytes) {
            errors.add(IndexValidationError.of(IndexValidationError.RULE_MAX_BYTES,
                    "INDEX_TOO_LARGE", json.length + " > " + maxBytes));
        }
        return errors;
    }

    /** 序列化（只走白名单 writer）。 */
    public byte[] serialize(DshIndexDocument document) {
        return writer.write(document);
    }

    /** 装配 → 序列化 → 18 条校验，全部通过才返回字节；任一失败抛 {@link IndexValidationError#buildFailure}。 */
    public byte[] build(PluginIndexInput input, ProbeContext ctx, long maxBytes) {
        DshIndexDocument document = assemble(input, ctx);
        byte[] json = serialize(document);
        List<IndexValidationError> errors = new ArrayList<>(validate(document));
        errors.addAll(validateSerialized(json, maxBytes));
        if (!errors.isEmpty()) {
            throw IndexValidationError.buildFailure(errors);
        }
        return json;
    }

    private void validateLocalized(LocalizedText text, String where, List<IndexValidationError> errors) {
        if (text == null) {
            return;
        }
        if (!text.hasEnglish()) {
            errors.add(IndexValidationError.of(IndexValidationError.RULE_LOCALIZED_TEXT,
                    "LOCALIZED_TEXT_EN_MISSING", where));
        }
    }

    private void validateSource(DshIndexSource source, String ref, List<IndexValidationError> errors) {
        if (source == null) {
            errors.add(IndexValidationError.of(IndexValidationError.RULE_SOURCE_COHERENT,
                    "SOURCE_MISSING", ref));
            return;
        }
        if (source.isNpm()) {
            if (source.registry() == null || source.registry().isBlank()) {
                errors.add(IndexValidationError.of(IndexValidationError.RULE_SOURCE_COHERENT,
                        "NPM_REGISTRY_MISSING", ref));
            }
            return;
        }
        errors.add(IndexValidationError.of(IndexValidationError.RULE_SOURCE_COHERENT,
                "SOURCE_TYPE_UNKNOWN", ref + ":" + source.type()));
    }

    private static boolean absoluteHttpUrl(String value) {
        return value != null && (value.startsWith("https://") || value.startsWith("http://"));
    }

    /**
     * 第 13 条：homepage 必须是<b>本站</b>绝对 URL，且落在配置的 base path 之下。
     *
     * <p>为什么不能用 {@code homepage.contains(basePath)}：basePath 为 {@code /hub} 时，
     * host {@code hub.example.com} 本身就 {@code contains("/hub")}，于是
     * {@code https://hub.example.com/plugins/a/b} 会被<b>假通过</b>——它根本没带子路径。
     * 因此按 URI 逐项比：scheme、host、端口（含默认端口归一）、路径<b>按段边界</b>前缀。
     *
     * <p>base url 未配置时只校验"是 http(s) 绝对 URL"：那种情况下装配阶段已经以 V13 失败，
     * 本方法不再重复报第二条错。
     */
    private boolean homepageWithinBaseUrl(String homepage) {
        if (!absoluteHttpUrl(homepage)) {
            return false;
        }
        URI candidate;
        try {
            candidate = URI.create(homepage);
        } catch (IllegalArgumentException malformed) {
            return false;
        }
        String configuredBaseUrl = urls.publicBaseUrl();
        if (configuredBaseUrl == null) {
            return true;
        }
        URI base = URI.create(configuredBaseUrl);
        if (!equalsIgnoreCase(base.getScheme(), candidate.getScheme())
                || !equalsIgnoreCase(base.getHost(), candidate.getHost())
                || effectivePort(base) != effectivePort(candidate)) {
            return false;
        }
        String basePath = urls.webBasePath();
        if (basePath == null || basePath.isBlank()) {
            return true;
        }
        return hasPathSegmentPrefix(candidate.getPath(), basePath);
    }

    /** 端口归一：显式端口优先，否则按 scheme 的默认端口。 */
    private static int effectivePort(URI uri) {
        if (uri.getPort() != -1) {
            return uri.getPort();
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    /** 按段边界判断前缀：{@code /hub} 匹配 {@code /hub/...} 与 {@code /hub}，不匹配 {@code /hubx/...}。 */
    private static boolean hasPathSegmentPrefix(String path, String basePath) {
        if (path == null || path.isBlank()) {
            return false;
        }
        String prefix = basePath.endsWith("/") ? basePath.substring(0, basePath.length() - 1) : basePath;
        if (prefix.isEmpty()) {
            return true;
        }
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }

    private static boolean equalsIgnoreCase(String left, String right) {
        return left != null && right != null && left.equalsIgnoreCase(right);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first.trim();
        }
        return second == null || second.isBlank() ? null : second.trim();
    }

    /** 供测试与告警使用的插件名 → 主标签映射（保持插入顺序）。 */
    public Map<String, String> primaryCategories(DshIndexDocument document) {
        Map<String, String> result = new LinkedHashMap<>();
        for (DshIndexPlugin plugin : document.plugins()) {
            result.put(plugin.name(), plugin.category());
        }
        return result;
    }
}
