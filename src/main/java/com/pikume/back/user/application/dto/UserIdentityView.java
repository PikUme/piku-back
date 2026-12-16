package com.pikume.back.user.application.dto;

public record UserIdentityView(
		String id,
		String passwordHash,
		String nickname,
		UserAvatarReference avatarReference,
		boolean onboardingRequired
) {
}
