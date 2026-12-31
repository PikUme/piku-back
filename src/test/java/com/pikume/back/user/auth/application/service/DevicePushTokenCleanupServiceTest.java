package com.pikume.back.user.auth.application.service;

import com.pikume.back.user.auth.application.port.out.RefreshSessionPort;
import com.pikume.back.user.auth.application.port.out.RevokeDevicePushTokenPort;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;

class DevicePushTokenCleanupServiceTest {
	private final RefreshSessionPort sessions = mock(RefreshSessionPort.class);
	private final RevokeDevicePushTokenPort push = mock(RevokeDevicePushTokenPort.class);
	private final DevicePushTokenCleanupService cleanup = new DevicePushTokenCleanupService(sessions, push);

	@Test
	void deletesOnlyCapturedRegistrationsWhenNoSessionIsActive() {
		given(push.findDevicePushRegistrations("user", "phone")).willReturn(List.of("old-registration"));

		cleanup.clean("user", "phone");

		then(push).should().revokeDevicePushRegistrations(List.of("old-registration"));
	}

	@Test
	void preservesRegistrationsWhenReloginHasAlreadyOccurred() {
		given(push.findDevicePushRegistrations("user", "phone")).willReturn(List.of("old-registration"));
		given(sessions.hasActiveSession("user", "phone")).willReturn(true);

		cleanup.clean("user", "phone");

		then(push).should(never()).revokeDevicePushRegistrations(List.of("old-registration"));
	}
	@Test
	void skipsRedisWhenThereAreNoRegistrations() {
		cleanup.clean("user", "phone");

		then(sessions).shouldHaveNoInteractions();
		then(push).should(never()).revokeDevicePushRegistrations(List.of());
	}

}
