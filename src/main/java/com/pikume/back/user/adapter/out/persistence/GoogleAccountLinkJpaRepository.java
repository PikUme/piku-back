package com.pikume.back.user.adapter.out.persistence;

import com.pikume.back.user.domain.GoogleAccountLink;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface GoogleAccountLinkJpaRepository extends JpaRepository<GoogleAccountLink, String> {

	Optional<GoogleAccountLink> findByGoogleSubject(String googleSubject);
}
