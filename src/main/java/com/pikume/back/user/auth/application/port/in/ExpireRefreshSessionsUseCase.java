package com.pikume.back.user.auth.application.port.in;

public interface ExpireRefreshSessionsUseCase {
	void deleteExpiredSessions();
}
