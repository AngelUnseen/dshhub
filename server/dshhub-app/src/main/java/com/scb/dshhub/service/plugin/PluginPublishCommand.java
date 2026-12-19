package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import java.util.List;

/**
 * 受理命令：{@code POST /plugins/{ns}/publish} 的 multipart 入参翻译。
 *
 * <p>与技能侧 {@code POST /skills/{ns}/publish} 同形：<b>一个请求同时携带字节与元信息</b>。
 * 包坐标（包名 / 版本 / sha512 / commit）一律由服务端解析结果决定，客户端夹带也进不到这里——
 * 这是「受理只认自己的解析结果」在类型上的保证，而不是运行期的一次字段校验。
 *
 * <p>展示三项（{@code displayName} / {@code shortDescription} / {@code overview}）是用户输入，
 * 与包坐标是两条独立来源：它们只影响市场里的标题与简介，不参与任何一致性校验。
 * 传 {@code null} 表示「沿用包内自带值」，不是「清空」。
 *
 * @param namespaceSlug     目标空间
 * @param sourceType        {@code zip} / {@code git}
 * @param originalFilename  上传文件名，只用于日志与错误上下文
 * @param bytes             zip 字节；git 来源为 {@code null}
 * @param gitUrl            仓库地址；zip 来源为 {@code null}
 * @param visibility        可见范围；缺失或非法一律 400，绝不兜底成 PUBLIC
 * @param confirmedWarnings 用户确认过的提示码
 * @param displayName       展示名；{@code null} 时回落包内 {@code dsh.displayName} 或包名
 * @param shortDescription  一句话简介；{@code null} 时回落包内 {@code description}
 * @param overview          详细概览（Markdown）；{@code null} 时回落包内 {@code dsh.overview} 或 README
 * @param avatarAction      头像动作；缺失按 {@link AvatarAction#KEEP} 处理（与技能侧同口径）
 * @param avatarUploadId    {@code REPLACE} 时必填的头像暂存 id
 */
public record PluginPublishCommand(String namespaceSlug,
                                   String sourceType,
                                   String originalFilename,
                                   byte[] bytes,
                                   String gitUrl,
                                   String visibility,
                                   List<String> confirmedWarnings,
                                   String displayName,
                                   String shortDescription,
                                   String overview,
                                   AvatarAction avatarAction,
                                   String avatarUploadId, String expectedSlug, String expectedPackageName) {

    public PluginPublishCommand(String namespaceSlug, String sourceType, String originalFilename, byte[] bytes, String gitUrl, String visibility, List<String> confirmedWarnings, String displayName, String shortDescription, String overview, AvatarAction avatarAction, String avatarUploadId) {
        this(namespaceSlug, sourceType, originalFilename, bytes, gitUrl, visibility, confirmedWarnings, displayName, shortDescription, overview, avatarAction, avatarUploadId, null, null);
    }

    /**
     * 头像动作。{@code REMOVE} 只在「更新现有插件」出现，且必须冻结进版本：
     * 上架时清空 {@code active_avatar_id}，并压住包内图标的兜底，否则删除会被新包图标覆盖。
     */
    public enum AvatarAction {
        KEEP, REPLACE, REMOVE
    }

    public PluginPublishCommand {
        confirmedWarnings = confirmedWarnings == null ? List.of() : List.copyOf(confirmedWarnings);
        avatarAction = avatarAction == null ? AvatarAction.KEEP : avatarAction;
    }

    /** 把入参翻译成包来源；来源类型非法时在这里就 400。 */
    public PluginPackageCommand packageCommand() {
        return PluginPackageCommand.parseSourceType(sourceType) == PluginSubmitSource.GIT
                ? PluginPackageCommand.git(gitUrl)
                : PluginPackageCommand.zip(originalFilename, bytes);
    }
}
