package com.pikume.back.user.auth.adapter.in.web;

import com.pikume.back.fixture.AgreementTestImages;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.json.JsonMapper;
import com.pikume.back.PikuBackApplication;
import com.pikume.back.user.auth.application.port.out.EmailVerificationStorePort;
import com.pikume.back.user.auth.application.port.out.IssueVerificationEmailPort;
import com.pikume.back.user.auth.application.service.EmailVerificationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@SpringBootTest(classes = PikuBackApplication.class, properties = {
		"spring.profiles.active=test",
		"spring.flyway.enabled=true",
		"spring.jpa.hibernate.ddl-auto=validate",
		"spring.jpa.database-platform=org.hibernate.dialect.MySQLDialect",
		"spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.MySQLDialect"
})
@AutoConfigureMockMvc(printOnlyOnFailure = false, print = MockMvcPrint.NONE)
@DisplayName("Signup agreements integration")
class SignupAgreementsIntegrationTest {

	private static final String EMAIL = "signup-agreements@example.com";
	private static final String PASSWORD = "abc@123";

	@Container
	private static final MySQLContainer<?> MYSQL = new MySQLContainer<>(AgreementTestImages.MYSQL)
			.withDatabaseName("signup_agreements_test")
			.withUsername("test")
			.withPassword("test");

	@Container
	private static final GenericContainer<?> REDIS = new GenericContainer<>(AgreementTestImages.REDIS)
			.withExposedPorts(6379);

