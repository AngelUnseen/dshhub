package com.scb.dshhub.config;

import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.PluginArchiveReaderPort;
import com.scb.dshhub.domain.plugin.index.PluginIndexStateRepository;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.plugin.scan.PluginScanDecision;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanWaiverRepository;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitRetryPolicy;
import com.scb.dshhub.domain.plugin.scan.PluginTrustScanPort;
import com.scb.dshhub.infra.http.HttpClient;
import com.scb.dshhub.infra.http.WebClientHttpClient;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.scb.dshhub.infra.plugin.archive.SafeZipExtractor;
import com.scb.dshhub.infra.plugin.archive.TarGzPackageReader;
import com.scb.dshhub.infra.plugin.npm.NpmRegistryHttpAdapter;
import com.scb.dshhub.infra.plugin.scan.PluginTrustScanClient;
import com.scb.dshhub.service.ReviewPluginDetailAppService;
import com.scb.dshhub.storage.ObjectStorageService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.cache.PluginStagedFileIndexCache;
import com.scb.dshhub.observability.RequestIdAccessor;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * 插件市场 T03 的 Bean 装配：domain 纯规则 + infra 适配器 + 两个专用 HTTP 客户端。
 *
 * <p>两个客户端刻意分开（不复用技能扫描的连接池）：
 * <ul>
 *   <li>{@code pluginScanHttpClient}：读超时 130s——扫描器内部预算 120s，外层必须比它长一点才能
 *       收到 {@code 504 scan_timeout} 而不是自己先断开；</li>
 *   <li>{@code pluginNpmHttpClient}：读超时短（元数据 GET 是毫秒级操作），避免同步受理被拖慢。</li>
 * </ul>
 */
@Configuration
public class PluginMarketConfig {

    @Bean
    public PluginScanDecision pluginScanDecision() {
        return new PluginScanDecision();
    }

    @Bean
    public PluginPackageInspector pluginPackageInspector() {
        return new PluginPackageInspector();
    }

    @Bean
    public PluginMetadataParser pluginMetadataParser() {
        return new PluginMetadataParser();
    }

    @Bean
    public SafeZipExtractor safeZipExtractor() {
        return new SafeZipExtractor();
    }

    @Bean
    public NpmTarballNormalizer npmTarballNormalizer() {
        return new NpmTarballNormalizer();
    }

    @Bean
    public TarGzPackageReader tarGzPackageReader() {
        return new TarGzPackageReader();
    }

    /** 读取暂存包/上传包共享的资源上限（design §7.6.2）。 */
    @Bean
    public ArchiveLimits pluginArchiveLimits(
            @Value("${dshhub.plugin.file.max-entries:2000}") int maxEntries,
            @Value("${dshhub.plugin.file.max-uncompressed-bytes:209715200}") long maxUncompressedBytes,
            @Value("${dshhub.plugin.file.max-entry-bytes:8388608}") long maxEntryBytes,
            @Value("${dshhub.plugin.file.max-text-bytes:524288}") long maxTextBytes,
            @Value("${dshhub.plugin.file.max-ratio:10}") int maxRatio) {
        return new ArchiveLimits(maxEntries, maxUncompressedBytes, maxEntryBytes, maxTextBytes,
                maxRatio, maxEntryBytes);
    }

    @Bean
    public PluginSubmitRetryPolicy pluginSubmissionRetryPolicy(
            @Value("${dshhub.plugin.submission.max-attempts:5}") int maxAttempts) {
        return new PluginSubmitRetryPolicy(maxAttempts);
    }

