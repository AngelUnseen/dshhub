package com.scb.dshhub.domain.plugin.submit;

import com.scb.dshhub.domain.namespace.NamespaceType;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;

/**
 * 扫描通过后的分流判定（design §5.2 / §5.3）：是否需要人工审核。
 *
 * <p>口径来自现有空间模型的唯一事实：个人空间就是"只有一个成员（OWNER）的普通团队空间"
 * （见 {@code PersonalNamespaceProvisioningService} 的类注释）。因此
 * <ul>
 *   <li>多成员团队空间 → 需审核：版本停在 {@code PENDING_REVIEW}，制品只在暂存区；</li>
 *   <li>单人空间（个人空间） → 免审：直接进入发布/上架，个人空间进度链不出现「等待审核」
 *       （PRD §11 验收 8）；</li>
 *   <li>{@code GLOBAL} / {@code CATALOG} 平台空间 → 免审，避免平台自身维护被自己的审核队列卡住。</li>
 * </ul>
 * 判定集中在此一处，worker 分支不再各自拼条件。
 */
public final class PluginSubmitRouting {

    private PluginSubmitRouting() {
    }

    public static boolean requiresReview(NamespaceType namespaceType, long memberCount) {
        if (namespaceType == null) {
            throw new IllegalArgumentException("namespaceType must not be null");
        }
        if (namespaceType != NamespaceType.TEAM) {
            return false;
        }
        return memberCount != 1;
    }

    /**
     * 扫描通过后的下一跳状态（不含审核通过/拒绝这两条人工边）。
     * 上传型来源与 npm/git 的差别只体现在这一处：{@code PUBLISHING} 只有上传型来源可达。
     */
    public static PluginVersionStatus nextStatusAfterScanPassed(PluginSubmitSource source,
                                                                   boolean requiresReview) {
        if (requiresReview) {
            return PluginVersionStatus.PENDING_REVIEW;
        }
        return source != null && source.requiresPublication()
                ? PluginVersionStatus.PUBLISHING
                : PluginVersionStatus.PUBLISHED;
    }
}
