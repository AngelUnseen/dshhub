package com.scb.dshhub.domain.namespace;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Deployment defaults for personal namespace provisioning.
 *
 * <p>Provisioning is on by default. Deployments that must not create a namespace per account set
 * {@code DSHHUB_NAMESPACE_PERSONAL_PROVISIONING_ENABLED=false}. The value is read once at startup
 * and is not refreshable, so changing it requires a restart.
 */
@Component
@ConfigurationProperties(prefix = "dshhub.namespace.personal-provisioning")
public class PersonalNamespaceProvisioningProperties {

    /**
     * Matches the {@code application.yml} default: a new account is expected to get a workspace of
     * its own. Turn it off with {@code DSHHUB_NAMESPACE_PERSONAL_PROVISIONING_ENABLED=false}.
     */
    private boolean enabled = true;

    /**
     * Templates remain code defaults because Spring treats {@code ${...}} in YAML as property
     * references.
     */
    private String slugTemplate = "personal-${random}";

    private String displayNameTemplate = "${username}-个人空间";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getSlugTemplate() {
        return slugTemplate;
    }

    public void setSlugTemplate(String slugTemplate) {
        this.slugTemplate = slugTemplate;
    }

    public String getDisplayNameTemplate() {
        return displayNameTemplate;
    }

    public void setDisplayNameTemplate(String displayNameTemplate) {
        this.displayNameTemplate = displayNameTemplate;
    }

    public PersonalNamespaceSettings toSettings() {
        return new PersonalNamespaceSettings(enabled, slugTemplate, displayNameTemplate);
    }
}
