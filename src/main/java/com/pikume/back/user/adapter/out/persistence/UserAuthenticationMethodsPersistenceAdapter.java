package com.pikume.back.user.adapter.out.persistence;

import com.pikume.back.user.auth.application.dto.AuthenticationMethodsResult;
import com.pikume.back.user.auth.application.port.out.LoadAuthenticationMethodsPort;
import com.pikume.back.user.domain.GoogleAccountLink;
import com.pikume.back.user.domain.User;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class UserAuthenticationMethodsPersistenceAdapter implements LoadAuthenticationMethodsPort {

	private final UserJpaRepository userRepository;
	private final GoogleAccountLinkJpaRepository googleAccountLinkRepository;

	@Override
	public Optional<AuthenticationMethodsResult> loadAuthenticationMethods(String userId) {
		return userRepository.findById(userId).map(user -> toResult(
				user, googleAccountLinkRepository.findById(userId)));
	}

	private AuthenticationMethodsResult toResult(User user, Optional<GoogleAccountLink> googleLink) {
		return new AuthenticationMethodsResult(
				user.getEmail(),
				user.getPassword() != null,
				googleLink.isPresent(),
				googleLink.map(GoogleAccountLink::getGoogleEmail).orElse(null),
				googleLink.map(GoogleAccountLink::getGoogleLinkVersion).orElse(null));
	}
}
