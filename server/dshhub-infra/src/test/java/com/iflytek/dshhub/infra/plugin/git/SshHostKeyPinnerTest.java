package com.iflytek.dshhub.infra.plugin.git;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.iflytek.dshhub.domain.plugin.GitSourceConfig;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.apache.sshd.common.util.buffer.ByteArrayBuffer;
import org.junit.jupiter.api.Test;

/**
 * host key pin 的真实密码学往返（QA Round 1 P0 回归）。
 *
 * <p>配置侧 SHA-256 Base64 必须与 MINA {@code KeyUtils.getFingerPrint} 在握手时算出的值同形态，
 * 否则任何正确配置的 pin 都会永不命中、Git 来源整体不可用。
 */
class SshHostKeyPinnerTest {

    private static final String HOST = "git.example.test";

    @Test
    void configuredHostKeyPinAcceptsTheRealHandshakeKey() throws Exception {
        KeyPair pair = keyPair();
        String blob = openSshBlob(pair.getPublic());

        GitSourceConfig config = config("", HOST + "=ssh-rsa " + blob);
        SshHostKeyPinner pinner = SshHostKeyPinner.create(config);

        assertTrue(accepts(pinner, pair.getPublic()),
                "配置 pin 必须让握手时的真实公钥通过校验");
        assertFalse(accepts(pinner, keyPair().getPublic()),
                "不同公钥必须被拒绝");
    }

    @Test
    void knownHostsPinAcceptsTheRealHandshakeKey() throws Exception {
        KeyPair pair = keyPair();
        String blob = openSshBlob(pair.getPublic());
        Path dir = Files.createTempDirectory("t14-known-hosts-");
        Path file = dir.resolve("known_hosts");
        Files.writeString(file, HOST + " ssh-rsa " + blob + "\n", StandardCharsets.UTF_8);

        GitSourceConfig config = config(file.toString(), "");
        SshHostKeyPinner pinner = SshHostKeyPinner.create(config);

        assertTrue(accepts(pinner, pair.getPublic()),
                "known_hosts 中正确配置的公钥必须让握手时的真实公钥通过校验");
        assertFalse(accepts(pinner, keyPair().getPublic()), "不同公钥必须被拒绝");
    }

    @Test
    void multiplePinsForTheSameHostAcceptAnyConfiguredKey() throws Exception {
        KeyPair current = keyPair();
        KeyPair next = keyPair();
        String pins = HOST + "=ssh-rsa " + openSshBlob(current.getPublic())
                + ";" + HOST + "=ssh-rsa " + openSshBlob(next.getPublic());

        SshHostKeyPinner pinner = SshHostKeyPinner.create(config("", pins));

        assertTrue(accepts(pinner, current.getPublic()), "轮换前的 host key 必须命中");
        assertTrue(accepts(pinner, next.getPublic()), "轮换后的 host key 必须命中");
        assertFalse(accepts(pinner, keyPair().getPublic()), "未配置的 host key 必须被拒绝");
    }

    private static GitSourceConfig config(String knownHosts, String hostKeyPins) {
        return new GitSourceConfig("ssh", List.of(HOST), Map.of(), Map.of(),
                "git", "/run/secrets/key", "", knownHosts, hostKeyPins);
    }

    private static boolean accepts(SshHostKeyPinner pinner, PublicKey key) {
        return pinner.accept(HOST, new InetSocketAddress(HOST, 22), key, null, null);
    }

    private static KeyPair keyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    /** OpenSSH known_hosts / HOST_KEY_PINS 第三段使用的公钥 blob（MINA 序列化格式）。 */
    private static String openSshBlob(PublicKey key) {
        ByteArrayBuffer buffer = new ByteArrayBuffer();
        buffer.putRawPublicKey(key);
        return Base64.getEncoder().encodeToString(Arrays.copyOf(buffer.array(), buffer.wpos()));
    }
}
