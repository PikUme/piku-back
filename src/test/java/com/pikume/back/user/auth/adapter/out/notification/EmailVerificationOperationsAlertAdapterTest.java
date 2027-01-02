package com.pikume.back.user.auth.adapter.out.notification;

import com.pikume.back.global.notification.DiscordWebhookService;
import com.pikume.back.global.notification.dto.OperationalAlert;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;

class EmailVerificationOperationsAlertAdapterTest {
	private final DiscordWebhookService discord = mock(DiscordWebhookService.class);
	private final EmailVerificationOperationsAlertAdapter adapter =
			new EmailVerificationOperationsAlertAdapter(discord, "prod");

	@AfterEach
	void clearRequest() {
		RequestContextHolder.resetRequestAttributes();
	}

	@Test
	void reportsActualSignupPaths() {
		for (String path : new String[]{"/api/auth/signup", "/api/mobile/auth/signup"}) {
			RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest("POST", path)));
			adapter.signupProofCleanupFailed("RedisFailure");
		}
		ArgumentCaptor<OperationalAlert> alerts = ArgumentCaptor.forClass(OperationalAlert.class);
		then(discord).should(org.mockito.Mockito.times(2)).sendOperationalAlert(alerts.capture());
		assertThat(alerts.getAllValues()).extracting(OperationalAlert::requestPath)
				.containsExactly("/api/auth/signup", "/api/mobile/auth/signup");
	}
}
