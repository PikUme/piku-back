package com.pikume.back.user.auth.adapter.in.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pikume.back.PikuBackApplication;
import com.pikume.back.global.config.OpenApiConfig;
import com.pikume.back.global.config.OpenApiSecuritySchemeNames;
import com.pikume.back.security.adapter.out.token.JwtTokenProvider;
import com.pikume.back.testsupport.UserPrincipalFixture;
import com.pikume.back.user.application.dto.UserAvatarReference;
import com.pikume.back.user.application.dto.UserIdentityView;
import com.pikume.back.user.application.port.in.QueryUserIdentityUseCase;
import com.pikume.back.user.auth.application.dto.AuthenticationMethodsResult;
import com.pikume.back.user.auth.application.dto.GoogleAuthenticationAttemptResult;
import com.pikume.back.user.auth.application.dto.GoogleAuthenticationProofResult;
import com.pikume.back.user.auth.application.exception.GoogleAuthException;
import com.pikume.back.user.auth.application.port.in.QueryAuthenticationMethodsUseCase;
import com.pikume.back.user.auth.application.service.GoogleAuthenticationLifecycleService;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationClient;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationPurpose;
import io.swagger.v3.oas.models.OpenAPI;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.net.URI;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = PikuBackApplication.class, properties = {
		"spring.profiles.active=test",
		"spring.datasource.url=jdbc:h2:mem:google-openapi;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE",
		"spring.datasource.username=sa",
		"spring.datasource.password=",
		"spring.flyway.enabled=false",
		"spring.jpa.hibernate.ddl-auto=create-drop",
		"spring.data.redis.url=redis://127.0.0.1:1",
		"google-auth.enabled=false"
})
@AutoConfigureMockMvc
@Import(GoogleAuthenticationOpenApiTest.DevOpenApiTestConfiguration.class)
@DisplayName("Google authentication OpenAPI and HTTP contract")
class GoogleAuthenticationOpenApiTest {

	private static final String USER_ID = "google-openapi-user";
	private static final String LINKED_USER_ID = "google-openapi-linked-user";
	private static final String ATTEMPT_ID = "00000000-0000-0000-0000-000000000001";
	private static final String CHALLENGE = "A".repeat(43);
	private static final String COMPLETION_CODE = "B".repeat(43);
	private static final String VERIFIER = "C".repeat(43);
	private static final LocalDateTime EXPIRES_AT = LocalDateTime.of(2026, 12, 12, 12, 0);

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@MockitoBean
	private GoogleAuthenticationLifecycleService lifecycleService;

	@MockitoBean
	private QueryAuthenticationMethodsUseCase methodsUseCase;

	@MockitoBean
	private JwtTokenProvider jwtTokenProvider;

	@MockitoBean
	private QueryUserIdentityUseCase queryUserIdentityUseCase;

