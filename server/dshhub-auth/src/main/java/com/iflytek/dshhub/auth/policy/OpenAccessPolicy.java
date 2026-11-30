package com.iflytek.dshhub.auth.policy;

import com.iflytek.dshhub.auth.oauth.OAuthClaims;

/**
 * Access policy that accepts all OAuth-authenticated users.
 */
public class OpenAccessPolicy implements AccessPolicy {
    @Override
    public AccessDecision evaluate(OAuthClaims claims) {
        return AccessDecision.ALLOW;
    }
}
