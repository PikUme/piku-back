package com.pikume.back.admin.adapter.out.cache;

import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.annotation.JsonTypeName;
import com.pikume.back.admin.application.port.out.AdminSessionCacheEntry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.JacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;

@Configuration
public class AdminSessionRedisConfig {

	@Bean
	public RedisTemplate<String, AdminSessionCacheEntry> adminSessionRedisTemplate(
			RedisConnectionFactory connectionFactory) {
		JsonMapper mapper = JsonMapper.builder()
				.addMixIn(AdminSessionCacheEntry.class, LegacySessionType.class)
				.enable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
				.build();

		RedisTemplate<String, AdminSessionCacheEntry> template = new RedisTemplate<>();
		template.setConnectionFactory(connectionFactory);
		template.setKeySerializer(new StringRedisSerializer());
		template.setHashKeySerializer(new StringRedisSerializer());
		JacksonJsonRedisSerializer<AdminSessionCacheEntry> serializer =
				new JacksonJsonRedisSerializer<>(mapper, AdminSessionCacheEntry.class);
		template.setValueSerializer(serializer);
		template.setHashValueSerializer(serializer);
		template.afterPropertiesSet();
		return template;
	}

	// 기존 @class 값은 타입 이름으로만 취급해 임의 클래스 조회를 방지한다.
	@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "@class")
	@JsonTypeName("com.pikume.back.admin.application.port.out.AdminSessionCacheEntry")
	private abstract static class LegacySessionType {
	}
}
