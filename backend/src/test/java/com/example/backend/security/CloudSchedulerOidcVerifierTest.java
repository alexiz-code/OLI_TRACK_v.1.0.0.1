package com.example.backend.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CloudSchedulerOidcVerifierTest {
    @Test
    void missingConfigurationFailsClosed() {
        CloudSchedulerOidcVerifier verifier = new CloudSchedulerOidcVerifier("", "scheduler@example.iam.gserviceaccount.com");

        assertFalse(verifier.isConfigured());
        assertFalse(verifier.isValid("not-a-jwt"));
    }

    @Test
    void malformedOrForgedTokenIsRejected() {
        CloudSchedulerOidcVerifier verifier = new CloudSchedulerOidcVerifier(
                "https://service-abc.run.app", "scheduler@example.iam.gserviceaccount.com");

        assertTrue(verifier.isConfigured());
        assertFalse(verifier.isValid("not-a-jwt"));
        assertFalse(verifier.isValid("eyJhbGciOiJub25lIn0.eyJhdWQiOiJodHRwczovL3NlcnZpY2UtYWJjLnJ1bi5hcHAifQ."));
    }
}
