package com.pikume.back.security.adapter.in.web;

import com.pikume.back.global.util.StorageFailureClassifier;
import com.pikume.back.security.adapter.in.web.problem.SecurityProblemType;
import com.pikume.back.security.adapter.out.token.JwtTokenProvider;
import com.pikume.back.security.principal.UserPrincipal;
import com.pikume.back.user.application.dto.UserIdentityView;
import com.pikume.back.user.application.port.in.QueryUserIdentityUseCase;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@Component
@Slf4j
@RequiredArgsConstructor
public class BearerTokenAuthenticationFilter extends OncePerRequestFilter {

	private final JwtTokenProvider jwtTokenProvider;
	private final QueryUserIdentityUseCase queryUserIdentityUseCase;
	private final AuthenticationEntryPoint authenticationEntryPoint;
	private final SecurityProblemResponseWriter problemResponseWriter;

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String token = extractBearerToken(request);
		if (token == null) {
			chain.doFilter(request, response);
			return;
		}

		Authentication authentication;
		try {
			authentication = authenticate(token);
		} catch (MissingJwtSubjectException exception) {
			log.warn("event=jwt_subject_missing outcome=denied reason=missing_user_id");
			reject(request, response, exception);
			return;
		} catch (Exception exception) {
			if (isGoogleAuthenticationRequest(request)
					&& StorageFailureClassifier.isKnownStorageFailure(exception)) {
				log.error("event=google_authentication_user_lookup_failed outcome=failed reason=storage_unavailable exception={}",
						exception.getClass().getSimpleName());
				problemResponseWriter.write(
						request,
						response,
						SecurityProblemType.GOOGLE_UNAVAILABLE,
						"Google 인증을 일시적으로 사용할 수 없습니다. 잠시 후 다시 시도해 주세요.",
						"GOOGLE_UNAVAILABLE");
				return;
			}
			log.warn("event=jwt_filter_authentication_failed outcome=denied reason={}",
					exception.getClass().getSimpleName());
			reject(request, response, new BadCredentialsException("인증이 필요합니다."));
			return;
		}
		SecurityContextHolder.getContext().setAuthentication(authentication);

		if (requiresOnboarding(authentication) && !isAllowedDuringOnboarding(request)) {
			problemResponseWriter.write(
					request,
					response,
					SecurityProblemType.ONBOARDING_REQUIRED,
					"가입 마무리를 완료한 뒤 이용해 주세요.",
					"ONBOARDING_REQUIRED");
			return;
		}

		chain.doFilter(request, response);
	}

	private boolean requiresOnboarding(Authentication authentication) {
		return authentication.getPrincipal() instanceof UserPrincipal principal
				&& principal.isOnboardingRequired();
	}

	private boolean isGoogleAuthenticationRequest(HttpServletRequest request) {
		String method = request.getMethod();
		String path = request.getRequestURI();
		return isGoogleAuthenticationEntry(method, path)
				|| isMethodAndPath(method, path, "GET", "/api/users/me/auth/methods")
				|| isMethodAndPath(method, path, "POST", "/api/users/me/auth/google/attempts")
				|| isMethodAndPath(method, path, "POST", "/api/users/me/auth/google/proofs");
	}

	private boolean isGoogleAuthenticationEntry(String method, String path) {
		return isMethodAndPath(method, path, "POST", "/api/auth/google/attempts")
				|| "POST".equals(method) && path.matches("/api/auth/google/attempts/[^/]+/cancel")
				|| isMethodAndPath(method, path, "POST", "/api/auth/google/proofs")
				|| isMethodAndPath(method, path, "GET", "/api/auth/google/callback");
	}

	private boolean isAllowedDuringOnboarding(HttpServletRequest request) {
		String path = request.getRequestURI();
		String method = request.getMethod();
		if ("OPTIONS".equals(method)) return true;
		if (isMethodAndPath(method, path, "GET", "/api/auth/me")
				|| isMethodAndPath(method, path, "GET", "/api/users/me/onboarding")
				|| isMethodAndPath(method, path, "PATCH", "/api/users/me/onboarding")
				|| isMethodAndPath(method, path, "POST", "/api/auth/reissue")
				|| isMethodAndPath(method, path, "POST", "/api/auth/logout")
				|| isMethodAndPath(method, path, "POST", "/api/mobile/auth/login")
				|| isMethodAndPath(method, path, "POST", "/api/mobile/auth/reissue")
				|| isMethodAndPath(method, path, "POST", "/api/mobile/auth/logout")) {
			return true;
		}
		return isPublicAuthenticationEntry(method, path);
	}

	private boolean isPublicAuthenticationEntry(String method, String path) {
		return isMethodAndPath(method, path, "POST", "/api/auth/login")
				|| isGoogleAuthenticationEntry(method, path)
				|| isMethodAndPath(method, path, "POST", "/api/auth/signup")
				|| isMethodAndPath(method, path, "POST", "/api/auth/signup/nickname-reservations")
				|| isMethodAndPath(method, path, "POST", "/api/auth/send-verification/sign-up")
				|| isMethodAndPath(method, path, "POST", "/api/auth/send-verification/password-reset")
				|| isMethodAndPath(method, path, "POST", "/api/auth/verify-code")
				|| isMethodAndPath(method, path, "POST", "/api/auth/password-reset")
				|| isMethodAndPath(method, path, "GET", "/api/auth/email")
				|| isMethodAndPath(method, path, "GET", "/api/auth/email-domains");
	}

	private boolean isMethodAndPath(String method, String path, String expectedMethod, String expectedPath) {
		return expectedMethod.equals(method) && expectedPath.equals(path);
	}

	private String extractBearerToken(HttpServletRequest request) {
		String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
		if (authHeader == null || !authHeader.startsWith(AuthWebConstants.BEARER_PREFIX)) {
			return null;
		}
		return authHeader.substring(AuthWebConstants.BEARER_PREFIX.length());
	}

	private Authentication authenticate(String token) {
		if (!jwtTokenProvider.validateToken(token)) {
			throw new BadCredentialsException("인증이 필요합니다.");
		}

		String userId = requireUserId(token);
		UserIdentityView user = queryUserIdentityUseCase.queryUserIdentityById(userId)
				.orElseThrow(() -> new BadCredentialsException("인증이 필요합니다."));
		UserPrincipal userPrincipal = UserPrincipal.from(user);
		return new UsernamePasswordAuthenticationToken(
				userPrincipal,
				null,
				userPrincipal.getAuthorities());
	}

	private String requireUserId(String token) {
		try {
			return jwtTokenProvider.getUserIdFromToken(token);
		} catch (BadCredentialsException exception) {
			throw new MissingJwtSubjectException(exception.getMessage(), exception);
		}
	}

	private void reject(HttpServletRequest request, HttpServletResponse response,
			AuthenticationException exception) throws IOException, ServletException {
		authenticationEntryPoint.commence(request, response, exception);
	}

	private static class MissingJwtSubjectException extends BadCredentialsException {

		private MissingJwtSubjectException(String message, Throwable cause) {
			super(message, cause);
		}
	}
}
