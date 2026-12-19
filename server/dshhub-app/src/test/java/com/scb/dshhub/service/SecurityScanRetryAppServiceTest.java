package com.scb.dshhub.service;

import com.scb.dshhub.domain.audit.AuditAction;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.security.ScanTask;
import com.scb.dshhub.domain.security.ScannerType;
import com.scb.dshhub.domain.security.SecurityAudit;
import com.scb.dshhub.domain.security.SecurityAuditRepository;
import com.scb.dshhub.domain.security.SecurityScanService;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.skill.Skill;
import com.scb.dshhub.domain.skill.SkillRepository;
import com.scb.dshhub.domain.skill.SkillVersion;
import com.scb.dshhub.domain.skill.SkillVersionRepository;
import com.scb.dshhub.domain.skill.SkillVersionStatus;
import com.scb.dshhub.domain.skill.SkillVisibility;
import com.scb.dshhub.storage.ObjectStorageService;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class SecurityScanRetryAppServiceTest {

    @Mock private SkillRepository skillRepository;
    @Mock private SkillVersionRepository skillVersionRepository;
    @Mock private SecurityAuditRepository securityAuditRepository;
    @Mock private SecurityScanService securityScanService;
    @Mock private ObjectStorageService objectStorageService;
    @Mock private AuditLogService auditLogService;
    @Mock private com.scb.dshhub.domain.plugin.PluginRepository pluginRepository;
    @Mock private com.scb.dshhub.domain.plugin.PluginVersionRepository pluginVersionRepository;
    @Mock private com.scb.dshhub.domain.namespace.NamespaceRepository namespaceRepository;

    private SecurityScanRetryAppService service;
    private Skill skill;
    private SkillVersion version;

    @BeforeEach
    void setUp() {
        service = new SecurityScanRetryAppService(org.mockito.Mockito.mock(com.scb.dshhub.domain.skill.SkillOwnerAccessPolicy.class), skillRepository,
                skillVersionRepository,
                securityAuditRepository,
                securityScanService,
                objectStorageService,
                auditLogService,
                pluginRepository,
                pluginVersionRepository,
                namespaceRepository
        );
        skill = skill(8L, "owner-1");
        version = version(42L, SkillVersionStatus.SCAN_FAILED);
        org.mockito.Mockito.lenient().when(skillRepository.findById(8L)).thenReturn(Optional.of(skill));
    }

    @Test
    void retry_asOwnerCreatesNewAttempt() {
        given(skillVersionRepository.findStatusByIdAndSkillId(42L, 8L))
                .willReturn(Optional.of(SkillVersionStatus.SCAN_FAILED));
        given(skillVersionRepository.findByIdForUpdate(42L)).willReturn(Optional.of(version));
        given(securityScanService.isEnabled()).willReturn(true);
        given(objectStorageService.exists("packages/8/42/bundle.zip")).willReturn(true);
        given(securityScanService.retryStoredBundleScan(version, "packages/8/42/bundle.zip", "owner-1"))
                .willReturn(new ScanTask("task-new", 42L, null, "packages/8/42/bundle.zip",
                        "owner-1", 1L, Map.of()));

        var result = service.retry(
                8L, 42L, "owner-1", Set.of(), Map.of(), new AuditRequestContext("127.0.0.1", "test"));

        assertThat(result.status()).isEqualTo("SCANNING");
        verify(securityScanService).retryStoredBundleScan(version, "packages/8/42/bundle.zip", "owner-1");
        verify(auditLogService).record(
                eq("owner-1"),
                eq(AuditAction.RETRY_SECURITY_SCAN),
                eq("SKILL_VERSION"),
                eq(42L),
                isNull(),
                eq("127.0.0.1"),
                eq("test"),
                contains("\"taskId\":\"task-new\""));
    }

    @Test
    void retryPlugin_recordsAuditWhenScanIsTriggered() {
        Namespace namespace = org.mockito.Mockito.mock(Namespace.class);
        Plugin plugin = org.mockito.Mockito.mock(Plugin.class);
        PluginVersion row = org.mockito.Mockito.mock(PluginVersion.class);
        given(namespaceRepository.findBySlug("demo")).willReturn(Optional.of(namespace));
        given(namespace.getId()).willReturn(5L);
        given(pluginRepository.findByNamespaceIdAndSlug(5L, "demo-plugin")).willReturn(Optional.of(plugin));
        given(pluginVersionRepository.findByPluginIdAndVersion(9L, "1.0.0")).willReturn(Optional.of(row));
        given(plugin.getId()).willReturn(9L);
        given(plugin.getPackageName()).willReturn("demo-plugin");
        given(row.getId()).willReturn(77L);
        given(row.getStatus()).willReturn(PluginVersionStatus.SCAN_FAILED);
        given(row.getTarballKey()).willReturn("plugins/9/77.tgz");
        given(row.getVersion()).willReturn("1.0.0");
        given(securityScanService.isEnabled()).willReturn(true);
        given(objectStorageService.exists("plugins/9/77.tgz")).willReturn(true);

        var result = service.retryPlugin("demo", "demo-plugin", "1.0.0", "admin",
                Set.of("SUPER_ADMIN"), Map.of(), new AuditRequestContext("10.0.0.1", "ua"));

        assertThat(result.status()).isEqualTo("SCANNING");
        verify(securityScanService).triggerScan(eq(77L), eq("plugins/9/77.tgz"), eq("admin"), any());
        verify(auditLogService).record(
                eq("admin"),
                eq(AuditAction.RETRY_SECURITY_SCAN),
                eq("PLUGIN_VERSION"),
                eq(77L),
                isNull(),
                eq("10.0.0.1"),
                eq("ua"),
                contains("\"scanner\":\"plugin-scanner\""));
    }

    @Test
    void retry_allowsNamespaceAdminAndPlatformSecurityAdmin() {
        given(skillVersionRepository.findStatusByIdAndSkillId(42L, 8L))
                .willReturn(Optional.of(SkillVersionStatus.SCAN_FAILED));
        given(skillVersionRepository.findByIdForUpdate(42L)).willReturn(Optional.of(version));
        given(securityScanService.isEnabled()).willReturn(true);
        given(objectStorageService.exists("packages/8/42/bundle.zip")).willReturn(true);
        given(securityScanService.retryStoredBundleScan(any(), any(), any()))
                .willReturn(new ScanTask("task-new", 42L, null, "bundle", "admin", 1L, Map.of()));

        service.retry(8L, 42L, "namespace-admin", Set.of(), Map.of(5L, NamespaceRole.ADMIN),
                new AuditRequestContext(null, null));
        version.setStatus(SkillVersionStatus.SCAN_FAILED);
        service.retry(8L, 42L, "security-admin", Set.of("SKILL_ADMIN"), Map.of(),
                new AuditRequestContext(null, null));

        verify(securityScanService, org.mockito.Mockito.times(2)).retryStoredBundleScan(any(), any(), any());
    }

    @Test
    void retry_rejectsUnauthorizedUserBeforeReadingVersionState() {
        assertThatThrownBy(() -> service.retry(
                8L, 42L, "viewer", Set.of(), Map.of(), new AuditRequestContext(null, null)))
                .isInstanceOf(DomainForbiddenException.class);

        verify(skillVersionRepository, never()).findByIdForUpdate(any());
        verify(skillVersionRepository, never()).findStatusByIdAndSkillId(any(), any());
    }

    @Test
    void retry_rejectsNonFailedVersion() {
        version.setStatus(SkillVersionStatus.PENDING_REVIEW);
        given(skillVersionRepository.findStatusByIdAndSkillId(42L, 8L))
                .willReturn(Optional.of(SkillVersionStatus.PENDING_REVIEW));

        assertThatThrownBy(() -> service.retry(
                8L, 42L, "owner-1", Set.of(), Map.of(), new AuditRequestContext(null, null)))
                .isInstanceOf(DomainBadRequestException.class);

        verify(securityScanService, never()).retryStoredBundleScan(any(), any(), any());
        verify(skillVersionRepository, never()).findByIdForUpdate(any());
    }

    @Test
    void retry_rejectsMissingStoredBundle() {
        given(skillVersionRepository.findStatusByIdAndSkillId(42L, 8L))
                .willReturn(Optional.of(SkillVersionStatus.SCAN_FAILED));
        given(securityScanService.isEnabled()).willReturn(true);

        assertThatThrownBy(() -> service.retry(
                8L, 42L, "owner-1", Set.of(), Map.of(), new AuditRequestContext(null, null)))
                .isInstanceOf(DomainBadRequestException.class);

        verify(securityScanService, never()).retryStoredBundleScan(any(), any(), any());
        verify(skillVersionRepository, never()).findByIdForUpdate(any());
    }

    @Test
    void retry_whenAttemptAlreadyStartedReturnsCurrentStateWithoutDuplicateTask() {
        version.setStatus(SkillVersionStatus.SCANNING);
        given(skillVersionRepository.findStatusByIdAndSkillId(42L, 8L))
                .willReturn(Optional.of(SkillVersionStatus.SCANNING));
        given(skillVersionRepository.findByIdForUpdate(42L)).willReturn(Optional.of(version));
        given(securityScanService.isEnabled()).willReturn(true);
        given(securityAuditRepository.findLatestActiveByVersionIdAndScannerType(42L, ScannerType.SKILL_SCANNER))
                .willReturn(Optional.of(new SecurityAudit(42L, ScannerType.SKILL_SCANNER, "task-existing")));

        var result = service.retry(
                8L, 42L, "owner-1", Set.of(), Map.of(), new AuditRequestContext(null, null));

        assertThat(result.status()).isEqualTo("SCANNING");
        verify(securityScanService, never()).retryStoredBundleScan(any(), any(), any());
    }

    private Skill skill(Long id, String ownerId) {
        Skill value = new Skill(5L, "demo", ownerId, SkillVisibility.PRIVATE);
        setField(value, "id", id);
        return value;
    }

    private SkillVersion version(Long id, SkillVersionStatus status) {
        SkillVersion value = new SkillVersion(8L, "1.0.0", "owner-1");
        setField(value, "id", id);
        value.setStatus(status);
        return value;
    }

    private void setField(Object target, String name, Object value) {
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
