package com.pikume.back.user.auth.application.service;

import com.pikume.back.user.application.dto.UserIdentityView;
import com.pikume.back.user.application.port.in.QueryUserIdentityUseCase;
import com.pikume.back.user.auth.application.dto.SignUpCommand;
import com.pikume.back.user.auth.application.port.in.SignUpUseCase;
import com.pikume.back.user.auth.application.port.out.AuthenticationTokenPort;
import com.pikume.back.user.auth.application.port.out.PasswordProtectionPort;
import com.pikume.back.user.auth.application.port.out.RefreshSessionPort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.BDDMockito.willThrow;

@DisplayName("가입 직후 로그인 세션")
class SignupSessionServiceTest {
	private final SignUpUseCase signup = mock(SignUpUseCase.class);
	private final QueryUserIdentityUseCase users = mock(QueryUserIdentityUseCase.class);
	private final AuthenticationTokenPort tokens = mock(AuthenticationTokenPort.class);
	private final RefreshSessionPort sessions = mock(RefreshSessionPort.class);
	private final UserLoginService login = new UserLoginService(users, mock(PasswordProtectionPort.class), tokens, sessions);
	private final SignupSessionService service = new SignupSessionService(signup, users, login);
	private final SignUpCommand command = new SignUpCommand("user@example.com", "Example123!", "nickname", 1L, "proof", true, true);

	@Test
	void issuesTheSameDeviceSessionAsLoginAfterSignup() {
		given(signup.signUp(command)).willReturn("user-1");
		given(users.queryUserIdentityById("user-1")).willReturn(Optional.of(
				new UserIdentityView("user-1", "hash", "nickname", null)));
		given(tokens.generateRefreshToken()).willReturn("refresh");
		given(tokens.generateAccessToken(eq("user-1"), anyString())).willReturn("access");

		var result = service.signUp(command, "Phone").orElseThrow();

		assertThat(result.accessToken()).isEqualTo("access");
		assertThat(result.refreshToken()).isEqualTo("refresh");
		assertThat(result.userInfo().id()).isEqualTo("user-1");
		ArgumentCaptor<String> sessionId = ArgumentCaptor.forClass(String.class);
		then(sessions).should().startSession(eq("user-1"), eq("Phone"), sessionId.capture(), eq("refresh"));
		assertThat(sessionId.getValue()).isNotBlank();
		then(tokens).should().generateAccessToken("user-1", sessionId.getValue());
	}

	@Test
	void mismatchedIdentityDoesNotIssueCredentials() {
		given(signup.signUp(command)).willReturn("user-1");
		given(users.queryUserIdentityById("user-1")).willReturn(Optional.of(
				new UserIdentityView("user-2", "hash", "nickname", null)));

		assertThat(service.signUp(command, "Phone")).isEmpty();
		then(tokens).shouldHaveNoInteractions();
		then(sessions).shouldHaveNoInteractions();
	}

	@Test
	void failedSignupNeverIssuesTokens() {
		given(signup.signUp(command)).willThrow(new IllegalStateException());

		assertThatThrownBy(() -> service.signUp(command, "Phone")).isInstanceOf(IllegalStateException.class);
		then(users).shouldHaveNoInteractions();
		then(tokens).shouldHaveNoInteractions();
		then(sessions).shouldHaveNoInteractions();
	}

	@Test
	void sessionFailureKeepsSignupSuccessfulWithoutCredentials() {
		given(signup.signUp(command)).willReturn("user-1");
		given(users.queryUserIdentityById("user-1")).willReturn(Optional.of(
				new UserIdentityView("user-1", "hash", "nickname", null)));
		given(tokens.generateRefreshToken()).willThrow(new IllegalStateException());

		assertThat(service.signUp(command, "Phone")).isEmpty();
		then(sessions).shouldHaveNoInteractions();
	}

	@Test
	void sessionStoreFailureDoesNotReturnCredentials() {
		given(signup.signUp(command)).willReturn("user-1");
		given(users.queryUserIdentityById("user-1")).willReturn(Optional.of(
				new UserIdentityView("user-1", "hash", "nickname", null)));
		given(tokens.generateRefreshToken()).willReturn("refresh");
		given(tokens.generateAccessToken(eq("user-1"), anyString())).willReturn("access");
		willThrow(new IllegalStateException()).given(sessions).startSession(eq("user-1"), eq("Phone"), anyString(), eq("refresh"));

		assertThat(service.signUp(command, "Phone")).isEmpty();
	}

	@Test
	void accessTokenFailureDoesNotStartSession() {
		given(signup.signUp(command)).willReturn("user-1");
		given(users.queryUserIdentityById("user-1")).willReturn(Optional.of(
				new UserIdentityView("user-1", "hash", "nickname", null)));
		given(tokens.generateRefreshToken()).willReturn("refresh");
		given(tokens.generateAccessToken(eq("user-1"), anyString())).willThrow(new IllegalStateException());

		assertThat(service.signUp(command, "Phone")).isEmpty();
		then(sessions).shouldHaveNoInteractions();
	}

	@Test
	void missingOrInvalidDeviceKeepsSignupSuccessfulWithoutCredentials() {
		given(signup.signUp(command)).willReturn("user-1");

		assertThat(service.signUp(command, null)).isEmpty();
		assertThat(service.signUp(command, " ")).isEmpty();
		assertThat(service.signUp(command, "x".repeat(256))).isEmpty();
		then(users).shouldHaveNoInteractions();
		then(tokens).shouldHaveNoInteractions();
		then(sessions).shouldHaveNoInteractions();
	}
}
