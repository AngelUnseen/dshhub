package com.scb.dshhub.auth.policy;

import com.scb.dshhub.auth.oauth.OAuthClaims;

/**
 * Access policy that accepts all OAuth-authenticated users.
 */
public class OpenAccessPolicy implements AccessPolicy {
    @Override
    public AccessDecision evaluate(OAuthClaims claims) {
        return AccessDecision.ALLOW;
    }
}
