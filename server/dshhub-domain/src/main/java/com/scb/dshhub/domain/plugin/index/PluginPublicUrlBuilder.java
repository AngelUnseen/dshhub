package com.scb.dshhub.domain.plugin.index;

import com.scb.dshhub.domain.plugin.PluginMarketContract;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 索引与安装文档里所有绝对 URL 的唯一拼装点（design §4.4「子路径」一行）。
 *
 * <p>三条约束：
 * <ol>
 *   <li><b>只用部署配置</b>，绝不读请求头（{@code X-Forwarded-Host} 之类会让索引内容随请求变化）；</li>
 *   <li>{@code public-base-url} 未配置时 <b>构建失败</b>：索引里不能出现相对 homepage，
 *       DSH 客户端也不接受（§8.4 第 13 条）；</li>
 *   <li>base path 与前端路由一致：{@code {publicBaseUrl}{webBasePath}/plugins/{ns}/{slug}}，
 *       {@code /dsh/} 路径同样带 base path——否则子路径部署下安装文档 404。</li>
 * </ol>
 */
@Component
public final class PluginPublicUrlBuilder {

    private final String publicBaseUrl;
    private final String webBasePath;

    public PluginPublicUrlBuilder(
            @Value("${dshhub.public.base-url:}") String publicBaseUrl,
            @Value("${dshhub.web.base-path:/}") String webBasePath) {
        this.publicBaseUrl = normalizeBaseUrl(publicBaseUrl);
        this.webBasePath = normalizeBasePath(webBasePath);
    }

    public String publicBaseUrl() {
        return publicBaseUrl;
    }

    public String webBasePath() {
        return webBasePath;
    }

    /** {@code {base}{basePath}/plugins/{ns}/{slug}}；base url 未配置即抛异常（构建失败）。 */
    public String detailUrl(String namespaceSlug, String pluginSlug) {
        return root() + "/plugins/" + segment(namespaceSlug) + "/" + segment(pluginSlug);
    }

    /** {@code {base}{basePath}/dsh/install/{ns}/{slug}/{version}.md}。 */
    public String installDocUrl(String namespaceSlug, String pluginSlug, String version) {
        return installDocBase(namespaceSlug, pluginSlug) + "/" + segment(version) + ".md";
    }

    /** 旧路径别名：{@code {base}{basePath}/dsh/install/{ns}/{slug}.md}（最新 PUBLISHED，直接 200）。 */
    public String installDocLatestUrl(String namespaceSlug, String pluginSlug) {
        return installDocBase(namespaceSlug, pluginSlug) + ".md";
    }

    /** {@code /dsh/install/index.md}：全站索引文档。 */
    public String installIndexDocUrl() {
        return root() + PluginMarketContract.INSTALL_DOC_PATH_PREFIX + "index.md";
    }

    /** {@code /dsh/index.json}：索引源地址（索引自检、安装文档里引用）。 */
    public String indexUrl() {
        return root() + PluginMarketContract.INDEX_DOC_PATH;
    }

    /** 市场页路径（安装文档 index.md 里"更多插件"指向这里）。 */
    public String marketUrl() {
        return root() + "/plugins";
    }

    /** 相对路径 → 绝对 URL；{@code relative} 已经是绝对 URL 时原样返回。 */
    public String resolve(String relative) {
        if (relative == null || relative.isBlank()) {
            return null;
        }
        if (relative.startsWith("http://") || relative.startsWith("https://")) {
            return relative;
        }
        return root() + "/" + stripLeadingSlash(relative);
    }

    private String installDocBase(String namespaceSlug, String pluginSlug) {
        return root() + PluginMarketContract.INSTALL_DOC_PATH_PREFIX
                + segment(namespaceSlug) + "/" + segment(pluginSlug);
    }

    private String root() {
        if (publicBaseUrl == null) {
            throw new IllegalStateException("dshhub.public.base-url is required to build plugin market URLs");
        }
        return publicBaseUrl + ("/".equals(webBasePath) ? "" : webBasePath);
    }

    private static String normalizeBaseUrl(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme();
            if (!("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))
                    || uri.getHost() == null
                    || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null) {
                return null;
            }
            return uri.toASCIIString().replaceAll("/+$", "");
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    /** base path 归一化为 {@code ""} 或 {@code "/sub"}（无尾斜杠），与 nginx 生成的 location 对齐。 */
    private static String normalizeBasePath(String value) {
        if (value == null || value.isBlank() || "/".equals(value.trim())) {
            return "";
        }
        String trimmed = value.trim();
        if (!trimmed.startsWith("/")) {
            trimmed = "/" + trimmed;
        }
        return trimmed.replaceAll("/+$", "");
    }

    private static String segment(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("URL segment must not be blank");
        }
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String stripLeadingSlash(String value) {
        return value.startsWith("/") ? value.substring(1) : value;
    }
}
