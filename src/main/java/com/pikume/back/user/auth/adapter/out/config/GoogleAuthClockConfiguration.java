package com.pikume.back.user.auth.adapter.out.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration
public class GoogleAuthClockConfiguration {

	@Bean
	public Clock googleAuthClock() {
		return Clock.systemUTC();
	}
}
