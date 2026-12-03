package com.scb.dshhub.service.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.source.GitErrors;
import com.scb.dshhub.domain.plugin.source.GitResolvedRef;
import com.scb.dshhub.domain.plugin.source.GitSourceConfig;
import com.scb.dshhub.domain.plugin.source.GitSourceResolver;
import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginSubmission;
import com.scb.dshhub.domain.plugin.submit.PluginSubmissionPayload;
import com.scb.dshhub.domain.plugin.submit.PluginSubmissionSource;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.infra.plugin.archive.TarGzPackageReader;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Git 物化：默认分支指纹、根目录校验成功/失败、不碰私服 publish（design §4.2）。 */
class PluginGitMaterializationTest {

    private static final String CANONICAL = "ssh://git@git.corp:2222/team/dsh-plugin.git";
    private static final Instant RESOLVED_AT = Instant.parse("2026-12-02T00:00:00Z");
    private static final String COMMIT = "a".repeat(40);

    @TempDir
    Path tempDir;

    private NpmRegistryPort npmRegistry;
    private ObjectStorageService objectStorage;
    private GitSourceResolver gitResolver;
    private PluginPackageMaterializer materializer;
    private GitSourceConfig gitConfig;

    @BeforeEach
    void setUp() {
        npmRegistry = mock(NpmRegistryPort.class);
        objectStorage = mock(ObjectStorageService.class);
        gitResolver = mock(GitSourceResolver.class);
        Map<String, String> properties = new LinkedHashMap<>();
        properties.put(GitSourceConfig.PREFIX + "allowed-hosts", "git.corp");
        properties.put(GitSourceConfig.PREFIX + "url-templates", "git.corp=ssh://git@git.corp:2222/{path}");
        gitConfig = GitSourceConfig.from(properties);
        ArchiveLimits limits = new ArchiveLimits(2000, 50L * 1024L * 1024L, 8L * 1024L * 1024L,
                512L * 1024L, 10, 8L * 1024L * 1024L);
        materializer = new PluginPackageMaterializer(npmRegistry, objectStorage,
                new TarGzPackageReader(), new PluginPackageInspector(), limits, "https://registry.corp",
                tempDir.resolve("staging"), gitResolver, gitConfig);
        when(gitResolver.resolve(any())).thenReturn(new GitResolvedRef("refs/heads/main", COMMIT, RESOLVED_AT));
    }

    private PluginSubmission submission() {
        PluginSubmission submission = new PluginSubmission(1L, "author", PluginSubmissionSource.GIT,
                "placeholder", "0.0.0+git.placeholder");
        submission.setSourcePayload(PluginSubmissionPayload.git(CANONICAL, PluginVisibility.PUBLIC));
        return submission;
    }

    private void cloneFixture(String packageJson) throws IOException {
        when(gitResolver.exportTree(any(), any(), any(), any())).thenAnswer(invocation -> {
            Path target = invocation.getArgument(2);
            Files.createDirectories(target);
            Files.writeString(target.resolve("package.json"), packageJson);
            return target;
        });
    }

    @Test
    void validRootPackageIsStagedWithFrozenGitFingerprint() throws IOException {
        cloneFixture("""
                {"name":"@team/demo","version":"1.2.3","dsh":{"bundle":"dist/index.js"}}
                """);
        PluginSubmission submission = submission();
        StagedPackage staged = materializer.materialize(submission);
        assertEquals("@team/demo", staged.packageName());
        assertEquals("1.2.3", staged.version());
        assertEquals(PluginSourceType.GIT, staged.sourceType());
        assertEquals(COMMIT, staged.gitCommit());
        assertEquals("refs/heads/main", staged.gitBranch());
        assertEquals(RESOLVED_AT, staged.gitResolvedAt());
        assertEquals(CANONICAL, staged.gitUrl());
        assertNotNull(staged.sha512());
        assertTrue(staged.sha512().length() >= 64);
        verify(objectStorage).putObject(anyString(), any(), anyLong(), anyString());
        // git 来源直接上架，绝不调用私服 publish。
        verify(npmRegistry, never()).publish(any(), anyString(), anyString());
    }

    @Test
    void missingRootPackageJsonIsTerminalGitPackageNotFound() throws IOException {
        when(gitResolver.exportTree(any(), any(), any(), any())).thenAnswer(invocation -> {
            Path target = invocation.getArgument(2);
            Files.createDirectories(target.resolve("nested"));
            Files.writeString(target.resolve("nested/package.json"),
                    "{\"name\":\"@team/demo\",\"version\":\"1.2.3\",\"dsh\":{\"bundle\":\"index.js\"}}");
            return target;
        });
        PluginApiException error = assertThrows(PluginApiException.class,
                () -> materializer.materialize(submission()));
        assertEquals(GitErrors.PACKAGE_NOT_FOUND, error.errorCode());
        verify(npmRegistry, never()).publish(any(), anyString(), anyString());
    }

    @Test
    void rootPackageWithoutDshBundleUsesTheSameFixedMessage() throws IOException {
        cloneFixture("{\"name\":\"@team/demo\",\"version\":\"1.2.3\"}");
        PluginApiException error = assertThrows(PluginApiException.class,
                () -> materializer.materialize(submission()));
        assertEquals(GitErrors.PACKAGE_NOT_FOUND, error.errorCode());
        assertTrue(GitErrors.PACKAGE_NOT_FOUND_MESSAGE.contains("根"));
    }

    @Test
    void clockIsNotUsedToInventAResolvedAt() throws IOException {
        cloneFixture("{\"name\":\"@team/demo\",\"version\":\"1.2.3\",\"dsh\":{\"bundle\":\"index.js\"}}");
        StagedPackage staged = materializer.materialize(submission());
        assertEquals(RESOLVED_AT, staged.gitResolvedAt());
    }
}
