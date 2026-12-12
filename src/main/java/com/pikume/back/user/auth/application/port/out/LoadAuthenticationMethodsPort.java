package com.pikume.back.user.auth.application.port.out;

import com.pikume.back.user.auth.application.dto.AuthenticationMethodsResult;

import java.util.Optional;

public interface LoadAuthenticationMethodsPort {

	Optional<AuthenticationMethodsResult> loadAuthenticationMethods(String userId);
}
