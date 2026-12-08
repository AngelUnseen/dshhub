package com.scb.dshhub.domain.plugin.source;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * 规范化后的 Git 克隆地址（design §3.4：原始输入与最终地址分离）。
 *
 * <p>用户只填一个仓库地址。接受 {@code https://host/group/repo(.git)} 与
 * {@code git@host:group/repo.git}；协议归一只走配置的 URL 模板，代码里不猜协议。
 * 鉴权方式由配置的服务账号私钥携带，URL 里永远不含凭据。
 */
public record GitCloneUrl(String scheme,
                          String host,
                          int port,
                          String path,
                          String canonicalUrl) {

    /**
     * 解析并归一用户输入，同时执行 host / 可选 path 前缀白名单校验。
     *
     * @throws LocalizedDomainException 地址不可解析（{@code gitUnreachable}）、host 未列或模板缺失
     *                                  （{@code gitHostNotAllowed}）
     */
    public static GitCloneUrl parse(String userInput, GitSourceConfig config) {
        if (userInput == null || userInput.isBlank()) {
            throw GitErrors.unreachable("", "parse");
        }
        if (config == null || !config.gitEnabled()) {
            throw GitErrors.hostNotAllowed("", config == null ? java.util.List.of() : config.allowedHosts());
        }
        String input = userInput.trim();
        String host;
        int port;
        String rawPath;
        try {
            if (input.startsWith("git@")) {
                // scp-like 写法：冒号后是路径而不是端口，不能用 URI 解析（"host:group/repo" 不是合法端口）。
                String withoutUser = input.substring(4);
                int colon = withoutUser.indexOf(':');
                if (colon <= 0 || colon == withoutUser.length() - 1) {
                    throw GitErrors.unreachable("", "parse");
                }
                host = withoutUser.substring(0, colon);
                port = GitSourceConfig.DEFAULT_SSH_PORT;
                rawPath = withoutUser.substring(colon + 1);
            } else if (input.startsWith("ssh://")) {
                URI uri = new URI(input);
                if (uri.getHost() == null || uri.getHost().isBlank()) {
                    throw GitErrors.unreachable("", "parse");
                }
                host = uri.getHost();
                port = uri.getPort() > 0 ? uri.getPort() : GitSourceConfig.DEFAULT_SSH_PORT;
                rawPath = uri.getPath();
            } else if (input.startsWith("https://") || input.startsWith("http://")) {
                URI uri = new URI(input);
                if (uri.getHost() == null || uri.getHost().isBlank()) {
                    throw GitErrors.unreachable("", "parse");
                }
                host = uri.getHost();
                // https:// 的端口是 web 端口，不是 SSH 端口；归一目标由模板决定。
                port = GitSourceConfig.DEFAULT_SSH_PORT;
                rawPath = uri.getPath();
            } else if (input.matches("^[^@/:]+:[^/].*$") && !input.contains("://")) {
                // scp-like 写法：git@host:group/repo.git 的简化形态（无 git@ 前缀）。
                int colon = input.indexOf(':');
                host = input.substring(0, colon);
                port = GitSourceConfig.DEFAULT_SSH_PORT;
                rawPath = input.substring(colon + 1);
            } else {
                throw GitErrors.unreachable("", "parse");
            }
        } catch (URISyntaxException e) {
            throw GitErrors.unreachable("", "parse");
        }

        String normalizedHost = host.toLowerCase(Locale.ROOT);
        String path = normalizePath(rawPath);
        if (path.isBlank()) {
            throw GitErrors.unreachable(normalizedHost, "parse");
        }
        if (!config.isHostAllowed(normalizedHost, port, path)) {
            throw GitErrors.hostNotAllowed(normalizedHost, config.allowedHosts());
        }
        String template = config.templateFor(normalizedHost, port);
        if (template == null || template.isBlank()) {
            // 没配匹配项就原样拒绝，提示联系管理员；绝不隐式转换协议。
            throw GitErrors.hostNotAllowed(normalizedHost, config.allowedHosts());
        }
        String canonical = template
                .replace("{host}", normalizedHost)
                .replace("{port}", String.valueOf(port))
                .replace("{path}", path);
        return new GitCloneUrl("ssh", normalizedHost, port, path, canonical);
    }

    private static String normalizePath(String rawPath) {
        String path = rawPath == null ? "" : rawPath.trim();
        while (path.startsWith("/")) {
            path = path.substring(1);
        }
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        if (path.isBlank()) {
            return "";
        }
        // 归一样例：https://git.corp/group/repo → ssh://git@git.corp:2222/group/repo.git。
        return path.endsWith(".git") ? path : path + ".git";
    }
}
