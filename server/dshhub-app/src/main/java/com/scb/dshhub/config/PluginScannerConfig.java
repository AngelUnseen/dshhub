package com.scb.dshhub.config;

import com.scb.dshhub.domain.security.SecurityScanner;
import com.scb.dshhub.infra.http.HttpClient;
import com.scb.dshhub.infra.scanner.PluginScannerAdapter;
import com.scb.dshhub.infra.scanner.PluginScannerService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the plugin scanner into the shared scan runtime. Gated by the same master switch as the
 * skill scanner, so the two scan families share one on/off switch.
 *
 * <p>It injects the concrete {@link PluginScannerService} rather than a domain port: the transport
 * has exactly one consumer (the adapter) and one implementation, so an interface would only add
 * indirection without a second side to swap.
 */
@Configuration
@ConditionalOnProperty(prefix = "dshhub.security.scanner", name = "enabled", havingValue = "true")
public class PluginScannerConfig {

    @Bean
    public SecurityScanner pluginScanner(PluginScannerService scanner) {
        return new PluginScannerAdapter(scanner);
    }

    @Bean
    public PluginScannerService pluginScannerService(
            @Qualifier("pluginScanHttpClient") HttpClient httpClient,
            SkillScannerProperties scannerProperties,
            PluginScannerProperties pluginProperties) {
        return new PluginScannerService(
                httpClient,
                scannerProperties.getBaseUrl(),
                pluginProperties.getPluginScanPath());
    }
}