    @Bean
    public HttpClient pluginScanHttpClient(WebClient.Builder webClientBuilder,
                                           @Value("${dshhub.plugin.scan.connect-timeout-ms:5000}") int connectTimeoutMs,
                                           @Value("${dshhub.plugin.scan.reader-timeout-ms:130000}") int readTimeoutMs) {
        reactor.netty.http.client.HttpClient reactorClient = reactor.netty.http.client.HttpClient.create()
                .followRedirect(false)
                .responseTimeout(Duration.ofMillis(readTimeoutMs))
                .option(io.netty.channel.ChannelOption.CONNECT_TIMEOUT_MILLIS, connectTimeoutMs);
        ExchangeStrategies strategies = ExchangeStrategies.builder()
                .codecs(configurer -> configurer.defaultCodecs().maxInMemorySize(32 * 1024 * 1024))
                .build();
        WebClient webClient = webClientBuilder.clone()
                .clientConnector(new ReactorClientHttpConnector(reactorClient))
                .exchangeStrategies(strategies)
                .build();
        return new WebClientHttpClient(webClient);
    }

    @Bean
    public HttpClient pluginNpmHttpClient(WebClient.Builder webClientBuilder,
                                          @Value("${dshhub.plugin.npm.connect-timeout-ms:3000}") int connectTimeoutMs,
                                          @Value("${dshhub.plugin.npm.read-timeout-ms:15000}") int readTimeoutMs) {
        reactor.netty.http.client.HttpClient reactorClient = reactor.netty.http.client.HttpClient.create()
                .followRedirect(false)
                .responseTimeout(Duration.ofMillis(readTimeoutMs))
                .option(io.netty.channel.ChannelOption.CONNECT_TIMEOUT_MILLIS, connectTimeoutMs);
        WebClient webClient = webClientBuilder.clone()
                .clientConnector(new ReactorClientHttpConnector(reactorClient))
                .build();
        return new WebClientHttpClient(webClient);
    }

    @Bean
    public PluginTrustScanPort pluginTrustScanPort(
            @Qualifier("pluginScanHttpClient") HttpClient pluginScanHttpClient,
            @Value("${dshhub.security.scanner.base-url:http://localhost:8000}") String scannerBaseUrl,
            @Value("${dshhub.plugin.scan.path:/scan-plugin-upload}") String scanPath) {
        return new PluginTrustScanClient(pluginScanHttpClient, scannerBaseUrl, scanPath);
    }

    /**
     * 分发来源**探测专用**客户端（裁决 D4）。
     *
     * <p>为什么不能复用 {@code pluginNpmHttpClient}：它的读超时是 15s（同步受理要等一次元数据 GET），
     * 而索引构建的整体预算只有 {@code PT20S} 覆盖全量条目——一个 15s 的卡顿就能吃掉 3/4 预算。
     * 这里固定连接 1s / 读 2s（design §8.1.1「单次 PT2S（连接 PT1S）」）。
     *
     * <p>超时值的配置键刻意不暴露给部署：它和整体预算是同一份契约，能被调大就等于能被调坏。
     */
    @Bean
    public HttpClient pluginIndexProbeHttpClient(WebClient.Builder webClientBuilder) {
        reactor.netty.http.client.HttpClient reactorClient = reactor.netty.http.client.HttpClient.create()
                .followRedirect(false)
                .responseTimeout(Duration.ofSeconds(2))
                .option(io.netty.channel.ChannelOption.CONNECT_TIMEOUT_MILLIS, 1000);
        WebClient webClient = webClientBuilder.clone()
                .clientConnector(new ReactorClientHttpConnector(reactorClient))
                .build();
        return new WebClientHttpClient(webClient);
    }

    /**
     * 索引与安装文档里的所有绝对 URL 的拼装点。
     *
     * <p>{@code public-base-url} 未配置时构造出的 builder 不会抛异常（应用照常启动、站内功能不受影响），
     * 但一旦要产出索引就会在装配阶段失败——这是刻意的：索引里不允许出现相对 homepage。
     */
    @Bean
    public com.scb.dshhub.domain.plugin.index.PluginPublicUrlBuilder pluginPublicUrlBuilder(
            @Value("${dshhub.public.base-url:}") String publicBaseUrl,
            @Value("${dshhub.web.base-path:/}") String webBasePath) {
        return new com.scb.dshhub.domain.plugin.index.PluginPublicUrlBuilder(publicBaseUrl, webBasePath);
    }

