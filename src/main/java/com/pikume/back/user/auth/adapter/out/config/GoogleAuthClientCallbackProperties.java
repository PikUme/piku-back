package com.pikume.back.user.auth.adapter.out.config;

import com.pikume.back.user.auth.application.exception.GoogleAuthException;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.net.URI;

@Component
@ConfigurationProperties(prefix = "google-auth.client-callback")
public class GoogleAuthClientCallbackProperties {

	private String webOrigin = "";

	public String getWebOrigin() { return webOrigin; }
	public void setWebOrigin(String webOrigin) { this.webOrigin = webOrigin == null ? "" : webOrigin.trim(); }

	public URI webCallbackUri() {
		try {
			URI origin = URI.create(webOrigin);
			if (!"https".equalsIgnoreCase(origin.getScheme()) || origin.getHost() == null
					|| origin.getUserInfo() != null
					|| origin.getPath() != null && !origin.getPath().isEmpty()
					|| origin.getQuery() != null || origin.getFragment() != null) {
				throw new IllegalArgumentException();
			}
			return URI.create("https://" + origin.getRawAuthority() + "/auth/google/callback");
		} catch (RuntimeException exception) {
			throw GoogleAuthException.unavailable();
		}
	}
}
