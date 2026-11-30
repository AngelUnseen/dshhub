package com.iflytek.dshhub.auth.direct;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;

/**
 * Extension point for username/password style direct authentication sources.
 */
public interface DirectAuthProvider {

    String providerCode();

    default String displayName() {
        return providerCode();
    }

    PlatformPrincipal authenticate(DirectAuthRequest request);
}
