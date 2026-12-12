package com.pikume.back.user.domain;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;

public final class UserAgreementAcceptance {
	private static final List<UserAgreementType> REQUIRED_AGREEMENTS =
			List.of(UserAgreementType.TERMS, UserAgreementType.PRIVACY);

	private final List<UserAgreementType> acceptedTypes;
	private final LocalDateTime acceptedAt;

	private UserAgreementAcceptance(List<UserAgreementType> acceptedTypes, LocalDateTime acceptedAt) {
		this.acceptedTypes = List.copyOf(acceptedTypes);
		this.acceptedAt = acceptedAt;
	}

	public static UserAgreementAcceptance forSignup(boolean termsAccepted, boolean privacyAccepted) {
		return forSignup(termsAccepted, privacyAccepted, Clock.systemUTC());
	}

	public static UserAgreementAcceptance forSignup(boolean termsAccepted, boolean privacyAccepted, Clock clock) {
		List<UserAgreementType> missingTypes = missingTypesForSignup(termsAccepted, privacyAccepted);
		if (!missingTypes.isEmpty()) {
			throw new UserAgreementConsentRequiredException(EnumSet.copyOf(missingTypes));
		}

		LocalDateTime acceptedAt = LocalDateTime.now(Objects.requireNonNull(clock).withZone(ZoneOffset.UTC));
		return new UserAgreementAcceptance(REQUIRED_AGREEMENTS, acceptedAt);
	}

	public static List<UserAgreementType> missingTypesForSignup(boolean termsAccepted, boolean privacyAccepted) {
		EnumSet<UserAgreementType> selectedTypes = selectedTypes(termsAccepted, privacyAccepted);
		return REQUIRED_AGREEMENTS.stream()
				.filter(type -> !selectedTypes.contains(type))
				.toList();
	}

	public LocalDateTime acceptedAt() {
		return acceptedAt;
	}

	public List<UserAgreement> forUser(String userId) {
		Objects.requireNonNull(userId);
		List<UserAgreement> agreements = new ArrayList<>(acceptedTypes.size());
		for (UserAgreementType agreementType : acceptedTypes) {
			agreements.add(new UserAgreement(
					new UserAgreementId(userId, agreementType, agreementType.currentVersion()), acceptedAt));
		}
		return List.copyOf(agreements);
	}

	private static EnumSet<UserAgreementType> selectedTypes(boolean termsAccepted, boolean privacyAccepted) {
		EnumSet<UserAgreementType> selectedTypes = EnumSet.noneOf(UserAgreementType.class);
		if (termsAccepted) selectedTypes.add(UserAgreementType.TERMS);
		if (privacyAccepted) selectedTypes.add(UserAgreementType.PRIVACY);
		return selectedTypes;
	}
}
