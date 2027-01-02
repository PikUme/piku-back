package com.pikume.back;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.pikume.back.security.adapter.out.token.JwtTokenProvider;
import com.pikume.back.user.application.dto.UserAvatarReference;
import com.pikume.back.user.application.dto.UserIdentityView;
import com.pikume.back.user.application.port.in.QueryUserIdentityUseCase;
import com.pikume.back.testsupport.FixedCharacterCatalogIsolationConfiguration;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(FixedCharacterCatalogIsolationConfiguration.class)
@Testcontainers
@Tag("mysql-migration")
@DisplayName("Spring Boot MySQL 마이그레이션 및 스키마 검증")
class BootFlywayMySqlValidationTest {

	@Container
	private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
			.withDatabaseName("pikume_validation")
			.withUsername("pikume")
			.withPassword("pikume");

	@DynamicPropertySource
	static void configureMySql(DynamicPropertyRegistry registry) {
		registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
		registry.add("spring.datasource.username", MYSQL::getUsername);
		registry.add("spring.datasource.password", MYSQL::getPassword);
		registry.add("spring.datasource.driver-class-name", MYSQL::getDriverClassName);
		registry.add("spring.flyway.enabled", () -> true);
		registry.add("spring.flyway.baseline-on-migrate", () -> true);
		registry.add("spring.flyway.baseline-version", () -> "1");
		registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
		registry.add("spring.jpa.properties.hibernate.dialect", () -> "org.hibernate.dialect.MySQLDialect");
	}

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private EntityManagerFactory entityManagerFactory;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private JwtTokenProvider jwtTokenProvider;

	@MockitoBean
	private QueryUserIdentityUseCase queryUserIdentityUseCase;

	@LocalServerPort
	private int port;

	@Test
	@DisplayName("기동 시 Flyway가 SQL을 이관하고 Hibernate가 MySQL 스키마를 검증한다")
	void validatesMigratedSchemaOnStartup() {
		assertThat(jdbcTemplate.queryForObject("SELECT DATABASE()", String.class))
				.isEqualTo("pikume_validation");
		assertThat(entityManagerFactory.getProperties().get("hibernate.hbm2ddl.auto"))
				.isEqualTo("validate");
		assertThat(jdbcTemplate.queryForObject("""
				SELECT COUNT(*) FROM flyway_schema_history
				WHERE version = '1' AND type = 'SQL' AND success = 1
				""", Integer.class)).isEqualTo(1);
		assertThat(jdbcTemplate.queryForObject("""
				SELECT COUNT(*) FROM flyway_schema_history
				WHERE version = '15' AND type = 'SQL' AND success = 1
				""", Integer.class)).isEqualTo(1);
		assertThat(jdbcTemplate.queryForObject("""
				SELECT IS_NULLABLE FROM information_schema.COLUMNS
				WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'users' AND COLUMN_NAME = 'character_id'
				""", String.class)).isEqualTo("NO");
	}

	@Test
	@DisplayName("생성된 인증 명세가 실제 200 및 401 응답과 일치한다")
	void matchesOpenApiProblemDetailsToUnauthorizedResponse() throws Exception {
		String userId = "openapi-validation-user";
		UserIdentityView user = new UserIdentityView(
				userId, "unused", "validation-user",
				new UserAvatarReference("https://example.test/avatar.webp", true, true));
		given(queryUserIdentityUseCase.queryUserIdentityById(userId)).willReturn(Optional.of(user));
		String token = jwtTokenProvider.generateAccessToken(userId, "session-1");
		HttpResponse<String> docs = get("/v3/api-docs", token);
		assertThat(docs.statusCode()).isEqualTo(200);
		JsonNode document = objectMapper.readTree(docs.body());
		JsonNode responses = document.path("paths").path("/api/auth/me").path("get").path("responses");
		JsonNode successSchema = resolveSchema(document, responses.path("200").path("content")
				.path("application/json").path("schema"));
		JsonNode successProperties = successSchema.path("properties");
		assertThat(successProperties.has("message")).isTrue();
		assertThat(successProperties.has("user")).isTrue();
		JsonNode userProperties = resolveSchema(document, successProperties.path("user")).path("properties");

		HttpResponse<String> success = get("/api/auth/me", token);
		assertThat(success.statusCode()).isEqualTo(200);
		assertThat(MediaType.parseMediaType(success.headers().firstValue("Content-Type").orElseThrow())
				.isCompatibleWith(MediaType.APPLICATION_JSON)).isTrue();
		JsonNode body = objectMapper.readTree(success.body());
		assertThat(body.path("message").asText()).isEqualTo("토큰 검증 성공");
		assertThat(body.path("user").path("id").asText()).isEqualTo(userId);
		assertThat(body.path("user").path("nickname").asText()).isEqualTo("validation-user");
		assertThat(body.path("user").path("avatarUrl").asText()).isEqualTo("https://example.test/avatar.webp");
		assertThat(successProperties.path("message").path("type").asText()).isEqualTo("string");
		assertThat(body.path("message").isTextual()).isTrue();
		for (String field : List.of("id", "nickname", "avatarUrl")) {
			assertThat(userProperties.path(field).path("type").asText()).as("OpenAPI type %s", field)
					.isEqualTo("string");
			assertThat(body.path("user").path(field).isTextual()).as("Response type %s", field).isTrue();
		}

		JsonNode schema = resolveSchema(document, responses.path("401").path("content")
				.path("application/problem+json").path("schema"));
		JsonNode properties = schema.path("properties");

		HttpResponse<String> response = get("/api/auth/me", null);
		assertThat(response.statusCode()).isEqualTo(401);
		assertThat(MediaType.parseMediaType(response.headers().firstValue("Content-Type").orElseThrow())
				.isCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)).isTrue();
		JsonNode problem = objectMapper.readTree(response.body());
		assertThat(properties.path("status").path("type").asText()).isEqualTo("integer");
		assertThat(problem.path("status").isIntegralNumber()).isTrue();
		assertThat(problem.path("status").asInt()).isEqualTo(response.statusCode());
		assertThat(problem.path("instance").asText()).isEqualTo("/api/auth/me");
		for (String field : List.of("type", "title", "status", "detail", "instance")) {
			assertThat(properties.has(field)).as("OpenAPI property %s", field).isTrue();
			assertThat(problem.hasNonNull(field)).as("Response field %s", field).isTrue();
		}
	}

	private JsonNode resolveSchema(JsonNode document, JsonNode schema) {
		assertThat(schema.isMissingNode()).isFalse();
		if (schema.has("$ref")) {
			String reference = schema.path("$ref").asText();
			assertThat(reference).startsWith("#/");
			schema = document.at(reference.substring(1));
		}
		return schema;
	}

	private HttpResponse<String> get(String path, String token) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
				.timeout(Duration.ofSeconds(30))
				.header("Accept", "application/json")
				.GET();
		if (token != null) {
			request.header("Authorization", "Bearer " + token);
		}
		return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
				.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}
}
