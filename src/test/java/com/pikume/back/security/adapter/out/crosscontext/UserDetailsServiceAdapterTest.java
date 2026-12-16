package com.pikume.back.security.adapter.out.crosscontext;

import com.pikume.back.security.principal.UserPrincipal;
import com.pikume.back.user.application.dto.UserAvatarReference;
import com.pikume.back.user.application.dto.UserIdentityView;
import com.pikume.back.user.application.port.in.QueryUserIdentityUseCase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

@ExtendWith(MockitoExtension.class)
@DisplayName("UserDetailsServiceAdapter")
class UserDetailsServiceAdapterTest {

	@Mock
	private QueryUserIdentityUseCase queryUserIdentityUseCase;

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	@DisplayName("UserPrincipal에 가입 마무리 상태를 그대로 전달한다")
	void preservesOnboardingState(boolean onboardingRequired) {
		UserIdentityView user = new UserIdentityView(
				"user-1",
				null,
				"nickname",
				new UserAvatarReference("avatar.webp", false, false),
				onboardingRequired);
		given(queryUserIdentityUseCase.queryUserIdentityById("user-1")).willReturn(Optional.of(user));

		UserDetailsServiceAdapter adapter = new UserDetailsServiceAdapter(queryUserIdentityUseCase);
		UserPrincipal principal = (UserPrincipal) adapter.loadUserByUsername("user-1");

		assertThat(principal.getId()).isEqualTo("user-1");
		assertThat(principal.getAvatarReference()).isEqualTo(user.avatarReference());
		assertThat(principal.isOnboardingRequired()).isEqualTo(onboardingRequired);
	}
}
