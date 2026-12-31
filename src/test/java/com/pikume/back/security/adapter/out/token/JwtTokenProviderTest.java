package com.pikume.back.security.adapter.out.token;

import com.pikume.back.security.config.UserTokenSettings;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jws;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.test.util.ReflectionTestUtils;

import javax.crypto.SecretKey;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("JwtTokenProvider")
class JwtTokenProviderTest {

	private static final String SECRET = "LhVYSkvR90p9A7jPFlWWZ0uB3RPiIGnN8s3aXk2lbE4=";

	private JwtTokenProvider jwtTokenProvider;

	@BeforeEach
	void setUp() {
		jwtTokenProvider = new JwtTokenProvider();
		ReflectionTestUtils.setField(
				jwtTokenProvider,
				"secretKey",
				SECRET);
	}

	@Test
	@DisplayName("사용자 Access Token에서 사용자 ID를 추출한다")
	void extractsUserIdFromAccessToken() {
		String token = jwtTokenProvider.generateAccessToken("user-1", "session-1");

		assertThat(jwtTokenProvider.validateToken(token)).isTrue();
		assertThat(jwtTokenProvider.getUserIdFromToken(token)).isEqualTo("user-1");

		Jws<Claims> signed = Jwts.parser().verifyWith(signingKey()).build().parseSignedClaims(token);
		Claims claims = signed.getPayload();
		assertThat(signed.getHeader().getAlgorithm()).isEqualTo("HS256");
		assertThat(claims.getSubject()).isEqualTo("user-1");
		assertThat(claims.get("roles", List.class)).containsExactly("ROLE_USER");
		assertThat(claims.getIssuedAt()).isNotNull();
		assertThat(claims.getExpiration().getTime() - claims.getIssuedAt().getTime())
				.isEqualTo(UserTokenSettings.ACCESS_TOKEN_EXPIRATION_MILLIS);
	}

	@Test
	@DisplayName("사용자 ID가 없는 Refresh Token은 사용자 인증 토큰으로 사용할 수 없다")
	void rejectsRefreshTokenWithoutUserId() {
		long earliestExpiration = Instant.now().plusMillis(UserTokenSettings.REFRESH_TOKEN_EXPIRATION_MILLIS).getEpochSecond();
		String refreshToken = Jwts.builder()
				.expiration(Date.from(Instant.now().plusMillis(UserTokenSettings.REFRESH_TOKEN_EXPIRATION_MILLIS)))
				.signWith(signingKey())
				.compact();
		long latestExpiration = Instant.now().plusMillis(UserTokenSettings.REFRESH_TOKEN_EXPIRATION_MILLIS).getEpochSecond();

		assertThat(jwtTokenProvider.validateToken(refreshToken)).isTrue();
		Claims claims = Jwts.parser().verifyWith(signingKey()).build().parseSignedClaims(refreshToken).getPayload();
		assertThat(claims.getSubject()).isNull();
		assertThat(claims.getIssuedAt()).isNull();
		assertThat(claims).doesNotContainKey("roles");
		assertThat(claims.getExpiration().toInstant().getEpochSecond())
				.isBetween(earliestExpiration, latestExpiration);
		assertThatThrownBy(() -> jwtTokenProvider.getUserIdFromToken(refreshToken))
				.isInstanceOf(BadCredentialsException.class)
				.hasMessage("사용자 ID가 없는 토큰입니다.");
	}

	@Test
	@DisplayName("변조되거나 만료된 토큰을 거절한다")
	void rejectsTamperedAndExpiredTokens() {
		String token = jwtTokenProvider.generateAccessToken("user-1", "session-1");
		int signatureStart = token.lastIndexOf('.') + 1;
		char replacement = token.charAt(signatureStart) == 'A' ? 'B' : 'A';
		String tampered = token.substring(0, signatureStart) + replacement + token.substring(signatureStart + 1);
		String expired = Jwts.builder()
				.subject("user-1")
				.expiration(new Date(System.currentTimeMillis() - 60_000))
				.signWith(signingKey())
				.compact();

		assertThat(jwtTokenProvider.validateToken(tampered)).isFalse();
		assertThat(jwtTokenProvider.validateToken(expired)).isFalse();
		assertThatThrownBy(() -> jwtTokenProvider.getUserIdFromToken(tampered)).isInstanceOf(JwtException.class);
		assertThatThrownBy(() -> jwtTokenProvider.getUserIdFromToken(expired)).isInstanceOf(JwtException.class);
	}

	private SecretKey signingKey() {
		return Keys.hmacShaKeyFor(SECRET.getBytes());
	}
}
