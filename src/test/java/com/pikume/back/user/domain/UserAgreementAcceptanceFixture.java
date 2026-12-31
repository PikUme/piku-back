package com.pikume.back.user.domain;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

public final class UserAgreementAcceptanceFixture {

	private UserAgreementAcceptanceFixture() {
	}

	public static UserAgreementAcceptance acceptanceAt(LocalDateTime acceptedAt) {
		Clock clock = Clock.fixed(acceptedAt.toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
		return UserAgreementAcceptance.forSignup(true, true, clock);
	}
}
