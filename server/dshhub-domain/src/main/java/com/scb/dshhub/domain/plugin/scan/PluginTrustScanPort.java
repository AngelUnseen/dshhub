package com.scb.dshhub.domain.plugin.scan;

import java.nio.file.Path;

/** 调用共享可信扫描器的出站端口。 */
public interface PluginTrustScanPort {

    TrustCheckReport scan(Path tarball, String packageName, String version, String spec);
}
