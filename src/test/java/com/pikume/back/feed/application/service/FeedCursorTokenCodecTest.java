package com.pikume.back.feed.application.service;

import com.pikume.back.feed.application.dto.FeedBucket;
import com.pikume.back.feed.application.dto.FeedCursor;
import com.pikume.back.feed.application.exception.InvalidFeedCursorException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

@SpringJUnitConfig(classes = {JacksonAutoConfiguration.class, FeedCursorTokenCodec.class})
@DisplayName("FeedCursorTokenCodec")
class FeedCursorTokenCodecTest {

	private final FeedCursorTokenCodec codec;

	@Autowired
	FeedCursorTokenCodecTest(FeedCursorTokenCodec codec) {
		this.codec = codec;
	}

	@Test
	@DisplayName("정렬 모드와 기록일 도입 전에 발급한 추천순 cursor를 읽는다")
	void readsLegacyRecommendedCursor() {
		String legacyJson = "{\"bucket\":\"NOT_CONSUMED_PUBLIC\",\"likeCount\":12,"
				+ "\"commentCount\":3,\"createdAt\":\"2026-05-31T12:34:56.123456\",\"diaryId\":42}";
		String token = encodeJson(legacyJson);

		FeedCursor cursor = codec.decode(token);

		assertThat(cursor).isEqualTo(new FeedCursor(FeedBucket.NOT_CONSUMED_PUBLIC, 12, 3,
				LocalDateTime.of(2026, 5, 31, 12, 34, 56, 123456000), 42));
	}

	@Test
	@DisplayName("잘못된 Base64와 날짜 변환 오류를 피드 cursor 예외로 처리한다")
	void mapsDecodingFailures() {
		assertThatThrownBy(() -> codec.decode("%%%"))
				.isInstanceOf(InvalidFeedCursorException.class);
		assertThatThrownBy(() -> codec.decode(encodeJson("{\"createdAt\":\"invalid-date\"}")))
				.isInstanceOf(InvalidFeedCursorException.class);
	}

	@Test
	@DisplayName("JSON 직렬화 실패를 피드 cursor 예외로 처리한다")
	void mapsEncodingFailure() {
		ObjectMapper mapper = mock(ObjectMapper.class);
		FeedCursor cursor = new FeedCursor(FeedBucket.NOT_CONSUMED_PUBLIC, 12, 3,
				LocalDateTime.of(2026, 5, 31, 12, 34, 56), 42);
		given(mapper.writeValueAsString(cursor)).willThrow(mock(JacksonException.class));
		FeedCursorTokenCodec failingCodec = new FeedCursorTokenCodec(mapper);

		assertThatThrownBy(() -> failingCodec.encode(cursor))
				.isInstanceOf(InvalidFeedCursorException.class);
	}

	private static String encodeJson(String json) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
	}
}
