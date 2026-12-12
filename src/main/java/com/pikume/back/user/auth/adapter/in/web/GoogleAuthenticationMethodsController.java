package com.pikume.back.user.auth.adapter.in.web;

import com.pikume.back.security.principal.UserPrincipal;
import com.pikume.back.user.auth.adapter.in.web.dto.response.GoogleAuthenticationMethodsResponse;
import com.pikume.back.user.auth.application.dto.AuthenticationMethodsResult;
import com.pikume.back.user.auth.application.port.in.QueryAuthenticationMethodsUseCase;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/users/me/auth")
@RequiredArgsConstructor
@SecurityRequirement(name = "JWT")
public class GoogleAuthenticationMethodsController {

	private final QueryAuthenticationMethodsUseCase queryAuthenticationMethodsUseCase;

	@Operation(summary = "인증 수단 조회", description = "현재 회원의 서비스 이메일, 비밀번호 설정 여부와 Google 연동 정보를 반환합니다.")
	@ApiResponses({
			@ApiResponse(responseCode = "200", description = "인증 수단 조회",
					content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
							schema = @Schema(implementation = GoogleAuthenticationMethodsResponse.class))),
			@ApiResponse(responseCode = "401", description = "로그인이 필요함",
					content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
							schema = @Schema(implementation = GoogleAuthProblemDetailSchema.class))),
			@ApiResponse(responseCode = "409", description = "가입 마무리가 필요함 (ONBOARDING_REQUIRED)",
					content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
							schema = @Schema(implementation = GoogleAuthProblemDetailSchema.class),
							examples = @ExampleObject(name = "onboardingRequired",
								value = "{\"type\":\"https://api.pikume.com/problems/user/onboarding-required\",\"title\":\"Conflict\",\"status\":409,\"detail\":\"가입 마무리를 완료한 뒤 이용해 주세요.\",\"instance\":\"/api/users/me/auth/methods\",\"code\":\"ONBOARDING_REQUIRED\"}"))),
			@ApiResponse(responseCode = "404", description = "인증된 회원을 찾을 수 없음",
					content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
							schema = @Schema(implementation = GoogleAuthProblemDetailSchema.class))),
			@ApiResponse(responseCode = "503", description = "Google 인증 저장소를 일시적으로 사용할 수 없음",
					headers = @Header(name = HttpHeaders.RETRY_AFTER, description = "재시도 전 대기 시간(초)",
							schema = @Schema(type = "string", example = "3")),
					content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
							schema = @Schema(implementation = GoogleAuthProblemDetailSchema.class)))
	})
	@GetMapping("/methods")
	public ResponseEntity<GoogleAuthenticationMethodsResponse> getAuthenticationMethods(
			@AuthenticationPrincipal UserPrincipal user) {
		AuthenticationMethodsResult result = queryAuthenticationMethodsUseCase.queryAuthenticationMethods(user.getId());
		return ResponseEntity.ok(GoogleAuthenticationMethodsResponse.from(result));
	}
}
