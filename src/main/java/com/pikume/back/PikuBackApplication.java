package com.pikume.back;

import org.springframework.boot.SpringApplication;
import com.pikume.back.runtime.RuntimeInput;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.scheduling.annotation.EnableScheduling;
import com.pikume.back.admin.adapter.out.crypto.AdminOtpCryptoProperties;
import com.pikume.back.diary.adapter.out.cache.ImageCacheProperties;
import com.pikume.back.diary.application.service.PhotoOptimizationProperties;
import com.pikume.back.global.storage.StorageProperties;
import com.pikume.back.security.config.AdminSecurityProperties;

@SpringBootApplication
@EnableJpaAuditing
@EnableScheduling
@EnableConfigurationProperties({StorageProperties.class, PhotoOptimizationProperties.class, ImageCacheProperties.class,
		AdminSecurityProperties.class, AdminOtpCryptoProperties.class})
public class PikuBackApplication {

	public static void main(String[] args) {
		if (args.length > 0 && (args[0].equals("--runtime-start") || args[0].equals("--runtime-input"))) {
            RuntimeInput.start(args);
            return;
        }
        SpringApplication.run(PikuBackApplication.class, args);
	}

}
