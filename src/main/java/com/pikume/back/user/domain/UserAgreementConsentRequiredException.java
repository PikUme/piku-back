package com.pikume.back.user.domain;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

public final class UserAgreementConsentRequiredException extends RuntimeException {
	private final Set<UserAgreementType> missingTypes;

	public UserAgreementConsentRequiredException(Set<UserAgreementType> missingTypes) {
		super("Required user agreements have not been accepted");
		if (missingTypes == null || missingTypes.isEmpty()) {
			throw new IllegalArgumentException("At least one missing agreement is required");
		}
		this.missingTypes = Collections.unmodifiableSet(EnumSet.copyOf(missingTypes));
	}

	public Set<UserAgreementType> missingTypes() {
		return missingTypes;
	}
}
