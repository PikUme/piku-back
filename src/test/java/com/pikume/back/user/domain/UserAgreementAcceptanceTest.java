package com.pikume.back.user.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class UserAgreementAcceptanceTest {

	@Test
	@DisplayName("동의하지 않은 필수 항목만 도메인 오류로 보고한다")
	void rejectsEveryInvalidSelectionCombination() {
		assertMissing(false, false, UserAgreementType.TERMS, UserAgreementType.PRIVACY);
		assertMissing(false, true, UserAgreementType.TERMS);
		assertMissing(true, false, UserAgreementType.PRIVACY);
	}

	@Test
	@DisplayName("두 필수 동의는 현재 버전과 같은 UTC 시각을 가진 정확한 이력으로 만든다")
	void createsCurrentAgreementRecordsAtOneUtcInstant() {
		Clock clock = Clock.fixed(Instant.parse("2026-12-12T02:30:15.123456Z"), ZoneId.of("Asia/Seoul"));
		LocalDateTime expectedAcceptedAt = LocalDateTime.of(2026, 12, 12, 2, 30, 15, 123_456_000);

		UserAgreementAcceptance acceptance = UserAgreementAcceptance.forSignup(true, true, clock);
		List<UserAgreement> records = acceptance.forUser("user-id");

		assertThat(acceptance.acceptedAt()).isEqualTo(expectedAcceptedAt);
		assertThat(records).extracting(UserAgreement::userId).containsOnly("user-id");
		assertThat(records).extracting(UserAgreement::agreementType)
				.containsExactly(UserAgreementType.TERMS, UserAgreementType.PRIVACY);
		assertThat(records).extracting(UserAgreement::agreementVersion).containsOnly("2025-07-24");
		assertThat(records).extracting(UserAgreement::acceptedAt)
				.containsExactly(expectedAcceptedAt, expectedAcceptedAt);
	}

	private static void assertMissing(boolean termsAccepted, boolean privacyAccepted,
			UserAgreementType... expectedMissing) {
		assertThatThrownBy(() -> UserAgreementAcceptance.forSignup(termsAccepted, privacyAccepted))
				.isInstanceOfSatisfying(UserAgreementConsentRequiredException.class,
						exception -> assertThat(exception.missingTypes()).containsExactlyInAnyOrder(expectedMissing));
	}
}
