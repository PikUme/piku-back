package com.pikume.back.diary.application.service;

import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.pikume.back.diary.application.dto.DiaryGalleryCursor;
import com.pikume.back.diary.application.exception.InvalidDiaryGalleryCursorException;

import java.time.LocalDate;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("DiaryGalleryCursorTokenCodec")
class DiaryGalleryCursorTokenCodecTest {

	private final DiaryGalleryCursorTokenCodec codec = new DiaryGalleryCursorTokenCodec(
			JsonMapper.builder().build());

	@Test
	@DisplayName("갤러리 cursor를 opaque token으로 인코딩하고 다시 디코딩한다")
	void encodesAndDecodesCursor() {
		DiaryGalleryCursor cursor = new DiaryGalleryCursor(LocalDate.of(2026, 5, 31), 42L);

		String token = codec.encode(cursor);
		DiaryGalleryCursor decoded = codec.decode(token);

		assertThat(token).isNotBlank();
		assertThat(decoded).isEqualTo(cursor);
	}

	@Test
	@DisplayName("기존 JSON 날짜 형식의 갤러리 cursor를 읽고 같은 형식으로 쓴다")
	void preservesLegacyCursorFormat() {
		String legacyJson = "{\"date\":\"2026-05-31\",\"diaryId\":42}";
		String legacyToken = Base64.getUrlEncoder().withoutPadding()
				.encodeToString(legacyJson.getBytes(StandardCharsets.UTF_8));

		DiaryGalleryCursor cursor = new DiaryGalleryCursor(LocalDate.of(2026, 5, 31), 42L);
		assertThat(codec.decode(legacyToken)).isEqualTo(cursor);
		assertThat(new String(Base64.getUrlDecoder().decode(codec.encode(cursor)), StandardCharsets.UTF_8))
				.isEqualTo(legacyJson);
	}

	@Test
	@DisplayName("빈 cursor token은 첫 페이지로 해석한다")
	void decodesBlankCursorAsFirstPage() {
		assertThat(codec.decode(null)).isNull();
		assertThat(codec.decode(" ")).isNull();
	}

	@Test
	@DisplayName("형식이 잘못된 cursor token은 갤러리 cursor 예외를 던진다")
	void rejectsMalformedCursor() {
		assertThatThrownBy(() -> codec.decode("not-base64"))
				.isInstanceOf(InvalidDiaryGalleryCursorException.class);
	}

	@Test
	@DisplayName("정렬 키가 부족한 cursor token은 갤러리 cursor 예외를 던진다")
	void rejectsCursorMissingSortKey() {
		String token = codec.encode(new DiaryGalleryCursor(LocalDate.of(2026, 5, 31), 0L));

		assertThatThrownBy(() -> codec.decode(token))
				.isInstanceOf(InvalidDiaryGalleryCursorException.class);
	}
}
