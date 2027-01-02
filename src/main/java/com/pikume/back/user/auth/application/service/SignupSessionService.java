package com.pikume.back.user.auth.application.service;

import com.pikume.back.user.application.port.in.QueryUserIdentityUseCase;
import com.pikume.back.user.auth.application.dto.LoginResult;
import com.pikume.back.user.auth.application.dto.SignUpCommand;
import com.pikume.back.user.auth.application.port.in.SignUpUseCase;
import com.pikume.back.user.auth.application.port.in.SignUpWithSessionUseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
class SignupSessionService implements SignUpWithSessionUseCase {

	private final SignUpUseCase signUpUseCase;
	private final QueryUserIdentityUseCase queryUserIdentityUseCase;
	private final UserLoginService userLoginService;

	@Override
	public Optional<LoginResult> signUp(SignUpCommand command, String deviceId) {
		String userId = signUpUseCase.signUp(command);
		if (deviceId == null || deviceId.isBlank() || deviceId.length() > 255) {
			return Optional.empty();
		}
		String stage = "identity";
		try {
			var user = queryUserIdentityUseCase.queryUserIdentityById(userId)
					.orElseThrow(() -> new IllegalStateException("New user identity not found"));
			if (!userId.equals(user.id())) throw new IllegalStateException("New user identity mismatch");
			stage = "session";
			return Optional.of(userLoginService.issue(user, deviceId));
		} catch (RuntimeException exception) {
			log.error("event=signup_session outcome=failed stage={} userId={} errorType={}",
					stage, userId, exception.getClass().getSimpleName());
			return Optional.empty();
		}
	}
}
