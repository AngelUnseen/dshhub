package com.scb.dshhub.domain.plugin.source;

import java.nio.file.Path;

/** Git 来源解析出站端口；v1 只交付 SSH 实现。 */
public interface GitSourcePort {

        /** 把 ref 解析为完整的 40 位小写 commit id。 */
    String resolveCommit(String url, String ref);

    Path exportTree(String url, String commit, Path target);
}
