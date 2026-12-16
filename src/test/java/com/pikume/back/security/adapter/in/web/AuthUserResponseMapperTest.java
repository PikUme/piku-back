package com.pikume.back.security.adapter.in.web;

import com.pikume.back.security.principal.UserPrincipal;
import com.pikume.back.global.port.out.ResolveObjectUrlPort;
import com.pikume.back.user.auth.application.dto.LoginResult;
import com.pikume.back.user.application.dto.UserAvatarReference;
import com.pikume.back.user.application.dto.UserIdentityView;
import com.pikume.back.security.adapter.in.web.dto.response.UserInfo;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

@ExtendWith(MockitoExtension.class)
@DisplayName("AuthUserResponseMapper")
class AuthUserResponseMapperTest {

	@InjectMocks
	private AuthUserResponseMapper authUserResponseMapper;

	@Mock
	private ResolveObjectUrlPort resolveObjectUrlPort;

	@Test
	@DisplayName("로그인 사용자 정보의 avatar path를 display URL로 변환한다")
	void convertsLoginUserAvatarPathToDisplayUrl() {
		LoginResult.UserInfo rawUserInfo = new LoginResult.UserInfo(
				"user-1",
				"pikume",
				new UserAvatarReference(
						"public/characters/fixed/base_image_1.webp", false, true),
				true);
		given(resolveObjectUrlPort.resolveObjectUrl(
				"public/characters/fixed/base_image_1.webp",
				true))
				.willReturn("https://assets.example.com/piku/public/characters/fixed/base_image_1.webp");

		UserInfo result = authUserResponseMapper.toDisplayUserInfo(rawUserInfo);

		assertThat(result.getAvatarUrl())
				.isEqualTo("https://assets.example.com/piku/public/characters/fixed/base_image_1.webp");
		assertThat(result.isOnboardingRequired()).isTrue();
	}

	@Test
	@DisplayName("인증 principal의 avatar path를 display URL로 변환한다")
	void convertsCurrentUserPrincipalAvatarPathToDisplayUrl() {
		UserPrincipal userDetails = UserPrincipal.from(new UserIdentityView(
				"user-1", null, "pikume", new UserAvatarReference("generated.webp", false, false), true));
		given(resolveObjectUrlPort.resolveObjectUrl(
				"generated.webp",
				false))
				.willReturn("https://assets.example.com/private/generated.webp");

		UserInfo result = authUserResponseMapper.toDisplayUserInfo(userDetails);

		assertThat(result.getAvatarUrl())
				.isEqualTo("https://assets.example.com/private/generated.webp");
		assertThat(result.isOnboardingRequired()).isTrue();
	}
}
