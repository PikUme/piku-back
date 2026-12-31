package com.pikume.back.security.adapter.out.persistence;

import com.pikume.back.security.config.UserTokenSettings;
import com.pikume.back.user.auth.application.port.out.RefreshSessionPort;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

@Component
@RequiredArgsConstructor
class RefreshTokenPersistenceAdapter implements RefreshSessionPort {
	private final JdbcTemplate jdbc;

	@Override
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public void startSession(String userId, String deviceId, String refreshToken) {
		lockUser(userId);
		revokeDeviceSessions(userId, deviceId);
		String sessionId = UUID.randomUUID().toString();
		long expiresAt = now() + UserTokenSettings.REFRESH_TOKEN_EXPIRATION_MILLIS / 1000L;
		jdbc.update("INSERT INTO refresh_sessions (id, user_id, device_id, expires_at, revoked) VALUES (?, ?, ?, ?, false)",
				sessionId, userId, deviceId, expiresAt);
		insertToken(sessionId, refreshToken);
	}

	@Override
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public Optional<Rotation> rotate(String refreshToken, String nextRefreshToken) {
		Optional<String> owner = findOwner(refreshToken);
		if (owner.isEmpty()) return Optional.empty();
		lockUser(owner.get());
		// A locking read observes the latest committed state after waiting for the user lock.
		var session = findSessionForUpdate(refreshToken);
		if (session.isEmpty()) return Optional.empty();
		TokenSession current = session.get();
		if (current.used()) {
			jdbc.update("UPDATE refresh_sessions SET revoked = true WHERE id = ?", current.id());
			return Optional.empty();
		}
		long remaining = current.expiresAt() - now();
		if (current.revoked() || remaining <= 0) return Optional.empty();
		jdbc.update("UPDATE refresh_session_tokens SET used = true WHERE token_hash = ?", hash(refreshToken));
		insertToken(current.id(), nextRefreshToken);
		return Optional.of(new Rotation(owner.get(), remaining));
	}

	@Override
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public void revokeDevice(String userId, String deviceId) {
		lockUser(userId);
		revokeDeviceSessions(userId, deviceId);
	}

	@Override
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public Optional<RevokedSession> revokeByToken(String refreshToken, String deviceId) {
		Optional<String> owner = findOwner(refreshToken);
		if (owner.isEmpty()) return Optional.empty();
		lockUser(owner.get());
		var session = findSessionForUpdate(refreshToken);
		if (session.isEmpty()) return Optional.empty();
		TokenSession current = session.get();
		if (deviceId != null && !deviceId.isBlank() && !current.deviceId().equals(deviceId)) {
			return Optional.empty();
		}
		if (!current.revoked()) {
			jdbc.update("UPDATE refresh_sessions SET revoked = true WHERE id = ?", current.id());
		}
		return Optional.of(new RevokedSession(owner.get(), current.deviceId()));
	}

	@Override
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public boolean lockAndHasActiveSession(String userId, String deviceId) {
		lockUser(userId);
		return !jdbc.queryForList("SELECT id FROM refresh_sessions WHERE user_id = ? AND device_id = ? "
				+ "AND revoked = false AND expires_at > ?", String.class, userId, deviceId, now()).isEmpty();
	}

	@Override
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public void deleteExpiredSessions() {
		jdbc.update("DELETE FROM refresh_sessions WHERE expires_at <= ?", now());
	}

	// The user row serializes changes for one account. READ COMMITTED avoids gap locks
	// when different accounts create their first session concurrently.
	private void lockUser(String userId) {
		jdbc.queryForList("SELECT id FROM users WHERE id = ? FOR UPDATE", String.class, userId);
	}

	private void revokeDeviceSessions(String userId, String deviceId) {
		jdbc.update("UPDATE refresh_sessions SET revoked = true WHERE user_id = ? AND device_id = ? AND revoked = false",
				userId, deviceId);
	}

	private Optional<String> findOwner(String token) {
		if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) return Optional.empty();
		return jdbc.query("SELECT s.user_id FROM refresh_session_tokens t JOIN refresh_sessions s ON s.id = t.session_id WHERE t.token_hash = ?",
				(rs, row) -> rs.getString(1), hash(token)).stream().findFirst();
	}

	private Optional<TokenSession> findSessionForUpdate(String token) {
		return jdbc.query("SELECT s.id, s.device_id, s.expires_at, s.revoked, t.used FROM refresh_session_tokens t "
						+ "JOIN refresh_sessions s ON s.id = t.session_id WHERE t.token_hash = ? FOR UPDATE",
				(rs, row) -> new TokenSession(rs.getString(1), rs.getString(2), rs.getLong(3),
						rs.getBoolean(4), rs.getBoolean(5)), hash(token)).stream().findFirst();
	}

	private void insertToken(String sessionId, String token) {
		jdbc.update("INSERT INTO refresh_session_tokens (token_hash, session_id, used) VALUES (?, ?, false)",
				hash(token), sessionId);
	}

	private static String hash(String token) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
					.digest(token.getBytes(StandardCharsets.US_ASCII)));
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException(exception);
		}
	}

	private static long now() { return Instant.now().getEpochSecond(); }

	private record TokenSession(String id, String deviceId, long expiresAt, boolean revoked, boolean used) { }
}
