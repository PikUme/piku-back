package com.pikume.back.user.domain;

import com.pikume.back.global.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Entity
@Table(name = "user_google_links", uniqueConstraints = {
		@UniqueConstraint(name = "uk_user_google_links_google_sub", columnNames = "google_sub")
})
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class GoogleAccountLink extends BaseEntity {

	@Id
	@Column(name = "user_id", nullable = false, length = 36)
	private String userId;

	@Column(name = "google_sub", nullable = false, length = 255)
	private String googleSubject;

	@Column(name = "google_email", nullable = false, length = 255)
	private String googleEmail;

	@Column(name = "google_link_version", nullable = false, length = 36)
	private String googleLinkVersion;

	public GoogleAccountLink(String userId, String googleSubject, String googleEmail) {
		this(userId, googleSubject, googleEmail, UUID.randomUUID().toString());
	}

	public GoogleAccountLink(String userId, String googleSubject, String googleEmail, String googleLinkVersion) {
		this.userId = requireText(userId, "userId");
		this.googleSubject = requireText(googleSubject, "googleSubject");
		this.googleEmail = requireText(googleEmail, "googleEmail");
		this.googleLinkVersion = requireText(googleLinkVersion, "googleLinkVersion");
	}

	public void updateVerifiedGoogleEmail(String googleEmail) {
		this.googleEmail = requireText(googleEmail, "googleEmail");
	}

	private static String requireText(String value, String field) {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException(field + " must not be blank");
		}
		return value;
	}
}
