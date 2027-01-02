package com.pikume.back.user.auth.application.port.in;

import com.pikume.back.user.auth.application.dto.SignUpCommand;

public interface SignUpUseCase {

	String signUp(SignUpCommand command);
}
