package com.pikume.back.user.auth.adapter.out.config;

import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationClientCallbackPort;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

@Component
@RequiredArgsConstructor
public class GoogleAuthenticationClientCallbackAdapter implements GoogleAuthenticationClientCallbackPort {

	private final GoogleAuthClientCallbackProperties properties;

	@Override
	public void validateTarget(GoogleAuthenticationClient client) {
		callbackUri(client);
	}

	@Override
	public URI successRedirect(GoogleAuthenticationClient client, String attemptId, String completionCode, String clientState) {
		return redirect(client, "SUCCESS", attemptId, completionCode, clientState, null);
	}

	@Override
	public URI errorRedirect(GoogleAuthenticationClient client, String attemptId, String clientState, String errorCode) {
		return redirect(client, "ERROR", attemptId, null, clientState, errorCode);
	}

	private URI redirect(
			GoogleAuthenticationClient client,
			String outcome,
			String attemptId,
			String completionCode,
			String clientState,
			String errorCode) {
		URI callback = callbackUri(client);
		StringBuilder query = new StringBuilder()
				.append("outcome=").append(encode(outcome))
				.append("&attemptId=").append(encode(attemptId));
		if (completionCode != null) query.append("&completionCode=").append(encode(completionCode));
		query.append("&state=").append(encode(clientState));
		if (errorCode != null) query.append("&errorCode=").append(encode(errorCode));
		return URI.create(callback.toASCIIString() + "?" + query);
	}

	private URI callbackUri(GoogleAuthenticationClient client) {
		return client == GoogleAuthenticationClient.MOBILE
				? URI.create("pikume://auth/google/callback")
				: properties.webCallbackUri();
	}

	private static String encode(String value) {
		return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
	}
}
