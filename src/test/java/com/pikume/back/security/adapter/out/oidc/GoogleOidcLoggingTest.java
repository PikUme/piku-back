package com.pikume.back.security.adapter.out.oidc;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pikume.back.user.auth.application.exception.InvalidGoogleOidcIdentityException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.slf4j.LoggerFactory;

import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@DisplayName("Google OIDC sensitive logging")
class GoogleOidcLoggingTest {

	private static final String DISCOVERY_URI = "https://accounts.google.com/.well-known/openid-configuration";
	private static final String TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token";
	private static final String CLIENT_ID = "fake-client-id";
	private static final String CLIENT_SECRET = "fake-client-secret";
	private static final String PROVIDER_CODE = "fake-provider-code";
	private static final String PKCE_VERIFIER = "fake-verifier-" + "v".repeat(43);

	@Test
	@DisplayName("redacts the token form even when Spring RestClient DEBUG logging is enabled")
	void redactsTokenExchangeFormFromDebugLogs() {
		GoogleOidcProperties properties = enabledProperties();
		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		server.expect(requestTo(DISCOVERY_URI))
				.andExpect(method(HttpMethod.GET))
				.andRespond(withSuccess(
						"{\"issuer\":\"https://accounts.google.com\","
								+ "\"authorization_endpoint\":\"https://accounts.google.com/o/oauth2/v2/auth\","
								+ "\"token_endpoint\":\"" + TOKEN_ENDPOINT + "\","
								+ "\"jwks_uri\":\"https://www.googleapis.com/oauth2/v3/certs\"}",
						MediaType.APPLICATION_JSON));
		server.expect(requestTo(TOKEN_ENDPOINT))
				.andExpect(method(HttpMethod.POST))
				.andExpect(content().formData(tokenForm()))
				.andRespond(withSuccess("{\"id_token\":\"not-a-token\"}", MediaType.APPLICATION_JSON));

		Logger logger = (Logger) LoggerFactory.getLogger("org.springframework.web.client.DefaultRestClient");
		Level previousLevel = logger.getLevel();
		ListAppender<ILoggingEvent> appender = new ListAppender<>();
		appender.setContext(logger.getLoggerContext());
		appender.start();
		logger.addAppender(appender);
		logger.setLevel(Level.DEBUG);
		try {
			GoogleOidcAuthenticationAdapter adapter = new GoogleOidcAuthenticationAdapter(
					properties, builder.build(), new ObjectMapper());
			assertThatThrownBy(() -> adapter.exchangeAuthorizationCode(
					PROVIDER_CODE, PKCE_VERIFIER, "fake-nonce"))
					.isInstanceOf(InvalidGoogleOidcIdentityException.class);
			server.verify();

			String messages = appender.list.stream()
					.map(ILoggingEvent::getFormattedMessage)
					.collect(Collectors.joining("\n"));
			assertThat(messages).contains("[redacted OIDC token exchange form]");
			assertThat(messages).doesNotContain(PROVIDER_CODE, CLIENT_SECRET, PKCE_VERIFIER);
		} finally {
			logger.detachAppender(appender);
			appender.stop();
			logger.setLevel(previousLevel);
		}
	}

	private static GoogleOidcProperties enabledProperties() {
		GoogleOidcProperties properties = new GoogleOidcProperties();
		properties.setEnabled(true);
		properties.setClientId(CLIENT_ID);
		properties.setClientSecret(CLIENT_SECRET);
		properties.setBackendCallbackUri("https://api.example.test/api/auth/google/callback");
		properties.validate();
		return properties;
	}

	private static MultiValueMap<String, String> tokenForm() {
		MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
		form.add("grant_type", "authorization_code");
		form.add("code", PROVIDER_CODE);
		form.add("client_id", CLIENT_ID);
		form.add("client_secret", CLIENT_SECRET);
		form.add("redirect_uri", "https://api.example.test/api/auth/google/callback");
		form.add("code_verifier", PKCE_VERIFIER);
		return form;
	}

}
