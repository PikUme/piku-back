package com.pikume.back.user.adapter.out.crosscontext;

import com.pikume.back.notification.application.port.in.RevokePushTokenUseCase;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;

class NotificationAdapterForUserTest {
	private final RevokePushTokenUseCase notifications = mock(RevokePushTokenUseCase.class);
	private final NotificationAdapterForUser adapter = new NotificationAdapterForUser(notifications);

	@Test
	void revokesOnlyCapturedRegistrations() {
		adapter.revokeDevicePushRegistrations(List.of("registration"));
		then(notifications).should().revokeDevicePushRegistrations(List.of("registration"));
	}
}
