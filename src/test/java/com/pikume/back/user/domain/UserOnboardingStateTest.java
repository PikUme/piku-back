package com.pikume.back.user.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("User onboarding state")
class UserOnboardingStateTest {

	private static final Clock ACCEPTANCE_CLOCK = Clock.fixed(
			Instant.parse("2026-12-11T03:00:00Z"), ZoneOffset.UTC);

	@Test
	@DisplayName("기존 생성 경로는 가입 완료 상태를 유지한다")
	void existingUserConstructionIsComplete() {
		User user = new User("user@example.com", "hashed", "nickname", 1L);

		assertThat(user.isOnboardingRequired()).isFalse();
	}

	@Test
	@DisplayName("검증된 동의가 있으면 미완료 상태를 완료로 전환한다")
	void completesOnboardingWithValidatedAgreementAcceptance() {
		User user = new User("user@example.com", null, "temporary", 1L);
		user.markOnboardingRequired();
		UserAgreementAcceptance acceptance = acceptance();

		assertThat(user.completeOnboarding(acceptance)).isTrue();

		assertThat(user.isOnboardingRequired()).isFalse();
		assertThat(acceptance.forUser("user-id"))
				.extracting(UserAgreement::agreementType)
				.containsExactly(UserAgreementType.TERMS, UserAgreementType.PRIVACY);
		assertThat(acceptance.forUser("user-id"))
				.extracting(UserAgreement::acceptedAt)
				.containsOnly(acceptance.acceptedAt());
	}

	@Test
	@DisplayName("완료 회원의 상태는 반복 동의로 변경되지 않는다")
	void doesNotChangeAlreadyCompleteUser() {
		User user = new User("user@example.com", null, "temporary", 1L);

		assertThat(user.completeOnboarding(acceptance())).isFalse();
		assertThat(user.isOnboardingRequired()).isFalse();
	}

	@Test
	@DisplayName("검증된 동의가 없으면 가입 완료로 전환하지 않는다")
	void requiresValidatedAgreementAcceptance() {
		User user = new User("user@example.com", null, "temporary", 1L);
		user.markOnboardingRequired();

		assertThatThrownBy(() -> user.completeOnboarding(null))
				.isInstanceOf(NullPointerException.class);
		assertThat(user.isOnboardingRequired()).isTrue();
	}

	private static UserAgreementAcceptance acceptance() {
		return UserAgreementAcceptance.forSignup(true, true, ACCEPTANCE_CLOCK);
	}
}
