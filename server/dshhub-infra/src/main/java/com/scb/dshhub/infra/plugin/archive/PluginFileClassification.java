package com.scb.dshhub.infra.plugin.archive;

import com.scb.dshhub.domain.plugin.validation.BinaryVerdict;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 包内文件的「是否二进制 / 是否敏感」判定，tarball 读取与逐文件读取共用同一份规则。
 *
 * <p>两处各写一遍的后果很具体：同一个文件从包内浏览与从行内浏览会得到不同的
 * {@code binary}/{@code sensitive} 结论，敏感文件就可能从另一条路径漏出去。
 */
public final class PluginFileClassification {

    /** 内容嗅探只看头部这么多字节：足够区分文本与二进制，又不用把大文件读进内存。 */
    public static final int SAMPLE_BYTES = 8192;

    private static final Pattern SENSITIVE = Pattern.compile(
            "\\.env.*|\\.npmrc|\\.yarnrc.*|.*\\.(pem|key|p12|pfx|keystore)|id_rsa.*|id_ed25519.*|"
                    + "credentials.*|secrets.*");

    private static final Set<String> BINARY_EXTENSIONS = Set.of(
            "png", "jpg", "jpeg", "gif", "webp", "ico", "woff", "woff2", "ttf", "otf", "eot",
            "wasm", "node", "so", "dll", "dylib", "zip", "tgz", "gz", "7z", "pdf", "mp4", "mp3");

    private PluginFileClassification() {
    }

    /**
     * 判定一个文件条目。
     *
     * @param head 文件头部字节；为空时只按路径判定（扩展名 + 敏感文件名），用于不读对象的清单场景
     */
    public static BinaryVerdict detect(byte[] head, String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        String name = lower.substring(lower.lastIndexOf('/') + 1);
        boolean sensitive = SENSITIVE.matcher(name).matches()
                || lower.startsWith(".git/") || lower.contains("/.git/");
        int dot = name.lastIndexOf('.');
        boolean binary = dot >= 0 && BINARY_EXTENSIONS.contains(name.substring(dot + 1));
        if (head != null && head.length > 0) {
            int sampleLength = Math.min(head.length, SAMPLE_BYTES);
            for (int i = 0; i < sampleLength && !binary; i++) {
                binary = head[i] == 0;
            }
            if (!binary) {
                String decoded = new String(head, 0, sampleLength, StandardCharsets.UTF_8);
                long replacements = decoded.chars().filter(c -> c == '\uFFFD').count();
                binary = replacements * 20 > decoded.length();
            }
        }
        return new BinaryVerdict(binary, sensitive,
                binary ? "application/octet-stream" : "text/plain; charset=utf-8");
    }
}
