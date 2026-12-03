package com.scb.dshhub.domain.plugin.source;

import java.nio.file.Path;

/** npm 元数据解析、tarball 下载与发布用的出站端口。 */
public interface NpmRegistryPort {

    NpmPackageMetadata resolveMetadata(String packageName, String versionOrDistTag);

        /** 从 registry 的 {@code latest} dist-tag 解析最新非预发布版本；提交时冻结，后续链路不再重解析。 */
    NpmPackageMetadata resolveLatest(String packageName);

    TarballRef downloadTarball(String packageName, String version, Path target);

    default boolean supportsPublication() {
        return false;
    }

    void publish(Path tarball, String packageName, String version);

    RegistryProbe probeAnonymousRead();
}