    /**
     * 分发来源判定的唯一实现（design §8.1.1）。
     *
     * <p>探测走 {@code pluginIndexProbeHttpClient}，与受理链路的 {@code pluginNpmHttpClient} 分开，
     * 两者共用同一个 {@link NpmRegistryHttpAdapter} 实例是不可能的（适配器绑定客户端），
     * 因此这里再建一个只用于探测的适配器：读写同一份 registry 配置，但超时预算不同。
     */
    @Bean
    public com.scb.dshhub.domain.plugin.source.PluginDistributionSourceResolver pluginDistributionSourceResolver(
            @Qualifier("pluginIndexProbeHttpClient") HttpClient pluginIndexProbeHttpClient,
            @Value("${dshhub.plugin.npm.registry-url:}") String registryUrl,
            @Value("${dshhub.plugin.npm.registry-username:}") String registryUsername,
            @Value("${dshhub.plugin.npm.registry-password:}") String registryPassword) {
        NpmRegistryHttpAdapter probeAdapter = new NpmRegistryHttpAdapter(pluginIndexProbeHttpClient,
                registryUrl, registryUsername, registryPassword);
        return new com.scb.dshhub.domain.plugin.source.DefaultPluginDistributionSourceResolver(
                probeAdapter, registryUrl);
    }

    @Bean
    public com.scb.dshhub.domain.plugin.index.PluginInstallDocRenderer pluginInstallDocRenderer() {
        return new com.scb.dshhub.domain.plugin.index.PluginInstallDocRenderer();
    }

    @Bean
    public com.scb.dshhub.domain.plugin.index.PluginIndexAssembler pluginIndexAssembler(
            com.scb.dshhub.domain.plugin.source.PluginDistributionSourceResolver resolver,
            com.scb.dshhub.domain.plugin.index.PluginPublicUrlBuilder pluginPublicUrlBuilder,
            java.time.Clock clock) {
        return new com.scb.dshhub.domain.plugin.index.PluginIndexAssembler(
                resolver, pluginPublicUrlBuilder, clock);
    }

    @Bean
    public com.scb.dshhub.domain.plugin.index.PluginIndexPublisherPort pluginIndexPublisher(
            ObjectStorageService objectStorage, java.time.Clock clock) {
        return new com.scb.dshhub.infra.plugin.index.ObjectStorageIndexPublisher(objectStorage, clock);
    }

    @Bean
    public com.scb.dshhub.service.plugin.PluginIndexReadCache pluginIndexReadCache(
            java.time.Clock clock,
            @Value("${dshhub.plugin.index.cache-ttl:PT60S}") Duration cacheTtl) {
        long ttlSeconds = cacheTtl == null || cacheTtl.isNegative() || cacheTtl.isZero()
                ? 60L : cacheTtl.toSeconds();
        return new com.scb.dshhub.service.plugin.PluginIndexReadCache(clock, ttlSeconds);
    }

    @Bean
    public NpmRegistryHttpAdapter npmRegistryPort(
            @Qualifier("pluginNpmHttpClient") HttpClient pluginNpmHttpClient,
            @Value("${dshhub.plugin.npm.registry-url:}") String registryUrl,
            @Value("${dshhub.plugin.npm.registry-username:}") String registryUsername,
            @Value("${dshhub.plugin.npm.registry-password:}") String registryPassword) {
        // 不填默认值：registry 地址为空时所有调用 fail closed（design §14.2 Q1），
        // 绝不静默降级到公网 npm 或本地假地址。
        // 账密由部署侧 Secret 注入、仅 server 持有，只用于写入（publish）请求头；
        // 读取侧强制匿名只读，二者均不进日志 / 错误 / 提交快照（PRD v2.22 §6.2）。
        return new NpmRegistryHttpAdapter(pluginNpmHttpClient, registryUrl, registryUsername, registryPassword);
    }

