package com.scb.dshhub.domain.plugin;

import com.scb.dshhub.domain.namespace.NamespaceRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginVisibilityCheckerTest {

    private PluginVisibilityChecker checker;
    private Plugin publicPlugin;
    private Plugin namespaceOnlyPlugin;
    private Plugin privatePlugin;
    private Plugin unpublishedPublicPlugin;
    private Plugin hiddenPublicPlugin;

    private static final Long NAMESPACE_ID = 1L;
    private static final String OWNER_ID = "user-100";
    private static final String OTHER_USER_ID = "user-200";
    private static final String ADMIN_USER_ID = "user-300";
    private static final String NAMESPACE_OWNER_ID = "user-400";

    @BeforeEach
    void setUp() {
        checker = new PluginVisibilityChecker();

        publicPlugin = new Plugin(NAMESPACE_ID, "public-plugin", "dsh-public", OWNER_ID, PluginVisibility.PUBLIC);
        publicPlugin.pointToLatestVersion(10L);
        namespaceOnlyPlugin = new Plugin(NAMESPACE_ID, "namespace-plugin", "dsh-namespace", OWNER_ID,
                PluginVisibility.NAMESPACE_ONLY);
        namespaceOnlyPlugin.pointToLatestVersion(11L);
        privatePlugin = new Plugin(NAMESPACE_ID, "private-plugin", "dsh-private", OWNER_ID, PluginVisibility.PRIVATE);
        privatePlugin.pointToLatestVersion(12L);
        unpublishedPublicPlugin = new Plugin(NAMESPACE_ID, "draft-public-plugin", "dsh-draft", OWNER_ID,
                PluginVisibility.PUBLIC);
        hiddenPublicPlugin = new Plugin(NAMESPACE_ID, "hidden-public-plugin", "dsh-hidden", OWNER_ID,
                PluginVisibility.PUBLIC);
        hiddenPublicPlugin.pointToLatestVersion(13L);
        hiddenPublicPlugin.hide("admin");
    }

    @Test
    void testPublicPluginAccessibleByAnonymous() {
        assertTrue(checker.canAccess(publicPlugin, null, Map.of()));
    }

    @Test
    void testNamespaceOnlyPluginNotAccessibleByAnonymousOrNonMember() {
        assertFalse(checker.canAccess(namespaceOnlyPlugin, null, Map.of()));
        assertFalse(checker.canAccess(namespaceOnlyPlugin, OTHER_USER_ID, Map.of()));
    }

    @Test
    void testNamespaceOnlyPluginAccessibleByMemberAndOwnerWithoutMembership() {
        assertTrue(checker.canAccess(namespaceOnlyPlugin, OTHER_USER_ID,
                Map.of(NAMESPACE_ID, NamespaceRole.MEMBER)));
        assertTrue(checker.canAccess(namespaceOnlyPlugin, OWNER_ID, Map.of()));
    }

    @Test
    void testPrivatePluginAccessibleOnlyByAuthorAndNamespaceGovernance() {
        assertFalse(checker.canAccess(privatePlugin, null, Map.of()));
        assertFalse(checker.canAccess(privatePlugin, OTHER_USER_ID, Map.of(NAMESPACE_ID, NamespaceRole.MEMBER)));
        assertTrue(checker.canAccess(privatePlugin, OWNER_ID, Map.of()));
        assertTrue(checker.canAccess(privatePlugin, ADMIN_USER_ID, Map.of(NAMESPACE_ID, NamespaceRole.ADMIN)));
        assertTrue(checker.canAccess(privatePlugin, NAMESPACE_OWNER_ID,
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER)));
    }

    @Test
    void testUnpublishedPluginAccessibleOnlyByAuthor() {
        assertFalse(checker.canAccess(unpublishedPublicPlugin, null, Map.of()));
        assertFalse(checker.canAccess(unpublishedPublicPlugin, OTHER_USER_ID, Map.of()));
        assertFalse(checker.canAccess(unpublishedPublicPlugin, ADMIN_USER_ID,
                Map.of(NAMESPACE_ID, NamespaceRole.ADMIN)));
        assertTrue(checker.canAccess(unpublishedPublicPlugin, OWNER_ID, Map.of()));
    }

    @Test
    void testHiddenPluginAccessibleByAuthorAndNamespaceAdmin() {
        assertFalse(checker.canAccess(hiddenPublicPlugin, null, Map.of()));
        assertFalse(checker.canAccess(hiddenPublicPlugin, OTHER_USER_ID, Map.of()));
        assertTrue(checker.canAccess(hiddenPublicPlugin, OWNER_ID, Map.of()));
        assertTrue(checker.canAccess(hiddenPublicPlugin, ADMIN_USER_ID,
                Map.of(NAMESPACE_ID, NamespaceRole.ADMIN)));
    }

    @Test
    void testSuperAdminBypassesAllChecks() {
        assertTrue(checker.canAccess(privatePlugin, OTHER_USER_ID, Map.of(), Set.of("SUPER_ADMIN")));
        assertTrue(checker.canAccess(hiddenPublicPlugin, OTHER_USER_ID, Map.of(), Set.of("SUPER_ADMIN")));
        assertTrue(checker.canAccess(unpublishedPublicPlugin, OTHER_USER_ID, Map.of(), Set.of("SUPER_ADMIN")));
    }

    @Test
    void testOtherPlatformRolesDoNotGrantAccess() {
        assertFalse(checker.canAccess(privatePlugin, OTHER_USER_ID, Map.of(), Set.of("REVIEWER")));
        assertFalse(checker.canAccess(privatePlugin, OTHER_USER_ID, Map.of(), Set.of()));
    }
}
