package com.pikume.back.user.adapter.out.persistence;

import com.pikume.back.user.application.port.out.GoogleAccountLinkStorePort;
import com.pikume.back.user.domain.GoogleAccountLink;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class GoogleAccountLinkPersistenceAdapter implements GoogleAccountLinkStorePort {

	private final GoogleAccountLinkJpaRepository repository;
	private final EntityManager entityManager;

	@Override
	public Optional<GoogleAccountLink> loadByUserId(String userId) {
		return repository.findById(userId);
	}

	@Override
	public Optional<GoogleAccountLink> loadByGoogleSubject(String googleSubject) {
		return repository.findByGoogleSubject(googleSubject);
	}

	@Override
	public void insert(GoogleAccountLink googleAccountLink) {
		entityManager.persist(googleAccountLink);
	}
}
