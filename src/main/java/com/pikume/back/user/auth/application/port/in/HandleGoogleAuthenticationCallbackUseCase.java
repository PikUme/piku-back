package com.pikume.back.user.auth.application.port.in;

import java.net.URI;

public interface HandleGoogleAuthenticationCallbackUseCase {
	URI handle(String oidcState, String providerCode, String providerError);
}
