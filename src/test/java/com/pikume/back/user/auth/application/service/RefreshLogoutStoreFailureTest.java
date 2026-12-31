package com.pikume.back.user.auth.application.service;

import com.pikume.back.fixture.AgreementTestImages;
import com.pikume.back.user.application.port.in.QueryUserIdentityUseCase;
import com.pikume.back.user.auth.application.exception.RefreshSessionStoreUnavailableException;
import com.pikume.back.user.auth.application.port.out.AuthenticationTokenPort;
import com.pikume.back.user.auth.application.port.out.RefreshSessionPort;
import com.pikume.back.user.auth.application.port.out.RevokeDevicePushTokenPort;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.*;

@Testcontainers
class RefreshLogoutStoreFailureTest {
	@Container
	private static final GenericContainer<?> REDIS = new GenericContainer<>(AgreementTestImages.REDIS).withExposedPorts(6379);

	@Test
	void failureCheckingActiveSessionDoesNotRestoreRevokedFamilyOrDeletePush() throws Exception {
		var factory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
		factory.afterPropertiesSet();
		try {
			var redis = new StringRedisTemplate(factory);
			redis.afterPropertiesSet();
			var type = Class.forName("com.pikume.back.security.adapter.out.persistence.RefreshTokenPersistenceAdapter");
			var constructor = type.getDeclaredConstructor(StringRedisTemplate.class);
			constructor.setAccessible(true);
			var real = (RefreshSessionPort) constructor.newInstance(redis);
			String old = token(1);
			real.startSession("user", "phone", "sid", old);
			var sessions = mock(RefreshSessionPort.class, delegatesTo(real));
			doThrow(new RefreshSessionStoreUnavailableException()).when(sessions).hasActiveSession("user", "phone");
			var push = mock(RevokeDevicePushTokenPort.class);
			given(push.findDevicePushRegistrations("user", "phone")).willReturn(List.of("registration"));
			var cleanup = new DevicePushTokenCleanupService(sessions, push);
			var service = new UserSessionService(mock(AuthenticationTokenPort.class), sessions, cleanup,
					mock(QueryUserIdentityUseCase.class));

			assertThatThrownBy(() -> service.logoutWithRefreshToken(old, "phone"))
					.isInstanceOf(RefreshSessionStoreUnavailableException.class);
			verify(push, never()).revokeDevicePushRegistrations(anyList());
			assertThat(real.rotate(old, token(2))).isEmpty();
		} finally {
			factory.destroy();
		}
	}

	private static String token(int value) {
		byte[] bytes = new byte[32];
		bytes[0] = (byte) value;
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}
}
