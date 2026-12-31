package com.scb.dshhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.clientdownload.ClientDownload;
import com.scb.dshhub.domain.clientdownload.ClientDownloadService;
import com.scb.dshhub.domain.clientdownload.ClientPlatform;
import com.scb.dshhub.domain.clientdownload.NewClientRelease;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.domain.shared.exception.DomainPayloadTooLargeException;
import com.scb.dshhub.dto.AppUpdateCheckResponse;
import com.scb.dshhub.dto.ClientDownloadCatalogueResponse;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.storage.ObjectStorageService;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;

class ClientDownloadAppServiceTest {

    private final ClientDownloadService domain = mock(ClientDownloadService.class);
    private final ObjectStorageService storage = mock(ObjectStorageService.class);
    private final AuditLogService auditLogService = mock(AuditLogService.class);
    private final ClientDownloadAppService service = new ClientDownloadAppService(
            domain, storage, auditLogService, new RequestIdAccessor(), 10L);

    @BeforeEach
    void setUp() {
        when(storage.generatePresignedUrl(anyString(), any(), anyString())).thenReturn(null);
        // Real providers drain the stream they are handed; the digest is computed while they do.
        doAnswer(invocation -> {
            invocation.<java.io.InputStream>getArgument(1).transferTo(java.io.OutputStream.nullOutputStream());
            return null;
        }).when(storage).putObject(anyString(), any(), anyLong(), anyString());
    }

    @Test
    void catalogueKeepsPlatformOrderAndDropsPlatformsWithoutALivePackage() {
        ClientPlatform windows = new ClientPlatform("windows", "Windows（64 位）", "Windows 10+", 0, "admin");
        ClientPlatform founder = new ClientPlatform("founder", "方德（64 位）", "方德 5.0+", 1, "admin");
        when(domain.listPlatforms()).thenReturn(List.of(windows, founder));
        when(domain.listLiveReleases()).thenReturn(List.of(live("windows", "1.2.0")));

        ClientDownloadCatalogueResponse catalogue = service.catalogue();

        assertThat(catalogue.downloads()).hasSize(1);
        assertThat(catalogue.downloads().get(0).platform().id()).isEqualTo("windows");
        assertThat(catalogue.downloads().get(0).release().version()).isEqualTo("1.2.0");
        assertThat(catalogue.downloads().get(0).release().downloadUrl()).endsWith("/file");
    }

    @Test
    void uploadWritesAStorageKeyThatNeverContainsTheOperatorFileName() {
        MockMultipartFile file = new MockMultipartFile("file", "C:\\builds\\DeepSeek 客户端.exe",
                "application/x-msdownload", "hello".getBytes());
        when(domain.requirePlatform("windows"))
                .thenReturn(new ClientPlatform("windows", "Windows", "Windows 10+", 0, "admin"));
        when(domain.createRelease(any()))
                .thenAnswer(invocation -> new ClientDownloadService.PublicationOutcome(
                        live("windows", "1.2.0"), null));

        service.uploadRelease("windows", "1.2.0", "notes", true, file, "admin",
                new AuditRequestContext("127.0.0.1", "JUnit"));

        ArgumentCaptor<NewClientRelease> captor = ArgumentCaptor.forClass(NewClientRelease.class);
        verify(domain).createRelease(captor.capture());
        NewClientRelease saved = captor.getValue();

        assertThat(saved.fileName()).isEqualTo("DeepSeek 客户端.exe");
        assertThat(saved.objectKey()).startsWith("client-download/windows/1.2.0/").endsWith(".exe");
        assertThat(saved.objectKey()).doesNotContain("DeepSeek");
        assertThat(saved.sha256()).isEqualTo("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824");
        assertThat(saved.published()).isTrue();
        // The release date is stamped by the domain service (its clock), not by the app layer.
        assertThat(saved.releasedAt()).isNull();
        verify(storage).putObject(eq(saved.objectKey()), any(), eq(5L), eq("application/x-msdownload"));
    }

    @Test
    void uploadingWithoutAFileIsRejectedBeforeTouchingStorage() {
        assertThatThrownBy(() -> service.uploadRelease("windows", "1.2.0", null, false,
                new MockMultipartFile("file", new byte[0]), "admin", null))
                .isInstanceOf(com.scb.dshhub.domain.shared.exception.DomainBadRequestException.class);
        verify(storage, never()).putObject(anyString(), any(), anyLong(), anyString());
    }

    @Test
    void uploadsLargerThanTheConfiguredLimitAreRejected() {
        MockMultipartFile file = new MockMultipartFile("file", "dsh.exe", "application/octet-stream", new byte[64]);

        assertThatThrownBy(() -> service.uploadRelease("windows", "1.2.0", null, false, file, "admin", null))
                .isInstanceOf(DomainPayloadTooLargeException.class);
    }

    @Test
    void aFailedInsertDeletesTheObjectItJustWrote() {
        MockMultipartFile file = new MockMultipartFile("file", "dsh.exe", "application/octet-stream", "hello".getBytes());
        when(domain.requirePlatform("windows")).thenReturn(new ClientPlatform("windows", "Windows", "10+", 0, "admin"));
        when(domain.createRelease(any())).thenThrow(new com.scb.dshhub.domain.shared.exception.DomainConflictException("dup"));

        assertThatThrownBy(() -> service.uploadRelease("windows", "1.2.0", null, false, file, "admin", null))
                .isInstanceOf(com.scb.dshhub.domain.shared.exception.DomainConflictException.class);

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(storage).deleteObject(key.capture());
        assertThat(key.getValue()).startsWith("client-download/windows/1.2.0/");
    }

