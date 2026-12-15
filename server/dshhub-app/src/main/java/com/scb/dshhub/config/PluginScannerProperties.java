package com.scb.dshhub.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Plugin-specific scanner settings nested under {@code dshhub.security.scanner}. The master switch
 * and the HTTP timeouts are shared with the skill scanner ({@link SkillScannerProperties}); only
 * the plugin trust-check endpoint path differs.
 */
@Component
@ConfigurationProperties(prefix = "dshhub.security.scanner")
public class PluginScannerProperties {

    /** Scanner-relative path of the plugin trust-check gate (design §9.1). */
    private String pluginScanPath = "/scan-plugin-upload";

    public String getPluginScanPath() {
        return pluginScanPath;
    }

    public void setPluginScanPath(String pluginScanPath) {
        this.pluginScanPath = pluginScanPath;
    }
}
