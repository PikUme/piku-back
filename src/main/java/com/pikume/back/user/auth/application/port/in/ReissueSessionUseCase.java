package com.pikume.back.user.auth.application.port.in;

import com.pikume.back.user.auth.application.dto.ReissueSessionResult;

public interface ReissueSessionUseCase {
	ReissueSessionResult reissueSession(String refreshToken);
}
