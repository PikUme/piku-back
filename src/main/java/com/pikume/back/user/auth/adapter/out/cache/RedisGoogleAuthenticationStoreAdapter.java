package com.pikume.back.user.auth.adapter.out.cache;

import com.pikume.back.user.auth.application.exception.GoogleAuthException;
import com.pikume.back.user.auth.application.model.GoogleAuthenticationCancellationResult;
import com.pikume.back.user.auth.application.model.GoogleAuthenticationProof;
import com.pikume.back.user.auth.application.model.GoogleOidcIdentity;
import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationStorePort;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationAttempt;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationClient;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationPurpose;
import io.lettuce.core.RedisBusyException;
import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.RedisLoadingException;
import io.lettuce.core.RedisReadOnlyException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.net.SocketTimeoutException;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

@Repository
public class RedisGoogleAuthenticationStoreAdapter implements GoogleAuthenticationStorePort {

	private static final String PREFIX = "google-auth:{auth}";

	private static final DefaultRedisScript<Long> SAVE_ATTEMPT = longScript("""
			local time = redis.call('TIME')
			local now = time[1] * 1000 + math.floor(time[2] / 1000)
			if tonumber(ARGV[11]) <= now then return 0 end
			if redis.call('EXISTS', KEYS[1]) == 1 then return 0 end
			local indexed = redis.call('SET', KEYS[2], ARGV[1], 'PXAT', ARGV[11], 'NX')
			if not indexed then return 0 end
			redis.call('HSET', KEYS[1],
				'attemptId', ARGV[1], 'purpose', ARGV[2], 'client', ARGV[3], 'status', 'PENDING',
				'userId', ARGV[4], 'clientState', ARGV[5], 'clientPkceChallenge', ARGV[6],
				'oidcStateHash', ARGV[7], 'nonce', ARGV[8], 'oidcPkceVerifier', ARGV[9],
				'attemptExpiresAt', ARGV[10])
			redis.call('PEXPIREAT', KEYS[1], ARGV[11])
			redis.call('SET', KEYS[3], 'attempt', 'PXAT', ARGV[11])
			return 1
			""");
	private static final DefaultRedisScript<List> CLAIM_CALLBACK = listScript("""
			if redis.call('PTTL', KEYS[1]) <= 0 or redis.call('PTTL', KEYS[2]) <= 0
				or redis.call('GET', KEYS[1]) ~= ARGV[1]
				or redis.call('HGET', KEYS[2], 'attemptId') ~= ARGV[1]
				or redis.call('HGET', KEYS[2], 'status') ~= 'PENDING' then
				return {}
			end
			redis.call('HSET', KEYS[2], 'status', 'PROCESSING')
			return redis.call('HGETALL', KEYS[2])
			""");
	private static final DefaultRedisScript<Long> COMPLETE_CALLBACK = longScript("""
			local time = redis.call('TIME')
			local now = time[1] * 1000 + math.floor(time[2] / 1000)
			if tonumber(ARGV[5]) <= now or redis.call('EXISTS', KEYS[2]) == 1 then return 0 end
			if redis.call('PTTL', KEYS[1]) <= 0
				or redis.call('HGET', KEYS[1], 'attemptId') ~= ARGV[1]
				or redis.call('HGET', KEYS[1], 'status') ~= 'PROCESSING' then
				return 0
			end
			redis.call('HSET', KEYS[2],
				'attemptId', ARGV[1],
				'purpose', redis.call('HGET', KEYS[1], 'purpose'),
				'client', redis.call('HGET', KEYS[1], 'client'),
				'userId', redis.call('HGET', KEYS[1], 'userId') or '',
				'clientPkceChallenge', redis.call('HGET', KEYS[1], 'clientPkceChallenge'),
				'googleSubject', ARGV[3], 'googleEmail', ARGV[4], 'expiresAt', ARGV[5])
			redis.call('PEXPIREAT', KEYS[2], ARGV[5])
			local oidcStateHash = redis.call('HGET', KEYS[1], 'oidcStateHash')
			redis.call('DEL', ARGV[6] .. ':oidc:' .. oidcStateHash, KEYS[1])
			redis.call('SET', KEYS[3], 'completion:' .. ARGV[2], 'PXAT', ARGV[5])
			return 1
			""");
	private static final DefaultRedisScript<Long> TERMINATE_CALLBACK = longScript("""
			if redis.call('HGET', KEYS[1], 'attemptId') ~= ARGV[1]
				or redis.call('HGET', KEYS[1], 'status') ~= 'PROCESSING' then
				return 0
			end
			local oidcStateHash = redis.call('HGET', KEYS[1], 'oidcStateHash')
			redis.call('DEL', ARGV[2] .. ':oidc:' .. oidcStateHash, KEYS[1], KEYS[2])
			return 1
			""");
	private static final DefaultRedisScript<Long> CANCEL_ATTEMPT = longScript("""
			local active = redis.call('GET', KEYS[2])
			local stage, credentialHash = nil, nil
			if active then stage, credentialHash = string.match(active, '^([^:]+):?(.*)$') end
			if stage == 'attempt' or not active then
				local challenge = redis.call('HGET', KEYS[1], 'clientPkceChallenge')
				if not challenge or challenge ~= ARGV[1] then return 0 end
				local status = redis.call('HGET', KEYS[1], 'status')
				if status ~= 'PENDING' and status ~= 'PROCESSING' then return -1 end
				local oidcStateHash = redis.call('HGET', KEYS[1], 'oidcStateHash')
				if oidcStateHash then redis.call('DEL', ARGV[2] .. ':oidc:' .. oidcStateHash) end
				redis.call('DEL', KEYS[1], KEYS[2])
				return 1
			end
			if stage ~= 'completion' and stage ~= 'proof' then return 0 end
			local credentialKey = ARGV[2] .. ':' .. stage .. ':' .. credentialHash
			local challenge = redis.call('HGET', credentialKey, 'clientPkceChallenge')
			if not challenge then
				redis.call('DEL', KEYS[2])
				return 0
			end
			if challenge ~= ARGV[1] then return 0 end
			redis.call('DEL', credentialKey, KEYS[2])
			return 1
			""");
	private static final DefaultRedisScript<List> EXCHANGE_COMPLETION_CODE = listScript("""
			local time = redis.call('TIME')
			local now = time[1] * 1000 + math.floor(time[2] / 1000)
			if tonumber(ARGV[6]) <= now or redis.call('EXISTS', KEYS[2]) == 1 then return {} end
			if redis.call('PTTL', KEYS[1]) <= 0 then return {} end
			local attemptId = redis.call('HGET', KEYS[1], 'attemptId')
			local purpose = redis.call('HGET', KEYS[1], 'purpose')
			local userId = redis.call('HGET', KEYS[1], 'userId') or ''
			if not attemptId or attemptId ~= ARGV[1]
				or redis.call('HGET', KEYS[1], 'clientPkceChallenge') ~= ARGV[2]
				or userId ~= ARGV[4]
				or (ARGV[3] ~= '' and purpose ~= ARGV[3])
				or (ARGV[3] == '' and purpose == 'LOGIN') then
				return {}
			end
			redis.call('HSET', KEYS[2],
				'attemptId', attemptId,
				'purpose', purpose,
				'client', redis.call('HGET', KEYS[1], 'client'),
				'userId', userId,
				'clientPkceChallenge', ARGV[2],
				'googleSubject', redis.call('HGET', KEYS[1], 'googleSubject'),
				'googleEmail', redis.call('HGET', KEYS[1], 'googleEmail'),
				'expiresAt', ARGV[6])
			redis.call('PEXPIREAT', KEYS[2], ARGV[6])
			redis.call('DEL', KEYS[1])
			redis.call('SET', ARGV[7] .. ':active:' .. attemptId, 'proof:' .. ARGV[5], 'PXAT', ARGV[6])
			return redis.call('HGETALL', KEYS[2])
			""");
	private static final DefaultRedisScript<List> LOAD_PROOF = listScript("""
			if redis.call('PTTL', KEYS[1]) <= 0
				or redis.call('HGET', KEYS[1], 'purpose') ~= ARGV[1]
				or redis.call('HGET', KEYS[1], 'client') ~= ARGV[2]
				or (redis.call('HGET', KEYS[1], 'userId') or '') ~= ARGV[3] then
				return {}
			end
			return redis.call('HGETALL', KEYS[1])
			""");
	private static final DefaultRedisScript<List> CONSUME_PROOF = listScript("""
			if redis.call('PTTL', KEYS[1]) <= 0
				or redis.call('HGET', KEYS[1], 'purpose') ~= ARGV[1]
				or redis.call('HGET', KEYS[1], 'client') ~= ARGV[2]
				or (redis.call('HGET', KEYS[1], 'userId') or '') ~= ARGV[3] then
				return {}
			end
			local fields = redis.call('HGETALL', KEYS[1])
			local attemptId = redis.call('HGET', KEYS[1], 'attemptId')
			if redis.call('GET', ARGV[4] .. ':active:' .. attemptId) == 'proof:' .. ARGV[5] then
				redis.call('DEL', ARGV[4] .. ':active:' .. attemptId)
			end
			redis.call('DEL', KEYS[1])
			return fields
			""");

