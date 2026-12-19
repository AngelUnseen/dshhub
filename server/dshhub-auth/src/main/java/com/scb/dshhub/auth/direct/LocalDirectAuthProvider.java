package com.scb.dshhub.auth.direct;

import com.scb.dshhub.auth.local.LocalAuthService;
import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import org.springframework.stereotype.Component;

/**
 * Direct-auth provider that delegates username and password verification to the local auth flow.
 */
@Component
public class LocalDirectAuthProvider implements DirectAuthProvider {

    private final LocalAuthService localAuthService;

    public LocalDirectAuthProvider(LocalAuthService localAuthService) {
        this.localAuthService = localAuthService;
    }

    @Override
    public String providerCode() {
        return "local";
    }

    @Override
    public String displayName() {
        return "Local Account";
    }

    @Override
    public PlatformPrincipal authenticate(DirectAuthRequest request) {
        return localAuthService.login(request.username(), request.password());
    }
}
