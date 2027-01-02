package com.pikume.back.user.auth.adapter.in.web;

import com.pikume.back.security.adapter.in.web.AuthUserResponseMapper;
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
			new MobileSignupController(signup, mapper)).build();
	private static final String BODY = """
			{"email":"user@example.com","password":"password","nickname":"nickname","fixedCharacterId":1,
			"emailVerificationToken":"proof","agreements":{"terms":true,"privacy":true}}
			""";
	private final LoginResult.UserInfo user = new LoginResult.UserInfo("user-1", "nickname", null);

	private void successfulSession() {
		given(signup.signUp(any(SignUpCommand.class), eq("Phone"))).willReturn(Optional.of(new LoginResult("access", "refresh", user)));
		given(mapper.toDisplayUserInfo(user)).willReturn(new UserInfo("user-1", "nickname", null));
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
				.andExpect(jsonPath("$.tokens").doesNotExist());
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
				.andExpect(jsonPath("$.tokens.refreshTokenExpiresIn").isNumber());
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
	void bothRoutesRejectInvalidAgreementBeforeSignup() throws Exception {
		for (String path : new String[]{"/api/auth/signup", "/api/mobile/auth/signup"}) {
			mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
					.content(BODY.replace("true", "\"true\"")))
					.andExpect(status().isBadRequest());
		}
		then(signup).shouldHaveNoInteractions();
	}
}
