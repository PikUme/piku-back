package com.pikume.back.security.adapter.in.web;

import com.pikume.back.global.dto.MessageResponse;
import com.pikume.back.security.adapter.in.web.dto.request.LoginRequest;
import com.pikume.back.security.adapter.in.web.dto.request.MobileLogoutRequest;
import com.pikume.back.security.adapter.in.web.dto.request.MobileReissueRequest;
import com.pikume.back.security.adapter.in.web.dto.response.LoginResponse;
import com.pikume.back.security.adapter.in.web.dto.response.MobileLoginResponse;
import com.pikume.back.security.adapter.in.web.dto.response.MobileReissueResponse;
import com.pikume.back.security.principal.UserPrincipal;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ProblemDetail;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Security OpenAPI contract")
class SecurityOpenApiTest {

	@Test
	@DisplayName("Web 인증 API는 실제 성공 DTO와 RFC 9457 오류 스키마를 명세한다")
	void documentsWebAuthenticationResponses() throws Exception {
		assertResponses(
				AuthSessionController.class.getDeclaredMethod(
						"getCurrentUser",
						UserPrincipal.class,
						HttpServletRequest.class),
				LoginResponse.class,
				"401");
		assertResponses(
				LoginController.class.getDeclaredMethod(
						"login",
						LoginRequest.class,
						HttpServletRequest.class),
				LoginResponse.class,
				"400", "401", "503");
		assertResponses(
				LoginController.class.getDeclaredMethod(
						"reissue",
						HttpServletRequest.class),
				MessageResponse.class,
				"401", "503");
		assertResponses(
				LoginController.class.getDeclaredMethod(
						"logout",
						HttpServletRequest.class),
				MessageResponse.class,
				"401", "409", "503");
	}

	@Test
	@DisplayName("모바일 인증 API는 Body Token 응답 DTO와 RFC 9457 오류 스키마를 명세한다")
	void documentsMobileAuthenticationResponses() throws Exception {
		assertResponses(
				MobileAuthController.class.getDeclaredMethod(
						"login",
						LoginRequest.class,
						HttpServletRequest.class),
				MobileLoginResponse.class,
				"400", "401", "503");
		assertResponses(
				MobileAuthController.class.getDeclaredMethod(
						"reissue",
						MobileReissueRequest.class,
						HttpServletRequest.class),
				MobileReissueResponse.class,
				"401", "503");

		Method logout = MobileAuthController.class.getDeclaredMethod(
				"logout",
				MobileLogoutRequest.class,
				HttpServletRequest.class);
		Map<String, ApiResponse> responses = Arrays.stream(logout.getAnnotation(ApiResponses.class).value())
				.collect(Collectors.toMap(ApiResponse::responseCode, Function.identity()));
		assertSuccessContent(responses.get("200"), MessageResponse.class);
		assertProblemContent(responses.get("503"));
	}

	private void assertResponses(Method method, Class<?> successType, String... errorCodes) {
		Map<String, ApiResponse> responses = Arrays.stream(method.getAnnotation(ApiResponses.class).value())
				.collect(Collectors.toMap(ApiResponse::responseCode, Function.identity()));

		assertSuccessContent(responses.get("200"), successType);
		for (String errorCode : errorCodes) {
			assertProblemContent(responses.get(errorCode));
		}
	}

	private void assertProblemContent(ApiResponse response) {
		assertThat(response).isNotNull();
		assertThat(response.content()).hasSize(1);
		assertThat(response.content()[0].mediaType()).isEqualTo("application/problem+json");
		assertThat(response.content()[0].schema().implementation()).isEqualTo(ProblemDetail.class);
	}

	private void assertSuccessContent(ApiResponse response, Class<?> successType) {
		assertThat(response).isNotNull();
		assertThat(response.content()).hasSize(1);
		assertThat(response.content()[0].mediaType()).isEqualTo("application/json");
		assertThat(response.content()[0].schema().implementation()).isEqualTo(successType);
	}
}
