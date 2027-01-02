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
	private static final String PREFIX = "user-refresh:v2:{sessions}:";
	private static final String ACTIVE = PREFIX + "active:";
	private static final String TOKEN = PREFIX + "token:";
	private static final String COMMON = """
			local info = redis.call('INFO', 'server')
			local run = string.match(info, 'run_id:([%w]+)')
			if not run then return redis.error_reply('server identity unavailable') end
			local now = tonumber(redis.call('TIME')[1])
			local function parse(raw)
			    if not raw then return nil end
			    local u,d,s,e,r = string.match(raw, '^([%w_-]+)%.([%w_-]+)%.([%w-]+)%.(%d+)%.([%w]+)$')
			    if not u or r ~= run or tonumber(e) <= now then return nil end
			    return {u=u,d=d,s=s,e=tonumber(e)}
			end
			local function activeKey(h)
			    return 'user-refresh:v2:{sessions}:active:' .. h.u .. ':' .. h.d
			end
			local function tokenKey(hash)
			    return 'user-refresh:v2:{sessions}:token:' .. hash
			end
			local function state(key)
			    local value = redis.call('GET', key)
			    if not value then return nil end
			    local raw,cur,prev = string.match(value, '^([^|]+)|([0-9a-f]+)|([0-9a-f]*)$')
			    if not raw then return nil end
			    return {raw=raw,cur=cur,prev=prev}
			end
			local function live(key)
			    local a = state(key)
			    if not a then return nil end
			    local h = parse(a.raw)
			    if not h or activeKey(h) ~= key then return nil end
			    a.h = h
			    return a
			end
			local function matches(a, raw, hash)
			    return a and a.raw == raw and (a.cur == hash or a.prev == hash)
			end
			local function indexed(key, raw)
			    return redis.call('GET', key) == raw
			end
			local function removeKeys(a, keep, previous)
			    local keys = {}
			    if not a then return keys end
			    for _,hash in ipairs({a.cur, a.prev}) do
			        if hash ~= '' and hash ~= keep and hash ~= previous and indexed(tokenKey(hash), a.raw) then
			            table.insert(keys, tokenKey(hash))
			        end
			    end
			    return keys
			end
			local function publish(key, raw, hash, previous, expiry, old)
			    if old and (old.cur == hash or old.prev == hash) then return redis.error_reply('token collision') end
			    local index = tokenKey(hash)
			    local value = raw .. '|' .. hash .. '|' .. previous
			    local remove = removeKeys(old, hash, previous)
			    -- Check cleanup permissions before the first write. Redis scripts do not roll back.
			    if not redis.acl_check_cmd('DEL', index) or
			       (#remove > 0 and not redis.acl_check_cmd('DEL', unpack(remove))) or
			       not redis.acl_check_cmd('SET', key, value, 'EXAT', expiry) or
			       not redis.acl_check_cmd('SET', index, raw, 'NX', 'EXAT', expiry) then
			        return redis.error_reply('session write denied')
			    end
			    local staged = redis.pcall('SET', index, raw, 'NX', 'EXAT', expiry)
			    if type(staged) == 'table' and staged.err then return redis.error_reply(staged.err) end
			    if not staged then return redis.error_reply('token collision') end
			    local saved = redis.pcall('SET', key, value, 'EXAT', expiry)
			    if type(saved) == 'table' and saved.err then
			        redis.call('DEL', index)
			        return redis.error_reply(saved.err)
			    end
			    if #remove > 0 then redis.call('DEL', unpack(remove)) end
			    return '1'
			end
			local function revoke(key, a)
			    local keys = {key}
			    for _,index in ipairs(removeKeys(a, '', '')) do table.insert(keys, index) end
			    redis.call('DEL', unpack(keys))
			end
			""";
	private static final DefaultRedisScript<String> START = script(COMMON + """
			local expiry = now + tonumber(ARGV[5])
			local raw = ARGV[1] .. '.' .. ARGV[2] .. '.' .. ARGV[3] .. '.' .. expiry .. '.' .. run
			return publish(KEYS[1], raw, ARGV[4], '', expiry, state(KEYS[1]))
			""");
	private static final DefaultRedisScript<String> ROTATE = script(COMMON + """
			local raw = redis.call('GET', KEYS[1])
			if raw ~= ARGV[1] then return '' end
			local h = parse(raw)
			if not h or activeKey(h) ~= KEYS[2] then return '' end
			local a = live(KEYS[2])
			if not matches(a, raw, ARGV[2]) then return '' end
			if a.prev == ARGV[2] then
			    revoke(KEYS[2], a)
			    return ''
			end
			local saved = publish(KEYS[2], raw, ARGV[3], a.cur, h.e, a)
			if type(saved) == 'table' and saved.err then return saved end
			return raw .. '|' .. (h.e - now)
			""");
	private static final DefaultRedisScript<String> REVOKE_TOKEN = script(COMMON + """
			local raw = redis.call('GET', KEYS[1])
			if raw ~= ARGV[1] then return '' end
			local h = parse(raw)
			if not h or activeKey(h) ~= KEYS[2] or (ARGV[3] ~= '' and h.d ~= ARGV[3]) then return '' end
			local a = live(KEYS[2])
			if not matches(a, raw, ARGV[2]) then return '' end
			revoke(KEYS[2], a)
			return raw
			""");
	private static final DefaultRedisScript<String> REVOKE_WEB = script(COMMON + """
			local a = live(KEYS[1])
			if not a or a.h.u ~= ARGV[1] or a.h.s ~= ARGV[2] then return '' end
			if ARGV[3] ~= '' and (not indexed(KEYS[2], a.raw) or not matches(a, a.raw, ARGV[3])) then return '' end
			if ARGV[4] ~= '1' then revoke(KEYS[1], a) end
			return a.raw
			""");
	private static final DefaultRedisScript<String> ACTIVE_CHECK = script(COMMON + """
			if live(KEYS[1]) then return '1' end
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
		execute(START, List.of(activeKey(userId, deviceId), tokenKey(hash)),
				encode(userId), encode(deviceId), sessionId, hash,
				Long.toString(UserTokenSettings.REFRESH_TOKEN_EXPIRATION_MILLIS / 1000L));
	}

	@Override
	public Optional<Rotation> rotate(String refreshToken, String nextRefreshToken) {
		String hash = hash(refreshToken);
		String next = hash(nextRefreshToken);
		if (hash == null || next == null) return Optional.empty();
		var lookup = loadToken(hash);
		if (lookup.isEmpty()) return Optional.empty();
		TokenLookup h = lookup.get();
		String result = execute(ROTATE, List.of(tokenKey(hash), activeKey(h.user(), h.device())),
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
		var lookup = loadToken(hash);
		if (lookup.isEmpty()) return Optional.empty();
		TokenLookup h = lookup.get();
		String result = execute(REVOKE_TOKEN, List.of(tokenKey(hash), activeKey(h.user(), h.device())),
				h.raw(), hash, deviceId == null ? "" : encode(deviceId));
		return result.isEmpty() ? Optional.empty() : Optional.of(new RevokedSession(h.user(), h.device()));
	}

	@Override
	public Optional<RevokedSession> revokeWeb(String userId, String sessionId, String deviceId, String refreshToken, boolean expired) {
		if (userId == null || userId.isBlank() || sessionId == null || sessionId.isBlank()) return Optional.empty();
		String hash = hash(refreshToken);
		String device = deviceId;
		if (refreshToken != null) {
			if (hash == null) return Optional.empty();
			var lookup = loadToken(hash);
			if (lookup.isEmpty()) return Optional.empty();
			TokenLookup h = lookup.get();
			if (!h.user().equals(userId) || !h.session().equals(sessionId)
					|| (device != null && !device.isBlank() && !h.device().equals(device))) return Optional.empty();
			device = h.device();
		} else if (expired) {
			return Optional.empty();
		}
		if (device == null || device.isBlank() || device.length() > 255) return Optional.empty();
		String key = activeKey(userId, device);
		String result = execute(REVOKE_WEB, List.of(key, hash == null ? key : tokenKey(hash)),
				encode(userId), sessionId, hash == null ? "" : hash, expired ? "1" : "0");
		return result.isEmpty() ? Optional.empty() : Optional.of(new RevokedSession(userId, device));
	}

	@Override
	public boolean hasActiveSession(String userId, String deviceId) {
		return "1".equals(execute(ACTIVE_CHECK, List.of(activeKey(userId, deviceId))));
	}

	private Optional<TokenLookup> loadToken(String hash) {
		try {
			String raw = redis.opsForValue().get(tokenKey(hash));
			if (raw == null) return Optional.empty();
			String[] parts = raw.split("\\.", -1);
			if (parts.length != 5) throw new IllegalStateException();
			return Optional.of(new TokenLookup(decode(parts[0]), decode(parts[1]), parts[2], raw));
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
	private static String tokenKey(String hash) { return TOKEN + hash; }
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
	private record TokenLookup(String user, String device, String session, String raw) { }
}
