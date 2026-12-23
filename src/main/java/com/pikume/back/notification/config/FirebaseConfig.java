package com.pikume.back.notification.config;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.pikume.back.runtime.RuntimeApplication;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.io.FileInputStream;
import java.io.InputStream;

@Configuration
@Profile("prod")
public class FirebaseConfig {

    @Value("${firebase.key-path:piku_fcm.json}")
    private String firebaseKeyPath;

    @PostConstruct
    public void initFirebase() {
        try {
            if (FirebaseApp.getApps().isEmpty()) {
                GoogleCredentials credentials;
                if (RuntimeApplication.hasRuntimeCredentials()) {
                    credentials = RuntimeApplication.firebaseCredentials();
                } else {
                    try (InputStream serviceAccount = new FileInputStream(firebaseKeyPath)) {
                        credentials = GoogleCredentials.fromStream(serviceAccount);
                    }
                }
                FirebaseOptions options = FirebaseOptions.builder().setCredentials(credentials).build();
                FirebaseApp.initializeApp(options);
            }
        } catch (Exception ignored) {
            throw new IllegalStateException("Firebase initialization failed");
        }
    }
}
