package com.scb.dshhub.domain.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scb.dshhub.domain.shared.PackageContentFingerprint.FileHash;
import com.scb.dshhub.domain.skill.SkillFingerprint;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * 内容指纹的口径锁定。
 *
 * <p>两件事必须同时成立，否则「重新构建」会让作者看到哈希无端变化：
 *
 * <ol>
 *   <li><b>顺序无关</b>：目录遍历顺序、打包顺序都不能影响结论；</li>
 *   <li><b>技能侧与插件侧同值</b>：算法只允许存在一份，两边各写一份必然在排序或分隔符上漂移。</li>
 * </ol>
 */
class PackageContentFingerprintTest {

    private static final FileHash A = new FileHash("package.json", "aa11");
    private static final FileHash B = new FileHash("lib/index.js", "bb22");

    @Test
    void ignoresTheOrderOfEntries() {
        assertThat(PackageContentFingerprint.compute(List.of(A, B)))
                .isEqualTo(PackageContentFingerprint.compute(List.of(B, A)));
    }

    @Test
    void changesWhenAnyByteOfAnyMemberChanges() {
        String base = PackageContentFingerprint.compute(List.of(A, B));
        assertThat(PackageContentFingerprint.compute(List.of(new FileHash("package.json", "aa12"), B)))
                .isNotEqualTo(base);
    }

    @Test
    void changesWhenAFileIsAddedOrRenamed() {
        String base = PackageContentFingerprint.compute(List.of(A, B));
        assertThat(PackageContentFingerprint.compute(List.of(A, B, new FileHash("LICENSE", "cc33"))))
                .isNotEqualTo(base);
        // 同样两段内容换个路径就是另一棵树：路径参与摘要，不能被丢掉。
        assertThat(PackageContentFingerprint.compute(List.of(A, new FileHash("lib/index.ts", "bb22"))))
                .isNotEqualTo(base);
    }

    @Test
    void prefixesTheValueWithItsAlgorithm() {
        // 纯 hex 不接受：读的人要能一眼看出算法，将来换算法也不会与旧值混淆。
        assertThat(PackageContentFingerprint.compute(List.of(A))).startsWith("sha256:").hasSize(7 + 64);
    }

    @Test
    void emptyPackageStillProducesAValidDigest() {
        String empty = PackageContentFingerprint.compute(List.of());
        assertThat(empty).startsWith("sha256:");
        assertThat(empty).isNotEqualTo(PackageContentFingerprint.compute(List.of(A)));
    }

    @Test
    void nullInputIsACallerBugNotAnEmptyPackage() {
        assertThatThrownBy(() -> PackageContentFingerprint.compute(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void skillSideDelegatesToTheSameAlgorithm() {
        // 技能侧的既有入口必须与插件侧逐字节同值，否则「同一份内容、两个哈希」。
        int count = 32;
        List<FileHash> shared = IntStream.range(0, count)
                .mapToObj(i -> new FileHash("src/f" + i + ".ts", String.format("%064x", i)))
                .toList();
        List<SkillFingerprint.FileHash> skill = shared.stream()
                .map(file -> new SkillFingerprint.FileHash(file.path(), file.sha256()))
                .toList();

        assertThat(SkillFingerprint.compute(skill)).isEqualTo(PackageContentFingerprint.compute(shared));
        // 反过来打乱顺序仍然同值：两个入口共用同一份排序规则。
        assertThat(SkillFingerprint.compute(skill.reversed())).isEqualTo(PackageContentFingerprint.compute(shared));
    }
}
