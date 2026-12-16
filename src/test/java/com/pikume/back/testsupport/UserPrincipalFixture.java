package com.pikume.back.testsupport;

import com.pikume.back.user.application.dto.UserIdentityView;
import com.pikume.back.security.principal.UserPrincipal;

public final class UserPrincipalFixture {

	private UserPrincipalFixture() {
	}

	public static UserPrincipal create(String id, String nickname) {
		return UserPrincipal.from(new UserIdentityView(id, null, nickname, null, false));
	}
}
