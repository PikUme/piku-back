package com.pikume.back.user.auth.application.port.out;

import com.pikume.back.user.auth.application.model.GoogleOidcIdentity;

public interface GoogleOidcAuthenticationPort {

	String createAuthorizationUrl(String oidcState, String nonce, String oidcPkceChallenge);

	GoogleOidcIdentity exchangeAuthorizationCode(String providerCode, String oidcPkceVerifier, String expectedNonce);
}
