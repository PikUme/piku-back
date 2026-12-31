package com.pikume.back.security.adapter.out.persistence;

import com.pikume.back.security.config.UserTokenSettings;
import com.pikume.back.user.auth.application.exception.RefreshSessionStoreUnavailableException;
import com.pikume.back.user.auth.application.port.out.RefreshSessionPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

@Component
class RefreshTokenPersistenceAdapter implements RefreshSessionPort {
	private static final String PREFIX = "user-refresh:v1:{sessions}:";
	private static final String ACTIVE = PREFIX + "active:";
	private static final String HISTORY = PREFIX + "token:";
	private static final String COMMON = """
			local info = redis.call('INFO', 'server')
			local run = string.match(info, 'run_id:([%w]+)')
			if not run then return redis.error_reply('server identity unavailable') end
			local now = tonumber(redis.call('TIME')[1])
			local function parse(value)
			    if not value then return nil end
			    local u,d,s,e,r = string.match(value, '^([%w_-]+)%.([%w_-]+)%.([%w-]+)%.(%d+)%.([%w]+)$')
			    if not u or r ~= run or tonumber(e) <= now then return nil end
			    return {u=u,d=d,s=s,e=tonumber(e),r=r}
			end
			local function activeKey(h)
			    return 'user-refresh:v1:{sessions}:active:' .. h.u .. ':' .. h.d
			end
			local function current(key)
			    local value = redis.call('GET', key)
			    if not value then return nil,nil,nil end
			    local history, hash = string.match(value, '^([^|]+)|([0-9a-f]+)$')
			    return parse(history),hash,history
			end
			""";
	// Write history first. An incomplete write cannot replace or consume the current token.
	private static final DefaultRedisScript<String> START = script(COMMON + """
			local expiry = now + tonumber(ARGV[5])
			local h = ARGV[1] .. '.' .. ARGV[2] .. '.' .. ARGV[3] .. '.' .. expiry .. '.' .. run
			if not redis.call('SET', KEYS[2], h, 'NX', 'EXAT', expiry) then
			    return redis.error_reply('token collision')
			end
			redis.call('SET', KEYS[1], h .. '|' .. ARGV[4], 'EXAT', expiry)
			return h
			""");
	private static final DefaultRedisScript<String> ROTATE = script(COMMON + """
			local raw = redis.call('GET', KEYS[1])
			if raw ~= ARGV[1] then return '' end
			local h = parse(raw)
			if not h or activeKey(h) ~= KEYS[2] then return '' end
			local a,hash,history = current(KEYS[2])
			if not a or a.s ~= h.s then return '' end
			if hash ~= ARGV[2] then
			    redis.call('DEL', KEYS[2])
			    return ''
			end
			if not redis.call('SET', KEYS[3], raw, 'NX', 'EXAT', h.e) then
			    return redis.error_reply('token collision')
			end
			redis.call('SET', KEYS[2], raw .. '|' .. ARGV[3], 'EXAT', h.e)
			return raw .. '|' .. (h.e - now)
			""");
	private static final DefaultRedisScript<String> REVOKE_TOKEN = script(COMMON + """
			local raw = redis.call('GET', KEYS[1])
			if raw ~= ARGV[1] then return '' end
			local h = parse(raw)
			if not h or activeKey(h) ~= KEYS[2] or (ARGV[2] ~= '' and h.d ~= ARGV[2]) then return '' end
			local a = current(KEYS[2])
			if not a or a.s ~= h.s then return '' end
			redis.call('DEL', KEYS[2])
			return raw
			""");
	private static final DefaultRedisScript<String> REVOKE_WEB = script(COMMON + """
			local a,hash,raw = current(KEYS[1])
			if not a or a.u ~= ARGV[1] or a.s ~= ARGV[2] then return '' end
			if ARGV[3] ~= '' then
			    local h = parse(redis.call('GET', KEYS[2]))
			    if not h or h.u ~= a.u or h.d ~= a.d or h.s ~= a.s then return '' end
			end
			if ARGV[4] ~= '1' then redis.call('DEL', KEYS[1]) end
			return raw
			""");
	private static final DefaultRedisScript<String> ACTIVE_CHECK = script(COMMON + """
			local a = current(KEYS[1])
			if a then return '1' end
			return '0'
			""");

	private final StringRedisTemplate redis;

	RefreshTokenPersistenceAdapter(StringRedisTemplate redis) {
		this.redis = redis;
	}

