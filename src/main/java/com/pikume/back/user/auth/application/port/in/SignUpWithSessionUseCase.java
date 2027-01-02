package com.pikume.back.user.auth.application.port.in;

import com.pikume.back.user.auth.application.dto.LoginResult;
import com.pikume.back.user.auth.application.dto.SignUpCommand;

import java.util.Optional;

public interface SignUpWithSessionUseCase {

	Optional<LoginResult> signUp(SignUpCommand command, String deviceId);
}
