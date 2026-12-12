package com.pikume.back.user.application.port.out;

import com.pikume.back.user.domain.GoogleAccountLink;

import java.util.Optional;

public interface GoogleAccountLinkStorePort {

	Optional<GoogleAccountLink> loadByUserId(String userId);

	Optional<GoogleAccountLink> loadByGoogleSubject(String googleSubject);

	void insert(GoogleAccountLink googleAccountLink);
}
