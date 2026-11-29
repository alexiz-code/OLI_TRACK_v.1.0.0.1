package com.example.backend.security;

import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.Collections;

/** Verifica en la aplicación la identidad OIDC dedicada de Cloud Scheduler. */
@Component
public class CloudSchedulerOidcVerifier {
    private final String audience;
    private final String serviceAccount;
    private final GoogleIdTokenVerifier verifier;

    public CloudSchedulerOidcVerifier(
            @Value("${app.pedidos.scheduler-audience:}") String audience,
            @Value("${app.pedidos.scheduler-service-account:}") String serviceAccount) {
        this.audience = audience == null ? "" : audience.trim();
        this.serviceAccount = serviceAccount == null ? "" : serviceAccount.trim();
        this.verifier = new GoogleIdTokenVerifier.Builder(new NetHttpTransport(), GsonFactory.getDefaultInstance())
                .setAudience(this.audience.isBlank() ? Collections.emptyList() : Collections.singletonList(this.audience))
                .build();
    }

    public boolean isConfigured() {
        return !audience.isBlank() && !serviceAccount.isBlank();
    }

    public boolean isValid(String token) {
        if (!isConfigured() || token == null || token.isBlank()) return false;
        try {
            GoogleIdToken idToken = verifier.verify(token);
            if (idToken == null) return false;
            GoogleIdToken.Payload payload = idToken.getPayload();
            String issuer = payload.getIssuer();
            return ("https://accounts.google.com".equals(issuer) || "accounts.google.com".equals(issuer))
                    && audience.equals(payload.getAudience())
                    && serviceAccount.equals(payload.getEmail())
                    && Boolean.TRUE.equals(payload.getEmailVerified());
        } catch (GeneralSecurityException | IOException | RuntimeException ignored) {
            // No registrar el token ni el mensaje del parser, que puede incluir datos sensibles.
            return false;
        }
    }
}
