package com.scb.dshhub.domain.shared;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/**
 * 包内容的指纹：把 {@code path:sha256} 排序后摘要成一个 {@code sha256:} 开头的值。
 *
 * <p>它回答的是「这份内容是不是同一份」，与「这个压缩包字节是不是一样」不同：同一棵树换一种
 * 打包顺序、换一个 gzip 等级、或者服务端重新构建一遍，整包 sha512 都会变，内容指纹不会。
 * 技能侧的文件浏览与安装计划一直用的是这个口径，插件侧构建后也必须用同一个——
 * 否则「重新构建」会让作者看到哈希无端变化，误以为内容被动过。
 *
 * <p>不带算法前缀的纯 hex 不接受：调用方需要能一眼看出算法，将来换算法时也不会与旧值混淆。
 */
public final class PackageContentFingerprint {

    private PackageContentFingerprint() {
    }

    /** 一个成员文件的内容标识：包内相对路径 + 该文件字节的 SHA-256（十六进制）。 */
    public record FileHash(String path, String sha256) {
    }

    /**
     * 计算指纹。
     *
     * @param files 成员文件；顺序无关（内部按路径排序），空列表得到一个合法的空摘要
     */
    public static String compute(List<FileHash> files) {
        if (files == null) {
            throw new IllegalArgumentException("files must not be null");
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            files.stream().sorted(Comparator.comparing(FileHash::path)).forEach(file ->
                    digest.update((file.path() + ":" + file.sha256() + "\n").getBytes(StandardCharsets.UTF_8)));
            return "sha256:" + HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}
