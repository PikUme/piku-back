package com.pikume.back.user.auth.adapter.in.web;

import com.pikume.back.user.auth.adapter.in.web.dto.request.GoogleLoginAuthenticationAttemptRequest;
import com.pikume.back.user.auth.adapter.in.web.dto.request.GoogleAuthenticationCancelRequest;
import com.pikume.back.user.auth.adapter.in.web.dto.request.GoogleAuthenticationProofRequest;
import com.pikume.back.user.auth.adapter.in.web.dto.response.GoogleAuthenticationAttemptResponse;
import com.pikume.back.user.auth.adapter.in.web.dto.response.GoogleAuthenticationProofResponse;
import com.pikume.back.global.error.ValidationProblemDetail;
import com.pikume.back.user.auth.application.exception.GoogleAuthException;
import com.pikume.back.user.auth.application.port.in.CancelGoogleAuthenticationAttemptUseCase;
import com.pikume.back.user.auth.application.port.in.ExchangeGoogleAuthenticationProofUseCase;
import com.pikume.back.user.auth.application.port.in.HandleGoogleAuthenticationCallbackUseCase;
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
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth/google")
@RequiredArgsConstructor
@SecurityRequirements
@ApiResponse(responseCode = "503", description = "Google 인증을 일시적으로 사용할 수 없음",
		headers = @Header(name = HttpHeaders.RETRY_AFTER, description = "재시도 전 대기 시간(초)",
				schema = @Schema(type = "string", example = "3")),
		content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
				schema = @Schema(implementation = GoogleAuthProblemDetailSchema.class)))
public class GoogleAuthenticationController {

	private final StartGoogleAuthenticationAttemptUseCase startUseCase;
	private final HandleGoogleAuthenticationCallbackUseCase callbackUseCase;
	private final ExchangeGoogleAuthenticationProofUseCase proofUseCase;
	private final CancelGoogleAuthenticationAttemptUseCase cancelUseCase;