	private final StringRedisTemplate redis;

	public RedisGoogleAuthenticationStoreAdapter(StringRedisTemplate redis) {
		this.redis = redis;
	}

	@Override
	public void saveAttempt(GoogleAuthenticationAttempt attempt) {
		Long saved = execute(SAVE_ATTEMPT,
				List.of(attemptKey(attempt.getAttemptId()), oidcKey(attempt.getOidcStateHash()), activeKey(attempt.getAttemptId())),
				attempt.getAttemptId(), attempt.getPurpose().name(), attempt.getClient().name(), empty(attempt.getUserId()),
				attempt.getClientState(), attempt.getClientPkceChallenge(), attempt.getOidcStateHash(), attempt.getNonce(),
				attempt.getOidcPkceVerifier(), attempt.getAttemptExpiresAt().toString(), epochMillis(attempt.getAttemptExpiresAt()));
		if (saved != 1L) throw GoogleAuthException.stateConflict();
	}

	@Override
	public Optional<GoogleAuthenticationAttempt> claimCallbackByOidcStateHash(String oidcStateHash) {
		String oidcKey = oidcKey(oidcStateHash);
		String attemptId = execute(() -> redis.opsForValue().get(oidcKey));
		if (attemptId == null) return Optional.empty();
		List<?> fields = execute(CLAIM_CALLBACK,
				List.of(oidcKey, attemptKey(attemptId)), attemptId);
		return mapResult(fields).map(this::toAttempt);
	}

