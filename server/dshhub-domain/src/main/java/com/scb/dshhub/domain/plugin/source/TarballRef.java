package com.scb.dshhub.domain.plugin.source;

import java.nio.file.Path;

/** tarball 物化到暂存区后的结果（路径、大小、sha512）。 */
public record TarballRef(Path path, long sizeBytes, String sha512) {
}
