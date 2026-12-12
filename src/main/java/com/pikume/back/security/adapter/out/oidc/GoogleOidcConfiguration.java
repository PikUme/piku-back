package com.pikume.back.security.adapter.out.oidc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationAvailabilityPort;
import com.pikume.back.user.auth.application.port.out.GoogleOidcAuthenticationPort;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(GoogleOidcProperties.class)
public class GoogleOidcConfiguration {

	@Bean
	public GoogleOidcAuthenticationAdapter googleOidcAuthenticationAdapter(
			GoogleOidcProperties properties,
			RestClient googleOidcRestClient,
			ObjectMapper objectMapper) {
		properties.validate();
		return new GoogleOidcAuthenticationAdapter(properties, googleOidcRestClient, objectMapper);
	}

	@Bean
	public GoogleAuthenticationAvailabilityPort googleAuthenticationAvailabilityPort(
			GoogleOidcProperties properties) {
		return properties::isEnabled;
	}

	@Bean
	public RestClient googleOidcRestClient(GoogleOidcProperties properties) {
		properties.validate();
		HttpClient httpClient = HttpClient.newBuilder()
				.connectTimeout(properties.getConnectTimeout())
				.followRedirects(HttpClient.Redirect.NEVER)
				.build();
		JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
		requestFactory.setReadTimeout(properties.getResponseTimeout());
		return RestClient.builder()
				.requestFactory(requestFactory)
				.build();
	}
}