	@Override
	public boolean completeCallback(
			String attemptId,
			String completionCodeHash,
			GoogleOidcIdentity identity,
			LocalDateTime completionExpiresAt) {
		Long completed = execute(COMPLETE_CALLBACK,
				List.of(attemptKey(attemptId), completionKey(completionCodeHash), activeKey(attemptId)),
				attemptId, completionCodeHash, identity.subject(), identity.email(),
				epochMillis(completionExpiresAt), PREFIX);
		return completed == 1L;
	}

	@Override
	public void terminateCallback(String attemptId) {
		execute(TERMINATE_CALLBACK,
				List.of(attemptKey(attemptId), activeKey(attemptId)), attemptId, PREFIX);
	}

	@Override
	public GoogleAuthenticationCancellationResult cancelAttempt(String attemptId, String clientPkceChallenge) {
		Long cancelled = execute(CANCEL_ATTEMPT,
				List.of(attemptKey(attemptId), activeKey(attemptId)), clientPkceChallenge, PREFIX);
		if (cancelled == 0L) return GoogleAuthenticationCancellationResult.INVALID_CREDENTIAL;
		if (cancelled < 0L) return GoogleAuthenticationCancellationResult.STATE_CONFLICT;
		return GoogleAuthenticationCancellationResult.CANCELLED;
	}

	@Override
	public Optional<GoogleAuthenticationProof> exchangeCompletionCode(
			String attemptId,
			String completionCodeHash,
			String clientPkceChallenge,
			GoogleAuthenticationPurpose expectedPurpose,
			String userId,
			String googleProofHash,
			LocalDateTime proofExpiresAt) {
		List<?> fields = execute(EXCHANGE_COMPLETION_CODE,
				List.of(completionKey(completionCodeHash), proofKey(googleProofHash)),
				attemptId, clientPkceChallenge, expectedPurpose == null ? "" : expectedPurpose.name(),
				empty(userId), googleProofHash, epochMillis(proofExpiresAt), PREFIX);
		return mapResult(fields).map(this::toProof);
	}

	@Override
	public Optional<GoogleAuthenticationProof> loadProof(
			String proofHash,
			GoogleAuthenticationPurpose purpose,
			GoogleAuthenticationClient client,
			String userId) {
		List<?> fields = execute(LOAD_PROOF, List.of(proofKey(proofHash)),
				purpose.name(), client.name(), empty(userId));
		return mapResult(fields).map(this::toProof);
	}

	@Override
	public Optional<GoogleAuthenticationProof> consumeProof(
			String proofHash,
			GoogleAuthenticationPurpose purpose,
			GoogleAuthenticationClient client,
			String userId) {
		List<?> fields = execute(CONSUME_PROOF, List.of(proofKey(proofHash)),
				purpose.name(), client.name(), empty(userId), PREFIX, proofHash);
		return mapResult(fields).map(this::toProof);
	}

