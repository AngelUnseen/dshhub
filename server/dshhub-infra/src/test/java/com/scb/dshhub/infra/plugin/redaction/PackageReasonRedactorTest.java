package com.scb.dshhub.infra.plugin.redaction;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 失败原因脱敏的口径锁定。
 *
 * <p>两件事必须成立：容器绝对路径不出现在作者眼前（它泄漏内部布局，也不是可用的信息），
 * 长度落在界面与审计都能承受的预算内。扫描与构建共用同一份实现——两边各写一份必然在
 * 正则与截断上漂移，界面上就会出现两种风格的同一句话。
 */
class PackageReasonRedactorTest {

    @Test
    void replacesContainerAndHostPaths() {
        assertThat(PackageReasonRedactor.part("could not read /tmp/dshhub-plugin-scans/x/package/package.json"))
                .isEqualTo("could not read <package>");
        assertThat(PackageReasonRedactor.part("failed at /work/build-7f3a/src/index.ts:12"))
                .isEqualTo("failed at <package>:12");
        assertThat(PackageReasonRedactor.part("locked C:\\Users\\Admin\\work\\pkg.json"))
                .isEqualTo("locked <package>");
    }

    @Test
    void keepsPackageRelativePathsBecauseTheyAreActionable() {
        // 相对路径是作者能自己对照的：剥掉它反而让人不知道改哪个文件。
        assertThat(PackageReasonRedactor.part("missing entry lib/index.js")).isEqualTo("missing entry lib/index.js");
    }

    @Test
    void flattensNewlinesAndTabs() {
        assertThat(PackageReasonRedactor.part("line one\r\n\tline two"))
                .isEqualTo("line one line two");
    }

    @Test
    void capsASinglePart() {
        String capped = PackageReasonRedactor.part("x".repeat(1000));
        assertThat(capped).hasSize(PackageReasonRedactor.MAX_PART_CHARS);
    }

    @Test
    void joinsPartsAndSkipsBlankOnes() {
        String reason = PackageReasonRedactor.reason("Plugin build failed: ",
                List.of("esbuild exited with code 1", "   ", ""),
                "unknown", ". Fix the package.");

        assertThat(reason).isEqualTo("Plugin build failed: esbuild exited with code 1. Fix the package.");
    }

    @Test
    void fallsBackWhenEveryPartIsBlank() {
        assertThat(PackageReasonRedactor.reason("Plugin build failed: ", List.of(" ", ""), "the build failed", null))
                .isEqualTo("Plugin build failed: the build failed");
    }

    @Test
    void capsTheWholeSentenceIncludingPrefixAndGuidance() {
        String reason = PackageReasonRedactor.reason("Plugin build failed: ",
                List.of("a".repeat(300), "b".repeat(300)),
                "unknown", ". Fix it.");

        assertThat(reason).hasSize(PackageReasonRedactor.MAX_REASON_CHARS);
        assertThat(reason).startsWith("Plugin build failed: ");
    }

    @Test
    void nullPartBecomesEmptyInsteadOfNull() {
        assertThat(PackageReasonRedactor.part(null)).isEmpty();
    }
}
