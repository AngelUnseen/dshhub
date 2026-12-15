package com.scb.dshhub.config;

import com.scb.dshhub.domain.plugin.validation.PluginPublishProperties;
import com.scb.dshhub.infra.http.HttpClient;
import com.scb.dshhub.infra.http.WebClientHttpClient;
import com.scb.dshhub.infra.plugin.git.GitRepositoryExporter;
import com.scb.dshhub.infra.plugin.git.GitRepositorySource;
import com.scb.dshhub.infra.plugin.git.GitSourceConfig;
import com.scb.dshhub.infra.plugin.git.GitSourceResolver;
import com.scb.dshhub.infra.plugin.git.GitTransportSelector;
import com.scb.dshhub.infra.plugin.git.HttpsTokenGitResolver;
import com.scb.dshhub.infra.plugin.git.SshHostKeyPinner;
import com.scb.dshhub.infra.plugin.git.SshKeyGitResolver;
import com.scb.dshhub.infra.plugin.npm.NpmRegistryHttpClient;
import io.netty.channel.ChannelOption;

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
 * 插件市场里无法用组件注解表达的装配点：三个超时预算不同的 HTTP 客户端、双实例的
 * npm 适配器工厂，以及需要条件选择的 Git 解析器。其余配置与适配器均由组件扫描注册。
 */
@Configuration
public class PluginMarketConfig {

    @Bean
    public HttpClient pluginScanHttpClient(WebClient.Builder webClientBuilder,
                                           @Value("${dshhub.security.scanner.connect-timeout-ms:5000}") int connectTimeoutMs,
                                           @Value("${dshhub.security.scanner.read-timeout-ms:900000}") int readTimeoutMs) {
        reactor.netty.http.client.HttpClient reactorClient = reactor.netty.http.client.HttpClient.create()
                .followRedirect(false)
                .responseTimeout(Duration.ofMillis(readTimeoutMs))
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, connectTimeoutMs);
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
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, connectTimeoutMs);
        WebClient webClient = webClientBuilder.clone()
                .clientConnector(new ReactorClientHttpConnector(reactorClient))
                .build();
        return new WebClientHttpClient(webClient);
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
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 1000);
        WebClient webClient = webClientBuilder.clone()
                .clientConnector(new ReactorClientHttpConnector(reactorClient))
                .build();
        return new WebClientHttpClient(webClient);
    }

    /**
     * 探测专用的 registry 客户端：与受理链路的 {@code NpmRegistryHttpClient} 分开，
     * 因为适配器绑定客户端、两者超时预算不同（2s vs 15s）。
     *
     * <p><b>当前无消费者</b>：分发来源判定已改为以本地库状态为准
     * （{@code DefaultPluginDistributionSourceResolver} 不再读 registry），这里保留工厂方法
     * 是为了让"落地巡检"这类旁路任务复用同一份短超时客户端，而不是回头把判据搬进读路径。
     */
    @Bean
    @Qualifier("probeRegistryPort")
    public NpmRegistryHttpClient probeRegistryPort(
            @Qualifier("pluginIndexProbeHttpClient") HttpClient pluginIndexProbeHttpClient,
            @Value("${dshhub.plugin.npm.registry-url:}") String registryUrl,
            @Value("${dshhub.plugin.npm.publish-url:}") String publishUrl,
            @Value("${dshhub.plugin.npm.registry-username:}") String registryUsername,
            @Value("${dshhub.plugin.npm.registry-password:}") String registryPassword) {
        return new NpmRegistryHttpClient(pluginIndexProbeHttpClient,
                registryUrl, publishUrl, registryUsername, registryPassword);
    }

    @Bean
    public SshHostKeyPinner sshHostKeyPinner(GitSourceConfig gitSourceConfig) {
        if (!gitSourceConfig.gitEnabled()) {
            return SshHostKeyPinner.rejectAll();
        }
        // 解析失败在启动期抛出：缺 pin / 双 pin 冲突属于 fail-closed 场景。
        return SshHostKeyPinner.create(gitSourceConfig);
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
    public GitSourceResolver gitSourceResolver(GitSourceConfig gitSourceConfig,
                                               SshHostKeyPinner sshHostKeyPinner,
                                               Clock clock) {
        SshKeyGitResolver ssh = new SshKeyGitResolver(gitSourceConfig, sshHostKeyPinner, clock);
        return GitTransportSelector.select(gitSourceConfig, ssh, new HttpsTokenGitResolver());
    }

    /**
     * 上层唯一可见的 Git 形状：可达性检查 + 导出文件，其余（clone、临时目录、遍历、清理）都在 infra。
     *
     * <p>Bean 刻意返回 {@link GitRepositorySource} 而不是实现类：调用方按类型注入时看不到
     * {@code Path}、{@code Duration} 这类实现参数，也就不会有人在业务层重新拼一遍 clone + walk。
     */
    @Bean
    public GitRepositorySource gitRepositorySource(GitSourceResolver gitSourceResolver,
                                                   GitSourceConfig gitSourceConfig,
                                                   PluginPublishProperties publishProperties) {
        return new GitRepositoryExporter(gitSourceResolver, gitSourceConfig, publishProperties);
    }

}
