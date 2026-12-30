package com.pikume.back.security.adapter.out.oidc;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.pikume.back.user.auth.application.exception.GoogleOidcAuthorizationCodeRejectedException;
import com.pikume.back.user.auth.application.exception.GoogleOidcProviderUnavailableException;
import com.pikume.back.user.auth.application.exception.InvalidGoogleOidcIdentityException;
import com.pikume.back.user.auth.application.model.GoogleOidcIdentity;
import com.pikume.back.user.auth.application.port.out.GoogleOidcAuthenticationPort;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.RequiredTypeException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CompletionException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.function.Supplier;

final class GoogleOidcAuthenticationAdapter implements GoogleOidcAuthenticationPort {

	private static final URI DISCOVERY_URI =
			URI.create("https://accounts.google.com/.well-known/openid-configuration");
	private static final Set<String> TRUSTED_GOOGLE_HOSTS = Set.of(
			"accounts.google.com",
			"oauth2.googleapis.com",
			"www.googleapis.com");
	private static final String EXPECTED_ISSUER = "https://accounts.google.com";
	private static final String ALTERNATE_ISSUER = "accounts.google.com";
	private static final String EXPECTED_ALGORITHM = "RS256";
	private static final String S256_CHALLENGE_PATTERN = "^[A-Za-z0-9_-]{43}$";
	private static final String PKCE_VERIFIER_PATTERN = "^[A-Za-z0-9._~-]{43,128}$";
	private static final int MAX_PROVIDER_RESPONSE_BYTES = 256 * 1024;
	private static final int MAX_ID_TOKEN_LENGTH = 32 * 1024;
	private static final Duration DEFAULT_DISCOVERY_CACHE_TTL = Duration.ofMinutes(10);
	private static final Duration DEFAULT_JWKS_CACHE_TTL = Duration.ofMinutes(5);
	private static final Pattern MAX_AGE_DIRECTIVE =
			Pattern.compile("(?i)^\\s*max-age\\s*=\\s*(\\d+)\\s*$");

	private final GoogleOidcProperties properties;
	private final RestClient restClient;
	private final ObjectMapper objectMapper;
	private final ConcurrentMap<URI, CompletableFuture<CachedValue<ProviderMetadata>>> discoveryRefreshes =
			new ConcurrentHashMap<>();
	private final ConcurrentMap<URI, CompletableFuture<CachedJwks>> jwksRefreshes = new ConcurrentHashMap<>();
	private volatile CachedValue<ProviderMetadata> cachedProviderMetadata;
	private volatile CachedJwks cachedJwks;

	GoogleOidcAuthenticationAdapter(
			GoogleOidcProperties properties,
			RestClient restClient,
			ObjectMapper objectMapper) {
		this.properties = properties;
		this.restClient = restClient;
		this.objectMapper = objectMapper;
	}

	@Override
	public String createAuthorizationUrl(String oidcState, String nonce, String oidcPkceChallenge) {
		ensureEnabled();
		requireText(oidcState, "OIDC state");
		requireText(nonce, "OIDC nonce");
		if (oidcPkceChallenge == null || !oidcPkceChallenge.matches(S256_CHALLENGE_PATTERN)) {
			throw new IllegalArgumentException("OIDC PKCE challenge must be an S256 value.");
		}

		ProviderMetadata metadata = providerMetadata();
		return UriComponentsBuilder.fromUriString(metadata.authorizationEndpoint().toString())
				.queryParam("client_id", properties.getClientId())
				.queryParam("redirect_uri", properties.getBackendCallbackUri().trim())
				.queryParam("response_type", "code")
				.queryParam("scope", "openid email")
				.queryParam("state", oidcState)
				.queryParam("nonce", nonce)
				.queryParam("code_challenge", oidcPkceChallenge)
				.queryParam("code_challenge_method", "S256")
				.build()
				.encode()
				.toUriString();
	}

