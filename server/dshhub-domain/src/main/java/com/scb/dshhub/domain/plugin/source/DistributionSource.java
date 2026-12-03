package com.scb.dshhub.domain.plugin.source;

/** 已上架版本的分发来源；刻意封闭为三种，探测失败只能返回 Unavailable，不得静默降级。 */
public sealed interface DistributionSource permits DistributionSource.Npm, DistributionSource.Git,
        DistributionSource.Unavailable {

    String kind();

    record Npm(String registryUrl, String packageName, String version) implements DistributionSource {
        @Override
        public String kind() {
            return "npm";
        }
    }

    record Git(String repositoryUrl, String commit) implements DistributionSource {
        @Override
        public String kind() {
            return "git";
        }
    }

    record Unavailable(String reasonCode) implements DistributionSource {
        @Override
        public String kind() {
            return "unavailable";
        }
    }
}