    @Bean
    public com.scb.dshhub.infra.plugin.icon.ObjectStorageIconStore pluginIconStore(
            ObjectStorageService objectStorage) {
        return new com.scb.dshhub.infra.plugin.icon.ObjectStorageIconStore(objectStorage);
    }

    /**
     * Git 来源配置（design §11.1）。键名与冻结契约一致；白名单为空即 Git 来源下线。
     */
    @Bean
    public com.scb.dshhub.domain.plugin.source.GitSourceConfig gitSourceConfig(
            @Value("${dshhub.plugin.git.transport:ssh}") String transport,
            @Value("${dshhub.plugin.git.allowed-hosts:}") String allowedHosts,
            @Value("${dshhub.plugin.git.allowed-path-prefixes:}") String allowedPathPrefixes,
            @Value("${dshhub.plugin.git.url-templates:}") String urlTemplates,
            @Value("${dshhub.plugin.git.ssh-user:git}") String sshUser,
            @Value("${dshhub.plugin.git.ssh-key-path:}") String sshKeyPath,
            @Value("${dshhub.plugin.git.ssh-key-path-next:}") String sshKeyPathNext,
            @Value("${dshhub.plugin.git.known-hosts:}") String knownHosts,
            @Value("${dshhub.plugin.git.host-key-pins:}") String hostKeyPins) {
        Map<String, String> properties = new LinkedHashMap<>();
        properties.put(com.scb.dshhub.domain.plugin.source.GitSourceConfig.PREFIX + "transport", transport);
        properties.put(com.scb.dshhub.domain.plugin.source.GitSourceConfig.PREFIX + "allowed-hosts", allowedHosts);
        properties.put(com.scb.dshhub.domain.plugin.source.GitSourceConfig.PREFIX + "allowed-path-prefixes", allowedPathPrefixes);
        properties.put(com.scb.dshhub.domain.plugin.source.GitSourceConfig.PREFIX + "url-templates", urlTemplates);
        properties.put(com.scb.dshhub.domain.plugin.source.GitSourceConfig.PREFIX + "ssh-user", sshUser);
        properties.put(com.scb.dshhub.domain.plugin.source.GitSourceConfig.PREFIX + "ssh-key-path", sshKeyPath);
        properties.put(com.scb.dshhub.domain.plugin.source.GitSourceConfig.PREFIX + "ssh-key-path-next", sshKeyPathNext);
        properties.put(com.scb.dshhub.domain.plugin.source.GitSourceConfig.PREFIX + "known-hosts", knownHosts);
        properties.put(com.scb.dshhub.domain.plugin.source.GitSourceConfig.PREFIX + "host-key-pins", hostKeyPins);
        return com.scb.dshhub.domain.plugin.source.GitSourceConfig.from(properties);
    }

    @Bean
    public com.scb.dshhub.infra.plugin.git.SshHostKeyPinner sshHostKeyPinner(
            com.scb.dshhub.domain.plugin.source.GitSourceConfig gitSourceConfig) {
        if (!gitSourceConfig.gitEnabled()) {
            return com.scb.dshhub.infra.plugin.git.SshHostKeyPinner.rejectAll();
        }
        // 解析失败在启动期抛出：缺 pin / 双 pin 冲突属于 fail-closed 场景。
        return com.scb.dshhub.infra.plugin.git.SshHostKeyPinner.create(gitSourceConfig);
    }

    /**
     * 启动时唯一装配点：HTTPS 配置直接失败，host key / 私钥配置不齐直接失败；
     * 白名单为空时返回只会 fail-closed 拒绝调用的 SSH 解析器。
     *
     * <p>两个候选实现刻意<b>不注册为 Bean</b>：否则 Spring 会看到三个 GitSourceResolver
     * 实例（包括未交付的 HTTPS 占位实现），按类型注入立刻歧义，等于把"两条路都能走"
     * 从设计风险变成运行期事实。唯一 Bean 就是本方法返回的被选中实现。
     */
    @Bean
    public com.scb.dshhub.domain.plugin.source.GitSourceResolver gitSourceResolver(
            com.scb.dshhub.domain.plugin.source.GitSourceConfig gitSourceConfig,
            com.scb.dshhub.infra.plugin.git.SshHostKeyPinner sshHostKeyPinner,
            java.time.Clock clock) {
        com.scb.dshhub.infra.plugin.git.SshKeyGitResolver ssh =
                new com.scb.dshhub.infra.plugin.git.SshKeyGitResolver(
                        gitSourceConfig, sshHostKeyPinner, clock);
        return com.scb.dshhub.infra.plugin.git.GitTransportSelector.select(
                gitSourceConfig, ssh, new com.scb.dshhub.infra.plugin.git.HttpsTokenGitResolver());
    }

