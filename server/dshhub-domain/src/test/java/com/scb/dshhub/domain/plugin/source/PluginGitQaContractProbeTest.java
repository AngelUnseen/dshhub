package com.scb.dshhub.domain.plugin.source;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * QA 独立探针（T14）：从 design §7.4 / §16 回归保护 7、8 原文独立构造断言，
 * 不复用工程师夹具。固定文案逐字符比对，错误码与 i18n key 逐类对齐。
 */
class PluginGitQaContractProbeTest {

    private static GitSourceConfig config() {
        Map<String, String> p = new LinkedHashMap<>();
        p.put(GitSourceConfig.PREFIX + "allowed-hosts", "git.qa.example");
        p.put(GitSourceConfig.PREFIX + "url-templates", "git.qa.example=ssh://git@git.qa.example:2222/{path}");
        return GitSourceConfig.from(p);
    }

    @Test
    void fixedSubdirectoryMessageMatchesDesignVerbatim() {
        // design/backend/12-api-error-codes.md L24 + design/frontend/04-i18n-keys.md L205（逐字符）
        assertEquals("本期不支持子目录，请将插件包置于仓库根目录", GitErrors.FIELD_NOT_SUPPORTED_MESSAGE);
        LocalizedDomainException error = GitErrors.fieldNotSupported(List.of("path"));
        assertEquals("PLUGIN_GIT_FIELD_NOT_SUPPORTED", error.errorCode());
        assertEquals("plugin.error.gitFieldNotSupported", error.messageCode());
        // guidance 词表已从服务端下线（由前端 plugin-error-codes.ts 单一持有），
        // 因此这里只钉住错误码与消息键，不再要求服务端下发 guidance。
        assertEquals("forbiddenFields", error.details().keySet().iterator().next());
    }

    @Test
    void fixedPackageNotFoundMessageMatchesDesignVerbatim() {
        // design/backend/12-api-error-codes.md L27 + design/frontend/04-i18n-keys.md L204（逐字符）
        assertEquals("仓库根目录必须包含含 DSH 插件声明的 package.json（一个插件一个仓库），请按规范调整仓库结构后重新提交",
                GitErrors.PACKAGE_NOT_FOUND_MESSAGE);
        LocalizedDomainException error = GitErrors.packageNotFound("f".repeat(40));
        assertEquals("PLUGIN_GIT_PACKAGE_NOT_FOUND", error.errorCode());
        assertEquals("plugin.error.gitPackageNotFound", error.messageCode());
        assertFalse(error.details().containsKey("path"), "调试细节不得进用户可见 details 的 path 字段");
    }

    @Test
    void fivePreflightErrorCodesAreDistinctWithDistinctI18nKeys() {
        LocalizedDomainException[] errors = {
                GitErrors.hostNotAllowed("git.qa.example", List.of()),
                GitErrors.unreachable("git.qa.example", "transport"),
                GitErrors.authFailed("git.qa.example"),
                GitErrors.repoNotFound("team/repo.git"),
                GitErrors.defaultBranchMissing("team/repo.git"),
        };
        String[] expectedCodes = {
                "PLUGIN_GIT_HOST_NOT_ALLOWED", "PLUGIN_GIT_UNREACHABLE", "PLUGIN_GIT_AUTH_FAILED",
                "PLUGIN_GIT_REPO_NOT_FOUND", "PLUGIN_GIT_DEFAULT_BRANCH_MISSING",
        };
        String[] expectedI18n = {
                "plugin.error.gitHostNotAllowed", "plugin.error.gitUnreachable", "plugin.error.gitAuthFailed",
                "plugin.error.gitRepoNotFound", "plugin.error.gitDefaultBranchMissing",
        };
        for (int i = 0; i < errors.length; i++) {
            assertEquals(expectedCodes[i], errors[i].errorCode());
            assertEquals(expectedI18n[i], errors[i].messageCode(), "五类错误必须逐类不同文案，禁止笼统报拉取失败");
        }
    }

    @Test
    void bothUserUrlFormsStillNormalizeAndTemplateMissingIsRejectedNotGuessed() {
        GitCloneUrl a = GitCloneUrl.parse("https://git.qa.example/team/plugin.git", config());
        GitCloneUrl b = GitCloneUrl.parse("git@git.qa.example:team/plugin.git", config());
        assertEquals(a.canonicalUrl(), b.canonicalUrl());
        assertEquals("ssh://git@git.qa.example:2222/team/plugin.git", a.canonicalUrl());

        GitSourceConfig noTemplate = new GitSourceConfig("ssh", List.of("git.qa.example"),
                Map.of(), Map.of(), "git", "/k", "", "/etc/git/known_hosts", "");
        LocalizedDomainException error = assertThrows(LocalizedDomainException.class,
                () -> GitCloneUrl.parse("https://git.qa.example/team/plugin.git", noTemplate));
        assertEquals(GitErrors.HOST_NOT_ALLOWED, error.errorCode(), "没配模板必须拒绝，不能猜协议");
    }
}