	@Test
	@DisplayName("생성된 OpenAPI 응답과 Google 인증 HTTP 상태·미디어·헤더를 일치시킨다")
	void generatedResponsesDescribeActualHttpContracts() throws Exception {
		given(lifecycleService.start(GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB,
				CHALLENGE, "login-state", null))
				.willReturn(new GoogleAuthenticationAttemptResult(
						ATTEMPT_ID, "https://accounts.google.com/o/oauth2/auth", EXPIRES_AT));
		given(lifecycleService.start(GoogleAuthenticationPurpose.LINK, GoogleAuthenticationClient.WEB,
				CHALLENGE, "link-state", USER_ID))
				.willReturn(new GoogleAuthenticationAttemptResult(
						ATTEMPT_ID, "https://accounts.google.com/o/oauth2/auth", EXPIRES_AT));
		given(lifecycleService.start(GoogleAuthenticationPurpose.INITIAL_PASSWORD, GoogleAuthenticationClient.WEB,
				CHALLENGE, "initial-password-state", USER_ID))
				.willReturn(new GoogleAuthenticationAttemptResult(
						ATTEMPT_ID, "https://accounts.google.com/o/oauth2/auth", EXPIRES_AT));
		given(lifecycleService.handle("oidc-state", "provider-code", null))
				.willReturn(URI.create("https://app.example.test/google/callback?outcome=SUCCESS"));
		given(lifecycleService.handle("html-state", "private-code", "private-provider-error"))
				.willThrow(GoogleAuthException.invalidRequest());
		given(lifecycleService.handle("api-state", null, null))
				.willThrow(GoogleAuthException.invalidRequest());
		given(lifecycleService.handle("wildcard-state", null, null))
				.willThrow(GoogleAuthException.invalidRequest());
		given(lifecycleService.exchange(ATTEMPT_ID, COMPLETION_CODE, VERIFIER,
				GoogleAuthenticationPurpose.LOGIN, null))
				.willReturn(new GoogleAuthenticationProofResult("login-proof-token", EXPIRES_AT));
		given(lifecycleService.exchange(ATTEMPT_ID, COMPLETION_CODE, VERIFIER, null, USER_ID))
				.willReturn(new GoogleAuthenticationProofResult("protected-proof-token", EXPIRES_AT));
		given(methodsUseCase.queryAuthenticationMethods(USER_ID))
				.willReturn(new AuthenticationMethodsResult("service@example.test", true, false, null, null));
		given(methodsUseCase.queryAuthenticationMethods(LINKED_USER_ID))
				.willReturn(new AuthenticationMethodsResult("linked@example.test", true, true,
						"google@example.test", "opaque-link-version"));

		MvcResult loginAttempt = mockMvc.perform(post("/api/auth/google/attempts")
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(Map.of("purpose", "LOGIN", "client", "WEB", "codeChallenge", CHALLENGE,
						"state", "login-state"))))
			.andExpect(status().isOk()).andReturn();
		MvcResult invalidPublicPurpose = mockMvc.perform(post("/api/auth/google/attempts")
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(Map.of("purpose", "LINK", "client", "WEB", "codeChallenge", CHALLENGE,
						"state", "invalid-public-purpose"))))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andReturn();
		MvcResult callback = mockMvc.perform(get("/api/auth/google/callback")
				.param("state", "oidc-state").param("code", "provider-code"))
			.andExpect(status().isFound()).andReturn();
		MvcResult browserInvalidCallback = mockMvc.perform(get("/api/auth/google/callback")
				.accept(MediaType.TEXT_HTML)
				.param("state", "html-state")
				.param("code", "private-code")
				.param("error", "private-provider-error"))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
			.andReturn();
		MvcResult apiInvalidCallback = mockMvc.perform(get("/api/auth/google/callback")
				.accept(MediaType.APPLICATION_JSON)
				.param("state", "api-state"))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andReturn();
		MvcResult wildcardInvalidCallback = mockMvc.perform(get("/api/auth/google/callback")
				.accept(MediaType.ALL)
				.param("state", "wildcard-state"))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andReturn();
		MvcResult loginProof = mockMvc.perform(post("/api/auth/google/proofs")
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(Map.of("attemptId", ATTEMPT_ID, "completionCode", COMPLETION_CODE,
						"verifier", VERIFIER))))
			.andExpect(status().isOk()).andReturn();
		MvcResult cancel = mockMvc.perform(post("/api/auth/google/attempts/{attemptId}/cancel", ATTEMPT_ID)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(Map.of("verifier", VERIFIER))))
			.andExpect(status().isNoContent()).andReturn();
		MvcResult protectedAttempt = mockMvc.perform(post("/api/users/me/auth/google/attempts")
				.with(user(UserPrincipalFixture.create(USER_ID, "openapi-user")))
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(Map.of("purpose", "LINK", "client", "WEB", "codeChallenge", CHALLENGE,
						"state", "link-state"))))
			.andExpect(status().isOk()).andReturn();
		MvcResult protectedInitialPasswordAttempt = mockMvc.perform(post("/api/users/me/auth/google/attempts")
				.with(user(UserPrincipalFixture.create(USER_ID, "openapi-user")))
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(Map.of("purpose", "INITIAL_PASSWORD", "client", "WEB", "codeChallenge", CHALLENGE,
						"state", "initial-password-state"))))
			.andExpect(status().isOk()).andReturn();
		MvcResult invalidProtectedPurpose = mockMvc.perform(post("/api/users/me/auth/google/attempts")
				.with(user(UserPrincipalFixture.create(USER_ID, "openapi-user")))
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(Map.of("purpose", "LOGIN", "client", "WEB", "codeChallenge", CHALLENGE,
						"state", "invalid-protected-purpose"))))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andReturn();
		MvcResult protectedProof = mockMvc.perform(post("/api/users/me/auth/google/proofs")
				.with(user(UserPrincipalFixture.create(USER_ID, "openapi-user")))
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(Map.of("attemptId", ATTEMPT_ID, "completionCode", COMPLETION_CODE,
						"verifier", VERIFIER))))
			.andExpect(status().isOk()).andReturn();
		MvcResult methods = mockMvc.perform(get("/api/users/me/auth/methods")
				.with(user(UserPrincipalFixture.create(USER_ID, "openapi-user"))))
			.andExpect(status().isOk()).andReturn();
		MvcResult linkedMethods = mockMvc.perform(get("/api/users/me/auth/methods")
				.with(user(UserPrincipalFixture.create(LINKED_USER_ID, "linked-openapi-user"))))
			.andExpect(status().isOk()).andReturn();
		MvcResult unauthenticated = mockMvc.perform(get("/api/users/me/auth/methods"))
				.andExpect(status().isUnauthorized()).andReturn();

		given(jwtTokenProvider.validateToken("onboarding-access-token")).willReturn(true);
		given(jwtTokenProvider.getUserIdFromToken("onboarding-access-token")).willReturn(USER_ID);
		given(queryUserIdentityUseCase.queryUserIdentityById(USER_ID)).willReturn(Optional.of(
				new UserIdentityView(USER_ID, "test-password-hash", "openapi-user",
						new UserAvatarReference("avatar.webp", false, false), true)));
		MvcResult onboardingRequired = mockMvc.perform(get("/api/users/me/auth/methods")
				.header(HttpHeaders.AUTHORIZATION, "Bearer onboarding-access-token"))
			.andExpect(status().isConflict())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andReturn();
		doThrow(new DataAccessResourceFailureException("isolated test failure"))
				.when(lifecycleService).start(GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB,
						CHALLENGE, "unavailable-state", null);
		MvcResult unavailable = mockMvc.perform(post("/api/auth/google/attempts")
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(Map.of("purpose", "LOGIN", "client", "WEB", "codeChallenge", CHALLENGE,
						"state", "unavailable-state"))))
			.andExpect(status().isServiceUnavailable()).andReturn();

		assertThat(callback.getResponse().getHeader("Location"))
				.isEqualTo("https://app.example.test/google/callback?outcome=SUCCESS");
		String browserErrorBody = browserInvalidCallback.getResponse().getContentAsString();
		assertThat(browserErrorBody).contains("Google 인증을 다시 시작해 주세요")
				.doesNotContain("html-state", "private-code", "private-provider-error");
		assertThat(browserInvalidCallback.getResponse().getContentType()).contains("charset=UTF-8");
		assertThat(browserInvalidCallback.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
		assertThat(browserInvalidCallback.getResponse().getHeader("Referrer-Policy")).isEqualTo("no-referrer");
		assertThat(browserInvalidCallback.getResponse().getHeader("Location")).isNull();
		JsonNode apiProblem = objectMapper.readTree(apiInvalidCallback.getResponse().getContentAsString());
		assertThat(apiProblem.path("code").asText()).isEqualTo("GOOGLE_INVALID_REQUEST");
		JsonNode wildcardProblem = objectMapper.readTree(wildcardInvalidCallback.getResponse().getContentAsString());
		assertThat(wildcardProblem.path("code").asText()).isEqualTo("GOOGLE_INVALID_REQUEST");
		assertThat(cancel.getResponse().getContentAsString()).isEmpty();
		assertThat(unavailable.getResponse().getHeader("Retry-After")).isEqualTo("3");
		JsonNode problem = objectMapper.readTree(unavailable.getResponse().getContentAsString());
		assertThat(problem.path("type").asText())
				.isEqualTo("https://api.pikume.com/problems/google/unavailable");
		assertThat(problem.path("code").asText()).isEqualTo("GOOGLE_UNAVAILABLE");

		JsonNode unauthenticatedProblem = objectMapper.readTree(unauthenticated.getResponse().getContentAsString());
		assertThat(unauthenticatedProblem.path("type").asText())
				.isEqualTo("https://api.pikume.com/problems/security/unauthenticated");
		assertThat(unauthenticatedProblem.has("code")).isFalse();

		JsonNode onboardingProblem = objectMapper.readTree(onboardingRequired.getResponse().getContentAsString());
		assertThat(onboardingRequired.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
		assertThat(onboardingProblem.path("type").asText())
				.isEqualTo("https://api.pikume.com/problems/user/onboarding-required");
		assertThat(onboardingProblem.path("title").asText()).isEqualTo("Conflict");
		assertThat(onboardingProblem.path("status").asInt()).isEqualTo(409);
		assertThat(onboardingProblem.path("detail").asText()).isEqualTo("가입 마무리를 완료한 뒤 이용해 주세요.");
		assertThat(onboardingProblem.path("code").asText()).isEqualTo("ONBOARDING_REQUIRED");
		assertThat(onboardingProblem.path("instance").asText()).isEqualTo("/api/users/me/auth/methods");

		JsonNode document = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs/user")
				.with(user(UserPrincipalFixture.create("openapi-docs", "openapi-docs"))))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
		assertResponse(document, "/api/auth/google/attempts", "post", loginAttempt,
				MediaType.APPLICATION_JSON_VALUE, Set.of("attemptId", "authorizationUrl", "expiresAt"));
		assertExpiresAtUtc(document, "/api/auth/google/attempts", "post", loginAttempt);
		assertResponse(document, "/api/auth/google/callback", "get", callback, null, Set.of());
		assertResponse(document, "/api/auth/google/proofs", "post", loginProof,
				MediaType.APPLICATION_JSON_VALUE, Set.of("googleProofToken", "expiresAt"));
		assertExpiresAtUtc(document, "/api/auth/google/proofs", "post", loginProof);
		assertResponse(document, "/api/auth/google/attempts/{attemptId}/cancel", "post", cancel, null, Set.of());
		assertResponse(document, "/api/users/me/auth/google/attempts", "post", protectedAttempt,
				MediaType.APPLICATION_JSON_VALUE, Set.of("attemptId", "authorizationUrl", "expiresAt"));
		assertResponse(document, "/api/users/me/auth/google/attempts", "post", protectedInitialPasswordAttempt,
				MediaType.APPLICATION_JSON_VALUE, Set.of("attemptId", "authorizationUrl", "expiresAt"));
		assertExpiresAtUtc(document, "/api/users/me/auth/google/attempts", "post", protectedAttempt);
		assertResponse(document, "/api/users/me/auth/google/proofs", "post", protectedProof,
				MediaType.APPLICATION_JSON_VALUE, Set.of("googleProofToken", "expiresAt"));
		assertExpiresAtUtc(document, "/api/users/me/auth/google/proofs", "post", protectedProof);
		assertResponse(document, "/api/users/me/auth/methods", "get", methods,
				MediaType.APPLICATION_JSON_VALUE,
				Set.of("serviceEmail", "hasPassword", "googleLinked", "googleEmail", "googleLinkVersion"));
		assertResponse(document, "/api/users/me/auth/methods", "get", linkedMethods,
				MediaType.APPLICATION_JSON_VALUE,
				Set.of("serviceEmail", "hasPassword", "googleLinked", "googleEmail", "googleLinkVersion"));
		JsonNode invalidPublicPurposeProblem = objectMapper.readTree(invalidPublicPurpose.getResponse().getContentAsString());
		assertInvalidPurposeProblem(invalidPublicPurposeProblem, "/api/auth/google/attempts");
		JsonNode invalidProtectedPurposeProblem = objectMapper.readTree(invalidProtectedPurpose.getResponse().getContentAsString());
		assertInvalidPurposeProblem(invalidProtectedPurposeProblem, "/api/users/me/auth/google/attempts");
		JsonNode linkedMethodsBody = objectMapper.readTree(linkedMethods.getResponse().getContentAsString());
		assertThat(linkedMethodsBody.path("googleLinked").asBoolean()).isTrue();
		assertThat(linkedMethodsBody.path("googleEmail").asText()).isEqualTo("google@example.test");
		assertThat(linkedMethodsBody.path("googleLinkVersion").asText()).isEqualTo("opaque-link-version");
		JsonNode methodsBody = objectMapper.readTree(methods.getResponse().getContentAsString());
		assertThat(methodsBody.path("googleLinked").asBoolean()).isFalse();
		assertThat(methodsBody.has("googleEmail")).isTrue();
		assertThat(methodsBody.path("googleEmail").isNull()).isTrue();
		assertThat(methodsBody.has("googleLinkVersion")).isTrue();
		assertThat(methodsBody.path("googleLinkVersion").isNull()).isTrue();
		JsonNode methodsResponseSchema = resolveSchema(document,
				operation(document, "/api/users/me/auth/methods", "get").path("responses").path("200")
						.path("content").path(MediaType.APPLICATION_JSON_VALUE).path("schema"));
		assertNullableString(document.path("openapi").asText(),
				methodsResponseSchema.path("properties").path("googleEmail"));
		assertNullableString(document.path("openapi").asText(),
				methodsResponseSchema.path("properties").path("googleLinkVersion"));
		assertAttemptRequestSchema(document, "/api/auth/google/attempts", "post",
				"GoogleLoginAuthenticationAttemptRequest", Set.of("LOGIN"));
		assertAttemptRequestSchema(document, "/api/users/me/auth/google/attempts", "post",
				"GoogleProtectedAuthenticationAttemptRequest", Set.of("LINK", "INITIAL_PASSWORD"));
		assertProblemResponse(document, "/api/users/me/auth/methods", "get", unauthenticated, false);
		assertProblemResponse(document, "/api/auth/google/callback", "get", apiInvalidCallback, true);
		assertProblemResponse(document, "/api/auth/google/attempts", "post", invalidPublicPurpose, true);
		assertProblemResponse(document, "/api/users/me/auth/google/attempts", "post", invalidProtectedPurpose, true);
		assertNoSecurityRequirement(document, "/api/auth/google/attempts", "post");
		assertNoSecurityRequirement(document, "/api/auth/google/callback", "get");
		assertNoSecurityRequirement(document, "/api/auth/google/proofs", "post");
		assertNoSecurityRequirement(document, "/api/auth/google/attempts/{attemptId}/cancel", "post");
		assertJwtSecurityRequirement(document, "/api/users/me/auth/google/attempts", "post");
		assertJwtSecurityRequirement(document, "/api/users/me/auth/google/proofs", "post");
		assertJwtSecurityRequirement(document, "/api/users/me/auth/methods", "get");
		assertThat(document.path("security").isArray()).isTrue();
		assertThat(document.path("security").size()).isEqualTo(1);
		assertThat(document.path("security").get(0).has("JWT")).isTrue();
		assertThat(document.path("components").path("securitySchemes").path("JWT").path("type").asText())
				.isEqualTo("http");
		assertThat(document.path("components").path("securitySchemes").path("JWT").path("scheme").asText())
				.isEqualTo("bearer");

		JsonNode methodsConflict = operation(document, "/api/users/me/auth/methods", "get").path("responses").path("409");
		assertThat(methodsConflict.path("description").asText()).contains("ONBOARDING_REQUIRED");
		assertProblemMatchesExample(onboardingProblem, exampleValue(methodsConflict, "onboardingRequired"));
		assertProtectedConflictExamples(document, "/api/users/me/auth/google/attempts", "post");
		assertProtectedConflictExamples(document, "/api/users/me/auth/google/proofs", "post");
		JsonNode unavailableResponse = assertUnavailableResponse(document, "/api/auth/google/attempts", "post");
		assertUnavailableResponse(document, "/api/auth/google/callback", "get");
		assertUnavailableResponse(document, "/api/auth/google/proofs", "post");
		assertUnavailableResponse(document, "/api/auth/google/attempts/{attemptId}/cancel", "post");
		assertUnavailableResponse(document, "/api/users/me/auth/google/attempts", "post");
		assertUnavailableResponse(document, "/api/users/me/auth/google/proofs", "post");
		JsonNode problemSchema = resolveSchema(document,
				unavailableResponse.path("content").path(MediaType.APPLICATION_PROBLEM_JSON_VALUE).path("schema"));
		assertThat(textValues(problemSchema.path("required")))
				.contains("type", "title", "status", "detail", "instance")
				.doesNotContain("fieldErrors", "code");
		assertThat(problemSchema.path("properties").path("code").path("type").asText()).isEqualTo("string");
		assertThat(problemSchema.path("properties").path("fieldErrors").path("type").asText()).isEqualTo("object");
		assertThat(unavailableResponse.path("headers").has("Retry-After")).isTrue();
		assertThat(unavailableResponse.path("headers").path("Retry-After").path("schema").path("type").asText())
				.isEqualTo("string");
		JsonNode callbackResponse = operation(document, "/api/auth/google/callback", "get")
				.path("responses").path("302");
		assertThat(callbackResponse.path("headers").has("Location")).isTrue();
		assertThat(callbackResponse.path("headers").path("Location").path("schema").path("format").asText())
				.isEqualTo("uri-reference");
		assertThat(callbackResponse.path("content").isMissingNode()).isTrue();
		JsonNode invalidCallbackContent = operation(document, "/api/auth/google/callback", "get")
				.path("responses").path("400").path("content");
		assertThat(invalidCallbackContent.has(MediaType.APPLICATION_PROBLEM_JSON_VALUE)).isTrue();
		assertThat(invalidCallbackContent.has(MediaType.TEXT_HTML_VALUE)).isTrue();
		assertThat(invalidCallbackContent.path(MediaType.TEXT_HTML_VALUE).path("schema").path("type").asText())
				.isEqualTo("string");
		JsonNode cancelResponse = operation(document, "/api/auth/google/attempts/{attemptId}/cancel", "post")
				.path("responses").path("204");
		assertThat(cancelResponse.path("content").isMissingNode()).isTrue();
	}

	private void assertAttemptRequestSchema(JsonNode document, String path, String method, String schemaName,
			Set<String> expectedPurposes) {
		JsonNode requestBody = operation(document, path, method).path("requestBody");
		assertThat(requestBody.path("required").asBoolean()).isTrue();
		JsonNode requestSchema = requestBody.path("content").path(MediaType.APPLICATION_JSON_VALUE).path("schema");
		assertThat(requestSchema.path("$ref").asText()).endsWith("/" + schemaName);
		assertThat(document.path("components").path("schemas").has(schemaName)).isTrue();
		JsonNode schema = resolveSchema(document, requestSchema);
		assertThat(textValues(schema.path("required")))
				.containsExactlyInAnyOrder("purpose", "client", "codeChallenge", "state");
		JsonNode purpose = resolveSchema(document, schema.path("properties").path("purpose"));
		assertThat(purpose.path("type").asText()).isEqualTo("string");
		assertThat(textValues(purpose.path("enum"))).containsExactlyInAnyOrderElementsOf(expectedPurposes);
		JsonNode client = resolveSchema(document, schema.path("properties").path("client"));
		assertThat(textValues(client.path("enum"))).containsExactlyInAnyOrder("WEB", "MOBILE");
		assertThat(schema.path("properties").path("codeChallenge").path("pattern").asText())
				.isEqualTo("[A-Za-z0-9_-]{43}");
		assertThat(schema.path("properties").path("state").path("pattern").asText())
				.isEqualTo("[^\\s]{1,255}");
	}

	private JsonNode assertUnavailableResponse(JsonNode document, String path, String method) {
		JsonNode response = operation(document, path, method).path("responses").path("503");
		assertThat(response.isObject()).as("%s %s documents 503", method, path).isTrue();
		assertThat(response.path("content").has(MediaType.APPLICATION_PROBLEM_JSON_VALUE)).isTrue();
		assertThat(response.path("headers").has("Retry-After")).isTrue();
		assertThat(response.path("headers").path("Retry-After").path("schema").path("type").asText())
				.isEqualTo("string");
		assertThat(response.path("headers").path("Retry-After").path("schema").path("example").asText())
				.isEqualTo("3");
		return response;
	}

	private void assertNullableString(String openApiVersion, JsonNode schema) {
		JsonNode type = schema.path("type");
		if (openApiVersion.startsWith("3.1")) {
			assertThat(type.isArray()).isTrue();
			assertThat(textValues(type)).contains("string", "null");
			return;
		}
		assertThat(openApiVersion).startsWith("3.0");
		assertThat(type.asText()).isEqualTo("string");
		assertThat(schema.path("nullable").asBoolean()).isTrue();
	}

	private void assertInvalidPurposeProblem(JsonNode problem, String instance) {
		assertThat(problem.path("type").asText())
				.isEqualTo("https://api.pikume.com/problems/google/invalid-request");
		assertThat(problem.path("title").asText()).isEqualTo("Bad Request");
		assertThat(problem.path("status").asInt()).isEqualTo(400);
		assertThat(problem.path("detail").asText()).isEqualTo("Google 인증 요청을 확인해 주세요.");
		assertThat(problem.path("instance").asText()).isEqualTo(instance);
		assertThat(problem.path("code").asText()).isEqualTo("GOOGLE_INVALID_REQUEST");
		assertThat(problem.has("fieldErrors")).isFalse();
	}

	private void assertExpiresAtUtc(JsonNode document, String path, String method, MvcResult actual) throws Exception {
		JsonNode response = operation(document, path, method).path("responses").path("200");
		JsonNode schema = resolveSchema(document,
				response.path("content").path(MediaType.APPLICATION_JSON_VALUE).path("schema"));
		assertThat(schema.path("properties").path("expiresAt").path("format").asText())
				.isEqualTo("date-time");
		JsonNode body = objectMapper.readTree(actual.getResponse().getContentAsString());
		assertThat(body.path("expiresAt").asText()).isEqualTo("2026-12-12T12:00:00Z");
	}

	private void assertNoSecurityRequirement(JsonNode document, String path, String method) {
		JsonNode security = operation(document, path, method).path("security");
		assertThat(security.isArray()).as("%s %s explicitly disables inherited security", method, path).isTrue();
		assertThat(security.size()).as("%s %s security requirements", method, path).isZero();
	}

	private void assertJwtSecurityRequirement(JsonNode document, String path, String method) {
		JsonNode security = operation(document, path, method).path("security");
		assertThat(security.isArray()).as("%s %s security requirements", method, path).isTrue();
		assertThat(security.size()).as("%s %s security requirements", method, path).isEqualTo(1);
		assertThat(security.get(0).has("JWT")).as("%s %s requires JWT", method, path).isTrue();
	}

	private void assertProtectedConflictExamples(JsonNode document, String path, String method) throws Exception {
		JsonNode conflict = operation(document, path, method).path("responses").path("409");
		assertThat(conflict.path("description").asText())
				.contains("ONBOARDING_REQUIRED", "GOOGLE_AUTH_STATE_CONFLICT");
		JsonNode onboarding = exampleValue(conflict, "onboardingRequired");
		JsonNode stateConflict = exampleValue(conflict, "googleAuthStateConflict");
		assertThat(onboarding.path("type").asText())
				.isEqualTo("https://api.pikume.com/problems/user/onboarding-required");
		assertThat(onboarding.path("status").asInt()).isEqualTo(409);
		assertThat(onboarding.path("code").asText()).isEqualTo("ONBOARDING_REQUIRED");
		assertThat(onboarding.path("instance").asText()).isEqualTo(path);
		assertThat(stateConflict.path("type").asText())
				.isEqualTo("https://api.pikume.com/problems/google/state-conflict");
		assertThat(stateConflict.path("status").asInt()).isEqualTo(409);
		assertThat(stateConflict.path("code").asText()).isEqualTo("GOOGLE_AUTH_STATE_CONFLICT");
		assertThat(stateConflict.path("instance").asText()).isEqualTo(path);
	}

	private JsonNode exampleValue(JsonNode response, String name) throws Exception {
		JsonNode value = response.path("content").path(MediaType.APPLICATION_PROBLEM_JSON_VALUE)
				.path("examples").path(name).path("value");
		return value.isTextual() ? objectMapper.readTree(value.asText()) : value;
	}

	private void assertProblemMatchesExample(JsonNode actual, JsonNode example) {
		for (String field : Set.of("type", "title", "status", "detail", "instance", "code")) {
			assertThat(actual.path(field)).as("Problem Details field %s", field).isEqualTo(example.path(field));
		}
	}

	private void assertProblemResponse(JsonNode document, String path, String method, MvcResult actual,
			boolean codeIncluded)
			throws Exception {
		assertThat(MediaType.parseMediaType(actual.getResponse().getContentType())
				.isCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)).isTrue();
		JsonNode response = operation(document, path, method)
				.path("responses").path(Integer.toString(actual.getResponse().getStatus()));
		JsonNode schema = resolveSchema(document,
				response.path("content").path(MediaType.APPLICATION_PROBLEM_JSON_VALUE).path("schema"));
		assertThat(textValues(schema.path("required")))
				.contains("type", "title", "status", "detail", "instance")
				.doesNotContain("code", "fieldErrors");
		assertThat(schema.path("properties").path("code").path("type").asText()).isEqualTo("string");
		JsonNode body = objectMapper.readTree(actual.getResponse().getContentAsString());
		assertThat(body.has("type")).isTrue();
		assertThat(body.has("title")).isTrue();
		assertThat(body.has("status")).isTrue();
		assertThat(body.has("detail")).isTrue();
		assertThat(body.has("instance")).isTrue();
		assertThat(body.has("code")).isEqualTo(codeIncluded);
	}

	private void assertResponse(JsonNode document, String path, String method, MvcResult actual,
			String mediaType, Set<String> expectedProperties) throws Exception {
		JsonNode response = operation(document, path, method)
				.path("responses").path(Integer.toString(actual.getResponse().getStatus()));
		assertThat(response.isObject()).as("%s %s response %d", method, path, actual.getResponse().getStatus())
				.isTrue();
		if (mediaType == null) {
			assertThat(response.path("content").isMissingNode()).isTrue();
			assertThat(actual.getResponse().getContentAsString()).isEmpty();
			return;
		}

		assertThat(MediaType.parseMediaType(actual.getResponse().getContentType()).isCompatibleWith(
				MediaType.parseMediaType(mediaType))).isTrue();
		JsonNode schema = resolveSchema(document, response.path("content").path(mediaType).path("schema"));
		assertThat(schema.path("properties").properties().stream().map(Map.Entry::getKey).toList())
				.containsExactlyInAnyOrderElementsOf(expectedProperties);
		JsonNode body = objectMapper.readTree(actual.getResponse().getContentAsString());
		assertThat(body.properties().stream().map(Map.Entry::getKey).toList())
				.containsExactlyInAnyOrderElementsOf(expectedProperties);
	}

	private JsonNode operation(JsonNode document, String path, String method) {
		return document.path("paths").path(path).path(method);
	}

	private JsonNode resolveSchema(JsonNode document, JsonNode schema) {
		String reference = schema.path("$ref").asText(null);
		if (reference == null) return schema;
		return document.at(reference.substring(1));
	}

	private java.util.List<String> textValues(JsonNode values) {
		return java.util.stream.StreamSupport.stream(values.spliterator(), false)
				.map(JsonNode::asText).toList();
	}

	private String json(Object value) throws Exception {
		return objectMapper.writeValueAsString(value);
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class DevOpenApiTestConfiguration {

		private OpenApiConfig config() {
			return new OpenApiConfig(new OpenApiSecuritySchemeNames("test-session-cookie", "X-Test-CSRF"));
		}

		@Bean
		OpenAPI openAPI() {
			return config().openAPI();
		}

		@Bean
		GroupedOpenApi userApi() {
			return config().userApi();
		}
	}
}
