package com.scb.dshhub.domain.plugin.scan;

import java.util.Objects;
import java.util.Set;

/**
 * 治理侧完整报告的读取口径（design §7.2 {@code GET /api/v1/plugins/scan-reports/{id}}）。
 *
 * <p>为什么这条判定必须是一个独立的纯函数，而不是散在控制器里：
 * <ol>
 *   <li><b>它是"谁能看证据"的唯一答案</b>：v2.20 ② 把披露全部撤到治理侧之后，
 *       这个端点就是唯一还能读到 {@code 文件:行号} 证据的地方——判定一旦被复制成两份，
 *       总有一天会有一份忘记加 {@code SKILL_ADMIN}，或者反过来把空间成员判成匿名可读；</li>
 *   <li><b>它不能依赖仓储</b>：成员关系与平台角色由调用方（安全链投影）解析好后传进来，
 *       纯函数才可以用"逐格"的方式钉住权限矩阵（{@code PRD §11} 验收 24 的判定面）。</li>
 * </ol>
 *
 * <p>放行集合与 {@code SecurityAuditController#canViewAudit}（技能侧同语义端点）逐项一致：
 * 平台 {@code SUPER_ADMIN} / {@code SKILL_ADMIN}、提交者本人、该提交所属空间的成员
 * （空间 {@code OWNER} / {@code ADMIN} 也在成员集合里）。
 *
 * <p>刻意<b>不</b>放行"任何人只要有 id 就能读"：报告 id 是自增的，可枚举。
 */
public final class PluginScanReportAccessPolicy {

    /** 平台治理角色：可读全部报告（与技能侧 {@code SecurityAuditController} 同口径）。 */
    public static final String SUPER_ADMIN = "SUPER_ADMIN";
    public static final String SKILL_ADMIN = "SKILL_ADMIN";

    private PluginScanReportAccessPolicy() {
    }

    /**
     * 判定一次治理侧报告读取。
     *
     * @param submissionNamespaceId 该次提交所属空间 id；{@code null} 表示无法解析（按拒绝处理）
     * @param submittedBy 提交者用户 id
     * @param userId 当前用户 id；{@code null} 表示匿名
     * @param memberNamespaceIds 当前用户所在空间 id 集合（含 OWNER / ADMIN）
     * @param platformRoles 当前用户平台角色集合；{@code null} 视为空
     * @return 是否允许读取完整证据
     */
    public static boolean canRead(Long submissionNamespaceId,
                                  String submittedBy,
                                  String userId,
                                  Set<Long> memberNamespaceIds,
                                  Set<String> platformRoles) {
        Set<String> roles = platformRoles == null ? Set.of() : platformRoles;
        if (roles.contains(SUPER_ADMIN) || roles.contains(SKILL_ADMIN)) {
            return true;
        }
        // 匿名一律拒绝：这条端点需要登录（安全链里是 authenticated），
        // 这里再判一次是因为"控制器忘了取 principal"是很容易发生的回归。
        if (userId == null || userId.isBlank()) {
            return false;
        }
        if (Objects.equals(userId, submittedBy)) {
            return true;
        }
        if (submissionNamespaceId == null) {
            // 空间解析不出来时宁可拒绝：把"数据不完整"当成"谁都能看"是最糟的默认值。
            return false;
        }
        return memberNamespaceIds != null && memberNamespaceIds.contains(submissionNamespaceId);
    }
}
