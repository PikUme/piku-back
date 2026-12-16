package com.pikume.back.user.auth.adapter.in.web;

import com.pikume.back.global.error.ProblemDetailFactory;
import com.pikume.back.security.principal.UserPrincipal;
import com.pikume.back.user.auth.application.dto.GoogleAuthenticationAttemptResult;
import com.pikume.back.user.auth.application.port.in.CancelGoogleAuthenticationAttemptUseCase;
import com.pikume.back.user.auth.application.port.in.ExchangeGoogleAuthenticationProofUseCase;
import com.pikume.back.user.auth.application.port.in.HandleGoogleAuthenticationCallbackUseCase;
import com.pikume.back.user.auth.application.port.in.StartGoogleAuthenticationAttemptUseCase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@DisplayName("Google start request enum boundaries")
class GoogleStartRequestEnumBoundaryTest {

	private static final String CODE_CHALLENGE = "a".repeat(43);

	@Test
	@DisplayName("both start endpoints reject numeric purpose and client values before invoking the use case")
	void rejectsNumericEnumValuesForBothStartEndpoints() throws Exception {
		StartGoogleAuthenticationAttemptUseCase startUseCase = mock(StartGoogleAuthenticationAttemptUseCase.class);
		given(startUseCase.start(any(), any(), any(), any(), any())).willReturn(
				new GoogleAuthenticationAttemptResult("attempt", "https://example.test/auth", LocalDateTime.now()));
		MockMvc mockMvc = mvc(startUseCase);
		UserPrincipal principal = mock(UserPrincipal.class);
		given(principal.getId()).willReturn("test-member");
		SecurityContextHolder.getContext().setAuthentication(
				new UsernamePasswordAuthenticationToken(principal, null, List.of()));

		try {
			for (String path : new String[] {
					"/api/auth/google/attempts",
					"/api/users/me/auth/google/attempts"
			}) {
				for (String field : new String[] {"purpose", "client"}) {
					String[] numericValues = numericValues(path, field);
					for (String value : numericValues) {
						mockMvc.perform(post(path)
								.contentType(MediaType.APPLICATION_JSON)
								.content(requestBody(path, field, value)))
							.andExpect(status().isBadRequest())
							.andExpect(jsonPath("$.type").value("https://api.pikume.com/problems/google/invalid-request"))
							.andExpect(jsonPath("$.status").value(400))
							.andExpect(jsonPath("$.detail").value("Google 인증 요청을 확인해 주세요."))
							.andExpect(jsonPath("$.code").value("GOOGLE_INVALID_REQUEST"))
							.andExpect(jsonPath("$.fieldErrors").doesNotExist());
					}
				}
			}
		} finally {
			SecurityContextHolder.clearContext();
		}

		verifyNoInteractions(startUseCase);
	}

	private static MockMvc mvc(StartGoogleAuthenticationAttemptUseCase startUseCase) {
		return MockMvcBuilders.standaloneSetup(
				new GoogleAuthenticationController(
						startUseCase,
						mock(HandleGoogleAuthenticationCallbackUseCase.class),
						mock(ExchangeGoogleAuthenticationProofUseCase.class),
						mock(CancelGoogleAuthenticationAttemptUseCase.class)),
				new GoogleProtectedAuthenticationController(
						startUseCase,
						mock(ExchangeGoogleAuthenticationProofUseCase.class)))
				.setControllerAdvice(new GoogleAuthExceptionHandler(new ProblemDetailFactory()))
				.setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
				.build();
	}

	private static String requestBody(String path, String replacedField, String value) {
		String validPurpose = path.startsWith("/api/auth/") ? "\"LOGIN\"" : "\"INITIAL_PASSWORD\"";
		String purpose = "purpose".equals(replacedField) ? value : validPurpose;
		String client = "client".equals(replacedField) ? value : "\"WEB\"";
		return "{\"purpose\":" + purpose + ",\"client\":" + client
				+ ",\"codeChallenge\":\"" + CODE_CHALLENGE + "\",\"state\":\"state\"}";
	}

	private static String[] numericValues(String path, String field) {
		if ("client".equals(field)) return new String[] {"0", "\"0\"", "1", "\"1\""};
		return path.startsWith("/api/auth/")
				? new String[] {"0", "\"0\""}
				: new String[] {"1", "\"1\"", "2", "\"2\""};
	}
}
