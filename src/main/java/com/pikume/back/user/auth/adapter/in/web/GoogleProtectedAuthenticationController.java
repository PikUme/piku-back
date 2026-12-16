package com.pikume.back.user.auth.adapter.in.web;

import com.pikume.back.security.principal.UserPrincipal;
import com.pikume.back.user.auth.adapter.in.web.dto.request.GoogleProtectedAuthenticationAttemptRequest;
import com.pikume.back.user.auth.adapter.in.web.dto.request.GoogleAuthenticationProofRequest;
import com.pikume.back.user.auth.adapter.in.web.dto.response.GoogleAuthenticationAttemptResponse;
import com.pikume.back.user.auth.adapter.in.web.dto.response.GoogleAuthenticationProofResponse;
import com.pikume.back.user.auth.application.exception.GoogleAuthException;
import com.pikume.back.user.auth.application.port.in.ExchangeGoogleAuthenticationProofUseCase;
import com.pikume.back.user.auth.application.port.in.StartGoogleAuthenticationAttemptUseCase;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationClient;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationPurpose;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/users/me/auth/google")
@RequiredArgsConstructor
@SecurityRequirement(name = "JWT")
@ApiResponse(responseCode = "503", description = "Google 인증을 일시적으로 사용할 수 없음",
		headers = @Header(name = HttpHeaders.RETRY_AFTER, description = "재시도 전 대기 시간(초)",
				schema = @Schema(type = "string", example = "3")),
		content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
				schema = @Schema(implementation = GoogleAuthProblemDetailSchema.class)))
public class GoogleProtectedAuthenticationController {

	private final StartGoogleAuthenticationAttemptUseCase startUseCase;
	private final ExchangeGoogleAuthenticationProofUseCase proofUseCase;

	@Operation(summary = "보호된 Google 인증 시도 시작", description = "현재 회원에 결합된 Google 연동·최초 비밀번호 설정 인증을 시작합니다.")
	@ApiResponses({
			@ApiResponse(responseCode = "200", description = "인증 시도 생성",
					content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
							schema = @Schema(implementation = GoogleAuthenticationAttemptResponse.class))),
			@ApiResponse(responseCode = "400", description = "잘못된 요청",
					content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
							schema = @Schema(implementation = GoogleAuthProblemDetailSchema.class))),
			@ApiResponse(responseCode = "401", description = "로그인이 필요하거나 인증 정보가 유효하지 않음",
					content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
							schema = @Schema(implementation = GoogleAuthProblemDetailSchema.class))),
			@ApiResponse(responseCode = "409",
					description = "가입 마무리가 필요하면 ONBOARDING_REQUIRED, 인증 시도 상태 충돌이면 GOOGLE_AUTH_STATE_CONFLICT",
					content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
							schema = @Schema(implementation = GoogleAuthProblemDetailSchema.class),
							examples = {
							@ExampleObject(name = "onboardingRequired", value = "{\"type\":\"https://api.pikume.com/problems/user/onboarding-required\",\"title\":\"Conflict\",\"status\":409,\"detail\":\"가입 마무리를 완료한 뒤 이용해 주세요.\",\"instance\":\"/api/users/me/auth/google/attempts\",\"code\":\"ONBOARDING_REQUIRED\"}"),
							@ExampleObject(name = "googleAuthStateConflict", value = "{\"type\":\"https://api.pikume.com/problems/google/state-conflict\",\"title\":\"Conflict\",\"status\":409,\"detail\":\"Google 인증 시도를 계속할 수 없습니다. 다시 시작해 주세요.\",\"instance\":\"/api/users/me/auth/google/attempts\",\"code\":\"GOOGLE_AUTH_STATE_CONFLICT\"}")
						})),
	})
	@PostMapping("/attempts")
	public ResponseEntity<GoogleAuthenticationAttemptResponse> startProtectedAttempt(
			@Valid @RequestBody GoogleProtectedAuthenticationAttemptRequest request,
			@AuthenticationPrincipal UserPrincipal principal) {
		GoogleAuthenticationPurpose purpose;
		GoogleAuthenticationClient client;
		try {
			purpose = GoogleAuthenticationPurpose.valueOf(request.purpose());
			client = GoogleAuthenticationClient.valueOf(request.client());
		} catch (IllegalArgumentException exception) {
			throw GoogleAuthException.invalidRequest();
		}
		if (purpose == GoogleAuthenticationPurpose.LOGIN) throw GoogleAuthException.invalidRequest();
		var result = startUseCase.start(
				purpose, client, request.codeChallenge(), request.state(),
				principal.getId());
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
				GoogleAuthenticationAttemptResponse.from(result));
	}

	@Operation(summary = "보호된 Google 인증 증거 교환", description = "현재 회원에 결합된 인증 시도의 완료 코드를 Google 인증 증거로 교환합니다.")
	@ApiResponses({
			@ApiResponse(responseCode = "200", description = "인증 증거 교환",
					content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
							schema = @Schema(implementation = GoogleAuthenticationProofResponse.class))),
			@ApiResponse(responseCode = "400", description = "잘못된 요청",
					content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
							schema = @Schema(implementation = GoogleAuthProblemDetailSchema.class))),
			@ApiResponse(responseCode = "401", description = "로그인이 필요하거나 인증 증거가 유효하지 않음",
					content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
							schema = @Schema(implementation = GoogleAuthProblemDetailSchema.class))),
			@ApiResponse(responseCode = "409",
					description = "가입 마무리가 필요하면 ONBOARDING_REQUIRED, 인증 시도 상태 충돌이면 GOOGLE_AUTH_STATE_CONFLICT",
					content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
							schema = @Schema(implementation = GoogleAuthProblemDetailSchema.class),
							examples = {
							@ExampleObject(name = "onboardingRequired", value = "{\"type\":\"https://api.pikume.com/problems/user/onboarding-required\",\"title\":\"Conflict\",\"status\":409,\"detail\":\"가입 마무리를 완료한 뒤 이용해 주세요.\",\"instance\":\"/api/users/me/auth/google/proofs\",\"code\":\"ONBOARDING_REQUIRED\"}"),
							@ExampleObject(name = "googleAuthStateConflict", value = "{\"type\":\"https://api.pikume.com/problems/google/state-conflict\",\"title\":\"Conflict\",\"status\":409,\"detail\":\"Google 인증 시도를 계속할 수 없습니다. 다시 시작해 주세요.\",\"instance\":\"/api/users/me/auth/google/proofs\",\"code\":\"GOOGLE_AUTH_STATE_CONFLICT\"}")
						})),
	})
	@PostMapping("/proofs")
	public ResponseEntity<GoogleAuthenticationProofResponse> exchangeProtectedProof(
			@Valid @RequestBody GoogleAuthenticationProofRequest request,
			@AuthenticationPrincipal UserPrincipal principal) {
		var proof = proofUseCase.exchange(
				request.attemptId(), request.completionCode(), request.verifier(),
				null, principal.getId());
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
				GoogleAuthenticationProofResponse.from(proof));
	}
}
