package com.pikume.back.user.auth.adapter.out.cache;

import com.pikume.back.user.auth.adapter.out.cache.RedisGoogleAuthenticationStoreAdapter;
import com.pikume.back.user.auth.application.dto.GoogleAuthenticationAttemptResult;
import com.pikume.back.user.auth.application.dto.GoogleAuthenticationProofResult;
import com.pikume.back.user.auth.application.model.GoogleOidcIdentity;
import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationAvailabilityPort;
import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationClientCallbackPort;
import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationStorePort;
import com.pikume.back.user.auth.application.port.out.GoogleOidcAuthenticationPort;
import com.pikume.back.user.auth.application.service.GoogleAuthenticationCredentialService;
import com.pikume.back.user.auth.application.service.GoogleAuthenticationLifecycleService;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationClient;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationPurpose;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.UUID;

final class GoogleAuthenticationRedisTestFixture {

	static final String PROVIDER_CODE = "synthetic-google-authorization-code";

	final GoogleAuthenticationStorePort store;
	final GoogleAuthenticationLifecycleService lifecycle;
	final GoogleAuthenticationCredentialService credentials;
	final TestOidc oidc;
	final TestClientCallback clientCallback;

	GoogleAuthenticationRedisTestFixture(StringRedisTemplate redis) {
		this.store = new RedisGoogleAuthenticationStoreAdapter(redis);
		this.oidc = new TestOidc(new GoogleOidcIdentity(
				"synthetic-google-subject-" + UUID.randomUUID(),
				"google-proof-" + UUID.randomUUID() + "@example.test"));
		this.clientCallback = new TestClientCallback();
		GoogleAuthenticationAvailabilityPort availability = () -> true;
		Clock clock = Clock.systemUTC();
		this.lifecycle = new GoogleAuthenticationLifecycleService(
				store, availability, oidc, clientCallback, clock);
		this.credentials = new GoogleAuthenticationCredentialService(store);
	}

	Flow start(GoogleAuthenticationPurpose purpose, GoogleAuthenticationClient client, String userId) {
		String clientVerifier = "client-verifier-" + UUID.randomUUID();
		String clientState = "client-state-" + UUID.randomUUID();
		String challenge = s256Challenge(clientVerifier);
		GoogleAuthenticationAttemptResult result = lifecycle.start(
				purpose, client, challenge, clientState, userId);
		return new Flow(
				result.attemptId(),
				result.expiresAt(),
				purpose,
				client,
				userId,
				clientVerifier,
				challenge,
				clientState,
				oidc.oidcState);
	}

	URI complete(Flow flow) {
		return lifecycle.handle(flow.oidcState(), PROVIDER_CODE, null);
	}

	GoogleAuthenticationProofResult exchange(
			Flow flow,
			String verifier,
			GoogleAuthenticationPurpose expectedPurpose,
			String userId) {
		return lifecycle.exchange(
				flow.attemptId(),
				clientCallback.completionCode,
				verifier,
				expectedPurpose,
				userId);
	}

	static String s256Challenge(String verifier) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256")
					.digest(verifier.getBytes(StandardCharsets.US_ASCII));
			return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

	record Flow(
			String attemptId,
			LocalDateTime attemptExpiresAt,
			GoogleAuthenticationPurpose purpose,
			GoogleAuthenticationClient client,
			String userId,
			String clientVerifier,
			String clientPkceChallenge,
			String clientState,
			String oidcState) {
	}

	static final class TestOidc implements GoogleOidcAuthenticationPort {

		private final GoogleOidcIdentity identity;
		String oidcState;
		String nonce;
		String oidcPkceChallenge;
		String exchangedProviderCode;
		String exchangedOidcPkceVerifier;
		String exchangedNonce;

		TestOidc(GoogleOidcIdentity identity) {
			this.identity = identity;
		}

		@Override
		public String createAuthorizationUrl(String oidcState, String nonce, String oidcPkceChallenge) {
			this.oidcState = oidcState;
			this.nonce = nonce;
			this.oidcPkceChallenge = oidcPkceChallenge;
			return "https://accounts.google.test/authorize?state=" + oidcState;
		}

		@Override
		public GoogleOidcIdentity exchangeAuthorizationCode(
				String providerCode,
				String oidcPkceVerifier,
				String expectedNonce) {
			this.exchangedProviderCode = providerCode;
			this.exchangedOidcPkceVerifier = oidcPkceVerifier;
			this.exchangedNonce = expectedNonce;
			return identity;
		}
	}

	static final class TestClientCallback implements GoogleAuthenticationClientCallbackPort {

		String completionCode;
		String clientState;
		String errorCode;
		int successRedirectCount;
		int errorRedirectCount;

		@Override
		public void validateTarget(GoogleAuthenticationClient client) { }

		@Override
		public URI successRedirect(
				GoogleAuthenticationClient client,
				String attemptId,
				String completionCode,
				String clientState) {
			this.successRedirectCount++;
			this.completionCode = completionCode;
			this.clientState = clientState;
			return URI.create("https://client.example.test/auth/google/callback");
		}

		@Override
		public URI errorRedirect(
				GoogleAuthenticationClient client,
				String attemptId,
				String clientState,
				String errorCode) {
			this.errorRedirectCount++;
			this.clientState = clientState;
			this.errorCode = errorCode;
			return URI.create("https://client.example.test/auth/google/callback");
		}
	}
}
