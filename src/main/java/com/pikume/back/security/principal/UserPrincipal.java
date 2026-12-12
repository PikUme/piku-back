package com.pikume.back.security.principal;

import com.pikume.back.user.application.dto.UserAvatarReference;
import com.pikume.back.user.application.dto.UserIdentityView;
import lombok.Getter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.util.Collection;
import java.util.List;

@Getter
public class UserPrincipal implements UserDetails {

	private final String id;
	private final String nickname;
	private final UserAvatarReference avatarReference;
	private final boolean onboardingRequired;

	public UserPrincipal(String id, String nickname) {
		this(id, nickname, null, false);
	}

	public static UserPrincipal from(UserIdentityView user) {
		return new UserPrincipal(user.id(), user.nickname(), user.avatarReference(), user.onboardingRequired());
	}

	private UserPrincipal(
			String id,
			String nickname,
			UserAvatarReference avatarReference,
			boolean onboardingRequired) {
		this.id = id;
		this.nickname = nickname;
		this.avatarReference = avatarReference;
		this.onboardingRequired = onboardingRequired;
	}

	@Override
	public Collection<? extends GrantedAuthority> getAuthorities() {
		return List.of(new SimpleGrantedAuthority("ROLE_USER"));
	}

	@Override
	public String getPassword() {
		return null;
	}

	@Override
	public String getUsername() {
		return id;
	}
}
