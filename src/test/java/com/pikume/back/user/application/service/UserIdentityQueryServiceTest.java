package com.pikume.back.user.application.service;

import com.pikume.back.user.application.dto.AvatarCharacterSelection;
import com.pikume.back.user.application.dto.UserAvatarReference;
import com.pikume.back.user.application.dto.UserIdentityView;
import com.pikume.back.user.application.port.out.LoadUserForAuthenticationPort;
import com.pikume.back.user.domain.User;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

@DisplayName("UserIdentityQueryService")
class UserIdentityQueryServiceTest {

	private final LoadUserForAuthenticationPort users = mock(LoadUserForAuthenticationPort.class);
	private final UserAvatarReferenceResolver avatarResolver = mock(UserAvatarReferenceResolver.class);
	private final UserIdentityQueryService service = new UserIdentityQueryService(users, avatarResolver);

	@Test
	@DisplayName("사용자 ID로 기존 회원의 인증 식별 정보를 조회한다")
	void queryUserIdentityByIdReturnsCompleteUserIdentity() {
		User user = new User("user-id", "user@example.com", "encoded-password", "pikume", 1L);
		AvatarCharacterSelection selection = new AvatarCharacterSelection("user-id", 1L);
		UserAvatarReference avatarReference = new UserAvatarReference("avatar.webp", false, true);
		given(users.loadForSession("user-id")).willReturn(Optional.of(user));
		given(avatarResolver.resolveRequired(List.of(selection))).willReturn(Map.of(selection, avatarReference));

		Optional<UserIdentityView> result = service.queryUserIdentityById("user-id");

		assertThat(result).isPresent();
		UserIdentityView identity = result.orElseThrow();
		assertThat(identity.id()).isEqualTo("user-id");
		assertThat(identity.passwordHash()).isEqualTo("encoded-password");
		assertThat(identity.nickname()).isEqualTo("pikume");
		assertThat(identity.avatarReference()).isEqualTo(avatarReference);
		assertThat(identity.onboardingRequired()).isFalse();
	}

	@Test
	@DisplayName("이메일로 기존 회원의 인증 식별 정보를 조회한다")
	void queryUserIdentityByEmailReturnsCompleteUserIdentity() {
		User user = new User("user-id", "user@example.com", "encoded-password", "pikume", 1L);
		AvatarCharacterSelection selection = new AvatarCharacterSelection("user-id", 1L);
		UserAvatarReference avatarReference = new UserAvatarReference("avatar.webp", false, true);
		given(users.loadForLogin("user@example.com")).willReturn(Optional.of(user));
		given(avatarResolver.resolveRequired(List.of(selection))).willReturn(Map.of(selection, avatarReference));

		Optional<UserIdentityView> result = service.queryUserIdentityByEmail("user@example.com");

		assertThat(result).isPresent();
		UserIdentityView identity = result.orElseThrow();
		assertThat(identity.id()).isEqualTo("user-id");
		assertThat(identity.passwordHash()).isEqualTo("encoded-password");
		assertThat(identity.nickname()).isEqualTo("pikume");
		assertThat(identity.avatarReference()).isEqualTo(avatarReference);
		assertThat(identity.onboardingRequired()).isFalse();
	}

	@Test
	@DisplayName("가입 미완료 회원의 상태를 인증 조회 모델에 전달한다")
	void includesOnboardingStateInIdentityView() {
		User user = new User("user-id", "user@example.com", null, "temporary", 1L);
		user.markOnboardingRequired();
		AvatarCharacterSelection selection = new AvatarCharacterSelection("user-id", 1L);
		UserAvatarReference avatarReference = new UserAvatarReference("avatar.webp", false, false);
		given(users.loadForSession("user-id")).willReturn(Optional.of(user));
		given(avatarResolver.resolveRequired(List.of(selection))).willReturn(Map.of(selection, avatarReference));

		Optional<UserIdentityView> result = service.queryUserIdentityById("user-id");

		assertThat(result).isPresent();
		UserIdentityView identity = result.orElseThrow();
		assertThat(identity.id()).isEqualTo("user-id");
		assertThat(identity.passwordHash()).isNull();
		assertThat(identity.nickname()).isEqualTo("temporary");
		assertThat(identity.avatarReference()).isEqualTo(avatarReference);
		assertThat(identity.onboardingRequired()).isTrue();
	}
}
