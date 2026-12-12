package com.pikume.back.user.auth.application.service;

import com.pikume.back.user.auth.application.dto.AuthenticationMethodsResult;
import com.pikume.back.user.auth.application.exception.AuthErrorCode;
import com.pikume.back.user.auth.application.exception.AuthException;
import com.pikume.back.user.auth.application.port.in.QueryAuthenticationMethodsUseCase;
import com.pikume.back.user.auth.application.port.out.LoadAuthenticationMethodsPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AuthenticationMethodsQueryService implements QueryAuthenticationMethodsUseCase {

	private final LoadAuthenticationMethodsPort loadAuthenticationMethodsPort;

	@Override
	public AuthenticationMethodsResult queryAuthenticationMethods(String userId) {
		return loadAuthenticationMethodsPort.loadAuthenticationMethods(userId)
				.orElseThrow(() -> new AuthException(AuthErrorCode.USER_NOT_FOUND));
	}
}
