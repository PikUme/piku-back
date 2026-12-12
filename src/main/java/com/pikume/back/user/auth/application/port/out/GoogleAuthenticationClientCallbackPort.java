package com.pikume.back.user.auth.application.port.out;

import com.pikume.back.user.auth.domain.google.GoogleAuthenticationClient;

import java.net.URI;

public interface GoogleAuthenticationClientCallbackPort {
	void validateTarget(GoogleAuthenticationClient client);
	URI successRedirect(GoogleAuthenticationClient client, String attemptId, String completionCode, String clientState);
	URI errorRedirect(GoogleAuthenticationClient client, String attemptId, String clientState, String errorCode);
}
