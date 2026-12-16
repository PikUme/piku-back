package com.pikume.back.user.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Google account link")
class GoogleAccountLinkTest {

	@Test
	@DisplayName("연동 생성 시 불투명한 버전을 발급한다")
	void createsLinkWithOpaqueVersion() {
		GoogleAccountLink link = new GoogleAccountLink("user-id", "google-sub", "google@example.com");

		assertThat(link.getUserId()).isEqualTo("user-id");
		assertThat(link.getGoogleSubject()).isEqualTo("google-sub");
		assertThat(link.getGoogleEmail()).isEqualTo("google@example.com");
		assertThat(UUID.fromString(link.getGoogleLinkVersion())).isNotNull();

		GoogleAccountLink relinked = new GoogleAccountLink("user-id", "google-sub", "google@example.com");

		assertThat(relinked.getGoogleLinkVersion()).isNotEqualTo(link.getGoogleLinkVersion());
	}

	@Test
	@DisplayName("검증된 Google 이메일만 갱신하고 연동 식별 정보는 보존한다")
	void updatesVerifiedGoogleEmailWithoutChangingLinkIdentity() {
		GoogleAccountLink link = new GoogleAccountLink("user-id", "google-sub", "old@example.com");
		String linkVersion = link.getGoogleLinkVersion();

		link.updateVerifiedGoogleEmail("new@example.com");

		assertThat(link.getUserId()).isEqualTo("user-id");
		assertThat(link.getGoogleSubject()).isEqualTo("google-sub");
		assertThat(link.getGoogleEmail()).isEqualTo("new@example.com");
		assertThat(link.getGoogleLinkVersion()).isEqualTo(linkVersion);
	}

	@Test
	@DisplayName("빈 Google 이메일로 연동 표시 정보를 덮어쓰지 않는다")
	void rejectsBlankVerifiedGoogleEmailWithoutChangingLink() {
		GoogleAccountLink link = new GoogleAccountLink("user-id", "google-sub", "old@example.com");

		assertThatThrownBy(() -> link.updateVerifiedGoogleEmail(" "))
				.isInstanceOf(IllegalArgumentException.class);

		assertThat(link.getGoogleEmail()).isEqualTo("old@example.com");
	}
}