    @Test
    void retiredVersionsAreNotDownloadable() {
        ClientDownload retired = release("windows", "1.1.0", false);
        when(domain.requireRelease(3L)).thenReturn(retired);

        assertThatThrownBy(() -> service.openRelease(3L)).isInstanceOf(DomainNotFoundException.class);
        verify(storage, never()).generatePresignedUrl(anyString(), any(), anyString());
    }

    @Test
    void aLivePackageStreamsThroughWhenTheProviderCannotPresign() {
        ClientDownload live = live("windows", "1.2.0");
        when(domain.requireRelease(4L)).thenReturn(live);
        when(storage.exists(live.getObjectKey())).thenReturn(true);

        ClientDownloadAppService.ClientDownloadFile file = service.openRelease(4L);

        assertThat(file.fileName()).isEqualTo("1.2.0.exe");
        assertThat(file.presignedUrl()).isNull();
        verify(domain).recordDownload(4L);
    }

    @Test
    void missingStorageObjectIsA404RatherThanABrokenStream() {
        ClientDownload live = live("windows", "1.2.0");
        when(domain.requireRelease(4L)).thenReturn(live);
        when(storage.exists(live.getObjectKey())).thenReturn(false);

        assertThatThrownBy(() -> service.openRelease(4L)).isInstanceOf(DomainNotFoundException.class);
    }

    @Test
    void checkAppUpdateUsesVersionInequalityRatherThanSemverOrdering() {
        when(domain.findLiveRelease("windows")).thenReturn(Optional.of(live("windows", "1.2.4")));

        AppUpdateCheckResponse newer = service.checkAppUpdate("windows", "1.2.3");
        assertThat(newer.hasUpdate()).isTrue();
        assertThat(newer.version()).isEqualTo("1.2.4");
        assertThat(newer.downloadUrl()).isEqualTo("/api/v1/client-downloads/1/file");
        assertThat(newer.sha256()).isEqualTo("sha");
        assertThat(newer.fileName()).isEqualTo("1.2.4.exe");
        assertThat(newer.sizeBytes()).isEqualTo(1024L);

        AppUpdateCheckResponse same = service.checkAppUpdate("windows", "1.2.4");
        assertThat(same.hasUpdate()).isFalse();
        assertThat(same.version()).isEqualTo("1.2.4");

        // Rollback is deliberately treated as an update too: any difference triggers it.
        assertThat(service.checkAppUpdate("windows", "1.2.5").hasUpdate()).isTrue();
    }

    @Test
    void checkAppUpdateReturnsNullFieldsWhenPlatformHasNoLivePackage() {
        when(domain.findLiveRelease("founder")).thenReturn(Optional.empty());

        AppUpdateCheckResponse response = service.checkAppUpdate("founder", "1.0.0");

        assertThat(response.hasUpdate()).isFalse();
        assertThat(response.version()).isNull();
        assertThat(response.downloadUrl()).isNull();
        assertThat(response.sha256()).isNull();
        assertThat(response.fileName()).isNull();
        assertThat(response.sizeBytes()).isNull();
    }

    @Test
    void checkAppUpdateBuildsAbsoluteDownloadUrlFromConfiguredPublicBaseUrl() {
        ClientDownloadAppService withBase = new ClientDownloadAppService(
                domain, storage, auditLogService, new RequestIdAccessor(), 10L,
                "https://dshhub.example.com/subpath/");
        when(domain.findLiveRelease("windows")).thenReturn(Optional.of(live("windows", "1.2.4")));

        assertThat(withBase.checkAppUpdate("windows", "1.2.3").downloadUrl())
                .isEqualTo("https://dshhub.example.com/subpath/api/v1/client-downloads/1/file");
    }

    @Test
    void checkAppUpdateRejectsBlankArgumentsBeforeQuerying() {
        assertThatThrownBy(() -> service.checkAppUpdate(" ", "1.2.3"))
                .isInstanceOf(com.scb.dshhub.domain.shared.exception.DomainBadRequestException.class);
        assertThatThrownBy(() -> service.checkAppUpdate("windows", ""))
                .isInstanceOf(com.scb.dshhub.domain.shared.exception.DomainBadRequestException.class);
        verify(domain, never()).findLiveRelease(anyString());
    }

    private static ClientDownload live(String platformId, String version) {
        return release(platformId, version, true);
    }

    private static ClientDownload release(String platformId, String version, boolean published) {
        ClientDownload release = new ClientDownload(platformId, version, version + ".exe",
                "client-download/" + platformId + "/" + version + "/token.exe",
                "application/octet-stream", 1024, "sha", null,
                LocalDate.of(2026, 12, 1), published, "admin");
        // Entities get their id from the database; the response mapper needs one to build the url.
        org.springframework.test.util.ReflectionTestUtils.setField(release, "id", 1L);
        return release;
    }
}
