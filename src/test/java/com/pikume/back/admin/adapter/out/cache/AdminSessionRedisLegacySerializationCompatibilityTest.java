package com.pikume.back.admin.adapter.out.cache;

import tools.jackson.databind.ObjectMapper;
import com.pikume.back.admin.application.port.out.AdminSessionCacheEntry;
import com.pikume.back.admin.domain.AdminSessionPhase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.SerializationException;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

@DisplayName("기존 Redis 세션 저장 형식")
class AdminSessionRedisLegacySerializationCompatibilityTest {

	// Spring Data Redis 3.5.0, Jackson 2.19.0, JavaTimeModule로 생성한 예제.
	private static final String LEGACY_SESSION_JSON = """
			{
			  "@class": "com.pikume.back.admin.application.port.out.AdminSessionCacheEntry",
			  "sessionId": "session-1",
			  "adminId": "admin-1",
			  "phase": "AUTHENTICATED",
			  "sessionTokenHash": "session-hash",
			  "csrfTokenHash": "csrf-hash",
			  "authenticationVersion": 3,
			  "absoluteExpiresAt": [2026, 6, 18, 18, 0],
			  "idleExpiresAt": [2026, 6, 18, 10, 30]
			}
			""";

	@Test
	@SuppressWarnings("unchecked")
	@DisplayName("기존 세션을 읽고 다시 쓴 값을 기존 JSON 구조와 비교한다")
	void readsAndRewritesLegacyAdminSession() throws Exception {
		RedisSerializer<AdminSessionCacheEntry> current = (RedisSerializer<AdminSessionCacheEntry>) new AdminSessionRedisConfig()
				.adminSessionRedisTemplate(mock(RedisConnectionFactory.class)).getValueSerializer();
		AdminSessionCacheEntry expected = new AdminSessionCacheEntry(
				"session-1", "admin-1", AdminSessionPhase.AUTHENTICATED,
				"session-hash", "csrf-hash", 3L,
				LocalDateTime.of(2026, 6, 18, 18, 0),
				LocalDateTime.of(2026, 6, 18, 10, 30));

		AdminSessionCacheEntry read = current.deserialize(LEGACY_SESSION_JSON.getBytes(java.nio.charset.StandardCharsets.UTF_8));
		byte[] rewritten = current.serialize(read);

		assertThat(read).isEqualTo(expected);
		ObjectMapper mapper = new ObjectMapper();
		assertThat(mapper.readTree(rewritten)).isEqualTo(mapper.readTree(LEGACY_SESSION_JSON));
	}

	@Test
	@SuppressWarnings("unchecked")
	@DisplayName("허용되지 않은 타입 이름은 역직렬화하지 않는다")
	void rejectsUnknownTypeName() {
		RedisSerializer<AdminSessionCacheEntry> serializer = (RedisSerializer<AdminSessionCacheEntry>)
				new AdminSessionRedisConfig().adminSessionRedisTemplate(mock(RedisConnectionFactory.class))
						.getValueSerializer();
		byte[] payload = LEGACY_SESSION_JSON.replace(
				"com.pikume.back.admin.application.port.out.AdminSessionCacheEntry", "java.lang.Runtime")
				.getBytes(java.nio.charset.StandardCharsets.UTF_8);

		assertThatThrownBy(() -> serializer.deserialize(payload)).isInstanceOf(SerializationException.class);
	}

}
