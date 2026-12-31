package com.pikume.back.security.adapter.out.token;

import com.pikume.back.security.adapter.in.web.AuthWebConstants;
import com.pikume.back.security.config.UserTokenSettings;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.util.Date;
import java.util.List;
import java.util.Optional;

@Slf4j
@Component
public class JwtTokenProvider {

	@Value("${jwt.secret}")
	private String secretKey;

	public String generateAccessToken(String userId, String sessionId) {
		log.debug("event=access_token_generation_requested");

		Date now = new Date();
		Date expiry = new Date(now.getTime() + UserTokenSettings.ACCESS_TOKEN_EXPIRATION_MILLIS);

		log.debug("event=access_token_generated expiresAt={}", expiry);
		return Jwts.builder()
				.subject(userId)
				.claim("sid", sessionId)
				.claim("roles", List.of("ROLE_USER"))
				.issuedAt(now)
				.expiration(expiry)
				.signWith(signingKey())
				.compact();
	}

	public record LogoutClaims(String userId, String sessionId, boolean expired) { }

	public Optional<LogoutClaims> verifyLogoutToken(String token) {
		if (token == null || !token.startsWith(AuthWebConstants.BEARER_PREFIX)) return Optional.empty();
		try {
			Claims claims;
			boolean expired = false;
			try {
				claims = parseClaims(cleanToken(token));
			} catch (io.jsonwebtoken.ExpiredJwtException exception) {
				claims = exception.getClaims();
				expired = true;
			}
			String user = claims.getSubject();
			String session = claims.get("sid", String.class);
			if (user == null || user.isBlank()) {
				return Optional.empty();
			}
			return Optional.of(new LogoutClaims(user, session, expired));
		} catch (RuntimeException exception) {
			return Optional.empty();
		}
	}

	public String getUserIdFromToken(String token) {
		token = cleanToken(token);
		log.debug("event=jwt_subject_parse_requested");

		String userId = parseClaims(token).getSubject();
		if (userId == null || userId.isBlank()) {
			throw new BadCredentialsException("사용자 ID가 없는 토큰입니다.");
		}

		log.debug("event=jwt_subject_parsed");
		return userId;
	}

	public boolean validateToken(String token) {
		try {
			token = cleanToken(token);
			parseClaims(token);
			log.debug("event=jwt_validation_succeeded");
			return true;
		} catch (Exception exception) {
			log.debug("event=jwt_validation_failed reason={}", exception.getClass().getSimpleName());
			return false;
		}
	}

	public String cleanToken(String token) {
		if (token != null && token.startsWith(AuthWebConstants.BEARER_PREFIX)) {
			return token.substring(AuthWebConstants.BEARER_PREFIX.length());
		}
		return token;
	}

	private Claims parseClaims(String token) {
		return Jwts.parser()
				.verifyWith(signingKey())
				.build()
				.parseSignedClaims(token)
				.getPayload();
	}

	private SecretKey signingKey() {
		return Keys.hmacShaKeyFor(secretKey.getBytes());
	}
}
