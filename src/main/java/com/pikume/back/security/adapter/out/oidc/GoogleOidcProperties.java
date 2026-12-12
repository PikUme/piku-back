package com.pikume.back.security.adapter.out.oidc;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.time.Duration;

@ConfigurationProperties(prefix = "google-auth")
public final class GoogleOidcProperties {

	private boolean enabled;
	private String clientId = "";
	private String clientSecret = "";
	private String backendCallbackUri = "";
	private Duration connectTimeout = Duration.ofSeconds(3);
	private Duration responseTimeout = Duration.ofSeconds(5);

	public void validate() {
		validateTimeout(connectTimeout, "connect-timeout");
		validateTimeout(responseTimeout, "response-timeout");
		if (!enabled) {
			return;
		}
		if (clientId == null || clientId.isBlank() || clientSecret == null || clientSecret.isBlank()) {
			throw new IllegalStateException("Google OIDC client credentials are required when Google authentication is enabled.");
		}
		if (backendCallbackUri == null || backendCallbackUri.isBlank()) {
			throw new IllegalStateException("Google OIDC backend callback URI is required when Google authentication is enabled.");
		}
		URI callbackUri;
		try {
			callbackUri = URI.create(backendCallbackUri.trim());
		} catch (IllegalArgumentException exception) {
			throw new IllegalStateException("Google OIDC backend callback URI must be a valid HTTPS URI.");
		}
		if (!"https".equalsIgnoreCase(callbackUri.getScheme())
				|| callbackUri.getHost() == null
				|| callbackUri.getHost().isBlank()
				|| callbackUri.getUserInfo() != null
				|| callbackUri.getQuery() != null
				|| callbackUri.getFragment() != null
				|| callbackUri.getPort() != -1 && callbackUri.getPort() != 443) {
			throw new IllegalStateException("Google OIDC backend callback URI must be a valid HTTPS URI.");
		}
	}

	public boolean isEnabled() {
		return enabled;
	}

	public void setEnabled(boolean enabled) {
		this.enabled = enabled;
	}

	public String getClientId() {
		return clientId;
	}

	public void setClientId(String clientId) {
		this.clientId = clientId;
	}

	public String getClientSecret() {
		return clientSecret;
	}

	public void setClientSecret(String clientSecret) {
		this.clientSecret = clientSecret;
	}

	public String getBackendCallbackUri() {
		return backendCallbackUri;
	}

	public void setBackendCallbackUri(String backendCallbackUri) {
		this.backendCallbackUri = backendCallbackUri;
	}

	public Duration getConnectTimeout() {
		return connectTimeout;
	}

	public void setConnectTimeout(Duration connectTimeout) {
		this.connectTimeout = connectTimeout;
	}

	public Duration getResponseTimeout() {
		return responseTimeout;
	}

	public void setResponseTimeout(Duration responseTimeout) {
		this.responseTimeout = responseTimeout;
	}

	private static void validateTimeout(Duration timeout, String propertyName) {
		if (timeout == null || timeout.isZero() || timeout.isNegative()) {
			throw new IllegalStateException("Google OIDC " + propertyName + " must be positive.");
		}
	}
}
