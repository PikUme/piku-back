package com.pikume.back.user.auth.adapter.in.web;

import com.pikume.back.security.adapter.in.web.AuthUserResponseMapper;
import com.pikume.back.global.error.ProblemDetailFactory;
import com.pikume.back.global.exception.GlobalExceptionHandler;
import com.pikume.back.user.adapter.in.web.NicknameReservationExceptionHandler;
import com.pikume.back.user.application.exception.NicknameReservationRequiredException;
import com.pikume.back.security.adapter.in.web.dto.response.UserInfo;
import com.pikume.back.user.auth.application.dto.LoginResult;
import com.pikume.back.user.auth.application.dto.SignUpCommand;
import com.pikume.back.user.auth.application.port.in.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class SignupSessionControllerTest {
	private final SignUpWithSessionUseCase signup = mock(SignUpWithSessionUseCase.class);
	private final AuthUserResponseMapper mapper = mock(AuthUserResponseMapper.class);
	private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
			new AuthController(signup, mapper, mock(VerifyEmailUseCase.class), mock(EmailVerificationUseCase.class),
					mock(ResetPasswordUseCase.class), mock(QueryAllowedEmailUseCase.class)),
			new MobileSignupController(signup, mapper))
			.setControllerAdvice(new NicknameReservationExceptionHandler(new ProblemDetailFactory()),
					new GlobalExceptionHandler(Optional.empty(), new ProblemDetailFactory())).build();
	private static final String BODY = """
			{"email":"user@example.com","password":"Example123!","nickname":"nickname","fixedCharacterId":1,
			"emailVerificationToken":"proof","agreements":{"terms":true,"privacy":true}}
			""";
	private final LoginResult.UserInfo user = new LoginResult.UserInfo("user-1", "nickname", null);

	private void successfulSession() {
		given(signup.signUp(any(SignUpCommand.class), eq("Phone"))).willReturn(Optional.of(new LoginResult("access", "refresh", user)));
		given(mapper.toDisplayUserInfo(user)).willReturn(new UserInfo("user-1", "nickname", null));
	}

	private void verifySubmittedCommand() {
		then(signup).should().signUp(argThat(command -> command.email().equals("user@example.com")
				&& command.password().equals("Example123!") && command.nickname().equals("nickname")
				&& command.fixedCharacterId().equals(1L) && command.emailVerificationToken().equals("proof")
				&& command.termsAccepted() && command.privacyAccepted()), eq("Phone"));
	}

	@Test
	void webReturnsBearerAndProtectedCookie() throws Exception {
		successfulSession();
		mvc.perform(post("/api/auth/signup").header("Device-Id", "Phone").contentType(MediaType.APPLICATION_JSON).content(BODY))
				.andExpect(status().isCreated())
				.andExpect(header().string("Authorization", "Bearer access"))
				.andExpect(header().string("Set-Cookie", containsString("rn=refresh")))
				.andExpect(header().string("Set-Cookie", containsString("HttpOnly")))
				.andExpect(header().string("Set-Cookie", containsString("Secure")))
				.andExpect(header().string("Set-Cookie", containsString("SameSite=Lax")))
				.andExpect(jsonPath("$.user.id").value("user-1"))
				.andExpect(jsonPath("$.tokens").doesNotExist())
				.andExpect(jsonPath("$.message").value("회원가입 성공"));
		verifySubmittedCommand();
	}

	@Test
	void mobileReturnsLoginTokenBundle() throws Exception {
		successfulSession();
		mvc.perform(post("/api/mobile/auth/signup").header("Device-Id", "Phone").contentType(MediaType.APPLICATION_JSON).content(BODY))
				.andExpect(status().isCreated())
				.andExpect(header().doesNotExist("Set-Cookie"))
				.andExpect(jsonPath("$.user.id").value("user-1"))
				.andExpect(jsonPath("$.tokens.tokenType").value("Bearer"))
				.andExpect(jsonPath("$.tokens.accessToken").value("access"))
				.andExpect(jsonPath("$.tokens.refreshToken").value("refresh"))
				.andExpect(jsonPath("$.tokens.accessTokenExpiresIn").isNumber())
				.andExpect(jsonPath("$.tokens.refreshTokenExpiresIn").isNumber())
				.andExpect(jsonPath("$.message").value("회원가입 성공"));
		verifySubmittedCommand();
	}

	@Test
	void bothRoutesReturnOnlyMessageWhenSessionUnavailable() throws Exception {
		given(signup.signUp(any(SignUpCommand.class), eq("Phone"))).willReturn(Optional.empty());
		for (String path : new String[]{"/api/auth/signup", "/api/mobile/auth/signup"}) {
			mvc.perform(post(path).header("Device-Id", "Phone").contentType(MediaType.APPLICATION_JSON).content(BODY))
					.andExpect(status().isCreated()).andExpect(jsonPath("$.message").value("회원가입 성공"))
					.andExpect(jsonPath("$.user").doesNotExist()).andExpect(jsonPath("$.tokens").doesNotExist())
					.andExpect(header().doesNotExist("Authorization")).andExpect(header().doesNotExist("Set-Cookie"));
		}
	}

	@Test
	void bothRoutesReturnProblemWhenReservationIsRequired() throws Exception {
		given(signup.signUp(any(SignUpCommand.class), eq("Phone"))).willThrow(new NicknameReservationRequiredException());
		for (String path : new String[]{"/api/auth/signup", "/api/mobile/auth/signup"}) {
			mvc.perform(post(path).header("Device-Id", "Phone").contentType(MediaType.APPLICATION_JSON).content(BODY))
					.andExpect(status().isConflict())
					.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
					.andExpect(jsonPath("$.status").value(409))
					.andExpect(jsonPath("$.detail").value("닉네임 중복을 다시 확인해 주세요."))
					.andExpect(jsonPath("$.type").value("https://api.pikume.com/problems/user/nickname-reservation-required"))
					.andExpect(jsonPath("$.instance").value(path))
					.andExpect(jsonPath("$.code").value("NICKNAME_RESERVATION_REQUIRED"))
					.andExpect(header().doesNotExist("Authorization")).andExpect(header().doesNotExist("Set-Cookie"))
					.andExpect(jsonPath("$.tokens").doesNotExist());
		}
	}

	@Test
	void bothRoutesRejectInvalidAgreementBeforeSignup() throws Exception {
		for (String path : new String[]{"/api/auth/signup", "/api/mobile/auth/signup"}) {
			mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
					.content(BODY.replace("true", "\"true\"")))
					.andExpect(status().isBadRequest())
					.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
					.andExpect(jsonPath("$.status").value(400))
					.andExpect(jsonPath("$.detail").value("요청 값이 올바르지 않습니다."))
					.andExpect(jsonPath("$.type").value("https://api.pikume.com/problems/validation/invalid-request"))
					.andExpect(jsonPath("$.instance").value(path))
					.andExpect(jsonPath("$.fieldErrors['agreements.terms']").value("이용약관에 동의해 주세요."))
					.andExpect(jsonPath("$.fieldErrors['agreements.privacy']").value("개인정보 처리방침에 동의해 주세요."))
					.andExpect(header().doesNotExist("Authorization")).andExpect(header().doesNotExist("Set-Cookie"))
					.andExpect(jsonPath("$.tokens").doesNotExist());
		}
		then(signup).shouldHaveNoInteractions();
	}
}