    @Bean
    public com.scb.dshhub.service.plugin.PluginPackageMaterializer pluginPackageMaterializer(
            ObjectStorageService objectStorage,
            TarGzPackageReader tarGzPackageReader,
            PluginPackageInspector pluginPackageInspector,
            PluginMetadataParser pluginMetadataParser,
            ArchiveLimits pluginArchiveLimits,
            @Value("${dshhub.plugin.staging.work-root:}") String workRoot) {
        Path root = workRoot == null || workRoot.isBlank()
                ? Path.of(System.getProperty("java.io.tmpdir"), "dshhub-plugin-staging")
                : Path.of(workRoot);
        return new com.scb.dshhub.service.plugin.PluginPackageMaterializer(objectStorage,
                tarGzPackageReader, pluginPackageInspector, pluginMetadataParser, pluginArchiveLimits, root);
    }

    /**
     * 提交能力判定的两处全局开关（design §7.2 判定表）。默认值与 {@code application.yml} 一致：
     * 全局 {@code true}、团队 {@code false}——P0 出口团队空间就是靠这个 {@code false} 关着，
     * P1 打开同一个开关即开放，前端零改动。
     */
    @Bean
    public com.scb.dshhub.domain.plugin.submit.PluginSubmitCapabilityConfig pluginSubmitCapabilityConfig(
            @Value("${dshhub.plugin.publish.enabled:true}") boolean globalPublishEnabled,
            @Value("${dshhub.plugin.publish.team-space-enabled:false}") boolean teamSpaceSubmitEnabled) {
        return new com.scb.dshhub.domain.plugin.submit.PluginSubmitCapabilityConfig(globalPublishEnabled,
                teamSpaceSubmitEnabled);
    }

    /**
     * 预检行的存活时长（决策定稿 §五）：zip 1h / git 2h。
     *
     * <p>放在配置里而不是写死常量：这是纯运维参数，调长只是多占一点对象存储，
     * 不改变任何语义；写死就得改代码发版。
     */
    @Bean
    public com.scb.dshhub.domain.plugin.preview.PluginPreviewConfig pluginPreviewConfig(
            @Value("${dshhub.plugin.preview.zip-ttl:PT1H}") Duration zipTtl,
            @Value("${dshhub.plugin.preview.git-ttl:PT2H}") Duration gitTtl) {
        return new com.scb.dshhub.domain.plugin.preview.PluginPreviewConfig(zipTtl, gitTtl);
    }

    /**
     * 「这个用户能不能往这个空间发布」的唯一判定入口；preview 与 publish 共用同一份。
     */
    @Bean
    public com.scb.dshhub.service.plugin.PluginPublishAccessGuard pluginPublishAccessGuard(
            com.scb.dshhub.domain.namespace.NamespaceRepository namespaces,
            com.scb.dshhub.domain.namespace.NamespaceMemberService namespaceMembers,
            com.scb.dshhub.domain.plugin.submit.PluginSubmitCapabilityConfig capabilityConfig) {
        return new com.scb.dshhub.service.plugin.PluginPublishAccessGuard(namespaces, namespaceMembers,
                capabilityConfig);
    }

