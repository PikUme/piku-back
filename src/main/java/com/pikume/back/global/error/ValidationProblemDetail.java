package com.pikume.back.global.error;

import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.http.ProblemDetail;

import java.net.URI;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

@Schema(name = "ValidationProblemDetail", description = "검증 오류를 포함한 RFC 9457 Problem Details",
		requiredProperties = {"type", "title", "status", "detail", "instance"})
public final class ValidationProblemDetail extends ProblemDetail {

	private final Map<String, String> fieldErrors;

	ValidationProblemDetail(ProblemDetail source, Map<String, String> fieldErrors) {
		super(source);
		this.fieldErrors = Collections.unmodifiableMap(
				new LinkedHashMap<>(Objects.requireNonNull(fieldErrors, "fieldErrors must not be null")));
	}

	@Schema(description = "필드 경로별 검증 오류. 검증 실패에만 포함될 수 있습니다.",
			requiredMode = Schema.RequiredMode.NOT_REQUIRED,
			additionalPropertiesSchema = String.class)
	public Map<String, String> getFieldErrors() {
		return fieldErrors;
	}

	@Override
	@Schema(hidden = true)
	public Map<String, Object> getProperties() {
		return super.getProperties();
	}

	@Override
	@Schema(implementation = String.class, format = "uri-reference",
			requiredMode = Schema.RequiredMode.REQUIRED)
	public URI getInstance() {
		return super.getInstance();
	}
}