	@Override
	public GoogleOidcIdentity exchangeAuthorizationCode(
			String providerCode,
			String oidcPkceVerifier,
			String expectedNonce) {
		ensureEnabled();
		if (providerCode == null || providerCode.isBlank()) {
			throw new GoogleOidcAuthorizationCodeRejectedException();
		}
		if (oidcPkceVerifier == null || !oidcPkceVerifier.matches(PKCE_VERIFIER_PATTERN)) {
			throw new IllegalArgumentException("OIDC PKCE verifier is invalid.");
		}
		requireText(expectedNonce, "OIDC expected nonce");

		ProviderMetadata metadata = providerMetadata();
		String idToken = exchangeCode(providerCode, oidcPkceVerifier, metadata);
		try {
			JsonNode claims = verifyIdentityToken(idToken, expectedNonce, metadata.jwksUri());
			String subject = textValue(claims, "sub");
			String email = textValue(claims, "email");
			if (!isValidSubject(subject) || email == null || email.isBlank() || email.length() > 255) {
				throw new InvalidGoogleOidcIdentityException();
			}
			if (!isEmailVerified(claims.get("email_verified"))) {
				throw new InvalidGoogleOidcIdentityException();
			}
			return new GoogleOidcIdentity(subject, email);
		} catch (RequiredTypeException exception) {
			throw new InvalidGoogleOidcIdentityException();
		}
	}

	private String exchangeCode(String providerCode, String oidcPkceVerifier, ProviderMetadata metadata) {
		MultiValueMap<String, String> form = new LinkedMultiValueMap<>() {
			@Override
			public String toString() {
				return "[redacted OIDC token exchange form]";
			}
		};
		form.add("grant_type", "authorization_code");
		form.add("code", providerCode);
		form.add("client_id", properties.getClientId());
		form.add("client_secret", properties.getClientSecret());
		form.add("redirect_uri", properties.getBackendCallbackUri().trim());
		form.add("code_verifier", oidcPkceVerifier);

		JsonNode responseBody;
		try {
			responseBody = restClient.post()
					.uri(metadata.tokenEndpoint())
					.contentType(MediaType.APPLICATION_FORM_URLENCODED)
					.accept(MediaType.APPLICATION_JSON)
					.body(form)
					.exchange((request, response) -> readProviderResponse(response, true).body());
		} catch (RestClientException exception) {
			throw new GoogleOidcProviderUnavailableException();
		}

		String idToken = textValue(responseBody, "id_token");
		if (idToken == null || idToken.isBlank() || idToken.length() > MAX_ID_TOKEN_LENGTH) {
			throw new GoogleOidcProviderUnavailableException();
		}
		return idToken;
	}

	private JsonNode verifyIdentityToken(String idToken, String expectedNonce, URI jwksUri) {
		String[] segments = idToken.split("\\.", -1);
		if (segments.length != 3 || segments[0].isBlank()) {
			throw new InvalidGoogleOidcIdentityException();
		}

		JsonNode header;
		try {
			byte[] encodedHeader = Base64.getUrlDecoder().decode(segments[0]);
			header = objectMapper.readTree(encodedHeader);
		} catch (IllegalArgumentException | JacksonException exception) {
			throw new InvalidGoogleOidcIdentityException();
		}

		String algorithm = textValue(header, "alg");
		String keyId = textValue(header, "kid");
		if (!EXPECTED_ALGORITHM.equals(algorithm) || keyId == null || keyId.isBlank() || keyId.length() > 256) {
			throw new InvalidGoogleOidcIdentityException();
		}

		PublicKey signingKey = signingKey(keyId, jwksUri);
		Claims claims;
		try {
			claims = Jwts.parser()
					.verifyWith(signingKey)
					.build()
					.parseSignedClaims(idToken)
					.getPayload();
		} catch (JwtException | IllegalArgumentException exception) {
			throw new InvalidGoogleOidcIdentityException();
		}

		// JJWT normalizes registered claims. Check the signed JSON to retain the
		// original claim types and audience count, including duplicate values.
		JsonNode payload;
		try {
			payload = objectMapper.readerFor(JsonNode.class)
					.with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
					.readValue(Base64.getUrlDecoder().decode(segments[1]));
		} catch (IllegalArgumentException | JacksonException exception) {
			throw new InvalidGoogleOidcIdentityException();
		}
		if (payload == null || !payload.isObject()) {
			throw new InvalidGoogleOidcIdentityException();
		}
		String issuer = textValue(payload, "iss");
		if (!EXPECTED_ISSUER.equals(issuer) && !ALTERNATE_ISSUER.equals(issuer)) {
			throw new InvalidGoogleOidcIdentityException();
		}
		if (!hasExpectedAudience(payload, properties.getClientId())) {
			throw new InvalidGoogleOidcIdentityException();
		}
		if (claims.getExpiration() == null || !claims.getExpiration().toInstant().isAfter(Instant.now())) {
			throw new InvalidGoogleOidcIdentityException();
		}
		if (!nonceMatches(expectedNonce, textValue(payload, "nonce"))) {
			throw new InvalidGoogleOidcIdentityException();
		}
		return payload;
	}

