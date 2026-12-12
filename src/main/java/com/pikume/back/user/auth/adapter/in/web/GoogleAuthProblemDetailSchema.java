package com.pikume.back.user.auth.adapter.in.web;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.Map;

/** Swagger-only schema for the RFC 9457 response returned by Google auth endpoints. */
@Schema(name = "GoogleAuthProblemDetail", description = "Google 인증 요청의 RFC 9457 문제 상세")
public class GoogleAuthProblemDetailSchema {

	@Schema(description = "문제 유형 URI", format = "uri", requiredMode = Schema.RequiredMode.REQUIRED)
	public String type;

	@Schema(description = "문제 제목", requiredMode = Schema.RequiredMode.REQUIRED)
	public String title;

	@Schema(description = "HTTP 상태 코드", requiredMode = Schema.RequiredMode.REQUIRED)
	public Integer status;

	@Schema(description = "문제 상세", requiredMode = Schema.RequiredMode.REQUIRED)
	public String detail;

	@Schema(description = "요청 경로", format = "uri-reference", requiredMode = Schema.RequiredMode.REQUIRED)
	public String instance;

	@Schema(description = "Google 인증 오류 코드. 보안 필터가 직접 응답하는 401에는 생략될 수 있습니다.",
			example = "GOOGLE_UNAVAILABLE", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
	public String code;

	@Schema(description = "필드 경로별 검증 오류", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
	public Map<String, String> fieldErrors;
}
