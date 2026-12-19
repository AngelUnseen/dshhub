package com.scb.dshhub.auth.policy;

import com.scb.dshhub.auth.oauth.OAuthClaims;

/**
 * Policy contract for deciding whether externally authenticated users may enter the platform.
 */
public interface AccessPolicy {
    AccessDecision evaluate(OAuthClaims claims);
}
