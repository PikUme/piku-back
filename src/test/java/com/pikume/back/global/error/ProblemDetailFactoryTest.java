package com.pikume.back.global.error;

import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.media.Schema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ProblemDetail;

import java.net.URI;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("ProblemDetailFactory")
class ProblemDetailFactoryTest {

	private final ProblemDetailFactory problemDetailFactory = new ProblemDetailFactory();

	@Test
	@DisplayName("공통 problem type으로 RFC 9457 응답을 생성한다")
	void createProblemDetail() {
		ProblemDetail problemDetail = problemDetailFactory.create(
				CommonProblemType.RESOURCE_NOT_FOUND,
				"요청한 리소스를 찾을 수 없습니다.",
				"/api/test");

		assertThat(problemDetail.getType())
				.isEqualTo(URI.create("https://api.pikume.com/problems/common/resource-not-found"));
		assertThat(problemDetail.getTitle()).isEqualTo("Not Found");
		assertThat(problemDetail.getStatus()).isEqualTo(404);
		assertThat(problemDetail.getDetail()).isEqualTo("요청한 리소스를 찾을 수 없습니다.");
		assertThat(problemDetail.getInstance()).isEqualTo(URI.create("/api/test"));
		assertThat(problemDetail).isExactlyInstanceOf(ProblemDetail.class);
	}

	@Test
	@DisplayName("validation 응답에는 fieldErrors 확장 필드가 포함된다")
	void createValidationProblemDetail() {
		ProblemDetail problemDetail = problemDetailFactory.validation(
				"요청 값이 올바르지 않습니다.",
				"/api/diary",
				Map.of("content", "비어 있을 수 없습니다."));

		assertThat(problemDetail.getType())
				.isEqualTo(URI.create("https://api.pikume.com/problems/validation/invalid-request"));
		assertThat(problemDetail.getTitle()).isEqualTo("Bad Request");
		assertThat(problemDetail.getStatus()).isEqualTo(400);
		assertThat(problemDetail.getDetail()).isEqualTo("요청 값이 올바르지 않습니다.");
		assertThat(problemDetail.getInstance()).isEqualTo(URI.create("/api/diary"));
		assertThat(problemDetail).isInstanceOf(ValidationProblemDetail.class);
		assertThat(((ValidationProblemDetail) problemDetail).getFieldErrors())
				.containsEntry("content", "비어 있을 수 없습니다.");
		assertThat(problemDetail.getProperties()).isNullOrEmpty();
	}

	@Test
	@DisplayName("모듈 문제 유형을 공용 검증 응답에 유지한다")
	void createsValidationForSpecifiedProblemType() {
		ValidationProblemDetail problem = problemDetailFactory.validation(
				CommonProblemType.RESOURCE_NOT_FOUND, "요청 값 오류", "/api/test", Map.of("id", "invalid"));

		assertThat(problem.getType()).isEqualTo(CommonProblemType.RESOURCE_NOT_FOUND.type());
		assertThat(problem.getStatus()).isEqualTo(404);
		assertThat(problem.getTitle()).isEqualTo("Not Found");
		assertThat(problem.getDetail()).isEqualTo("요청 값 오류");
		assertThat(problem.getInstance()).isEqualTo(URI.create("/api/test"));
		assertThat(problem.getFieldErrors()).containsEntry("id", "invalid");
		assertThat(problem.getProperties()).isNullOrEmpty();
	}

	@Test
	@DisplayName("OpenAPI 3.0은 검증 오류를 flat fieldErrors로 문서화한다")
	void validationSchemaHasNoPropertiesWrapperAndKeepsRelativeInstanceFormat() {
		Schema<?> schema = ModelConverters.getInstance(false).read(ValidationProblemDetail.class)
				.get("ValidationProblemDetail");
		Map<String, Schema> properties = schema.getProperties();

		assertThat(properties).doesNotContainKey("properties");
		assertThat(properties).containsKey("fieldErrors");
		assertThat(((Schema<?>) properties.get("type")).getFormat()).isEqualTo("uri");
		assertThat(((Schema<?>) properties.get("instance")).getFormat()).isEqualTo("uri-reference");
		assertThat(schema.getRequired()).contains("type", "title", "status", "detail", "instance")
				.doesNotContain("fieldErrors");
	}
}