	private PublicKey signingKey(String keyId, URI jwksUri) {
		CachedJwks keySet = cachedJwks;
		boolean refreshed = false;
		if (keySet == null || keySet.isExpired() || !keySet.source().equals(jwksUri)) {
			keySet = refreshJwks(jwksUri, keyId, keySet);
			refreshed = true;
		}
		PublicKey key = keySet.keys().get(keyId);
		if (key != null) {
			return key;
		}
		if (!refreshed) {
			keySet = refreshJwks(jwksUri, keyId, keySet);
			key = keySet.keys().get(keyId);
		}
		if (key == null) {
			throw new InvalidGoogleOidcIdentityException();
		}
		return key;
	}

	private CachedJwks refreshJwks(URI jwksUri, String keyId, CachedJwks observedKeySet) {
		return refreshOnce(jwksUri, jwksRefreshes, () -> {
			CachedJwks current = cachedJwks;
			if (isUsableJwks(current, jwksUri, keyId, observedKeySet)) {
				return current;
			}
			return loadJwks(jwksUri);
		});
	}

	private static boolean isUsableJwks(
			CachedJwks keySet,
			URI jwksUri,
			String keyId,
			CachedJwks observedKeySet) {
		return keySet != null
				&& keySet.source().equals(jwksUri)
				&& !keySet.isExpired()
				&& (keySet != observedKeySet || keySet.keys().containsKey(keyId));
	}

	private CachedJwks loadJwks(URI jwksUri) {
		JsonResponse response = getProviderJson(jwksUri);
		JsonNode document = response.body();
		JsonNode keysNode = document.path("keys");
		if (!keysNode.isArray() || keysNode.isEmpty()) {
			throw new GoogleOidcProviderUnavailableException();
		}

		Map<String, PublicKey> keys = new HashMap<>();
		for (JsonNode jwk : keysNode) {
			PublicKey key = parseRsaSigningKey(jwk);
			if (key != null) {
				String publishedKeyId = textValue(jwk, "kid");
				if (publishedKeyId != null && !publishedKeyId.isBlank()) {
					if (keys.putIfAbsent(publishedKeyId, key) != null) {
						throw new GoogleOidcProviderUnavailableException();
					}
				}
			}
		}
		if (keys.isEmpty()) {
			throw new GoogleOidcProviderUnavailableException();
		}

		CachedJwks refreshed = new CachedJwks(
				jwksUri,
				Map.copyOf(keys),
				expirationTime(response.headers(), DEFAULT_JWKS_CACHE_TTL));
		cachedJwks = refreshed;
		return refreshed;
	}

