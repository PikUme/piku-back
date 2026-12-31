package com.pikume.back.security.adapter.in.scheduler;

import com.pikume.back.user.auth.application.port.in.ExpireRefreshSessionsUseCase;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class RefreshSessionCleanupScheduler {
	private final ExpireRefreshSessionsUseCase sessions;

	@Scheduled(fixedDelay = 3600000)
	void cleanExpiredSessions() {
		sessions.deleteExpiredSessions();
	}
}