	@Operation(summary = "Google 로그인 인증 시도 시작", description = "Google OIDC 중개 로그인 절차를 시작합니다.")
	@ApiResponses({
			@ApiResponse(responseCode = "200", description = "인증 시도 생성",
					content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
							schema = @Schema(implementation = GoogleAuthenticationAttemptResponse.class))),
			@ApiResponse(responseCode = "400", description = "잘못된 요청",
					content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
							schema = @Schema(allOf = {ValidationProblemDetail.class, GoogleAuthProblemDetailSchema.class}))),
			@ApiResponse(responseCode = "409", description = "인증 시도 상태 충돌 (GOOGLE_AUTH_STATE_CONFLICT)",
					content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
							schema = @Schema(implementation = GoogleAuthProblemDetailSchema.class),
							examples = @ExampleObject(name = "googleAuthStateConflict", value = "{\"type\":\"https://api.pikume.com/problems/google/state-conflict\",\"title\":\"Conflict\",\"status\":409,\"detail\":\"Google 인증 시도를 계속할 수 없습니다. 다시 시작해 주세요.\",\"instance\":\"/api/auth/google/attempts\",\"code\":\"GOOGLE_AUTH_STATE_CONFLICT\"}"))),
	})
	@PostMapping("/attempts")
	public ResponseEntity<GoogleAuthenticationAttemptResponse> startLogin(
			@Valid @RequestBody GoogleLoginAuthenticationAttemptRequest request) {
		GoogleAuthenticationPurpose purpose;
		GoogleAuthenticationClient client;
		try {
			purpose = GoogleAuthenticationPurpose.valueOf(request.purpose());
			client = GoogleAuthenticationClient.valueOf(request.client());
		} catch (IllegalArgumentException exception) {
			throw GoogleAuthException.invalidRequest();
		}
		if (purpose != GoogleAuthenticationPurpose.LOGIN) throw GoogleAuthException.invalidRequest();
		var result = startUseCase.start(purpose, client,
				request.codeChallenge(), request.state(), null);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
				GoogleAuthenticationAttemptResponse.from(result));
	}

	@Operation(hidden = true)
	@RequestMapping(value = "/callback", method = RequestMethod.HEAD)
	public ResponseEntity<Void> callbackHead() {
		return ResponseEntity.ok()
				.cacheControl(CacheControl.noStore())
				.header("Referrer-Policy", "no-referrer")
				.build();
	}

	@Operation(summary = "Google 인증 callback", description = "검증한 Google 인증 결과를 허용된 앱 callback으로 전달합니다.")
	@ApiResponses({
			@ApiResponse(responseCode = "302", description = "앱 callback으로 이동",
					headers = @Header(name = HttpHeaders.LOCATION, description = "허용된 앱 callback URI",
							schema = @Schema(type = "string", format = "uri-reference"))),
			@ApiResponse(responseCode = "400", description = "잘못된 callback 요청; text/html에는 재시작 안내를 반환합니다.",
					content = {
							@Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
									schema = @Schema(implementation = GoogleAuthProblemDetailSchema.class)),
							@Content(mediaType = MediaType.TEXT_HTML_VALUE,
									schema = @Schema(type = "string", description = "고정된 인증 재시작 안내 HTML"))
					}),
	})
	@GetMapping("/callback")
	public ResponseEntity<Void> callback(
			@RequestParam(required = false) String state,
			@RequestParam(required = false) String code,
			@RequestParam(required = false) String error) {
		var location = callbackUseCase.handle(state, code, error);
		return ResponseEntity.status(302)
				.location(location)
				.cacheControl(CacheControl.noStore())
				.header("Referrer-Policy", "no-referrer")
				.build();
	}

	@Operation(summary = "Google 로그인 증거 교환", description = "로그인 시도의 완료 코드를 일회용 Google 인증 증거로 교환합니다.")
	@ApiResponses({
			@ApiResponse(responseCode = "200", description = "인증 증거 교환",
					content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
							schema = @Schema(implementation = GoogleAuthenticationProofResponse.class))),
			@ApiResponse(responseCode = "400", description = "잘못된 요청",
					content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
							schema = @Schema(allOf = {ValidationProblemDetail.class, GoogleAuthProblemDetailSchema.class}))),
			@ApiResponse(responseCode = "401", description = "인증 증거가 유효하지 않음",
					content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
							schema = @Schema(implementation = GoogleAuthProblemDetailSchema.class))),
	})
	@PostMapping("/proofs")
	public ResponseEntity<GoogleAuthenticationProofResponse> exchangeLoginProof(
			@Valid @RequestBody GoogleAuthenticationProofRequest request) {
		var proof = proofUseCase.exchange(
				request.attemptId(), request.completionCode(), request.verifier(),
				GoogleAuthenticationPurpose.LOGIN, null);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
				GoogleAuthenticationProofResponse.from(proof));
	}

	@Operation(summary = "Google 인증 시도 취소", description = "원래 verifier로 Google 로그인 시도를 취소합니다.")
	@ApiResponses({
			@ApiResponse(responseCode = "204", description = "인증 시도 취소"),
			@ApiResponse(responseCode = "400", description = "잘못된 취소 요청",
					content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
							schema = @Schema(allOf = {ValidationProblemDetail.class, GoogleAuthProblemDetailSchema.class}))),
			@ApiResponse(responseCode = "401", description = "취소 verifier가 유효하지 않음",
					content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
							schema = @Schema(implementation = GoogleAuthProblemDetailSchema.class))),
			@ApiResponse(responseCode = "409", description = "인증 시도 상태 충돌 (GOOGLE_AUTH_STATE_CONFLICT)",
					content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
							schema = @Schema(implementation = GoogleAuthProblemDetailSchema.class),
							examples = @ExampleObject(name = "googleAuthStateConflict", value = "{\"type\":\"https://api.pikume.com/problems/google/state-conflict\",\"title\":\"Conflict\",\"status\":409,\"detail\":\"Google 인증 시도를 계속할 수 없습니다. 다시 시작해 주세요.\",\"instance\":\"/api/auth/google/attempts/00000000-0000-0000-0000-000000000001/cancel\",\"code\":\"GOOGLE_AUTH_STATE_CONFLICT\"}"))),
	})
	@PostMapping("/attempts/{attemptId}/cancel")
	public ResponseEntity<Void> cancel(
			@PathVariable String attemptId,
			@Valid @RequestBody GoogleAuthenticationCancelRequest request) {
		cancelUseCase.cancel(attemptId, request.verifier());
		return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
	}
}
