package com.scb.dshhub.domain.plugin.validation;

import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 「上传的字节必须已经是构建产物」的<b>唯一</b>闸门：预览与发布共用同一条判定、同一句文案。
 *
 * <p>平台只收构建产物：作者必须在本地执行 {@code build}（并 {@code pack}）后上传，平台按原样分发。
 * <b>不在服务端构建、也不代作者构建</b>，因此一个源码树进来只有两条路——
 * 要么在被分发前就拒掉，要么上线一个装不上的包。
 *
 * <p>两条判据各自对应一种「这不是产物」：
 *
 * <ul>
 *   <li><b>lockfile</b>：{@code npm pack} / {@code bun pm pack} 不会把 lockfile 打进产物，
 *       所以包里还有 lockfile 就说明这是源码树（哪怕它顺手带了一个陈旧的 {@code dist/}）；</li>
 *   <li><b>声明的入口缺失</b>：{@code exports} / {@code main} / {@code dsh.main} 指向的文件
 *       不在包里，说明作者只交了源码，入口要等构建才产出。</li>
 * </ul>
 *
 * <p>细节串保持英文、模板负责本地化：与 {@code error.plugin.publish.package.invalid} 同一形态，
 * 不在 Java 里拼中文。{@code details.reason} 同时填进文案的 {@code {0}}，机器可读与人类可读
 * 是同一条事实，不会出现「日志里有原因、界面上只有占位符」。
 */
public final class PluginBuildArtifactRule {

    /** {@code messages*.properties} 里的文案码；四语言各一条，都必须带 {@code {0}}。 */
    public static final String MESSAGE_CODE = "error.plugin.publish.buildRequired";

    /** 冻结的错误码（{@code PluginMarketContract#ERROR_CODES}）；前端按它选兜底文案与动作。 */
    public static final String ERROR_CODE = "PLUGIN_PACKAGE_BUILD_REQUIRED";

    /** 与打包工具的排除规则同源：这几种文件名代表「这是一棵源码树」。 */
    private static final Set<String> LOCKFILES = Set.of(
            "bun.lock", "bun.lockb", "package-lock.json", "pnpm-lock.yaml", "yarn.lock");

    private static final String PACKAGE_JSON = "package.json";

    private PluginBuildArtifactRule() {
    }

    /**
     * 校验这是一份构建产物，不是源码树。
     *
     * <p>在完整内容校验<b>之前</b>调用：一个源码包同时会触发「入口缺失」等若干条内容规则，
     * 那些说法都指向「包被改坏了」，而真正可执行的下一步是「先在本地构建」。
     *
     * @throws DomainBadRequestException 上传的是源码树或缺入口的半成品
     */
    public static void requireBuiltArtifact(List<PackageEntry> entries, PluginMetadata metadata,
                                            PluginPackageValidator validator) {
        String lockfile = lockfileOf(entries);
        if (lockfile != null) {
            throw reject("the package still contains " + lockfile
                    + ", which only source trees carry");
        }
        for (PluginPackageValidator.EntryDeclaration declared : validator.entryDeclarations(entries, metadata)) {
            if (declared.path() != null && !declared.present()) {
                throw reject("the declared entry " + declared.path()
                        + (declared.declaredBy() == null || declared.declaredBy().isBlank()
                                ? ""
                                : " (declared by " + declared.declaredBy() + ")")
                        + " is missing from the package");
            }
        }
    }

    /**
     * 包内 lockfile 的路径，没有则 {@code null}。
     *
     * <p>只看 {@code package.json} 所在的那一层：{@code test/fixtures/} 里随包带的 lockfile
     * 不代表这棵树要被构建，按任意深度匹配会误拒一类正常的产物。
     */
    static String lockfileOf(List<PackageEntry> entries) {
        String baseDirectory = PackageEntries.findRootFile(entries, PACKAGE_JSON)
                .map(PackageEntries::directoryOf)
                .orElse("");
        for (PackageEntry entry : entries) {
            if (!PackageEntries.directoryOf(entry).equals(baseDirectory)) {
                continue;
            }
            String name = entry.path().substring(entry.path().lastIndexOf('/') + 1);
            if (LOCKFILES.contains(name.toLowerCase(Locale.ROOT))) {
                return entry.path();
            }
        }
        return null;
    }

    /** 供调用方判断「要不要再跑一遍入口校验」时读取同一份声明，避免两处各解析一次清单。 */
    public static boolean hasMissingEntry(List<PackageEntry> entries, PluginMetadata metadata,
                                          PluginPackageValidator validator) {
        return validator.entryDeclarations(entries, metadata).stream()
                .anyMatch(declared -> declared.path() != null && !declared.present());
    }

    /** 统一的拒绝形态：机器可读的 {@code details.reason} 与消息参数是同一个值。 */
    private static DomainBadRequestException reject(String reason) {
        return new DomainBadRequestException(MESSAGE_CODE, ERROR_CODE, Map.of("reason", reason), reason);
    }

    /** 仅用于测试与诊断：包内是否有 lockfile。 */
    public static Optional<String> lockfile(List<PackageEntry> entries) {
        return Optional.ofNullable(lockfileOf(entries));
    }
}
