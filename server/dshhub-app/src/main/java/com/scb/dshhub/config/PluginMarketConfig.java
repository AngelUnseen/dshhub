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
import io.netty.channel.ChannelOption;

import java.time.Clock;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * 插件市场里无法用组件注解表达的装配点：扫描与 npm 代发两个 HTTP 客户端、以及需要
 * 条件选择的 Git 解析器。其余配置与适配器均由组件扫描注册。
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

    /**
     * npm 代发专用 HTTP 客户端：必须禁用重定向（PUT 被 302 会静默变成 GET），
     * 单次请求预算由 {@code NpmRegistryHttpClient} 按 publish / login 分别控制。
     */
    @Bean
    public HttpClient pluginNpmHttpClient(WebClient.Builder webClientBuilder) {
        reactor.netty.http.client.HttpClient reactorClient = reactor.netty.http.client.HttpClient.create()
                .followRedirect(false)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 10_000);
        WebClient webClient = webClientBuilder.clone()
                .clientConnector(new ReactorClientHttpConnector(reactorClient))
                .exchangeStrategies(ExchangeStrategies.builder()
                        .codecs(configurer -> configurer.defaultCodecs().maxInMemorySize(1024 * 1024))
                        .build())
                .build();
        return new WebClientHttpClient(webClient);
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