	@Override
	public void startSession(String userId, String deviceId, String sessionId, String refreshToken) {
		String hash = hash(refreshToken);
		if (hash == null || userId == null || userId.isBlank() || deviceId == null || deviceId.isBlank()
				|| deviceId.length() > 255) throw new IllegalArgumentException("Invalid session");
		execute(START, List.of(activeKey(userId, deviceId), historyKey(hash)),
				encode(userId), encode(deviceId), sessionId, hash,
				Long.toString(UserTokenSettings.REFRESH_TOKEN_EXPIRATION_MILLIS / 1000L));
	}

	@Override
	public Optional<Rotation> rotate(String refreshToken, String nextRefreshToken) {
		String hash = hash(refreshToken);
		String next = hash(nextRefreshToken);
		if (hash == null || next == null) return Optional.empty();
		var history = loadHistory(hash);
		if (history.isEmpty()) return Optional.empty();
		History h = history.get();
		String result = execute(ROTATE, List.of(historyKey(hash), activeKey(h.user(), h.device()), historyKey(next)),
				h.raw(), hash, next);
		if (result.isEmpty()) return Optional.empty();
		String[] parts = result.split("\\|", -1);
		if (parts.length != 2) throw new RefreshSessionStoreUnavailableException();
		return Optional.of(new Rotation(h.user(), h.session(), Long.parseLong(parts[1])));
	}

	@Override
	public Optional<RevokedSession> revokeByToken(String refreshToken, String deviceId) {
		String hash = hash(refreshToken);
		if (hash == null || (deviceId != null && (deviceId.isBlank() || deviceId.length() > 255))) return Optional.empty();
		var history = loadHistory(hash);
		if (history.isEmpty()) return Optional.empty();
		History h = history.get();
		String result = execute(REVOKE_TOKEN, List.of(historyKey(hash), activeKey(h.user(), h.device())),
				h.raw(), deviceId == null ? "" : encode(deviceId));
		return result.isEmpty() ? Optional.empty() : Optional.of(new RevokedSession(h.user(), h.device()));
	}

	@Override
	public Optional<RevokedSession> revokeWeb(String userId, String sessionId, String deviceId, String refreshToken, boolean expired) {
		if (userId == null || userId.isBlank() || sessionId == null || sessionId.isBlank()) return Optional.empty();
		String hash = hash(refreshToken);
		String device = deviceId;
		if (refreshToken != null) {
			if (hash == null) return Optional.empty();
			var history = loadHistory(hash);
			if (history.isEmpty()) return Optional.empty();
			History h = history.get();
			if (!h.user().equals(userId) || !h.session().equals(sessionId)
					|| (device != null && !device.isBlank() && !h.device().equals(device))) return Optional.empty();
			device = h.device();
		} else if (expired) {
			return Optional.empty();
		}
		if (device == null || device.isBlank() || device.length() > 255) return Optional.empty();
		String key = activeKey(userId, device);
		String result = execute(REVOKE_WEB, List.of(key, hash == null ? key : historyKey(hash)),
				encode(userId), sessionId, hash == null ? "" : hash, expired ? "1" : "0");
		return result.isEmpty() ? Optional.empty() : Optional.of(new RevokedSession(userId, device));
	}

	@Override
	public boolean hasActiveSession(String userId, String deviceId) {
		return "1".equals(execute(ACTIVE_CHECK, List.of(activeKey(userId, deviceId))));
	}

	private Optional<History> loadHistory(String hash) {
		try {
			String raw = redis.opsForValue().get(historyKey(hash));
			if (raw == null) return Optional.empty();
			String[] parts = raw.split("\\.", -1);
			if (parts.length != 5) throw new IllegalStateException();
			return Optional.of(new History(decode(parts[0]), decode(parts[1]), parts[2], raw));
		} catch (RuntimeException exception) {
			throw new RefreshSessionStoreUnavailableException();
		}
	}

	private String execute(DefaultRedisScript<String> script, List<String> keys, String... args) {
		try {
			String result = redis.execute(script, keys, (Object[]) args);
			if (result == null) throw new IllegalStateException();
			return result;
		} catch (RuntimeException exception) {
			throw new RefreshSessionStoreUnavailableException();
		}
	}

	private static String activeKey(String user, String device) { return ACTIVE + encode(user) + ":" + encode(device); }
	private static String historyKey(String hash) { return HISTORY + hash; }
	private static String encode(String value) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
	}
	private static String decode(String value) {
		return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
	}
	private static String hash(String token) {
		if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) return null;
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
					.digest(token.getBytes(StandardCharsets.US_ASCII)));
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException(exception);
		}
	}
	private static DefaultRedisScript<String> script(String source) { return new DefaultRedisScript<>(source, String.class); }
	private record History(String user, String device, String session, String raw) { }
}
