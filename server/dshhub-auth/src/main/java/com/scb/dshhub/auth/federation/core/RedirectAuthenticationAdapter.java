package com.scb.dshhub.auth.federation.core;

import com.scb.dshhub.auth.connection.core.AdapterDescriptor;
import com.scb.dshhub.auth.connection.core.LoginConnectionRuntimeConfig;
import com.scb.dshhub.auth.connection.core.LoginConnectionRuntimeSnapshot;

/** Two-phase contract for redirect-based authentication adapters. */
public interface RedirectAuthenticationAdapter<C extends LoginConnectionRuntimeConfig> {

    AdapterDescriptor descriptor();

    Class<C> configType();

    RedirectStartResult start(LoginConnectionRuntimeSnapshot<C> connection, RedirectStartRequest request);

    IdentityAssertion complete(LoginConnectionRuntimeSnapshot<C> connection, RedirectCompleteRequest request);
}
