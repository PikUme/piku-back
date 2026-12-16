package com.pikume.back.user.auth.adapter.out.config;

import com.pikume.back.user.auth.domain.google.GoogleAuthenticationClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("GoogleAuthenticationClientCallbackAdapter")
class GoogleAuthenticationClientCallbackAdapterTest {

	@Test
	@DisplayName("success callback strictly encodes reserved client state characters")
	void successRedirectEncodesPlusAndQuerySeparators() {
		GoogleAuthenticationClientCallbackAdapter adapter = adapter();
		String clientState = "a+b&next=x#frag";

		URI redirect = adapter.successRedirect(GoogleAuthenticationClient.WEB, "attempt-1", "completion", clientState);
		Map<String, String> query = decodedQuery(redirect);

		assertThat(redirect.toASCIIString()).contains("state=a%2Bb%26next%3Dx%23frag");
		assertThat(query.get("state")).isEqualTo(clientState);
		assertThat(query.get("outcome")).isEqualTo("SUCCESS");
		assertThat(query).containsKey("completionCode");
	}

	@Test
	@DisplayName("error callback strictly encodes state and returns only the fixed error code")
	void errorRedirectEncodesStateAndOmitsCompletionCode() {
		GoogleAuthenticationClientCallbackAdapter adapter = adapter();
		String clientState = "a+b&next=x#frag";

		URI redirect = adapter.errorRedirect(GoogleAuthenticationClient.MOBILE, "attempt-1", clientState, "GOOGLE_CANCELLED");
		Map<String, String> query = decodedQuery(redirect);

		assertThat(redirect.toASCIIString()).startsWith("pikume://auth/google/callback?");
		assertThat(query.get("state")).isEqualTo(clientState);
		assertThat(query.get("outcome")).isEqualTo("ERROR");
		assertThat(query.get("errorCode")).isEqualTo("GOOGLE_CANCELLED");
		assertThat(query).doesNotContainKey("completionCode");
	}

	private static GoogleAuthenticationClientCallbackAdapter adapter() {
		GoogleAuthClientCallbackProperties properties = new GoogleAuthClientCallbackProperties();
		properties.setWebOrigin("https://app.example.com");
		return new GoogleAuthenticationClientCallbackAdapter(properties);
	}

	private static Map<String, String> decodedQuery(URI uri) {
		return Arrays.stream(uri.getRawQuery().split("&"))
				.map(part -> part.split("=", 2))
				.collect(Collectors.toMap(
						parts -> URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
						parts -> URLDecoder.decode(parts.length > 1 ? parts[1] : "", StandardCharsets.UTF_8)));
	}
}
