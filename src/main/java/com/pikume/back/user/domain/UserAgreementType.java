package com.pikume.back.user.domain;

public enum UserAgreementType {
	TERMS("2025-07-24"),
	PRIVACY("2025-07-24");

	private final String currentVersion;

	UserAgreementType(String currentVersion) {
		this.currentVersion = currentVersion;
	}

	public String currentVersion() {
		return currentVersion;
	}
}
