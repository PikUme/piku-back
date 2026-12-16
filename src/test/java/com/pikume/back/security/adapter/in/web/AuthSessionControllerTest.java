package com.pikume.back.security.adapter.in.web;

import com.pikume.back.security.principal.UserPrincipal;
import com.pikume.back.user.application.dto.UserAvatarReference;
import com.pikume.back.user.application.dto.UserIdentityView;
import com.pikume.back.global.error.ProblemDetailFactory;
import com.pikume.back.security.adapter.in.web.problem.SecurityProblemType;
import com.pikume.back.security.adapter.in.web.dto.response.UserInfo;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@DisplayName("AuthSessionController")
class AuthSessionControllerTest {

	private final ProblemDetailFactory problemDetailFactory = new ProblemDetailFactory();
	private final AuthUserResponseMapper authUserResponseMapper = org.mockito.Mockito.mock(AuthUserResponseMapper.class);

	@Test
	@DisplayName("GET /api/auth/me는 인증 사용자를 LoginResponse 형태로 반환한다")
	void getCurrentUserReturnsLoginResponseShape() throws Exception {
		UserPrincipal userDetails = UserPrincipal.from(new UserIdentityView(
				"user-1", null, "pikume",
				new UserAvatarReference("public/characters/fixed/base_image_1.webp", false, true), false));
		UserInfo displayUserInfo = new UserInfo(
				"user-1",
				"pikume",
				"https://assets.example.com/piku/public/characters/fixed/base_image_1.webp",
				false);
		org.mockito.BDDMockito.given(authUserResponseMapper.toDisplayUserInfo(userDetails)).willReturn(displayUserInfo);
		MockMvc mockMvc = mockMvcWith(userDetails);

		mockMvc.perform(get("/api/auth/me")
						.accept(MediaType.APPLICATION_JSON))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.message").value("토큰 검증 성공"))
				.andExpect(jsonPath("$.user.id").value("user-1"))
				.andExpect(jsonPath("$.user.email").doesNotExist())
				.andExpect(jsonPath("$.user.nickname").value("pikume"))
				.andExpect(jsonPath("$.user.avatarUrl")
						.value("https://assets.example.com/piku/public/characters/fixed/base_image_1.webp"));
	}

	@Test
	@DisplayName("GET /api/auth/me는 인증 사용자가 없으면 Problem Details 401을 반환한다")
	void getCurrentUserReturnsProblemDetailWhenPrincipalMissing() throws Exception {
		MockMvc mockMvc = mockMvcWith(null);

		mockMvc.perform(get("/api/auth/me")
						.accept(MediaType.APPLICATION_JSON))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.type").value(SecurityProblemType.UNAUTHENTICATED.type().toString()))
				.andExpect(jsonPath("$.title").value("Unauthorized"))
				.andExpect(jsonPath("$.status").value(401))
				.andExpect(jsonPath("$.detail").value("인증이 필요합니다."))
				.andExpect(jsonPath("$.instance").value("/api/auth/me"));
	}

	private MockMvc mockMvcWith(UserPrincipal userDetails) {
		AuthSessionController authSessionController = new AuthSessionController(problemDetailFactory, authUserResponseMapper);
		return MockMvcBuilders.standaloneSetup(authSessionController)
				.setCustomArgumentResolvers(new AuthenticationPrincipalResolver(userDetails))
				.build();
	}

	private record AuthenticationPrincipalResolver(UserPrincipal userDetails) implements HandlerMethodArgumentResolver {
		@Override
		public boolean supportsParameter(MethodParameter parameter) {
			return parameter.getParameterType().equals(UserPrincipal.class);
		}

		@Override
		public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mavContainer,
				NativeWebRequest webRequest, WebDataBinderFactory binderFactory) {
			return userDetails;
		}
	}
}
