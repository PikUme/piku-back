package com.pikume.back.user.domain;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.Objects;

@Entity
@Table(name = "user_agreements")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class UserAgreement {
	@EmbeddedId
	private UserAgreementId id;

	@Column(name = "accepted_at", nullable = false)
	private LocalDateTime acceptedAt;

	UserAgreement(UserAgreementId id, LocalDateTime acceptedAt) {
		this.id = Objects.requireNonNull(id);
		this.acceptedAt = Objects.requireNonNull(acceptedAt);
	}

	public String userId() {
		return id.userId();
	}

	public UserAgreementType agreementType() {
		return id.agreementType();
	}

	public String agreementVersion() {
		return id.agreementVersion();
	}

	public LocalDateTime acceptedAt() {
		return acceptedAt;
	}
}
