package com.pikume.back.user.auth.application.service;

import com.pikume.back.user.application.port.in.QueryUserIdentityUseCase;
import com.pikume.back.user.application.dto.UserIdentityView;
import com.pikume.back.user.auth.application.dto.LoginCommand;
import com.pikume.back.user.auth.application.dto.LoginResult;
import com.pikume.back.user.auth.application.exception.InvalidCredentialsException;
import com.pikume.back.user.auth.application.port.in.LoginUseCase;
import com.pikume.back.user.auth.application.port.out.AuthenticationTokenPort;
import com.pikume.back.user.auth.application.port.out.PasswordProtectionPort;
import com.pikume.back.user.auth.application.port.out.RefreshSessionPort;
import com.pikume.back.user.domain.exception.InvalidEmailException;
import com.pikume.back.user.domain.vo.Email;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
@RequiredArgsConstructor
@Slf4j
class UserLoginService implements LoginUseCase {

	private final QueryUserIdentityUseCase queryUserIdentityUseCase;
	private final PasswordProtectionPort passwordProtectionPort;
	private final AuthenticationTokenPort authenticationTokenPort;
	private final RefreshSessionPort refreshSessionPort;

	@Override
	public LoginResult login(LoginCommand command) {
		if (!StringUtils.hasText(command.deviceId()) || command.deviceId().length() > 255) throw new InvalidCredentialsException();
		validateEmail(command.email());
		var user = queryUserIdentityUseCase.queryUserIdentityByEmail(command.email())
				.orElseThrow(InvalidCredentialsException::new);
		if (!passwordProtectionPort.matches(command.password(), user.passwordHash())) {
			throw new InvalidCredentialsException();
		}
		return issue(user, command.deviceId());
	}

	LoginResult issue(UserIdentityView user, String deviceId) {
		String sessionId = java.util.UUID.randomUUID().toString();
		String refreshToken = authenticationTokenPort.generateRefreshToken();
		String accessToken = authenticationTokenPort.generateAccessToken(user.id(), sessionId);
		refreshSessionPort.startSession(user.id(), deviceId, sessionId, refreshToken);
		log.info("event=login_completed outcome=success userId={}", user.id());
		return new LoginResult(accessToken, refreshToken,
				new LoginResult.UserInfo(user.id(), user.nickname(), user.avatarReference()));
	}

	private void validateEmail(String email) {
		try {
			new Email(email);
		} catch (InvalidEmailException exception) {
			throw new InvalidCredentialsException();
		}
	}
}
