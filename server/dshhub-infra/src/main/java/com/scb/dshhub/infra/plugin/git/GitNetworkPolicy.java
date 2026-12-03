package com.scb.dshhub.infra.plugin.git;

import com.scb.dshhub.domain.plugin.source.GitCloneUrl;
import com.scb.dshhub.domain.plugin.source.GitErrors;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;

/**
 * DNS 解析后的二次校验（design §3.4.1 授权边界）。
 *
 * <p>host 白名单只在字符串层面拦一次还不够：DNS rebinding 可以把合法域名指向环回地址，
 * 把内网 Git 变成 SSRF 跳板。这里在真正握手前解析一次并逐条检查解析结果。
 * 拒绝环回 / 链路本地 / 云元数据段；不拒绝 RFC1918 私网段——内网 Git 本身就在私网里。
 */
public final class GitNetworkPolicy {

    private static final List<String> METADATA_HOSTS = List.of(
            "metadata.google.internal", "metadata.goog", "169.254.169.254", "100.100.100.200");

    private GitNetworkPolicy() {
    }

    /** 不安全时抛 {@code PLUGIN_GIT_HOST_NOT_ALLOWED}，不返回布尔值给调用方自行决定。 */
    public static void assertDnsSafe(GitCloneUrl url) {
        String host = url.host() == null ? "" : url.host().toLowerCase(Locale.ROOT);
        if (METADATA_HOSTS.contains(host)) {
            throw GitErrors.hostNotAllowed(host, List.of());
        }
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            throw GitErrors.unreachable(host, "dns");
        }
        if (addresses == null || addresses.length == 0) {
            throw GitErrors.unreachable(host, "dns");
        }
        for (InetAddress address : addresses) {
            if (address.isLoopbackAddress() || address.isLinkLocalAddress()
                    || address.isAnyLocalAddress() || address.isMulticastAddress()
                    || isCloudMetadata(address)) {
                throw GitErrors.hostNotAllowed(host, List.of());
            }
        }
    }

    private static boolean isCloudMetadata(InetAddress address) {
        String literal = address.getHostAddress();
        return "169.254.169.254".equals(literal) || "100.100.100.200".equals(literal)
                || "fd00:ec2::254".equalsIgnoreCase(literal);
    }
}
