package com.pikume.back.recommendation.adapter.out.persistence;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("기존 추천 JSON 저장 형식")
class RecommendationLegacyJsonCompatibilityTest {

	@Test
	@DisplayName("기존 친화도 JSON을 읽고 다시 쓴 값을 기존 형식으로 읽는다")
	void readsAndRewritesLegacyAffinities() throws Exception {
		TopicAffinitiesConverter converter = new TopicAffinitiesConverter();
		Map<String, Double> expected = Map.of("travel", 0.6, "food", 0.25);

		var value = converter.convertToEntityAttribute("{\"travel\":0.6,\"food\":0.25}");
		String rewritten = converter.convertToDatabaseColumn(value);

		assertThat(value.values()).isEqualTo(expected);
		assertThat(new ObjectMapper().readValue(rewritten, new TypeReference<Map<String, Double>>() {}))
				.isEqualTo(expected);
	}

	@Test
	@DisplayName("기존 점수 JSON을 읽고 다시 쓴 값을 기존 형식으로 읽는다")
	void readsAndRewritesLegacyScores() throws Exception {
		TopicScoresConverter converter = new TopicScoresConverter();
		Map<String, Double> expected = Map.of("daily", 1.0, "food", 0.9);

		var value = converter.convertToEntityAttribute("{\"daily\":1.0,\"food\":0.9}");
		String rewritten = converter.convertToDatabaseColumn(value);

		assertThat(value.values()).isEqualTo(expected);
		assertThat(new ObjectMapper().readValue(rewritten, new TypeReference<Map<String, Double>>() {}))
				.isEqualTo(expected);
	}
}
