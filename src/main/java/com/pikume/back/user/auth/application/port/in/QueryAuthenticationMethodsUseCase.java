package com.pikume.back.user.auth.application.port.in;

import com.pikume.back.user.auth.application.dto.AuthenticationMethodsResult;

public interface QueryAuthenticationMethodsUseCase {

	AuthenticationMethodsResult queryAuthenticationMethods(String userId);
}