    /**
     * Git 来源预检：一次 ls-remote 检查 + 一次浅克隆导出，检查过的 commit 就是打进去的 commit。
     */
    @Bean
    public com.scb.dshhub.service.plugin.PluginGitPreviewSource pluginGitPreviewSource(
            com.scb.dshhub.domain.plugin.source.GitSourceResolver gitSourceResolver,
            ArchiveLimits pluginArchiveLimits,
            PluginPackageInspector pluginPackageInspector,
            PluginMetadataParser pluginMetadataParser) {
        return new com.scb.dshhub.service.plugin.PluginGitPreviewSource(gitSourceResolver,
                pluginArchiveLimits, pluginPackageInspector, pluginMetadataParser);
    }

    /**
     * 预检服务：解包/克隆 → 规范化 → sha512 → 落对象 → 插 {@code plugin_preview}。
     */
    @Bean
    public com.scb.dshhub.service.plugin.PluginPreviewService pluginPreviewService(
            com.scb.dshhub.domain.plugin.preview.PluginPreviewRepository previews,
            com.scb.dshhub.service.plugin.PluginPreviewCleanupService cleanupService,
            com.scb.dshhub.service.plugin.PluginPublishAccessGuard accessGuard,
            NpmRegistryHttpAdapter npmRegistryPort,
            SafeZipExtractor safeZipExtractor,
            NpmTarballNormalizer npmTarballNormalizer,
            PluginMetadataParser pluginMetadataParser,
            ArchiveLimits pluginArchiveLimits,
            com.scb.dshhub.service.plugin.PluginGitPreviewSource gitPreviewSource,
            com.scb.dshhub.domain.plugin.source.GitSourceConfig gitSourceConfig,
            com.scb.dshhub.domain.plugin.preview.PluginPreviewConfig pluginPreviewConfig,
            ObjectStorageService objectStorage,
            com.fasterxml.jackson.databind.ObjectMapper objectMapper,
            java.time.Clock clock) {
        return new com.scb.dshhub.service.plugin.PluginPreviewService(previews, cleanupService,
                accessGuard, npmRegistryPort, safeZipExtractor, npmTarballNormalizer,
                pluginMetadataParser, pluginArchiveLimits, gitPreviewSource, gitSourceConfig,
                pluginPreviewConfig, objectStorage, objectMapper, clock);
    }

    /**
     * 受理服务：校验 fileId 五条 → 幂等矩阵 → 建 {@code DRAFT} 版本 → 写审计。
     *
     * <p>Bean 显式声明是为了让依赖（预检仓库、版本仓库、对象存储、审计、可见性申请）一眼可见，
     * 而不是散落在字段注入里。
     */
    @Bean
    public com.scb.dshhub.service.plugin.PluginPublishAppService pluginPublishAppService(
            com.scb.dshhub.domain.plugin.PluginRepository plugins,
            com.scb.dshhub.domain.plugin.PluginVersionRepository versions,
            com.scb.dshhub.domain.plugin.preview.PluginPreviewRepository previews,
            com.scb.dshhub.service.plugin.PluginPublishAccessGuard accessGuard,
            com.scb.dshhub.repository.PluginVisibilityQueryRepository visibilityRequests,
            ObjectStorageService objectStorage,
            com.scb.dshhub.domain.audit.AuditLogService auditLogService,
            com.scb.dshhub.observability.RequestIdAccessor requestIdAccessor,
            com.fasterxml.jackson.databind.ObjectMapper objectMapper,
            java.time.Clock clock) {
        return new com.scb.dshhub.service.plugin.PluginPublishAppService(plugins, versions, previews,
                accessGuard, visibilityRequests, objectStorage, auditLogService, requestIdAccessor,
                objectMapper, clock);
    }

