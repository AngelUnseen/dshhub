package com.scb.dshhub.domain.plugin.scan;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 治理侧完整报告的读取口径（design §7.2，{@code PRD §11} 验收 24 的判定面）。
 *
 * <p>断言方式是"逐格"的权限矩阵 + 三条反例，因为这个判定是 v2.20 ② 之后
 * 唯一还能看到 {@code 文件:行号} 证据的入口：
 * <ul>
 *   <li>反例 1：把匿名当成"能读"——id 是自增的，等于把证据公开；</li>
 *   <li>反例 2：只认提交者、不认空间成员——审核人打开提交详情会 403，
 *       于是审核流程被迫绕过站点去查库；</li>
 *   <li>反例 3：空间解析不出来时按"放行"兜底——数据不完整时最安全的默认值是拒绝。</li>
 * </ul>
 */
class PluginScanReportAccessPolicyTest {

    private static final Long NAMESPACE_ID = 42L;
    private static final String SUBMITTER = "user-submitter";

    @Test
    @DisplayName("提交者本人可读")
    void submitterCanRead() {
        assertThat(PluginScanReportAccessPolicy.canRead(NAMESPACE_ID, SUBMITTER, SUBMITTER,
                Set.of(), Set.of())).isTrue();
    }

    @Test
    @DisplayName("该提交所属空间的成员可读（含 OWNER / ADMIN，它们在成员集合里）")
    void namespaceMemberCanRead() {
        assertThat(PluginScanReportAccessPolicy.canRead(NAMESPACE_ID, SUBMITTER, "user-member",
                Set.of(NAMESPACE_ID), Set.of())).isTrue();
    }

    @Test
    @DisplayName("平台 SKILL_ADMIN / SUPER_ADMIN 可读（与技能侧 SecurityAuditController 同口径）")
    void platformReviewersCanRead() {
        assertThat(PluginScanReportAccessPolicy.canRead(NAMESPACE_ID, SUBMITTER, "user-admin",
                Set.of(), Set.of("SKILL_ADMIN"))).isTrue();
        assertThat(PluginScanReportAccessPolicy.canRead(NAMESPACE_ID, SUBMITTER, "user-admin",
                Set.of(), Set.of("SUPER_ADMIN"))).isTrue();
    }

    @Test
    @DisplayName("非成员 / 其他空间的成员 / 匿名一律拒绝")
    void everybodyElseIsRejected() {
        assertThat(PluginScanReportAccessPolicy.canRead(NAMESPACE_ID, SUBMITTER, "user-other",
                Set.of(), Set.of("USER"))).isFalse();
        assertThat(PluginScanReportAccessPolicy.canRead(NAMESPACE_ID, SUBMITTER, "user-other",
                Set.of(7L), Set.of("USER"))).isFalse();
        assertThat(PluginScanReportAccessPolicy.canRead(NAMESPACE_ID, SUBMITTER, null,
                Set.of(NAMESPACE_ID), Set.of())).isFalse();
        assertThat(PluginScanReportAccessPolicy.canRead(NAMESPACE_ID, SUBMITTER, "  ",
                Set.of(NAMESPACE_ID), Set.of())).isFalse();
    }

    @Test
    @DisplayName("空间解析不出来时按拒绝处理；仅当平台角色放行时才不受影响")
    void unknownNamespaceIsDeniedUnlessPlatformRole() {
        assertThat(PluginScanReportAccessPolicy.canRead(null, SUBMITTER, "user-member",
                Set.of(NAMESPACE_ID), Set.of())).isFalse();
        assertThat(PluginScanReportAccessPolicy.canRead(null, null, "user-admin",
                Set.of(), Set.of("SUPER_ADMIN"))).isTrue();
    }

    @Test
    @DisplayName("角色与成员集合为 null 时不抛异常（安全链缺投影是常见回归）")
    void nullCollectionsAreTolerated() {
        assertThat(PluginScanReportAccessPolicy.canRead(NAMESPACE_ID, SUBMITTER, SUBMITTER,
                null, null)).isTrue();
        assertThat(PluginScanReportAccessPolicy.canRead(NAMESPACE_ID, SUBMITTER, "user-other",
                null, null)).isFalse();
    }
}