	private static String attemptKey(String attemptId) {
		return PREFIX + ":attempt:" + attemptId;
	}

	private static String oidcKey(String oidcStateHash) {
		return PREFIX + ":oidc:" + oidcStateHash;
	}

	private static String completionKey(String completionCodeHash) {
		return PREFIX + ":completion:" + completionCodeHash;
	}

	private static String proofKey(String proofHash) {
		return PREFIX + ":proof:" + proofHash;
	}

	private static String activeKey(String attemptId) {
		return PREFIX + ":active:" + attemptId;
	}

	private GoogleAuthenticationAttempt toAttempt(Map<String, String> fields) {
		return new GoogleAuthenticationAttempt(
				fields.get("attemptId"),
				GoogleAuthenticationPurpose.valueOf(fields.get("purpose")),
				GoogleAuthenticationClient.valueOf(fields.get("client")),
				nullIfEmpty(fields.get("userId")),
				fields.get("clientState"),
				fields.get("clientPkceChallenge"),
				fields.get("oidcStateHash"),
				fields.get("nonce"),
				fields.get("oidcPkceVerifier"),
				LocalDateTime.parse(fields.get("attemptExpiresAt")));
	}

	private GoogleAuthenticationProof toProof(Map<String, String> fields) {
		return new GoogleAuthenticationProof(
				fields.get("attemptId"),
				GoogleAuthenticationPurpose.valueOf(fields.get("purpose")),
				GoogleAuthenticationClient.valueOf(fields.get("client")),
				nullIfEmpty(fields.get("userId")),
				fields.get("googleSubject"),
				fields.get("googleEmail"),
				Instant.ofEpochMilli(Long.parseLong(fields.get("expiresAt")))
						.atZone(ZoneOffset.UTC)
						.toLocalDateTime());
	}

	private <T> T execute(DefaultRedisScript<T> script, List<String> keys, Object... arguments) {
		T result = execute(() -> redis.execute(script, keys, stringify(arguments)));
		if (result == null) throw GoogleAuthException.unavailable();
		return result;
	}

	private <T> T execute(Supplier<T> action) {
		try {
			return action.get();
		} catch (DataAccessException exception) {
			if (isAvailabilityFailure(exception)) throw GoogleAuthException.unavailable();
			throw exception;
		}
	}

	private boolean isAvailabilityFailure(Throwable failure) {
		for (Throwable current = failure; current != null; current = current.getCause()) {
			if (current instanceof RedisCommandExecutionException commandFailure) {
				String message = commandFailure.getMessage();
				if (message != null && (message.equals("OOM") || message.startsWith("OOM ")
						|| message.equals("MISCONF") || message.startsWith("MISCONF "))) return true;
			}
			if (current instanceof DataAccessResourceFailureException
					|| current instanceof TransientDataAccessException
					|| current instanceof RecoverableDataAccessException
					|| current instanceof RedisConnectionFailureException
					|| current instanceof RedisLoadingException
					|| current instanceof RedisBusyException
					|| current instanceof RedisReadOnlyException
					|| current instanceof SocketTimeoutException
					|| current instanceof TimeoutException) return true;
		}
		return false;
	}

	private static Object[] stringify(Object[] arguments) {
		Object[] strings = new Object[arguments.length];
		for (int index = 0; index < arguments.length; index++) strings[index] = String.valueOf(arguments[index]);
		return strings;
	}

	private static Optional<Map<String, String>> mapResult(List<?> result) {
		if (result.isEmpty()) return Optional.empty();
		Map<String, String> fields = new LinkedHashMap<>();
		for (int index = 0; index + 1 < result.size(); index += 2) {
			fields.put(String.valueOf(result.get(index)), String.valueOf(result.get(index + 1)));
		}
		return fields.isEmpty() ? Optional.empty() : Optional.of(fields);
	}

	private static String empty(String value) {
		return value == null ? "" : value;
	}

	private static String nullIfEmpty(String value) {
		return value == null || value.isEmpty() ? null : value;
	}

	private static long epochMillis(LocalDateTime value) {
		return value.toInstant(ZoneOffset.UTC).toEpochMilli();
	}

	private static DefaultRedisScript<Long> longScript(String source) {
		return new DefaultRedisScript<>(source, Long.class);
	}

	private static DefaultRedisScript<List> listScript(String source) {
		return new DefaultRedisScript<>(source, List.class);
	}

}
