package com.pikume.back.user.auth.adapter.in.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pikume.back.global.error.ProblemDetailFactory;
import com.pikume.back.global.exception.ProblemDetailFallbackExceptionResolver;
import com.pikume.back.user.auth.adapter.out.cache.RedisGoogleAuthenticationStoreAdapter;
import com.pikume.back.user.auth.application.exception.GoogleAuthException;
import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationAvailabilityPort;
import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationClientCallbackPort;
import com.pikume.back.user.auth.application.port.out.GoogleOidcAuthenticationPort;
import com.pikume.back.user.auth.application.service.GoogleAuthenticationLifecycleService;
import io.lettuce.core.RedisBusyException;
import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.RedisLoadingException;
import io.lettuce.core.RedisReadOnlyException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@DisplayName("Google Redis availability HTTP mapping")
class GoogleRedisAvailabilityHttpTest {

	private static final String ATTEMPT_BODY = "{\"purpose\":\"LOGIN\",\"client\":\"WEB\","
			+ "\"codeChallenge\":\"" + "A".repeat(43) + "\",\"state\":\"state\"}";

	@Test
	@DisplayName("wrapped Redis availability failures map to Google unavailable")
	void mapsKnownRedisServerStatesToUnavailable() throws Exception {
		List<RedisCommandExecutionException> failures = List.of(
				new RedisLoadingException("Redis is loading"),
				new RedisBusyException("Redis is busy"),
				new RedisReadOnlyException("Replica is read-only"),
				new RedisCommandExecutionException("OOM command not allowed when used memory exceeds maxmemory"),
				new RedisCommandExecutionException("MISCONF Redis is configured to save RDB snapshots"));

		for (RedisCommandExecutionException failure : failures) {
			StringRedisTemplate redis = redisThrowing(failure);
			MockMvc mockMvc = googleProblemMvc(controller(redis));

			MvcResult result = mockMvc.perform(post("/api/auth/google/attempts")
						.contentType(MediaType.APPLICATION_JSON)
						.content(ATTEMPT_BODY))
				.andExpect(status().isServiceUnavailable())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.title").value("Service Unavailable"))
				.andExpect(jsonPath("$.instance").value("/api/auth/google/attempts"))
				.andExpect(jsonPath("$.type").value("https://api.pikume.com/problems/google/unavailable"))
				.andExpect(jsonPath("$.status").value(503))
				.andExpect(jsonPath("$.code").value("GOOGLE_UNAVAILABLE"))
				.andExpect(jsonPath("$.detail").value("Google 인증을 일시적으로 사용할 수 없습니다. 잠시 후 다시 시도해 주세요."))
				.andExpect(header().string("Retry-After", "3"))
				.andReturn();
			assertThat(result.getResolvedException()).isInstanceOf(GoogleAuthException.class);
			verify(redis).execute(any(RedisScript.class), anyList(), any(Object[].class));
		}
	}

	@Test
	@DisplayName("ordinary Redis command errors retain the existing internal server error")
	void keepsOrdinaryRedisCommandFailureAsInternalServerError() throws Exception {
		List<String> messages = List.of(
				"ERR script error",
				"ERR script failed with OOM or MISCONF",
				"OOMISH command failed",
				"MISCONFIRM command failed");
		for (String message : messages) {
			RedisCommandExecutionException failure = new RedisCommandExecutionException(message);
			StringRedisTemplate redis = redisThrowing(failure);
			MockMvc mockMvc = fallbackMvc(controller(redis));

			MvcResult result = mockMvc.perform(post("/api/auth/google/attempts")
						.contentType(MediaType.APPLICATION_JSON)
						.content(ATTEMPT_BODY))
				.andExpect(status().isInternalServerError())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.type").value("https://api.pikume.com/problems/common/internal-server-error"))
				.andExpect(jsonPath("$.status").value(500))
				.andExpect(jsonPath("$.code").doesNotExist())
				.andExpect(header().doesNotExist("Retry-After"))
				.andReturn();
			assertThat(result.getResolvedException()).isInstanceOf(RedisSystemException.class).hasCause(failure);
			verify(redis).execute(any(RedisScript.class), anyList(), any(Object[].class));
		}
	}

	private static StringRedisTemplate redisThrowing(RedisCommandExecutionException commandFailure) {
		StringRedisTemplate redis = mock(StringRedisTemplate.class);
		doThrow(new RedisSystemException("Redis command failed", commandFailure))
				.when(redis).execute(any(RedisScript.class), anyList(), any(Object[].class));
		return redis;
	}

	private static GoogleAuthenticationController controller(StringRedisTemplate redis) {
		RedisGoogleAuthenticationStoreAdapter store = new RedisGoogleAuthenticationStoreAdapter(redis);
		GoogleAuthenticationAvailabilityPort availability = mock(GoogleAuthenticationAvailabilityPort.class);
		given(availability.isEnabled()).willReturn(true);
		GoogleOidcAuthenticationPort oidc = mock(GoogleOidcAuthenticationPort.class);
		given(oidc.createAuthorizationUrl(anyString(), anyString(), anyString()))
				.willReturn("https://accounts.google.com/o/oauth2/v2/auth");
		GoogleAuthenticationLifecycleService lifecycle = new GoogleAuthenticationLifecycleService(
				store,
				availability,
				oidc,
				mock(GoogleAuthenticationClientCallbackPort.class),
				Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));
		return new GoogleAuthenticationController(lifecycle, lifecycle, lifecycle, lifecycle);
	}

	private static MockMvc googleProblemMvc(Object controller) {
		ProblemDetailFactory factory = new ProblemDetailFactory();
		return MockMvcBuilders.standaloneSetup(controller)
				.setControllerAdvice(new GoogleAuthExceptionHandler(factory))
				.build();
	}

	private static MockMvc fallbackMvc(Object controller) {
		ProblemDetailFactory factory = new ProblemDetailFactory();
		StaticApplicationContext context = new StaticApplicationContext();
		context.getBeanFactory().registerSingleton(
				"googleAuthExceptionHandler", new GoogleAuthExceptionHandler(factory));
		context.refresh();
		ExceptionHandlerExceptionResolver adviceResolver = new ExceptionHandlerExceptionResolver();
		adviceResolver.setApplicationContext(context);
		adviceResolver.afterPropertiesSet();

		return MockMvcBuilders.standaloneSetup(controller)
				.setHandlerExceptionResolvers(
						adviceResolver,
						new ProblemDetailFallbackExceptionResolver(new ObjectMapper(), factory, Optional.empty()))
				.build();
	}
}
