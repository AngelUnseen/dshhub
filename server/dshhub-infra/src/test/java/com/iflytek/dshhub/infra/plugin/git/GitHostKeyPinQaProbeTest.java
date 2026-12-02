package com.iflytek.dshhub.infra.plugin.git;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.iflytek.dshhub.domain.plugin.GitSourceConfig;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.util.buffer.ByteArrayBuffer;
import org.junit.jupiter.api.Test;

/**
 * QA 独立探针（T14）：host key pin 的真实密码学往返。
 *
 * <p>工程师的夹具只断言 {@code hasPinFor()}（字符串键是否存在），从不让一个真实公钥走一遍
 * {@code accept()}。这里用运行时生成的 RSA 公钥构造 pin，断言：
 * <ol>
 *   <li>MINA 在握手时算出的指纹（{@link KeyUtils#getFingerPrint(PublicKey)}）必须与
 *       {@code SshHostKeyPinner} 从配置里解析出的指纹逐字符相等；</li>
 *   <li>pin 命中时 {@code accept()} 必须为 true，否则任何正确配置的部署都无法完成 SSH 握手，
 *       "fail closed" 会退化成"永远连不上"。</li>
 * </ol>
 * 固定向量取自 design §11.1 的 {@code HOST_KEY_PINS} 写法（{@code host=ssh-ed25519 AAAA...}）。
 */
class GitHostKeyPinQaProbeTest {

    @Test
    void realPublicKeyFingerprintRoundTripsThroughConfiguredPin() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        PublicKey publicKey = generator.generateKeyPair().getPublic();

        String fingerprintAtHandshake = KeyUtils.getFingerPrint(publicKey);

        // 构造 OpenSSH 公钥 blob（known_hosts / HOST_KEY_PINS 的第三段就是它的 base64）。
        ByteArrayBuffer buffer = new ByteArrayBuffer();
        buffer.putRawPublicKey(publicKey);
        String keyBlobBase64 = Base64.getEncoder().encodeToString(
                java.util.Arrays.copyOf(buffer.array(), buffer.wpos()));

        GitSourceConfig config = new GitSourceConfig("ssh", List.of("git.qa.test"), Map.of(), Map.of(),
                "git", "/run/secrets/key", "", "",
                "git.qa.test=ssh-rsa " + keyBlobBase64);
        SshHostKeyPinner pinner = SshHostKeyPinner.create(config);

        // 密码学指纹往返：配置侧 SHA-256 的 base64 去掉 = padding 后，必须与 MINA 握手指纹同形态。
        // 修复前 SshHostKeyPinner 保留了 = padding 导致两者永不相等；真正的业务判据是下方 accept()。
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(keyBlobBase64));
        String fingerprintFromConfig = "SHA256:" + Base64.getEncoder().encodeToString(digest).replace("=", "");
        assertEquals(fingerprintAtHandshake, fingerprintFromConfig,
                "配置解析出的指纹归一化后必须与 MINA 握手时的指纹逐字符一致，否则 pin 永不命中");

        assertTrue(pinner.accept("git.qa.test", new java.net.InetSocketAddress("git.qa.test", 22),
                        publicKey, null, null),
                "正确配置的 host key pin 必须让真实公钥通过校验");
    }

    @Test
    void wrongHostOrWrongKeyIsRejected() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pairA = generator.generateKeyPair();
        KeyPair pairB = generator.generateKeyPair();

        ByteArrayBuffer buffer = new ByteArrayBuffer();
        buffer.putRawPublicKey(pairA.getPublic());
        String blobA = Base64.getEncoder().encodeToString(
                java.util.Arrays.copyOf(buffer.array(), buffer.wpos()));

        GitSourceConfig config = new GitSourceConfig("ssh", List.of("git.qa.test"), Map.of(), Map.of(),
                "git", "/run/secrets/key", "", "",
                "git.qa.test=ssh-rsa " + blobA);
        SshHostKeyPinner pinner = SshHostKeyPinner.create(config);

        assertFalse(pinner.accept("git.qa.test", new java.net.InetSocketAddress("git.qa.test", 22),
                        pairB.getPublic(), null, null), "不同公钥必须被拒绝");
        assertFalse(pinner.accept("attacker.qa.test", new java.net.InetSocketAddress("attacker.qa.test", 22),
                        pairA.getPublic(), null, null), "未 pin 的 host 必须被拒绝");
        assertFalse(SshHostKeyPinner.rejectAll().accept("git.qa.test", null, pairA.getPublic(), null, null),
                "rejectAll 表必须拒绝一切");
    }

    @Test
    void knownHostsFormatAlsoProducesHandshakeCompatibleFingerprint() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        PublicKey publicKey = generator.generateKeyPair().getPublic();
        ByteArrayBuffer buffer = new ByteArrayBuffer();
        buffer.putRawPublicKey(publicKey);
        String blob = Base64.getEncoder().encodeToString(
                java.util.Arrays.copyOf(buffer.array(), buffer.wpos()));

        String line = "git.qa.test ssh-rsa " + blob + "\n";
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("qa-known-hosts-");
        java.nio.file.Path file = dir.resolve("known_hosts");
        java.nio.file.Files.writeString(file, line, StandardCharsets.UTF_8);

        GitSourceConfig config = new GitSourceConfig("ssh", List.of("git.qa.test"), Map.of(), Map.of(),
                "git", "/run/secrets/key", "", file.toString(), "");
        SshHostKeyPinner pinner = SshHostKeyPinner.create(config);
        assertTrue(pinner.accept("git.qa.test", new java.net.InetSocketAddress("git.qa.test", 22),
                        publicKey, null, null),
                "known_hosts 里正确配置的公钥必须让握手时的真实公钥通过校验");
    }
}