	private PublicKey parseRsaSigningKey(JsonNode jwk) {
		String keyType = textValue(jwk, "kty");
		String algorithm = textValue(jwk, "alg");
		String use = textValue(jwk, "use");
		String modulus = textValue(jwk, "n");
		String exponent = textValue(jwk, "e");
		if (!"RSA".equals(keyType)
				|| algorithm != null && !EXPECTED_ALGORITHM.equals(algorithm)
				|| use != null && !"sig".equals(use)
				|| !jwk.path("key_ops").isMissingNode()
						&& (!jwk.path("key_ops").isArray() || !containsText(jwk.path("key_ops"), "verify"))
				|| modulus == null
				|| exponent == null) {
			return null;
		}

		try {
			BigInteger n = new BigInteger(1, Base64.getUrlDecoder().decode(modulus));
			BigInteger e = new BigInteger(1, Base64.getUrlDecoder().decode(exponent));
			return KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(n, e));
		} catch (IllegalArgumentException | NoSuchAlgorithmException | InvalidKeySpecException exception) {
			return null;
		}
	}

	private ProviderMetadata providerMetadata() {
		CachedValue<ProviderMetadata> cached = cachedProviderMetadata;
		if (cached != null && !cached.isExpired()) {
			return cached.value();
		}
		return refreshOnce(DISCOVERY_URI, discoveryRefreshes, () -> {
			CachedValue<ProviderMetadata> current = cachedProviderMetadata;
			if (current != null && !current.isExpired()) {
				return current;
			}
			return loadProviderMetadata();
		}).value();
	}

	private CachedValue<ProviderMetadata> loadProviderMetadata() {
		JsonResponse response = getProviderJson(DISCOVERY_URI);
		JsonNode document = response.body();
		String issuer = textValue(document, "issuer");
		if (!EXPECTED_ISSUER.equals(issuer)) {
			throw new GoogleOidcProviderUnavailableException();
		}
		ProviderMetadata metadata = new ProviderMetadata(
				trustedGoogleEndpoint(document, "authorization_endpoint"),
				trustedGoogleEndpoint(document, "token_endpoint"),
				trustedGoogleEndpoint(document, "jwks_uri"));
		CachedValue<ProviderMetadata> refreshed = new CachedValue<>(
				metadata,
				expirationTime(response.headers(), DEFAULT_DISCOVERY_CACHE_TTL));
		cachedProviderMetadata = refreshed;
		return refreshed;
	}

	private static <T> T awaitRefresh(CompletableFuture<T> refresh) {
		try {
			return refresh.join();
		} catch (CompletionException exception) {
			Throwable cause = exception.getCause();
			if (cause instanceof RuntimeException runtimeException) {
				throw runtimeException;
			}
			if (cause instanceof Error error) {
				throw error;
			}
			throw exception;
		}
	}

	private static <K, V> V refreshOnce(
			K key,
			ConcurrentMap<K, CompletableFuture<V>> inFlightRefreshes,
			Supplier<V> refreshOperation) {
		CompletableFuture<V> refresh = new CompletableFuture<>();
		CompletableFuture<V> existingRefresh = inFlightRefreshes.putIfAbsent(key, refresh);
		if (existingRefresh != null) {
			return awaitRefresh(existingRefresh);
		}

		try {
			V value = refreshOperation.get();
			refresh.complete(value);
			return value;
		} catch (RuntimeException | Error exception) {
			refresh.completeExceptionally(exception);
			throw exception;
		} finally {
			inFlightRefreshes.remove(key, refresh);
		}
	}

	private URI trustedGoogleEndpoint(JsonNode discoveryDocument, String field) {
		String value = textValue(discoveryDocument, field);
		if (value == null || value.isBlank()) {
			throw new GoogleOidcProviderUnavailableException();
		}
		URI endpoint;
		try {
			endpoint = URI.create(value);
		} catch (IllegalArgumentException exception) {
			throw new GoogleOidcProviderUnavailableException();
		}
		if (!"https".equalsIgnoreCase(endpoint.getScheme())
				|| endpoint.getHost() == null
				|| !TRUSTED_GOOGLE_HOSTS.contains(endpoint.getHost().toLowerCase())
				|| endpoint.getUserInfo() != null
				|| endpoint.getQuery() != null
				|| endpoint.getFragment() != null
				|| endpoint.getPort() != -1 && endpoint.getPort() != 443) {
			throw new GoogleOidcProviderUnavailableException();
		}
		return endpoint;
	}

	private JsonResponse getProviderJson(URI uri) {
		try {
			return restClient.get()
					.uri(uri)
					.accept(MediaType.APPLICATION_JSON)
					.exchange((request, response) -> readProviderResponse(response, false));
		} catch (RestClientException exception) {
			throw new GoogleOidcProviderUnavailableException();
		}
	}

	private JsonResponse readProviderResponse(ClientHttpResponse response, boolean tokenExchange) throws IOException {
		var status = response.getStatusCode();
		if (tokenExchange && status.is4xxClientError()) {
			throw new GoogleOidcAuthorizationCodeRejectedException();
		}
		if (!status.is2xxSuccessful()) {
			throw new GoogleOidcProviderUnavailableException();
		}
		byte[] body = response.getBody().readNBytes(MAX_PROVIDER_RESPONSE_BYTES + 1);
		if (body.length == 0 || body.length > MAX_PROVIDER_RESPONSE_BYTES) {
			throw new GoogleOidcProviderUnavailableException();
		}
		JsonNode document;
		try {
			document = objectMapper.readerFor(JsonNode.class)
					.with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
					.readValue(body);
		} catch (JacksonException exception) {
			throw new GoogleOidcProviderUnavailableException();
		}
		if (document == null || !document.isObject()) {
			throw new GoogleOidcProviderUnavailableException();
		}
		HttpHeaders headers = new HttpHeaders();
		headers.putAll(response.getHeaders());
		return new JsonResponse(document, headers);
	}

	private static Instant expirationTime(HttpHeaders headers, Duration defaultTtl) {
		Duration ttl = cacheTtl(headers.get(HttpHeaders.CACHE_CONTROL), defaultTtl);
		String ageValue = headers.getFirst(HttpHeaders.AGE);
		if (ageValue != null) {
			try {
				long ageSeconds = Long.parseLong(ageValue);
				ttl = ageSeconds < 0 ? Duration.ZERO : ttl.minusSeconds(ageSeconds);
			} catch (NumberFormatException exception) {
				ttl = Duration.ZERO;
			}
		}
		if (ttl.isNegative()) {
			ttl = Duration.ZERO;
		}
		return Instant.now().plus(ttl);
	}

	private static Duration cacheTtl(Collection<String> cacheControlHeaders, Duration defaultTtl) {
		if (cacheControlHeaders == null) {
			return defaultTtl;
		}
		Duration ttl = defaultTtl;
		boolean maxAgeFound = false;
		for (String cacheControlHeader : cacheControlHeaders) {
			if (cacheControlHeader == null) {
				continue;
			}
			for (String directive : cacheControlHeader.split(",")) {
				String normalized = directive.trim();
				if ("no-store".equalsIgnoreCase(normalized)
						|| "no-cache".equalsIgnoreCase(normalized)) {
					return Duration.ZERO;
				}
				Matcher matcher = MAX_AGE_DIRECTIVE.matcher(normalized);
				if (!maxAgeFound && matcher.matches()) {
					try {
						ttl = Duration.ofSeconds(Long.parseLong(matcher.group(1)));
						maxAgeFound = true;
					} catch (NumberFormatException exception) {
						return Duration.ZERO;
					}
				}
			}
		}
		return ttl;
	}

	private static boolean hasExpectedAudience(JsonNode claims, String clientId) {
		JsonNode authorizedParty = claims.get("azp");
		if (authorizedParty != null && !authorizedParty.isString()) {
			return false;
		}
		JsonNode audience = claims.get("aud");
		if (audience == null) {
			return false;
		}
		if (audience.isString()) {
			return clientId.equals(audience.asString());
		}
		return audience.isArray() && audience.size() == 1
				&& audience.get(0).isString() && clientId.equals(audience.get(0).asString());
	}

	private static boolean isValidSubject(String subject) {
		if (subject == null || subject.isBlank() || subject.length() > 255) {
			return false;
		}
		return subject.chars().allMatch(character -> character >= 0x21 && character <= 0x7e);
	}

	private static boolean isEmailVerified(JsonNode emailVerified) {
		return emailVerified != null && (emailVerified.isBoolean() && emailVerified.booleanValue()
				|| emailVerified.isString() && "true".equals(emailVerified.asString()));
	}

	private static boolean nonceMatches(String expectedNonce, String actualNonce) {
		if (actualNonce == null) {
			return false;
		}
		return MessageDigest.isEqual(
				expectedNonce.getBytes(StandardCharsets.UTF_8),
				actualNonce.getBytes(StandardCharsets.UTF_8));
	}

	private static boolean containsText(JsonNode values, String expected) {
		for (JsonNode value : values) {
			if (expected.equals(value.asText())) {
				return true;
			}
		}
		return false;
	}

	private static String textValue(JsonNode node, String field) {
		JsonNode value = node.get(field);
		return value != null && value.isTextual() ? value.textValue() : null;
	}

	private static String requireText(String value, String name) {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException(name + " must not be blank.");
		}
		return value;
	}

	private void ensureEnabled() {
		if (!properties.isEnabled()) {
			throw new GoogleOidcProviderUnavailableException();
		}
		properties.validate();
	}

	private record ProviderMetadata(URI authorizationEndpoint, URI tokenEndpoint, URI jwksUri) {
	}

	private record JsonResponse(JsonNode body, HttpHeaders headers) {
	}

	private record CachedValue<T>(T value, Instant expiresAt) {

		private boolean isExpired() {
			return !Instant.now().isBefore(expiresAt);
		}
	}

	private record CachedJwks(URI source, Map<String, PublicKey> keys, Instant expiresAt) {

		private boolean isExpired() {
			return !Instant.now().isBefore(expiresAt);
		}
	}
}
