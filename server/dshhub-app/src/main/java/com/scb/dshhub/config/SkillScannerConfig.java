package com.scb.dshhub.config;

import com.scb.dshhub.domain.security.ScanTaskProducer;
import com.scb.dshhub.domain.security.SecurityScanner;
import com.scb.dshhub.domain.security.SecurityScannerRegistry;
import com.scb.dshhub.infra.http.HttpClient;
import com.scb.dshhub.infra.http.WebClientHttpClient;
import com.scb.dshhub.infra.scanner.ScanOptions;
import com.scb.dshhub.infra.scanner.SkillScannerAdapter;
import com.scb.dshhub.infra.scanner.SkillScannerService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;

@Configuration
public class SkillScannerConfig {

    private static final Logger log = LoggerFactory.getLogger(SkillScannerConfig.class);

    @Bean
    @ConditionalOnProperty(prefix = "dshhub.security.scanner", name = "enabled", havingValue = "true")
    public HttpClient scannerHttpClient(
            WebClient.Builder webClientBuilder,
            SkillScannerProperties properties
    ) {
        int readTimeoutMs = properties.getReadTimeoutMs();
        int connectTimeoutMs = properties.getConnectTimeoutMs();

        log.info("Creating scanner-specific HttpClient with connectTimeout={}ms, readTimeout={}ms",
                connectTimeoutMs, readTimeoutMs);

        // Configure connection pool to avoid stale connections and improve reliability
        reactor.netty.resources.ConnectionProvider connectionProvider =
                reactor.netty.resources.ConnectionProvider.builder("scanner-pool")
                .maxConnections(10)
                .maxIdleTime(Duration.ofSeconds(20))
                .maxLifeTime(Duration.ofSeconds(60))
                .pendingAcquireTimeout(Duration.ofSeconds(45))
                .evictInBackground(Duration.ofSeconds(30))
                .build();

        reactor.netty.http.client.HttpClient reactorClient = reactor.netty.http.client.HttpClient.create(connectionProvider)
                .followRedirect(false)
                .responseTimeout(Duration.ofMillis(readTimeoutMs))
                .option(io.netty.channel.ChannelOption.CONNECT_TIMEOUT_MILLIS, connectTimeoutMs);

        ExchangeStrategies strategies = ExchangeStrategies.builder()
                .codecs(configurer -> configurer.defaultCodecs().maxInMemorySize(100 * 1024 * 1024))
                .build();

        WebClient webClient = webClientBuilder.clone()
                .clientConnector(new ReactorClientHttpConnector(reactorClient))
                .exchangeStrategies(strategies)
                .build();

        log.info("Scanner HttpClient created with connection pool (maxConn=10, maxIdleTime=20s, evictInterval=30s)");
        return new WebClientHttpClient(webClient);
    }

    @Bean
    @ConditionalOnProperty(prefix = "dshhub.security.scanner", name = "enabled", havingValue = "true")
    public SkillScannerService skillScannerService(HttpClient scannerHttpClient,
                                                   SkillScannerProperties properties) {
        log.info("Creating SkillScannerService with baseUrl={}", properties.getBaseUrl());
        return new SkillScannerService(
                scannerHttpClient,
                properties.getBaseUrl(),
                properties.getSkillScanPath(),
                properties.getHealthPath()
        );
    }

    @Bean
    @ConditionalOnProperty(prefix = "dshhub.security.scanner", name = "enabled", havingValue = "true")
    public SecurityScanner securityScanner(SkillScannerService skillScannerService,
                                           SkillScannerProperties properties) {
        ScanOptions scanOptions = buildScanOptions(properties);
        return new SkillScannerAdapter(skillScannerService, properties.getMode(), scanOptions);
    }

    /**
     * Resolves the adapter per scan task. Every {@link SecurityScanner} bean declares its own
     * scanner type, so adding the plugin adapter needs no change here.
     */
    @Bean
    public SecurityScannerRegistry securityScannerRegistry(
            org.springframework.beans.factory.ObjectProvider<SecurityScanner> scanners) {
        return new SecurityScannerRegistry(scanners.orderedStream().toList());
    }

    private ScanOptions buildScanOptions(SkillScannerProperties properties) {
        SkillScannerProperties.Analyzers analyzers = properties.getAnalyzers();
        return new ScanOptions(
                analyzers.isBehavioral(),
                analyzers.isLlm(),
                analyzers.getLlmProvider(),
                analyzers.getLlmConsensusRuns(),
                properties.getPolicy().getPreset(),
                analyzers.isMeta(),
                analyzers.isAiDefense(),
                analyzers.getAiDefenseApiKey(),
                analyzers.isVirusTotal(),
                analyzers.isTrigger()
        );
    }

    @Bean
    @ConditionalOnMissingBean(ScanTaskProducer.class)
    @ConditionalOnProperty(prefix = "dshhub.security.scanner", name = "enabled", havingValue = "false", matchIfMissing = true)
    public ScanTaskProducer noOpScanTaskProducer() {
        return task -> {
        };
    }
}
