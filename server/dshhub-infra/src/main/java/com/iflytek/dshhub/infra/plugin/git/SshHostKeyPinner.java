package com.iflytek.dshhub.infra.plugin.git;

import com.iflytek.dshhub.domain.plugin.GitSourceConfig;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.sshd.ServerKeyDatabase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * host key pin 校验（design §3.4.1，二选一方案 A/B）。
 *
 * <p>配置两种来源，但启动时必须二选一：
 * <ul>
 *   <li>{@code known_hosts} 文件：逐行读取 {@code host [port] ssh-xxx BASE64}；</li>
 *   <li>{@code HOST_KEY_PINS}：{@code host:port=ssh-ed25519 AAAA...} 分号分隔。</li>
 * </ul>
 * 比对用 SHA-256 指纹 + {@link MessageDigest#isEqual(byte[], byte[])} 常量时间比较，
 * 不做前缀匹配、不做"第一次连接自动信任"。任何没有命中 pin 的连接一律拒绝。
 */
public final class SshHostKeyPinner implements ServerKeyDatabase {

    private static final Logger log = LoggerFactory.getLogger(SshHostKeyPinner.class);

    /** MINA {@code KeyUtils.getFingerPrint} 的输出前缀；其 Base64 不带 {@code =} padding。 */
    private static final String SHA256_PREFIX = "SHA256:";

    private final Map<String, List<String>> fingerprintsByHost;

    private SshHostKeyPinner(Map<String, List<String>> fingerprintsByHost) {
        Map<String, List<String>> copy = new LinkedHashMap<>();
        fingerprintsByHost.forEach((host, values) -> copy.put(host, List.copyOf(values)));
        this.fingerprintsByHost = Collections.unmodifiableMap(copy);
    }

    /**
     * 从配置构造。解析失败即启动失败（fail closed），不返回"空 pin 也允许"的对象。
     */
    public static SshHostKeyPinner create(GitSourceConfig config) {
        boolean hasKnownHosts = config != null && !config.knownHosts().isBlank();
        boolean hasPins = config != null && !config.hostKeyPins().isBlank();
        if (hasKnownHosts == hasPins) {
            throw new IllegalStateException("plugin.git.hostKeyPin: exactly one pin source is required");
        }
        Map<String, List<String>> entries = hasKnownHosts
                ? readKnownHosts(Path.of(config.knownHosts()))
                : parsePins(config.hostKeyPins());
        if (entries.isEmpty()) {
            throw new IllegalStateException("plugin.git.hostKeyPin.missing: no usable host key pin found");
        }
        return new SshHostKeyPinner(entries);
    }

    /** Git 来源禁用时的空 pin 表：任何握手都会拒绝，不会意外放行。 */
    public static SshHostKeyPinner rejectAll() {
        return new SshHostKeyPinner(Map.of());
    }

    @Override
    public List<PublicKey> lookup(String host, InetSocketAddress address, Configuration configuration) {
        // 指纹来自 OpenSSH 公钥 blob，而不是 X.509 PublicKey；实际判定在 accept() 做。
        return List.of();
    }

    @Override
    public boolean accept(String host, InetSocketAddress address, PublicKey key,
                          Configuration configuration, CredentialsProvider credentialsProvider) {
        if (key == null) {
            return false;
        }
        String actual = fingerprint(key);
        if (actual == null) {
            return false;
        }
        for (String candidate : candidates(host, address)) {
            List<String> expected = fingerprintsByHost.get(candidate);
            if (expected == null) {
                continue;
            }
            for (String fingerprint : expected) {
                if (constantTimeEquals(actual, fingerprint)) {
                    return true;
                }
            }
        }
        log.warn("Plugin Git host key rejected: host={}", host);
        return false;
    }

    /** 供单测断言空 pin 表不会意外放行。 */
    int fingerprintsSizeForTest() {
        return fingerprintsByHost.size();
    }

    /** 供单测断言"pin 已加载但不含某个 host"而不暴露内部 map。 */
    public boolean hasPinFor(String host, int port) {
        String normalized = host.toLowerCase(Locale.ROOT);
        return fingerprintsByHost.containsKey(normalized)
                || fingerprintsByHost.containsKey(normalized + ":" + port)
                || fingerprintsByHost.containsKey("[" + normalized + "]:" + port);
    }

    private static boolean constantTimeEquals(String actual, String expected) {
        // 两侧都归一化 padding：配置工具可能给出带 = 的 Base64，而 MINA 握手侧一律不带。
        byte[] left = normalizeFingerprint(actual).getBytes(StandardCharsets.UTF_8);
        byte[] right = normalizeFingerprint(expected).getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(left, right);
    }

    /**
     * 统一为 MINA 的指纹形态：{@code SHA256:<base64-no-padding>}。
     * 归一化只作用于公开常量（算法前缀与 padding），不泄漏任何密钥材料。
     */
    private static String normalizeFingerprint(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        if (!trimmed.startsWith(SHA256_PREFIX)) {
            return trimmed;
        }
        return SHA256_PREFIX + trimmed.substring(SHA256_PREFIX.length()).replace("=", "");
    }

    private static String fingerprint(PublicKey key) {
        try {
            return normalizeFingerprint(KeyUtils.getFingerPrint(key));
        } catch (RuntimeException e) {
            log.warn("Plugin Git host key fingerprint failed: {}", e.getClass().getSimpleName());
            return null;
        }
    }

    private static List<String> candidates(String host, InetSocketAddress address) {
        List<String> values = new ArrayList<>();
        if (host != null && !host.isBlank()) {
            String normalized = host.replaceAll("^\\[|\\]$", "").toLowerCase(Locale.ROOT);
            addCandidate(values, normalized);
            int colon = normalized.lastIndexOf(':');
            if (colon > 0 && normalized.substring(colon + 1).chars().allMatch(Character::isDigit)) {
                addCandidate(values, normalized.substring(0, colon));
            }
        }
        if (address != null) {
            String addressHost = address.getHostString();
            if (addressHost != null && !addressHost.isBlank()) {
                String normalized = addressHost.replaceAll("^\\[|\\]$", "").toLowerCase(Locale.ROOT);
                addCandidate(values, normalized);
                addCandidate(values, normalized + ":" + address.getPort());
                addCandidate(values, "[" + normalized + "]:" + address.getPort());
            }
        }
        return values;
    }

    private static void addCandidate(List<String> values, String value) {
        if (!values.contains(value)) {
            values.add(value);
        }
    }

    private static Map<String, List<String>> readKnownHosts(Path path) {
        List<String> lines;
        try {
            lines = Files.readAllLines(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("plugin.git.knownHosts.unreadable: " + path, e);
        }
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split("\\s+");
            if (parts.length < 3 || parts[0].startsWith("@") || parts[0].startsWith("|1|")) {
                // 证书颁发者标记与哈希主机名都不接受：无法做可解释的精确 pin。
                continue;
            }
            String host = parts[0].replaceAll("^\\[|\\]$", "").toLowerCase(Locale.ROOT);
            int colon = host.lastIndexOf(':');
            if (colon > 0 && host.substring(colon + 1).chars().allMatch(Character::isDigit)) {
                host = host.substring(0, colon);
            }
            addFingerprint(result, host, parts[1] + " " + parts[2], line);
        }
        return result;
    }

    private static Map<String, List<String>> parsePins(String raw) {
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (String item : raw.split(";")) {
            int equals = item.indexOf('=');
            if (equals <= 0) {
                continue;
            }
            String host = item.substring(0, equals).trim().toLowerCase(Locale.ROOT);
            int colon = host.lastIndexOf(':');
            if (colon > 0 && host.substring(colon + 1).chars().allMatch(Character::isDigit)) {
                host = host.substring(0, colon);
            }
            addFingerprint(result, host, item.substring(equals + 1).trim(), item);
        }
        return result;
    }

    private static void addFingerprint(Map<String, List<String>> result, String host, String key, String source) {
        String[] parts = key.trim().split("\\s+");
        if (parts.length < 2) {
            throw new IllegalStateException("plugin.git.hostKeyPin.invalid: " + source);
        }
        byte[] blob;
        try {
            blob = Base64.getDecoder().decode(parts[1]);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("plugin.git.hostKeyPin.invalid: " + source, e);
        }
        if (blob.length == 0) {
            throw new IllegalStateException("plugin.git.hostKeyPin.invalid: " + source);
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(blob);
            // MINA KeyUtils.getFingerPrint 去掉 = padding；配置侧必须同形态，否则握手永不命中。
            String fingerprint = SHA256_PREFIX + Base64.getEncoder().encodeToString(digest).replace("=", "");
            result.computeIfAbsent(host, ignored -> new ArrayList<>()).add(fingerprint);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required for host key pins", e);
        }
    }
}