    @Bean
    public com.scb.dshhub.service.plugin.PluginVersionStateService pluginVersionStateService(
            com.scb.dshhub.domain.plugin.PluginRepository plugins,
            com.scb.dshhub.domain.plugin.PluginVersionRepository versions,
            com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository publicationTasks,
            PluginScanReportRepository reports,
            PluginScanWaiverRepository waivers,
            PluginIndexStateRepository indexStates,
            com.scb.dshhub.domain.namespace.NamespaceRepository namespaces,
            com.scb.dshhub.domain.namespace.NamespaceMemberRepository namespaceMembers,
            com.scb.dshhub.domain.plugin.index.PluginIconStorePort iconStore,
            com.scb.dshhub.domain.audit.AuditLogService auditLogService,
            com.scb.dshhub.observability.RequestIdAccessor requestIdAccessor,
            PluginSubmitRetryPolicy retryPolicy,
            java.time.Clock clock,
            com.scb.dshhub.domain.review.ReviewTaskRepository reviewTasks,
            org.springframework.context.ApplicationEventPublisher events) {
        return new com.scb.dshhub.service.plugin.PluginVersionStateService(plugins,
                versions, publicationTasks, reports, waivers, indexStates, namespaces, namespaceMembers, iconStore,
                auditLogService, requestIdAccessor, retryPolicy, clock, reviewTasks, events);
    }

    /**
     * 包内文件浏览的开关与请求预算（design §7.6.2 / tasks.md T12）。
     */
    @Bean
    public com.scb.dshhub.config.PluginStagedFileProperties pluginStagedFileProperties(
            @Value("${dshhub.plugin.file.browse-enabled:true}") boolean browseEnabled,
            @Value("${dshhub.plugin.file.index-timeout:PT5S}") Duration indexTimeout,
            @Value("${dshhub.plugin.file.read-timeout:PT10S}") Duration readTimeout,
            @Value("${dshhub.plugin.file.index-cache-ttl:PT10M}") Duration indexCacheTtl,
            @Value("${dshhub.plugin.file.index-cache-max:200}") int indexCacheMaxEntries) {
        return new com.scb.dshhub.config.PluginStagedFileProperties(browseEnabled, indexTimeout,
                readTimeout, indexCacheTtl, indexCacheMaxEntries);
    }

    /**
     * 暂存包清单缓存：键 {@code versionId + tarball sha512}，single-flight（§7.6.2）。
     */
    @Bean
    public PluginStagedFileIndexCache pluginStagedFileIndexCache(
            com.scb.dshhub.config.PluginStagedFileProperties pluginStagedFileProperties,
            Clock clock) {
        return new PluginStagedFileIndexCache(pluginStagedFileProperties, clock);
    }

    /**
     * 审核页包内文件浏览编排服务。刻意<b>不注入</b> {@code NpmRegistryPort}：
     * 数据源只有暂存包，410 之后不存在"回退私服/上游"的分支（§7.6.4，S11）。
     */
    @Bean
    public ReviewPluginDetailAppService reviewPluginDetailAppService(
            com.scb.dshhub.domain.plugin.PluginVersionRepository versions,
            com.scb.dshhub.domain.review.ReviewTaskRepository reviewTasks,
            com.scb.dshhub.domain.plugin.PluginRepository plugins,
            com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository reports,
            com.scb.dshhub.domain.namespace.NamespaceRepository namespaces,
            com.scb.dshhub.domain.review.ReviewPermissionChecker reviewPermissions,
            com.scb.dshhub.auth.rbac.RbacService rbac,
            ObjectStorageService objectStorage,
            PluginArchiveReaderPort pluginArchiveReader,
            PluginStagedFileIndexCache pluginStagedFileIndexCache,
            com.scb.dshhub.config.PluginStagedFileProperties pluginStagedFileProperties,
            ArchiveLimits pluginArchiveLimits,
            com.scb.dshhub.domain.audit.AuditLogService auditLogService,
            ObjectMapper objectMapper,
            RequestIdAccessor requestIdAccessor,
            MeterRegistry meterRegistry,
            Clock clock) {
        return new ReviewPluginDetailAppService(versions, reviewTasks,
                plugins, reports, namespaces, reviewPermissions, rbac,
                objectStorage, pluginArchiveReader, pluginStagedFileIndexCache,
                pluginStagedFileProperties, pluginArchiveLimits, auditLogService, objectMapper,
                requestIdAccessor, meterRegistry, clock);
    }
}
