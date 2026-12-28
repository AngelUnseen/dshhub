package com.scb.dshhub.auth.policy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.springframework.http.HttpMethod;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class RouteSecurityPolicyRegistryTest {

    private static final Set<String> PUBLISH_CAPABILITIES =
            Set.of("skill:submit", "skill:publish-private", "skill:manage", "suite:legacy-write");
    private static final Set<String> ALL_SCOPES = Set.of(
            "skill:read", "skill:submit", "skill:publish-private", "skill:manage",
            "suite:legacy-write", "skill:delete", "token:manage");

    private final RouteSecurityPolicyRegistry registry = new RouteSecurityPolicyRegistry();


    @Test
    void teamAutoPublicationGrantsAreSessionOnlyForEveryTokenScope() {
        Set<String> everyScope = Set.of("skill:read", "skill:publish", "skill:delete", "token:manage",
                "skill:submit", "skill:publish-private", "skill:manage");
        for (String prefix : List.of("/api/v1", "/api/web")) {
            String route = prefix + "/namespaces/team-a/members/publisher/team-auto-publication";
            assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED, registry.accessLevel("PUT", route));
            assertTrue(registry.sessionOnlyRoutes()
                    .contains("PUT " + prefix + "/namespaces/*/members/*/team-auto-publication"));
            assertFalse(registry.authorizeApiToken("PUT", route, everyScope).allowed());
            assertFalse(registry.authorizeApiToken("PUT", route, Set.of()).allowed());
        }
        assertFalse(registry.authorizeApiToken("PUT", "/api/web/namespaces/team-a/trusted-publish-policy",
                everyScope).allowed());
    }

    @Test
    void sitePresentationIsPublicReadOnlyAndManagementIsNeverAnApiTokenCapability() {
        for (String route : List.of("/api/v1/site-presentation", "/api/v1/site-presentation/assets/asset-id")) {
            assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL, registry.accessLevel("GET", route));
            assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED, registry.accessLevel("PUT", route));
            assertTrue(registry.authorizeApiToken("GET", route, Set.of()).allowed());
            assertFalse(registry.authorizeApiToken("PUT", route, ALL_SCOPES).allowed());
        }
        assertFalse(registry.authorizeApiToken("PUT", "/api/v1/admin/system-config/presentation", ALL_SCOPES).allowed());
        assertFalse(registry.authorizeApiToken("POST", "/api/v1/admin/system-config/presentation/assets", ALL_SCOPES).allowed());
    }

    @Test
    void clientDownloadCatalogueIsPublicReadButNeverWritable() {
        for (String route : List.of("/api/v1/client-downloads", "/api/v1/client-downloads/12/file")) {
            assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL, registry.accessLevel("GET", route));
            assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED, registry.accessLevel("POST", route));
            assertTrue(registry.authorizeApiToken("GET", route, Set.of("skill:read")).allowed());
            assertFalse(registry.authorizeApiToken("GET", route, Set.of()).allowed());
            assertFalse(registry.authorizeApiToken("DELETE", route, ALL_SCOPES).allowed());
        }
        // Backstage management is session-only: no API token may create or retire a package.
        assertFalse(registry.authorizeApiToken("POST", "/api/v1/admin/client-downloads/platforms", ALL_SCOPES).allowed());
        assertFalse(registry.authorizeApiToken("POST", "/api/v1/admin/client-downloads/releases", ALL_SCOPES).allowed());
    }

    @Test
    void dshAppUpdateCheckIsAnonymousAndRequiresReadScopeForApiTokens() {
        String route = "/api/v1/dsh/app/update/check";
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL, registry.accessLevel("GET", route));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED, registry.accessLevel("POST", route));
        assertTrue(registry.authorizeApiToken("GET", route, Set.of("skill:read")).allowed());
        assertFalse(registry.authorizeApiToken("GET", route, Set.of()).allowed());
    }

    @Test
    void visibilityWritesRequirePublishScopeAndAuthenticatedReads() {
        for (String prefix : List.of("/api/v1", "/api/web")) {
            String route = prefix + "/skills/team/foo/visibility";
            assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED, registry.accessLevel("GET", route));
            assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED, registry.accessLevel("POST", route));
            assertFalse(registry.authorizeApiToken("POST", route, Set.of("skill:read")).allowed());
            assertTrue(registry.authorizeApiToken("POST", route, Set.of("skill:manage")).allowed());
        }
    }

    @Test
    void packagePreviewIsAuthenticatedAndRequiresPublishScope() {
        for (String prefix : java.util.List.of("/api/v1", "/api/web")) {
            assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                    registry.accessLevel("POST", prefix + "/skills/package-preview"));
            assertFalse(registry.authorizeApiToken("POST", prefix + "/skills/package-preview", Set.of("skill:read")).allowed());
            assertTrue(registry.authorizeApiToken(
                    "POST", prefix + "/skills/package-preview", Set.of("skill:submit")).allowed());
        }
    }

    @Test
    void accessLevel_respectsMethodSpecificPublicRoutesAndProtectedFallback() {
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("GET", "/api/v1/skills"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                registry.accessLevel("POST", "/api/v1/skills"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                registry.accessLevel("GET", "/api/v1/unlisted"));
        // 错误转发必须匿名：否则匿名端点上的 5xx 会被 /error 的认证入口换成 401「需要先登录」，
        // 真实原因（如 dshhub.public.base-url 未配置）被伪装成登录问题。
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("GET", "/error"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("POST", "/error"));
    }

    @Test
    void accessLevel_matchesPublicSubpaths() {
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("GET", "/api/v1/resolve/team/demo"));
    }

    @Test
    void currentAvatarMayBePublicButCandidateAndReviewRoutesRequireAuthentication() {
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("GET", "/api/v1/skills/global/demo/avatar"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("GET", "/api/web/skills/global/demo/avatar"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                registry.accessLevel("GET", "/api/v1/skills/global/demo/avatar/candidates/1/image"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                registry.accessLevel("GET", "/api/v1/reviews"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                registry.accessLevel("GET", "/api/web/reviews"));
    }

    @Test
    void stagedAvatarUploadRequiresSessionWhilePreviewRequiresAnAuthenticatedUploader() {
        for (String prefix : List.of("/api/v1", "/api/web")) {
            String upload = prefix + "/skills/avatar-uploads";
            assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED, registry.accessLevel("POST", upload));
            assertTrue(registry.sessionOnlyRoutes().contains("POST " + upload));
            assertFalse(registry.authorizeApiToken("POST", upload, ALL_SCOPES).allowed());
            assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                    registry.accessLevel("GET", upload + "/upload-id/image"));
        }
    }

    @Test
    void reviewRoutesExposePublicListingButProtectCurrentUserMutations() {
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("GET", "/api/v1/skills/10/reviews"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                registry.accessLevel("GET", "/api/v1/skills/10/reviews/me"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                registry.accessLevel("PUT", "/api/v1/skills/10/reviews/me"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                registry.accessLevel("DELETE", "/api/v1/skills/10/reviews/me"));
    }

    @Test
    void apiTokenPolicyAllowsCurrentUserReviewMutations() {
        assertTrue(registry.authorizeApiToken(
                "PUT", "/api/v1/skills/10/reviews/me", Set.of()).allowed());
        assertTrue(registry.authorizeApiToken(
                "DELETE", "/api/v1/skills/10/reviews/me", Set.of()).allowed());
    }

    @Test
    void authorizeApiToken_requiresPublishScopeForPublishEndpoints() {
        var denied = registry.authorizeApiToken("POST", "/api/web/skills/global/publish", Set.of("skill:read"));
        var allowed = registry.authorizeApiToken("POST", "/api/web/skills/global/publish", Set.of("skill:submit"));

        assertFalse(denied.allowed());
        assertEquals("skill:submit", denied.requiredScope());
        assertTrue(allowed.allowed());
    }


    @Test
    void suiteRoutes_keepDiscoveryPublicAndProtectMutations() {
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("GET", "/api/v1/resources"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("GET", "/api/web/resources"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                registry.accessLevel("GET", "/api/web/me/suites"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("GET", "/api/v1/suites/global/starter"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("GET", "/api/v1/suites/global/starter/labels"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                registry.accessLevel("PUT", "/api/v1/suites/global/starter/labels/official"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                registry.accessLevel("DELETE", "/api/web/suites/global/starter/labels/official"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("POST", "/api/v1/suites/global/starter/install-plan"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                registry.accessLevel("GET", "/api/v1/suites/member-candidates"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                registry.accessLevel("POST", "/api/v1/suites"));
    }

    @Test
    void skillLabelApiTokenPolicies_requirePublishScope() {
        for (String path : new String[] {
                "/api/v1/skills/global/demo/labels/official", "/api/web/skills/global/demo/labels/official"}) {
            var deniedAttach = registry.authorizeApiToken("PUT", path, Set.of("skill:read"));
            assertFalse(deniedAttach.allowed());
            assertEquals("skill:manage", deniedAttach.requiredScope());
            var deniedDetach = registry.authorizeApiToken("DELETE", path, Set.of("skill:read"));
            assertFalse(deniedDetach.allowed());
            assertEquals("skill:manage", deniedDetach.requiredScope());
            assertFalse(registry.authorizeApiToken("PUT", path, Set.of()).allowed());
            assertFalse(registry.authorizeApiToken("DELETE", path, Set.of()).allowed());
            assertTrue(registry.authorizeApiToken("PUT", path, Set.of("skill:manage")).allowed());
            assertTrue(registry.authorizeApiToken("DELETE", path, Set.of("skill:manage")).allowed());
        }
        assertTrue(registry.authorizeApiToken("GET", "/api/v1/skills/global/demo/labels", Set.of()).allowed());
    }

    @Test
    void suiteApiTokenPolicies_requirePublishScopeAndKeepReviewSessionOnly() {
        assertTrue(registry.authorizeApiToken(
                "GET", "/api/v1/suites/global/starter", Set.of()).allowed());
        assertTrue(registry.authorizeApiToken(
                "POST", "/api/v1/suites/global/starter/install-plan", Set.of()).allowed());
        var deniedAttachLabel = registry.authorizeApiToken(
                "PUT", "/api/v1/suites/global/starter/labels/official", Set.of("skill:read"));
        var allowedAttachLabel = registry.authorizeApiToken(
                "PUT", "/api/v1/suites/global/starter/labels/official", Set.of("suite:legacy-write"));
        assertFalse(deniedAttachLabel.allowed());
        assertEquals("suite:legacy-write", deniedAttachLabel.requiredScope());
        assertTrue(allowedAttachLabel.allowed());

        var deniedCreate = registry.authorizeApiToken("POST", "/api/v1/suites", Set.of("skill:read"));
        var allowedCreate = registry.authorizeApiToken("POST", "/api/v1/suites", Set.of("suite:legacy-write"));
        var deniedSubmit = registry.authorizeApiToken(
                "POST", "/api/v1/suites/8/versions/42/submit", Set.of("skill:read"));

        assertFalse(deniedCreate.allowed());
        assertEquals("suite:legacy-write", deniedCreate.requiredScope());
        assertTrue(allowedCreate.allowed());
        assertFalse(deniedSubmit.allowed());
        assertEquals("suite:legacy-write", deniedSubmit.requiredScope());
        assertFalse(registry.authorizeApiToken(
                "POST", "/api/v1/suites/reviews/7/approve", ALL_SCOPES).allowed());
    }

    @Test
    void authorizeApiToken_requiresPublishScopeForSecurityScanRetry() {
        var denied = registry.authorizeApiToken(
                "POST", "/api/v1/skills/8/versions/42/security-audit/retry", Set.of("skill:read"));
        var allowed = registry.authorizeApiToken(
                "POST", "/api/v1/skills/8/versions/42/security-audit/retry", Set.of("skill:manage"));

        assertFalse(denied.allowed());
        assertEquals("skill:manage", denied.requiredScope());
        assertTrue(allowed.allowed());
    }

    @Test
    void authorizeApiToken_requiresDeleteScopeForHardDeleteEndpoint() {
        var denied = registry.authorizeApiToken("DELETE", "/api/v1/skills/global/demo-skill", PUBLISH_CAPABILITIES);
        var allowed = registry.authorizeApiToken("DELETE", "/api/v1/skills/global/demo-skill", Set.of("skill:delete"));

        assertFalse(denied.allowed());
        assertEquals("skill:delete", denied.requiredScope());
        assertTrue(allowed.allowed());
    }

    @Test
    void authorizeApiToken_requiresPublishScopeForArchiveAndUnarchive() {
        for (String prefix : List.of("/api/v1", "/api/web")) {
            for (String action : List.of("archive", "unarchive")) {
                String path = prefix + "/skills/global/demo-skill/" + action;
                var denied = registry.authorizeApiToken("POST", path, Set.of("skill:read", "skill:delete"));
                var allowed = registry.authorizeApiToken("POST", path, Set.of("skill:manage"));

                assertFalse(denied.allowed(), path);
                assertEquals("skill:manage", denied.requiredScope(), path);
                assertTrue(allowed.allowed(), path);
            }
        }
    }

    @Test
    void authorizeApiToken_requiresDeleteScopeForVersionDeleteEndpoint() {
        for (String prefix : List.of("/api/v1", "/api/web")) {
            String path = prefix + "/skills/global/demo-skill/versions/1.2.3";
            var denied = registry.authorizeApiToken("DELETE", path, PUBLISH_CAPABILITIES);
            var allowed = registry.authorizeApiToken("DELETE", path, Set.of("skill:delete"));

            assertFalse(denied.allowed(), path);
            assertEquals("skill:delete", denied.requiredScope(), path);
            assertTrue(allowed.allowed(), path);
        }
    }

    @Test
    void authorizeApiToken_requiresPublishScopeForOwnerYankEndpoint() {
        for (String prefix : List.of("/api/v1", "/api/web")) {
            String path = prefix + "/skills/global/demo-skill/versions/1.2.3/yank";
            var denied = registry.authorizeApiToken("POST", path, Set.of("skill:read", "skill:delete"));
            var allowed = registry.authorizeApiToken("POST", path, Set.of("skill:manage"));

            assertFalse(denied.allowed(), path);
            assertEquals("skill:manage", denied.requiredScope(), path);
            assertTrue(allowed.allowed(), path);
        }
    }

    @Test
    void authorizeApiToken_keepsAdminYankSessionOnly() {
        assertFalse(registry.authorizeApiToken("POST", "/api/v1/admin/skills/versions/42/yank", ALL_SCOPES).allowed());
    }

    @Test
    void authorizeApiToken_requiresPublishScopeForOwnerLifecycleEndpoints() {
        for (String prefix : List.of("/api/v1", "/api/web")) {
            for (String path : List.of(
                    prefix + "/skills/global/demo-skill/versions/1.2.3/withdraw-review",
                    prefix + "/skills/global/demo-skill/versions/1.2.3/rerelease",
                    prefix + "/skills/global/demo-skill/submit-review",
                    prefix + "/skills/global/demo-skill/confirm-publish")) {
                var denied = registry.authorizeApiToken("POST", path, Set.of("skill:read", "skill:delete"));
                var allowed = registry.authorizeApiToken("POST", path, PUBLISH_CAPABILITIES);

                assertFalse(denied.allowed(), path);
                String expected = path.endsWith("confirm-publish") ? "skill:publish-private"
                        : path.endsWith("withdraw-review") ? "skill:manage" : "skill:submit";
                assertEquals(expected, denied.requiredScope(), path);
                assertTrue(allowed.allowed(), path);
            }
        }
    }

    @Test
    void authorizeApiToken_keepsWholeSkillWebDeleteSessionOnlyWhileAllowingVersionDelete() {
        assertFalse(registry.authorizeApiToken("DELETE", "/api/web/skills/global/demo-skill", ALL_SCOPES).allowed());
        assertTrue(registry.authorizeApiToken(
                "DELETE", "/api/web/skills/global/demo-skill/versions/1.2.3", ALL_SCOPES).allowed());
    }

    @Test
    void authorizationPolicies_shouldDeclareSuperAdminDeleteRuleForHardDeleteEndpoint() {
        boolean matched = registry.authorizationPolicies().stream()
                .anyMatch(policy -> policy.method() == HttpMethod.DELETE
                        && "/api/v1/skills/*/*".equals(policy.pattern())
                        && policy.accessLevel() == RouteSecurityPolicyRegistry.AccessLevel.ROLE_PROTECTED
                        && Set.of(policy.roles()).contains("SUPER_ADMIN"));

        assertTrue(matched);
    }

    @Test
    void authorizationPolicies_shouldKeepPublicLabelsEndpointsAnonymous() {
        boolean matchedV1 = registry.authorizationPolicies().stream()
                .anyMatch(policy -> policy.method() == HttpMethod.GET
                        && "/api/v1/labels".equals(policy.pattern())
                        && policy.accessLevel() == RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL);
        boolean matchedWeb = registry.authorizationPolicies().stream()
                .anyMatch(policy -> policy.method() == HttpMethod.GET
                        && "/api/web/labels".equals(policy.pattern())
                        && policy.accessLevel() == RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL);

        assertTrue(matchedV1);
        assertTrue(matchedWeb);
    }

    @Test
    void authorizationPolicies_shouldRequireAuthenticationForNamespaceDiscovery() {
        boolean matchedV1 = registry.authorizationPolicies().stream()
                .anyMatch(policy -> policy.method() == HttpMethod.GET
                        && "/api/v1/namespaces".equals(policy.pattern())
                        && policy.accessLevel() == RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED);
        boolean matchedWeb = registry.authorizationPolicies().stream()
                .anyMatch(policy -> policy.method() == HttpMethod.GET
                        && "/api/web/namespaces".equals(policy.pattern())
                        && policy.accessLevel() == RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED);

        assertTrue(matchedV1);
        assertTrue(matchedWeb);
    }

    @Test
    void authorizationPolicies_shouldNotDeclareNamespaceBundleDownloadRoutes() {
        String v1Route = "/api/v1/namespaces/*/skills/" + "download";
        String webRoute = "/api/web/namespaces/*/skills/" + "download";
        boolean matchedV1 = registry.authorizationPolicies().stream()
                .anyMatch(policy -> policy.method() == HttpMethod.GET
                        && v1Route.equals(policy.pattern()));
        boolean matchedWeb = registry.authorizationPolicies().stream()
                .anyMatch(policy -> policy.method() == HttpMethod.GET
                        && webRoute.equals(policy.pattern()));

        assertFalse(matchedV1);
        assertFalse(matchedWeb);
        assertFalse(registry.authorizeApiToken("GET", "/api/v1/namespaces/global/skills/" + "download", Set.of()).allowed());
        assertFalse(registry.authorizeApiToken("GET", "/api/web/namespaces/global/skills/" + "download", Set.of()).allowed());
    }

    @Test
    void apiTokenPolicySupportsNativeCliRoutes() {
        assertTrue(registry.authorizeApiToken("GET", "/api/cli/v1/auth/whoami", Set.of()).allowed());
        assertTrue(registry.authorizeApiToken("GET", "/api/cli/v1/namespaces/team-a/skills", Set.of()).allowed());
        assertTrue(registry.authorizeApiToken("GET", "/api/cli/v1/skills/search", Set.of()).allowed());
        assertTrue(registry.authorizeApiToken("GET", "/api/cli/v1/skills/global/demo/resolve", Set.of()).allowed());
        assertFalse(registry.authorizeApiToken("POST", "/api/cli/v1/skills/global/publish", Set.of()).allowed());
        assertTrue(registry.authorizeApiToken("POST", "/api/cli/v1/skills/global/publish", Set.of("skill:submit")).allowed());
        assertFalse(registry.authorizeApiToken("POST", "/api/cli/v1/skills/global/publish/validate", Set.of()).allowed());
        assertTrue(registry.authorizeApiToken(
                "POST", "/api/cli/v1/skills/global/publish/validate", Set.of("skill:submit")).allowed());
        assertTrue(registry.authorizeApiToken("DELETE", "/api/cli/v1/skills/global/demo", Set.of("skill:delete")).allowed());
    }

    @Test
    void routeAuthorizationRequiresAuthenticationForNativeCliNamespaceSync() {
        boolean matched = registry.authorizationPolicies().stream()
                .anyMatch(policy -> policy.method() == HttpMethod.GET
                        && "/api/cli/v1/namespaces/*/skills".equals(policy.pattern())
                        && policy.accessLevel() == RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED);

        assertTrue(matched);
    }

    @Test
    void routeAuthorizationProtectsNativeCliRemoteDeleteByAuthenticationNotSuperAdminRole() {
        boolean matched = registry.authorizationPolicies().stream()
                .anyMatch(policy -> policy.method() == HttpMethod.DELETE
                        && "/api/cli/v1/skills/*/*".equals(policy.pattern())
                        && policy.accessLevel() == RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED);

        assertTrue(matched);
    }

    @Test
    void shouldIgnoreCsrf_onlyForBearerTokensAndDeviceTokenFlow() {
        assertFalse(registry.shouldIgnoreCsrf("POST", "/api/v1/admin/users", null, false));
        assertFalse(registry.shouldIgnoreCsrf("POST", "/api/v1/auth/local/change-password", null, false));
        assertTrue(registry.shouldIgnoreCsrf("POST", "/not-api", "Bearer token", false));
        assertFalse(registry.shouldIgnoreCsrf("POST", "/not-api", "Bearer token", true));
        assertTrue(registry.shouldIgnoreCsrf("POST", "/api/v1/auth/device/code", null, false));
        assertTrue(registry.shouldIgnoreCsrf("POST", "/api/v1/auth/device/token", null, false));
        assertFalse(registry.shouldIgnoreCsrf("GET", "/api/v1/auth/device/code", null, false));
        assertFalse(registry.shouldIgnoreCsrf("POST", "/api/v1/auth/device/authorize", null, false));
        assertFalse(registry.shouldIgnoreCsrf("POST", "/ui/settings", null, false));
    }

    @Test
    void shouldProjectRequestContext_onlyForApiRoutes() {
        assertTrue(registry.shouldProjectRequestContext("/api/web/namespaces/team-a"));
        assertFalse(registry.shouldProjectRequestContext("/assets/index.css"));
    }

    @Test
    void requestPathUsesApplicationRouteBehindForwardedPrefix() {
        MockHttpServletRequest request = new MockHttpServletRequest(
                "GET",
                "/dshhub/api/cli/v1/auth/whoami"
        );
        request.setContextPath("/dshhub");
        request.setServletPath("/api/cli/v1/auth/whoami");

        assertEquals("/api/cli/v1/auth/whoami", RouteSecurityPolicyRegistry.requestPath(request));
    }

    @Test
    void authorizeApiToken_allowsPublicLabelCatalogue() {
        assertTrue(registry.authorizeApiToken("GET", "/api/v1/labels", Set.of()).allowed());
        assertTrue(registry.authorizeApiToken("GET", "/api/web/labels", Set.of()).allowed());
    }

    @Test
    void authorizeApiToken_allowsStarAndRatingWritesWithoutSkillDeleteScope() {
        assertTrue(registry.authorizeApiToken("PUT", "/api/v1/skills/42/star", Set.of("skill:read")).allowed());
        assertTrue(registry.authorizeApiToken("DELETE", "/api/v1/skills/42/star", Set.of("skill:read")).allowed());
        assertTrue(registry.authorizeApiToken("PUT", "/api/v1/skills/42/rating", Set.of("skill:read")).allowed());
    }

    @Test
    void authorizationPolicies_declareStarAndRatingWritesBeforeTheSuperAdminDeleteRule() {
        int unstar = indexOf(HttpMethod.DELETE, "/api/v1/skills/*/star");
        int hardDelete = indexOf(HttpMethod.DELETE, "/api/v1/skills/*/*");

        assertTrue(unstar >= 0, "un-star must have its own authorization policy");
        assertTrue(hardDelete >= 0);
        assertTrue(unstar < hardDelete, "un-star must be matched before the SUPER_ADMIN hard-delete rule");
    }

    @Test
    void authorizeApiToken_allowsDownloadsBelowTheDownloadRoot() {
        assertTrue(registry.authorizeApiToken("GET", "/api/v1/download/global/demo-skill", Set.of()).allowed());
    }

    @Test
    void apiTokenPolicies_coverEveryTokenReachableAuthorizationRoute() {
        List<String> gaps = new ArrayList<>();

        for (RouteSecurityPolicyRegistry.RouteAuthorizationPolicy policy : registry.authorizationPolicies()) {
            if (policy.accessLevel() == RouteSecurityPolicyRegistry.AccessLevel.ROLE_PROTECTED) {
                continue;
            }
            if (!policy.pattern().startsWith("/api/")) {
                continue;
            }
            String key = RouteSecurityPolicyRegistry.routeKey(policy.method(), policy.pattern());
            if (registry.sessionOnlyRoutes().contains(key)) {
                continue;
            }

            String method = policy.method() == null ? "GET" : policy.method().name();
            String path = samplePath(policy.pattern());
            if (!registry.authorizeApiToken(method, path, ALL_SCOPES).allowed()) {
                gaps.add(key);
            }
        }

        assertTrue(gaps.isEmpty(),
                "Authorization routes with no API-token policy and no session-only declaration: " + gaps);
    }

    @Test
    void suiteBundleWritesRequireAuthenticationAndPublishTokenScope() {
        for (String path : List.of(
                "/api/v1/suite-bundles/preview",
                "/api/v1/suite-bundles/previews/token/confirm",
                "/api/v1/suite-bundles/operations/operation/cancel",
                "/api/v1/suite-bundles/operations/operation/retry",
                "/api/web/suite-bundles/preview",
                "/api/web/suite-bundles/previews/token/confirm",
                "/api/web/suite-bundles/operations/operation/cancel",
                "/api/web/suite-bundles/operations/operation/retry")) {
            assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                    registry.accessLevel("POST", path));
            assertTrue(registry.authorizeApiToken("POST", path, Set.of("suite:legacy-write")).allowed());
            assertFalse(registry.authorizeApiToken("POST", path, Set.of("skill:read")).allowed());
        }
        for (String path : List.of(
                "/api/v1/suite-bundles/operations/operation",
                "/api/web/suite-bundles/operations/operation")) {
            assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                    registry.accessLevel("GET", path));
            assertTrue(registry.authorizeApiToken("GET", path, Set.of("suite:legacy-write")).allowed());
            assertFalse(registry.authorizeApiToken("GET", path, Set.of("skill:read")).allowed());
        }
    }

    @Test
    void sessionOnlyRoutes_areRejectedForApiTokens() {
        for (String route : registry.sessionOnlyRoutes()) {
            String[] parts = route.split(" ", 2);
            String method = "ANY".equals(parts[0]) ? "POST" : parts[0];
            assertFalse(registry.authorizeApiToken(method, samplePath(parts[1]), ALL_SCOPES).allowed(),
                    "session-only route must stay closed to API tokens: " + route);
        }
    }

    @Test
    void pluginMarketReadRoutesAreAnonymousWhileSubmissionRoutesStayAuthenticated() {
        // /dsh/** 匿名：DSH 客户端不带任何凭据，索引源一旦要求登录就整链路不可用。
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("GET", "/dsh/index.json"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("GET", "/dsh/install/team/foo/1.0.0.md"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("GET", "/dsh/icons/0123456789abcdef.svg"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("GET", "/plugin-avatars/3/0c981653-eb38-4f21-9a01-000000000001.png"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("GET", "/api/v1/plugins/team/foo"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("GET", "/api/v1/plugins/team/foo/versions"));
        // 预检与发布：package-preview / publish 必须登录。
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                registry.accessLevel("POST", "/api/v1/plugins/package-preview"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                registry.accessLevel("POST", "/api/v1/plugins/team/foo/publish"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                registry.accessLevel("POST", "/api/web/plugins/team/foo/publish"));
        // 顺序钉子：publish 是"两段 + 动词"，不会被 detail 通配吃掉；但 package-preview 是单段，
        // 一旦哪天有人补一条 permitAll(GET, "/api/v1/plugins/*") 就会漏，所以显式钉住它在前。
        assertTrue(indexOf(HttpMethod.POST, "/api/v1/plugins/package-preview")
                < indexOf(HttpMethod.GET, "/api/v1/plugins/*/*"),
                "the preview policy must be declared before the public plugin detail pattern");
    }

    @Test
    void pluginReservedSegmentsStayAuthenticatedWhilePublicReadsAndCopyCountingAreAnonymous() {
        // 通配 permitAll(GET, "/api/v1/plugins/*/*") 会兜住**任何**两段路径，
        // 因此治理/提交侧的保留段必须显式前置为 authenticated（首个命中生效）。
        // web 前缀同理：PluginController / PluginSubmitController / PluginSecurityScanController
        // 都是双映射，`/api/web/plugins/*/*` 一旦放开就会顺带让 scan-reports/{id} 匿名可读。
        for (String reserved : List.of(
                "/api/v1/plugins/scan-reports/42",
                "/api/v1/plugins/reports/42",
                "/api/web/plugins/scan-reports/42",
                "/api/web/plugins/reports/42")) {
            assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                    registry.accessLevel("GET", reserved),
                    "reserved plugin segment must never fall through to the anonymous detail pattern: " + reserved);
        }
        // 写操作本来就不被 GET 通配命中，这里钉住"别哪天顺手写成 ANY"。
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                registry.accessLevel("POST", "/api/v1/plugins/team/foo/stats"));

        // 复制提示词计数上报：与技能侧下载同口径，匿名也算一次请求。防刷靠 @RateLimit
        // （IP + 签名 Cookie），不靠登录墙——登录墙挡不住登录用户刷，却会吞掉匿名访客的真实行为。
        for (String prefix : List.of("/api/v1", "/api/web")) {
            assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                    registry.accessLevel("POST", prefix + "/plugins/team/foo/prompt-copies"),
                    "prompt-copy counting must stay anonymous, like the skill download: " + prefix);
        }

        // 下面枚举的几条（+ /dsh/** 与 /plugin-avatars/** 前缀）是匿名的；多一条都要在这里显式加断言，
        // 匿名面每扩一条都是一次"证据/治理数据是否会被匿名读到"的复核机会。
        for (String anonymous : List.of(
                "/dsh/index.json",
                "/dsh/install/index.md",
                "/plugin-avatars/3/0c981653-eb38-4f21-9a01-000000000001.png",
                "/api/v1/plugins/team/foo",
                "/api/v1/plugins/team/foo/versions",
                "/api/v1/plugins/team/foo/versions/1.0.0/file",
                "/api/v1/plugins/team/foo/labels",
                "/api/web/plugins/team/foo",
                "/api/web/plugins/team/foo/versions",
                "/api/web/plugins/team/foo/versions/1.0.0/file",
                "/api/web/plugins/team/foo/labels")) {
            assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                    registry.accessLevel("GET", anonymous), "public plugin read must stay anonymous: " + anonymous);
        }
        // 写标签仍然要登录（读匿名不代表写匿名）。
        for (String write : List.of(
                "/api/v1/plugins/team/foo/labels/verified",
                "/api/web/plugins/team/foo/labels/verified")) {
            assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                    registry.accessLevel("PUT", write), write);
            assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                    registry.accessLevel("DELETE", write), write);
        }

        // 顺序钉子：保留段条目都必须排在 plugins/*/* 之前。
        int wildcard = indexOf(HttpMethod.GET, "/api/v1/plugins/*/*");
        assertTrue(wildcard >= 0);
        assertReservedPrecedes(wildcard, HttpMethod.POST, "/api/v1/plugins/package-preview");
        assertReservedPrecedes(wildcard, HttpMethod.GET, "/api/v1/plugins/scan-reports/**");
        assertReservedPrecedes(wildcard, HttpMethod.GET, "/api/v1/plugins/reports/**");
        int webWildcard = indexOf(HttpMethod.GET, "/api/web/plugins/*/*");
        assertTrue(webWildcard >= 0, "the web plugin detail wildcard must stay declared");
        assertReservedPrecedes(webWildcard, HttpMethod.POST, "/api/web/plugins/package-preview");
        assertReservedPrecedes(webWildcard, HttpMethod.GET, "/api/web/plugins/scan-reports/**");
        assertReservedPrecedes(webWildcard, HttpMethod.GET, "/api/web/plugins/reports/**");
    }

    @Test
    void pluginRoutesRejectEveryApiTokenWhileStayingAnonymousOnTheWebLayer() {
        // 插件市场在 v1 对 API token 一律不开放：拒绝语义 = "没有任何匹配的 policy ⇒ unsupported"。
        // 连 ALL_SCOPES 也必须拒——只要给公开读配上 skill:read，Ant 的两段通配就会把
        // scan-reports/42 一起放进来（提权）。
        for (String route : List.of(
                "/api/v1/plugins/scan-reports/42",
                "/api/v1/plugins/reports/42",
                "/api/v1/plugins/team/foo",
                "/api/v1/plugins/team/foo/versions",
                "/api/v1/plugins/team/foo/labels")) {
            assertFalse(registry.authorizeApiToken("GET", route, ALL_SCOPES).allowed(), route);
            assertFalse(registry.authorizeApiToken("GET", route, Set.of()).allowed(), route);
        }
        // 写路径同期也不开：本期没有 CLI 发布插件，package-preview 会解包、publish 会落版本，
        // 两者都必须只认浏览器会话。这里钉住"不给 token 留口子"，防止哪天有人
        // 顺手配一条 require(..., "skill:submit") 就把现有 CLI 凭据变成插件发布权。
        assertFalse(registry.authorizeApiToken("POST", "/api/v1/plugins/package-preview",
                ALL_SCOPES).allowed());
        assertFalse(registry.authorizeApiToken("POST", "/api/v1/plugins/team/foo/publish",
                ALL_SCOPES).allowed());
        // 复制提示词：匿名可调用，但 API token 依然不行——否则任何一把 CLI 凭据都能替人刷计数。
        assertFalse(registry.authorizeApiToken("POST", "/api/v1/plugins/team/foo/prompt-copies",
                ALL_SCOPES).allowed());
        // web 层匿名可读不受影响：token 侧拒绝 ≠ 浏览器/DSH 客户端被要求登录。
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("GET", "/api/v1/plugins/team/foo"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("GET", "/api/v1/plugins/team/foo/versions"));
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("GET", "/dsh/index.json"));
    }

    @Test
    void pluginRoutesDeclareNoApiTokenPolicyAtAll() {
        // 结构性钉子：任何 /api/v1/plugins/** 的 token 策略出现都会立刻变红。
        // 本期插件发布只走浏览器会话（无 CLI），所以 preview / publish 也不该有策略；
        // 一旦有人给它们配 scope，这条断言就是唯一会拦住"顺手开放"的地方。
        List<String> pluginTokenPolicies = registry.apiTokenPolicies().stream()
                .map(policy -> RouteSecurityPolicyRegistry.routeKey(policy.method(), policy.pattern()))
                .filter(key -> key.contains("/api/v1/plugins/"))
                .toList();

        assertTrue(pluginTokenPolicies.isEmpty(),
                "plugin routes are session/anonymous only; unexpected token policies: "
                        + pluginTokenPolicies);
    }

    @Test
    void pluginScanSummaryAndMarketListAreAnonymousWhileDashboardStaysSessionOnly() {
        // 市场列表是「单段」路径：两段通配 `/api/web/plugins/*/*` 匹配不到它，
        // 漏了这条声明就会落到 "未声明 ⇒ AUTHENTICATED" 的兜底上，表现是"未登录打不开市场"。
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("GET", "/api/web/plugins"));
        // `/api/v1/plugins` 单段别名已下线（市场列表只挂 web 前缀，与 `/api/web/skills` 同构），
        // 不再有匿名声明——顺手把别名加回来时，这条会立刻变红。
        assertNotEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("GET", "/api/v1/plugins"));
        // 扫描摘要是五段路径，既不吃两段通配也不吃 `*/*/versions`，必须显式声明。
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL,
                registry.accessLevel("GET", "/api/v1/plugins/team/foo/versions/1.0.0/security-scan"));
        // 治理侧完整报告与「我的插件」都必须登录。
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                registry.accessLevel("GET", "/api/v1/plugins/scan-reports/42"));
        for (String prefix : List.of("/api/v1/me", "/api/web/me")) {
            String route = prefix + "/plugins";
            assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                    registry.accessLevel("GET", route), route);
            assertFalse(registry.authorizeApiToken("GET", route, ALL_SCOPES).allowed(), route);
            assertFalse(registry.authorizeApiToken("GET", route, Set.of()).allowed(), route);
        }
        // 插件市场维持 session / 匿名口径。
        for (String route : List.of(
                "/api/web/plugins",
                "/api/v1/plugins/team/foo/versions/1.0.0/security-scan")) {
            assertFalse(registry.authorizeApiToken("GET", route, ALL_SCOPES).allowed(), route);
            assertFalse(registry.authorizeApiToken("GET", route, Set.of()).allowed(), route);
        }
        // 顺序钉子：单段列表声明在两段通配之前，避免将来引入 `/**` 时把它先兜走。
        assertTrue(indexOf(HttpMethod.GET, "/api/web/plugins")
                < indexOf(HttpMethod.GET, "/api/web/plugins/*/*"));
        // 写操作仍旧不被 GET 通配命中（别哪天顺手把 permitAll 改成 ANY）。
        assertEquals(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED,
                registry.accessLevel("PUT", "/api/v1/plugins/team/foo/versions/1.0.0/security-scan"));
    }

    private void assertReservedPrecedes(int wildcard, HttpMethod method, String pattern) {
        int index = indexOf(method, pattern);
        assertTrue(index >= 0, "missing reserved segment policy: " + pattern);
        assertTrue(index < wildcard,
                pattern + " must be declared before /api/v1/plugins/*/* or it becomes anonymous");
    }

    private int indexOf(HttpMethod method, String pattern) {
        List<RouteSecurityPolicyRegistry.RouteAuthorizationPolicy> policies = registry.authorizationPolicies();
        for (int i = 0; i < policies.size(); i++) {
            if (policies.get(i).method() == method && pattern.equals(policies.get(i).pattern())) {
                return i;
            }
        }
        return -1;
    }

    private static String samplePath(String pattern) {
        return pattern.replace("/**", "/sample/leaf").replace("*", "sample");
    }
}
