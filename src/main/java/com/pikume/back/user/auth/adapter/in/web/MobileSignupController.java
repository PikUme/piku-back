package com.pikume.back.user.auth.adapter.in.web;

import com.pikume.back.global.dto.MessageResponse;
import com.pikume.back.global.error.ValidationProblemDetail;
import com.pikume.back.security.adapter.in.web.AuthUserResponseMapper;
import com.pikume.back.security.adapter.in.web.AuthWebConstants;
import com.pikume.back.security.adapter.in.web.dto.response.MobileLoginResponse;
import com.pikume.back.security.adapter.in.web.dto.response.MobileTokenBundle;
import com.pikume.back.security.config.UserTokenSettings;
import com.pikume.back.user.auth.adapter.in.web.dto.request.SignupRequest;
import com.pikume.back.user.auth.application.dto.SignUpCommand;
import com.pikume.back.user.auth.application.port.in.SignUpWithSessionUseCase;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Slf4j
@Tag(name = "Mobile Auth", description = "모바일 인증 API")
@RestController
@RequestMapping("/api/mobile/auth")
@RequiredArgsConstructor
public class MobileSignupController {

	private final SignUpWithSessionUseCase signUpWithSessionUseCase;
	private final AuthUserResponseMapper authUserResponseMapper;

	@Operation(summary = "모바일 회원가입", description = "가입 전에 인증된 이메일로 닉네임을 예약해야 합니다. 가입 후 Device-Id가 있으면 사용자와 토큰을 반환합니다. 세션 발급 실패 또는 Device-Id 누락 시 가입 성공 메시지만 반환합니다.", parameters = @Parameter(name = AuthWebConstants.DEVICE_ID_HEADER, in = ParameterIn.HEADER,
			description = "로그인 기기 ID. 공백만 입력할 수 없으며 최대 255자입니다.",
			schema = @Schema(type = "string", minLength = 1, maxLength = 255, pattern = ".*\\S.*")))
	@ApiResponses(value = {
			@ApiResponse(responseCode = "201", description = "회원가입 성공", content = @Content(
					mediaType = "application/json", schema = @Schema(anyOf = {MobileLoginResponse.class, MessageResponse.class}), examples = {
						@ExampleObject(name = "세션 발급 성공", value = """
								{"message":"회원가입 성공","user":{"id":"user-1","nickname":"닉네임","avatarUrl":null},"tokens":{"tokenType":"Bearer","accessToken":"access-token","refreshToken":"refresh-token","accessTokenExpiresIn":1800,"refreshTokenExpiresIn":604800}}
								"""),
						@ExampleObject(name = "가입 후 세션 발급 실패", value = """
								{"message":"회원가입 성공"}
								""")
					})),
			@ApiResponse(responseCode = "400", description = "잘못된 요청", content = @Content(
					mediaType = "application/problem+json", schema = @Schema(implementation = ValidationProblemDetail.class))),
			@ApiResponse(responseCode = "409", description = "중복 가입 정보 또는 닉네임 중복 재확인 필요", content = @Content(
					mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class))),
			@ApiResponse(responseCode = "503", description = "닉네임 예약 저장소를 사용할 수 없음", content = @Content(
					mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
	})
	@io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
			content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = SignupRequest.class),
					examples = @ExampleObject(name = "이메일 회원가입", value = """
							{"email":"user@example.com","password":"Example123!","nickname":"닉네임","fixedCharacterId":1,
							 "emailVerificationToken":"verification-token","agreements":{"terms":true,"privacy":true}}
							""")))
	@PostMapping("/signup")
	public ResponseEntity<?> signup(@Valid @RequestBody SignupRequest dto,
			@RequestHeader(value = AuthWebConstants.DEVICE_ID_HEADER, required = false) String deviceId) {
		var session = signUpWithSessionUseCase.signUp(new SignUpCommand(
				dto.getEmail(), dto.getPassword(), dto.getNickname(), dto.getFixedCharacterId(),
				dto.getEmailVerificationToken(), dto.termsAccepted(), dto.privacyAccepted()), deviceId);
		try {
			if (session.isPresent()) {
				var result = session.get();
				return ResponseEntity.status(HttpStatus.CREATED).body(new MobileLoginResponse(
						"회원가입 성공", authUserResponseMapper.toDisplayUserInfo(result.userInfo()),
						new MobileTokenBundle("Bearer", result.accessToken(), result.refreshToken(),
							UserTokenSettings.ACCESS_TOKEN_EXPIRATION_MILLIS / 1000L,
							UserTokenSettings.REFRESH_TOKEN_EXPIRATION_MILLIS / 1000L)));
			}
		} catch (RuntimeException exception) {
			log.error("event=signup_response outcome=failed stage=response_mapping errorType={}",
					exception.getClass().getSimpleName());
		}
		return ResponseEntity.status(HttpStatus.CREATED).body(new MessageResponse("회원가입 성공"));
	}

}
