package com.scb.dshhub.config;

import com.scb.dshhub.domain.security.SecurityScanner;
import com.scb.dshhub.infra.scanner.PluginScannerAdapter;
import com.scb.dshhub.infra.scanner.PluginScannerService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the plugin scanner into the shared scan runtime. Gated by the same master switch as the
 * skill scanner, with {@code plugin-enabled} as the per-product opt-out that defaults to on.
 *
 * <p>It injects the concrete {@link PluginScannerService} rather than a domain port: the transport
 * has exactly one consumer (the adapter) and one implementation, so an interface would only add
 * indirection without a second side to swap.
 */
@Configuration
@ConditionalOnProperty(prefix = "dshhub.security.scanner", name = "enabled", havingValue = "true")
public class PluginScannerConfig {

    @Bean
    @ConditionalOnProperty(prefix = "dshhub.security.scanner", name = "plugin-enabled",
            havingValue = "true", matchIfMissing = true)
    public SecurityScanner pluginScanner(PluginScannerService scanner) {
        return new PluginScannerAdapter(scanner);
    }
}
