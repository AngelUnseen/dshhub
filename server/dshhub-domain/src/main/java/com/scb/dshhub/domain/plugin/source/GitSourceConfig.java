package com.scb.dshhub.domain.plugin.source;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Git 来源的启动配置（design §11.1 / §3.4.1）。
 *
 * <p>这是纯值对象：不读环境变量、不碰网络。所有字符串解析在这里完成一次，
 * 之后 host 白名单、URL 归一与 host key pin 都只读这一份不可变配置，
 * 避免各处重复解析产生口径漂移。
 */
@Component
public record GitSourceConfig(String transport,
                              List<String> allowedHosts,
                              Map<String, List<String>> allowedPathPrefixes,
                              Map<String, String> urlTemplates,
                              String sshUser,
                              String sshKeyPath,
                              String sshKeyPathNext,
                              String knownHosts,
                              String hostKeyPins) {

    public static final String PREFIX = "dshhub.plugin.git.";
    public static final String DEFAULT_TRANSPORT = "ssh";
    public static final String DEFAULT_SSH_USER = "git";
    public static final int DEFAULT_SSH_PORT = 22;

    public GitSourceConfig {
        allowedHosts = allowedHosts == null ? List.of() : List.copyOf(allowedHosts);
        allowedPathPrefixes = allowedPathPrefixes == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(allowedPathPrefixes));
        urlTemplates = urlTemplates == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(urlTemplates));
        transport = hasText(transport) ? transport.trim() : DEFAULT_TRANSPORT;
        sshUser = hasText(sshUser) ? sshUser.trim() : DEFAULT_SSH_USER;
        sshKeyPath = normalize(sshKeyPath);
        sshKeyPathNext = normalize(sshKeyPathNext);
        knownHosts = normalize(knownHosts);
        hostKeyPins = normalize(hostKeyPins);
    }

    /** Spring 装配入口：键名与 {@code from(Map)} 一致，解析仍只在本类发生一次。 */
    @Autowired
    public GitSourceConfig(
            @Value("${dshhub.plugin.git.transport:ssh}") String transport,
            @Value("${dshhub.plugin.git.allowed-hosts:}") String allowedHosts,
            @Value("${dshhub.plugin.git.allowed-path-prefixes:}") String allowedPathPrefixes,
            @Value("${dshhub.plugin.git.url-templates:}") String urlTemplates,
            @Value("${dshhub.plugin.git.ssh-user:git}") String sshUser,
            @Value("${dshhub.plugin.git.ssh-key-path:}") String sshKeyPath,
            @Value("${dshhub.plugin.git.ssh-key-path-next:}") String sshKeyPathNext,
            @Value("${dshhub.plugin.git.known-hosts:}") String knownHosts,
            @Value("${dshhub.plugin.git.host-key-pins:}") String hostKeyPins) {
        this(transport, parseHosts(allowedHosts), parsePathPrefixes(allowedPathPrefixes),
                parseTemplates(urlTemplates), sshUser, sshKeyPath, sshKeyPathNext,
                knownHosts, hostKeyPins);
    }

    /** 空配置：Git 来源整体禁用（fail closed），供未配置 Git 的部署与单测使用。 */
    public static GitSourceConfig disabled() {
        return new GitSourceConfig(DEFAULT_TRANSPORT, List.of(), Map.of(), Map.of(),
                DEFAULT_SSH_USER, "", "", "", "");
    }

    /**
     * 从 Spring 属性映射构造。键名与 {@code application.yml} 的 {@code dshhub.plugin.git.*} 一致。
     */
    public static GitSourceConfig from(Map<String, String> properties) {
        Map<String, String> source = properties == null ? Map.of() : properties;
        return new GitSourceConfig(
                value(source, "transport", DEFAULT_TRANSPORT),
                parseHosts(value(source, "allowed-hosts", "")),
                parsePathPrefixes(value(source, "allowed-path-prefixes", "")),
                parseTemplates(value(source, "url-templates", "")),
                value(source, "ssh-user", DEFAULT_SSH_USER),
                value(source, "ssh-key-path", ""),
                value(source, "ssh-key-path-next", ""),
                value(source, "known-hosts", ""),
                value(source, "host-key-pins", ""));
    }

    /**
     * 转成 {@link PluginGitStartupContract} 的环境视图，让启动断言只有一个定义。
     *
     * <p>额外把全部配置值放入映射，是为了让契约里的
     * {@code StrictHostKeyChecking=no} 扫描覆盖任何配置入口，而不是只覆盖原环境变量名。
     */
    public Map<String, String> startupEnvironment() {
        Map<String, String> environment = new LinkedHashMap<>();
        environment.put(PluginGitStartupContract.TRANSPORT_ENV, transport);
        environment.put(PluginGitStartupContract.KNOWN_HOSTS_ENV, knownHosts);
        environment.put(PluginGitStartupContract.HOST_KEY_PINS_ENV, hostKeyPins);
        environment.put(PluginGitStartupContract.SSH_KEY_PATH_ENV, sshKeyPath);
        environment.put(PREFIX + "ssh-key-path-next", sshKeyPathNext);
        environment.put(PREFIX + "url-templates", String.join(";", urlTemplates.values()));
        environment.put(PREFIX + "allowed-hosts", String.join(",", allowedHosts));
        return Collections.unmodifiableMap(environment);
    }

    /** 白名单为空即 Git 来源下线（design §11.4 第 4 条）；不降级 HTTPS。 */
    public boolean gitEnabled() {
        return !allowedHosts.isEmpty();
    }

    public GitTransport transportType() {
        return GitTransport.fromConfig(transport);
    }

    /**
     * host + 可选 path 前缀白名单。白名单只写 host 或 host:port，不写 scheme。
     */
    public boolean isHostAllowed(String host, int port, String path) {
        if (!hasText(host) || allowedHosts.isEmpty()) {
            return false;
        }
        String normalizedHost = host.toLowerCase(Locale.ROOT);
        String hostAndPort = normalizedHost + ":" + port;
        boolean hostListed = allowedHosts.stream()
                .map(value -> value.toLowerCase(Locale.ROOT).trim())
                .anyMatch(entry -> entry.equals(normalizedHost) || entry.equals(hostAndPort));
        if (!hostListed) {
            return false;
        }
        List<String> prefixes = allowedPathPrefixes.get(hostAndPort);
        if (prefixes == null) {
            prefixes = allowedPathPrefixes.get(normalizedHost);
        }
        if (prefixes == null || prefixes.isEmpty()) {
            return true;
        }
        String normalizedPath = path == null ? "" : path;
        if (!normalizedPath.startsWith("/")) {
            normalizedPath = "/" + normalizedPath;
        }
        String slashPath = normalizedPath;
        return prefixes.stream().anyMatch(prefix -> slashPath.startsWith(prefix));
    }

    /** 找不到归一模板就拒绝，不在代码里猜协议、不隐式转换为 https。 */
    public String templateFor(String host, int port) {
        String hostAndPort = host.toLowerCase(Locale.ROOT) + ":" + port;
        String template = urlTemplates.get(hostAndPort);
        return template == null ? urlTemplates.get(host.toLowerCase(Locale.ROOT)) : template;
    }

    private static String value(Map<String, String> properties, String key, String fallback) {
        String raw = properties.get(PREFIX + key);
        return hasText(raw) ? raw.trim() : fallback;
    }

    private static String normalize(String raw) {
        return hasText(raw) ? raw.trim() : "";
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static List<String> parseHosts(String raw) {
        if (!hasText(raw)) {
            return List.of();
        }
        List<String> hosts = new ArrayList<>();
        for (String item : raw.split(",")) {
            String host = item.trim().toLowerCase(Locale.ROOT);
            if (!host.isEmpty() && !hosts.contains(host)) {
                hosts.add(host);
            }
        }
        return List.copyOf(hosts);
    }

    private static Map<String, List<String>> parsePathPrefixes(String raw) {
        if (!hasText(raw)) {
            return Map.of();
        }
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (String item : raw.split(";")) {
            int equals = item.indexOf('=');
            if (equals <= 0) {
                continue;
            }
            String host = item.substring(0, equals).trim().toLowerCase(Locale.ROOT);
            List<String> prefixes = new ArrayList<>();
            for (String prefix : item.substring(equals + 1).split(",")) {
                String value = prefix.trim();
                if (!value.isEmpty()) {
                    prefixes.add(value);
                }
            }
            if (!host.isEmpty() && !prefixes.isEmpty()) {
                result.put(host, List.copyOf(prefixes));
            }
        }
        return Map.copyOf(result);
    }

    private static Map<String, String> parseTemplates(String raw) {
        if (!hasText(raw)) {
            return Map.of();
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (String item : raw.split(";")) {
            int equals = item.indexOf('=');
            if (equals <= 0) {
                continue;
            }
            String host = item.substring(0, equals).trim().toLowerCase(Locale.ROOT);
            String template = item.substring(equals + 1).trim();
            if (!host.isEmpty() && !template.isEmpty()) {
                result.put(host, template);
            }
        }
        return Map.copyOf(result);
    }
}
