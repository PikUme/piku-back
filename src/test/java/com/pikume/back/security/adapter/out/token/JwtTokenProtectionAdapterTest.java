package com.pikume.back.security.adapter.out.token;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

class JwtTokenProtectionAdapterTest {
	@Test
	@DisplayName("갱신 토큰은 32바이트 난수의 패딩 없는 Base64URL이다")
	void generatesOpaqueRefreshTokens() {
		JwtTokenProvider provider = mock(JwtTokenProvider.class);
		given(provider.generateAccessToken("user-1", "session-1")).willReturn("access");
		var adapter = new JwtTokenProtectionAdapter(provider);

		String first = adapter.generateRefreshToken();
		String second = adapter.generateRefreshToken();

		assertThat(first).matches("[A-Za-z0-9_-]{43}").isNotEqualTo(second);
		assertThat(Base64.getUrlDecoder().decode(first)).hasSize(32);
		assertThat(adapter.generateAccessToken("user-1", "session-1")).isEqualTo("access");
		assertThat(adapter.accessTokenExpiresInSeconds()).isEqualTo(1800L);
	}
}