	@DynamicPropertySource
	static void configureContainers(DynamicPropertyRegistry properties) {
		properties.add("spring.datasource.url", MYSQL::getJdbcUrl);
		properties.add("spring.datasource.username", MYSQL::getUsername);
		properties.add("spring.datasource.password", MYSQL::getPassword);
		properties.add("spring.datasource.driver-class-name", MYSQL::getDriverClassName);
		properties.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.MySQLDialect");
		properties.add("spring.data.redis.url",
				() -> "redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379));
	}

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private EmailVerificationStorePort verificationStore;

	@MockitoBean
	private IssueVerificationEmailPort emailDelivery;
	private final AtomicReference<String> sentVerificationCode = new AtomicReference<>();
	private final ListAppender<ILoggingEvent> applicationLogs = new ListAppender<>();
	private Logger applicationLogger;

	@BeforeEach
	void captureSignupLogsAndStubEmailDelivery() {
		applicationLogger = (Logger) LoggerFactory.getLogger("com.pikume.back");
		applicationLogs.start();
		applicationLogger.addAppender(applicationLogs);
		doAnswer(invocation -> {
			sentVerificationCode.set(invocation.getArgument(1, String.class));
			return null;
		}).when(emailDelivery).deliverVerificationCode(eq(EMAIL), anyString());
	}

	@AfterEach
	void stopSignupLogCapture() {
		applicationLogger.detachAppender(applicationLogs);
		applicationLogs.stop();
	}

	@Test
	@DisplayName("동의 누락·거절·타입 오류는 증명을 보존하고 올바른 재요청은 이력을 저장한다")
	void preservesSignupProofUntilStrictAgreementSignupSucceeds() throws Exception {
		jdbcTemplate.update("INSERT INTO allowed_email (domain) VALUES ('example.com')");
		jdbcTemplate.update("INSERT INTO characters (image_url, type) VALUES ('signup-test-character.webp', 'FIXED')");
		Long characterId = jdbcTemplate.queryForObject(
				"SELECT id FROM characters WHERE image_url = 'signup-test-character.webp'", Long.class);
		MvcResult malformed = mockMvc.perform(post("/api/auth/signup")
					.contentType(MediaType.APPLICATION_JSON)
					.content("{"))
				.andExpect(status().isBadRequest())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andReturn();
		JsonNode malformedProblem = objectMapper.readTree(malformed.getResponse().getContentAsString());
		assertThat(malformedProblem.path("type").asText())
				.isEqualTo("https://api.pikume.com/problems/common/malformed-request");
		assertThat(malformedProblem.has("fieldErrors")).isFalse();

		mockMvc.perform(post("/api/auth/send-verification/sign-up")
					.contentType("application/json")
					.content(objectMapper.writeValueAsString(Map.of("email", EMAIL))))
				.andExpect(status().isOk());
		String verificationCode = sentVerificationCode.get();
		assertThat(verificationCode != null && !verificationCode.isBlank())
				.as("test mail delivery captures a signup code")
				.isTrue();

		MvcResult verified = mockMvc.perform(post("/api/auth/verify-code")
					.contentType("application/json")
					.content(objectMapper.writeValueAsString(Map.of(
							"email", EMAIL, "code", verificationCode, "type", "SIGN_UP"))))
				.andExpect(status().isOk())
				.andReturn();
		JsonNode proof = objectMapper.readTree(verified.getResponse().getContentAsString());
		String token = proof.path("emailVerificationToken").asText();
		assertThat(token).isNotBlank();

		Map<String, Object> signup = new HashMap<>(Map.of(
				"email", EMAIL,
				"password", PASSWORD,
				"nickname", "agreement-user",
				"fixedCharacterId", characterId,
				"emailVerificationToken", token));
		Map<String, Object> withoutProofOrAgreements = new HashMap<>(signup);
		withoutProofOrAgreements.remove("emailVerificationToken");
		withoutProofOrAgreements.remove("agreements");
		rejectSignupAndAssertNoSideEffects(withoutProofOrAgreements, Map.of(
				"emailVerificationToken", "이메일 인증 토큰은 필수 값입니다.",
				"agreements.terms", "이용약관에 동의해 주세요.",
				"agreements.privacy", "개인정보 처리방침에 동의해 주세요."), token);

		Map<String, String> bothAgreementErrors = Map.of(
				"agreements.terms", "이용약관에 동의해 주세요.",
				"agreements.privacy", "개인정보 처리방침에 동의해 주세요.");
		MvcResult rejected = rejectAgreementInput(signup, false, null, bothAgreementErrors, token);
		rejectAgreementInput(signup, true, null, bothAgreementErrors, token);
		JsonNode nullTerms = objectMapper.createObjectNode().putNull("terms").put("privacy", true);
		rejectAgreementInput(signup, true, nullTerms,
				Map.of("agreements.terms", "이용약관에 동의해 주세요."), token);
		JsonNode nullPrivacy = objectMapper.createObjectNode().put("terms", true).putNull("privacy");
		rejectAgreementInput(signup, true, nullPrivacy,
				Map.of("agreements.privacy", "개인정보 처리방침에 동의해 주세요."), token);
		rejectAgreementInput(signup, true, "not-an-object", bothAgreementErrors, token);
		rejectAgreementInput(signup, true, List.of(true, false), bothAgreementErrors, token);
		rejectAgreementInput(signup, true, Map.of("terms", true, "privacy", false),
				Map.of("agreements.privacy", "개인정보 처리방침에 동의해 주세요."), token);
		rejectAgreementInput(signup, true, Map.of("terms", "true", "privacy", 1), Map.of(
				"agreements.terms", "이용약관에 동의해 주세요.",
				"agreements.privacy", "개인정보 처리방침에 동의해 주세요."), token);

		String spoofedUserId = "spoofed-user-id";
		signup.put("userId", spoofedUserId);
		signup.put("agreementVersion", "2099-12-31");
		signup.put("acceptedAt", "2000-01-01T00:00:00");
		Map<String, Object> forgedAgreements = new HashMap<>(Map.of("terms", true, "privacy", true));
		forgedAgreements.put("userId", spoofedUserId);
		forgedAgreements.put("version", "2099-12-31");
		forgedAgreements.put("acceptedAt", "2000-01-01T00:00:00");
		signup.put("agreements", forgedAgreements);
		mockMvc.perform(post("/api/auth/signup/nickname-reservations")
					.contentType(MediaType.APPLICATION_JSON)
					.content(objectMapper.writeValueAsString(Map.of(
							"email", EMAIL, "emailVerificationToken", token, "nickname", "agreement-user"))))
					.andExpect(status().isOk());
		LocalDateTime utcBefore = LocalDateTime.now(ZoneOffset.UTC);
		MvcResult created = mockMvc.perform(post("/api/auth/signup")
					.contentType("application/json")
					.content(objectMapper.writeValueAsString(signup)))
				.andExpect(status().isCreated())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
				.andReturn();
		LocalDateTime utcAfter = LocalDateTime.now(ZoneOffset.UTC);
		JsonNode createdBody = objectMapper.readTree(created.getResponse().getContentAsString());
		assertThat(createdBody.size()).isEqualTo(1);
		assertThat(createdBody.path("message").asText()).isEqualTo("회원가입 성공");

		String userId = jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = ?", String.class, EMAIL);
		assertThat(userId).isNotEqualTo(spoofedUserId);
		List<AgreementRecord> agreements = jdbcTemplate.query("""
				SELECT agreement_type, agreement_version, accepted_at
				FROM user_agreements
				WHERE user_id = ?
				""", (resultSet, rowNumber) -> new AgreementRecord(
					resultSet.getString("agreement_type"),
					resultSet.getString("agreement_version"),
					resultSet.getObject("accepted_at", LocalDateTime.class)), userId);
		assertThat(agreements).hasSize(2);
		assertThat(agreements).extracting(AgreementRecord::type).containsExactlyInAnyOrder("TERMS", "PRIVACY");
		assertThat(agreements).extracting(AgreementRecord::version).containsOnly("2025-07-24");
		assertThat(agreements.get(0).acceptedAt()).isEqualTo(agreements.get(1).acceptedAt());
		assertThat(agreements.get(0).acceptedAt()).isBetween(utcBefore, utcAfter);
		assertThat(verificationStore.loadProof(
				EmailVerificationService.hash(EMAIL), EmailVerificationService.hash(token))).isEmpty();

		assertSignupOpenApiMatches(created, rejected);

		assertSignupLogsDoNotContainSensitiveValues(PASSWORD, verificationCode, token, userId);
	}

	private MvcResult rejectAgreementInput(Map<String, Object> baseSignup, boolean includeAgreements,
			Object agreements, Map<String, String> expectedFieldErrors, String token) throws Exception {
		Map<String, Object> request = new HashMap<>(baseSignup);
		if (includeAgreements) {
			request.put("agreements", agreements);
		} else {
			request.remove("agreements");
		}
		return rejectSignupAndAssertNoSideEffects(request, expectedFieldErrors, token);
	}

	private void assertSignupLogsDoNotContainSensitiveValues(
			String password, String verificationCode, String token, String generatedUserId) {
		boolean successWasLogged = applicationLogs.list.stream()
				.map(ILoggingEvent::getFormattedMessage)
				.anyMatch(message -> message.contains("event=user_signup outcome=success"));
		assertThat(successWasLogged).as("successful signup event is captured").isTrue();
		assertNotLogged(password, "password", generatedUserId);
		assertNotLogged(verificationCode, "verification code", generatedUserId);
		assertNotLogged(token, "email verification token", generatedUserId);
	}

	private void assertNotLogged(String sensitiveValue, String label, String generatedUserId) {
		boolean logged = applicationLogs.list.stream()
				.map(ILoggingEvent::getFormattedMessage)
				.map(message -> message.replace(generatedUserId, "<generated-user-id>"))
				.anyMatch(message -> message.contains(sensitiveValue));
		assertThat(logged)
				.as("%s must not appear in emitted application logs", label)
				.isFalse();
	}

	private MvcResult rejectSignupAndAssertNoSideEffects(
			Map<String, Object> signup, Map<String, String> expectedFieldErrors, String token) throws Exception {
		MvcResult rejected = mockMvc.perform(post("/api/auth/signup")
					.contentType(MediaType.APPLICATION_JSON)
					.content(objectMapper.writeValueAsString(signup)))
				.andExpect(status().isBadRequest())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andReturn();
		JsonNode problem = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build()
				.readTree(rejected.getResponse().getContentAsString());
		assertThat(problem.size()).isEqualTo(6);
		assertThat(problem.path("type").asText())
				.isEqualTo("https://api.pikume.com/problems/validation/invalid-request");
		assertThat(problem.path("title").asText()).isEqualTo("Bad Request");
		assertThat(problem.path("status").isIntegralNumber()).isTrue();
		assertThat(problem.path("status").asInt()).isEqualTo(400);
		assertThat(problem.path("detail").asText()).isEqualTo("요청 값이 올바르지 않습니다.");
		assertThat(problem.path("instance").asText()).isEqualTo("/api/auth/signup");
		assertThat(problem.has("properties")).isFalse();
		JsonNode fieldErrors = problem.path("fieldErrors");
		assertThat(fieldErrors.isObject()).isTrue();
		assertThat(fieldErrors.size()).isEqualTo(expectedFieldErrors.size());
		expectedFieldErrors.forEach((field, message) -> {
			assertThat(fieldErrors.path(field).isTextual()).isTrue();
			assertThat(fieldErrors.path(field).asText()).isEqualTo(message);
		});
		assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM users WHERE email = ?", Integer.class, EMAIL))
				.isZero();
		assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_agreements", Integer.class)).isZero();
		assertThat(verificationStore.loadProof(
				EmailVerificationService.hash(EMAIL), EmailVerificationService.hash(token))).isPresent();
		return rejected;
	}

	private void assertSignupOpenApiMatches(MvcResult created, MvcResult rejected) throws Exception {
		String response = mockMvc.perform(get("/v3/api-docs").with(user("openapi-docs")))
				.andExpect(status().isOk())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
				.andReturn()
				.getResponse()
				.getContentAsString();
		JsonNode document = objectMapper.readTree(response);
		JsonNode operation = document.path("paths").path("/api/auth/signup").path("post");
		for (String path : List.of("/api/auth/signup", "/api/mobile/auth/signup")) {
			JsonNode responses = document.path("paths").path(path).path("post").path("responses");
			JsonNode validation = responses.path("400").path("content")
					.path(MediaType.APPLICATION_PROBLEM_JSON_VALUE).path("schema");
			assertThat(validation.path("$ref").asText()).endsWith("/ValidationProblemDetail");
			assertThat(resolveSchema(document, validation).path("properties").path("fieldErrors").path("type").asText())
					.isEqualTo("object");
			JsonNode success = responses.path("201").path("content").path(MediaType.APPLICATION_JSON_VALUE)
					.path("schema").path("anyOf");
			assertThat(success.size()).isEqualTo(2);
			assertThat(resolveSchema(document, success.get(0)).path("properties").has("user")).isTrue();
			assertThat(resolveSchema(document, success.get(1)).path("properties").has("message")).isTrue();
		}

		JsonNode requestBody = operation.path("requestBody");
		assertThat(requestBody.path("required").asBoolean()).isTrue();
		JsonNode requestSchema = resolveSchema(document,
				requestBody.path("content").path(MediaType.APPLICATION_JSON_VALUE).path("schema"));
		JsonNode requestProperties = requestSchema.path("properties");
		assertThat(textValues(requestSchema.path("required"))).contains("agreements");
		JsonNode agreementsSchema = resolveSchema(document, requestProperties.path("agreements"));
		assertThat(textValues(agreementsSchema.path("required")))
				.containsExactlyInAnyOrder("terms", "privacy");
		assertThat(agreementsSchema.path("properties").path("terms").path("type").asText())
				.isEqualTo("boolean");
		assertThat(agreementsSchema.path("properties").path("privacy").path("type").asText())
				.isEqualTo("boolean");

		JsonNode successResponse = operation.path("responses").path(String.valueOf(created.getResponse().getStatus()));
		JsonNode successContent = successResponse.path("content").path(MediaType.APPLICATION_JSON_VALUE);
		JsonNode successSchema = resolveSchema(document, successContent.path("schema").path("anyOf").get(0));
		assertThat(successSchema.path("properties").path("message").path("type").asText())
				.isEqualTo("string");
		assertThat(successSchema.path("properties").has("user")).isTrue();
		JsonNode fallbackSchema = resolveSchema(document, successContent.path("schema").path("anyOf").get(1));
		assertThat(fallbackSchema.path("properties").path("message").path("type").asText()).isEqualTo("string");
		assertThat(MediaType.parseMediaType(created.getResponse().getContentType())
				.isCompatibleWith(MediaType.APPLICATION_JSON)).isTrue();

		JsonNode errorResponse = operation.path("responses").path(String.valueOf(rejected.getResponse().getStatus()));
		JsonNode errorContent = errorResponse.path("content").path(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
		assertThat(errorContent.path("schema").path("$ref").asText())
				.endsWith("/ValidationProblemDetail");
		JsonNode errorSchema = resolveSchema(document, errorContent.path("schema"));
		JsonNode errorProperties = errorSchema.path("properties");
		assertThat(textValues(errorSchema.path("required")))
				.contains("type", "title", "status", "detail", "instance")
				.doesNotContain("fieldErrors");
		assertThat(errorProperties.path("type").path("type").asText()).isEqualTo("string");
		assertThat(errorProperties.path("title").path("type").asText()).isEqualTo("string");
		assertThat(errorProperties.path("status").path("type").asText()).isEqualTo("integer");
		assertThat(errorProperties.path("detail").path("type").asText()).isEqualTo("string");
		assertThat(errorProperties.path("instance").path("type").asText()).isEqualTo("string");
		assertThat(errorProperties.path("type").path("format").asText()).isEqualTo("uri");
		assertThat(errorProperties.path("instance").path("format").asText()).isEqualTo("uri-reference");
		assertThat(errorProperties.path("fieldErrors").path("type").asText()).isEqualTo("object");
		assertThat(errorProperties.has("properties")).isFalse();
		assertThat(errorProperties.path("fieldErrors").path("additionalProperties").path("type").asText())
				.isEqualTo("string");
		assertThat(MediaType.parseMediaType(rejected.getResponse().getContentType())
				.isCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)).isTrue();
	}

	private JsonNode resolveSchema(JsonNode document, JsonNode schema) {
		String reference = schema.path("$ref").asText(null);
		if (reference == null) {
			return schema;
		}
		return document.at(reference.substring(1));
	}

	private List<String> textValues(JsonNode values) {
		return StreamSupport.stream(values.spliterator(), false).map(JsonNode::asText).toList();
	}

	private record AgreementRecord(String type, String version, LocalDateTime acceptedAt) {
	}
}
