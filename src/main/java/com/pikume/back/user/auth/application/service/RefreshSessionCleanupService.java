package com.pikume.back.user.auth.application.service;

import com.pikume.back.user.auth.application.port.in.ExpireRefreshSessionsUseCase;
import com.pikume.back.user.auth.application.port.out.RefreshSessionPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
class RefreshSessionCleanupService implements ExpireRefreshSessionsUseCase {
	private final RefreshSessionPort sessions;

	@Override
	@Transactional
	public void deleteExpiredSessions() {
		sessions.deleteExpiredSessions();
	}
}
