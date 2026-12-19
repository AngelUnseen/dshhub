package com.scb.dshhub.domain.plugin.validation;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 插件包发布的资源上限，与技能侧 {@code SkillPublishProperties} 同构：字段命名与语义一致，
 * 配置前缀为 {@code dshhub.publish.plugin}（不走环境变量注入，由 application.yml 配置）。
 *
 * <p>超限直接拒绝，不截断。默认值与插件发布包口径一致：5000 个文件、单文件 50 MiB、
 * 整包 500 MiB。
 */
@Component
@ConfigurationProperties(prefix = "dshhub.publish.plugin")
public class PluginPublishProperties {

    private int maxFileCount = 5000;
    private long maxSingleFileSize = 50L * 1024L * 1024L;
    private long maxPackageSize = 500L * 1024L * 1024L;

    public PluginPublishProperties() {
    }

    public PluginPublishProperties(int maxFileCount, long maxSingleFileSize, long maxPackageSize) {
        this.maxFileCount = maxFileCount;
        this.maxSingleFileSize = maxSingleFileSize;
        this.maxPackageSize = maxPackageSize;
    }

    public int getMaxFileCount() {
        return maxFileCount;
    }

    public void setMaxFileCount(int maxFileCount) {
        this.maxFileCount = maxFileCount;
    }

    public long getMaxSingleFileSize() {
        return maxSingleFileSize;
    }

    public void setMaxSingleFileSize(long maxSingleFileSize) {
        this.maxSingleFileSize = maxSingleFileSize;
    }

    public long getMaxPackageSize() {
        return maxPackageSize;
    }

    public void setMaxPackageSize(long maxPackageSize) {
        this.maxPackageSize = maxPackageSize;
    }
}
