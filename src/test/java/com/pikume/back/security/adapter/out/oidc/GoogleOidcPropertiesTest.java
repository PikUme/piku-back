package com.pikume.back.security.adapter.out.oidc;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Google OIDC properties")
class GoogleOidcPropertiesTest {

	@Test
	@DisplayName("Google authentication defaults to disabled with no checked-in credentials")
	void defaultsToDisabledWithoutCredentials() {
		GoogleOidcProperties properties = new GoogleOidcProperties();

		properties.validate();

		assertThat(properties.isEnabled()).isFalse();
		assertThat(properties.getClientId()).isEmpty();
		assertThat(properties.getClientSecret()).isEmpty();
		assertThat(properties.getBackendCallbackUri()).isEmpty();
		assertThat(properties.getConnectTimeout()).isEqualTo(Duration.ofSeconds(3));
		assertThat(properties.getResponseTimeout()).isEqualTo(Duration.ofSeconds(5));
	}

	@Test
	@DisplayName("requires client credentials and an HTTPS callback URI when enabled")
	void requiresHttpsBackendCallbackWhenEnabled() {
		GoogleOidcProperties properties = enabledProperties();
		properties.setBackendCallbackUri("http://api.example.com/api/auth/google/callback");

		assertThatThrownBy(properties::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("Google OIDC backend callback URI must be a valid HTTPS URI.")
				.hasMessageNotContaining("local-test-client-secret");
	}

	@Test
	@DisplayName("accepts an HTTPS callback URI without query, fragment, or user info")
	void acceptsConfiguredHttpsBackendCallback() {
		GoogleOidcProperties properties = enabledProperties();
		properties.setBackendCallbackUri("https://api.example.com/api/auth/google/callback");

		properties.validate();
	}

	@Test
	@DisplayName("rejects non-positive outbound timeouts")
	void rejectsInvalidTimeouts() {
		GoogleOidcProperties properties = enabledProperties();
		properties.setConnectTimeout(Duration.ZERO);

		assertThatThrownBy(properties::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("Google OIDC connect-timeout must be positive.");
	}

	private static GoogleOidcProperties enabledProperties() {
		GoogleOidcProperties properties = new GoogleOidcProperties();
		properties.setEnabled(true);
		properties.setClientId("local-test-client-id");
		properties.setClientSecret("local-test-client-secret");
		properties.setBackendCallbackUri("https://api.example.com/api/auth/google/callback");
		return properties;
	}
}
