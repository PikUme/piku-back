package com.pikume.back.user.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;

import java.io.Serializable;
import java.util.Objects;

@Embeddable
public class UserAgreementId implements Serializable {
	@Column(name = "user_id", nullable = false, length = 36)
	private String userId;

	@Enumerated(EnumType.STRING)
	@Column(name = "agreement_type", nullable = false, length = 16)
	private UserAgreementType agreementType;

	@Column(name = "agreement_version", nullable = false, length = 32)
	private String agreementVersion;

	protected UserAgreementId() {
	}

	public UserAgreementId(String userId, UserAgreementType agreementType, String agreementVersion) {
		this.userId = userId;
		this.agreementType = agreementType;
		this.agreementVersion = agreementVersion;
	}

	public String userId() {
		return userId;
	}

	public UserAgreementType agreementType() {
		return agreementType;
	}

	public String agreementVersion() {
		return agreementVersion;
	}

	@Override
	public boolean equals(Object other) {
		if (this == other) {
			return true;
		}
		if (!(other instanceof UserAgreementId that)) {
			return false;
		}
		return Objects.equals(userId, that.userId)
				&& agreementType == that.agreementType
				&& Objects.equals(agreementVersion, that.agreementVersion);
	}

	@Override
	public int hashCode() {
		return Objects.hash(userId, agreementType, agreementVersion);
	}
}
