package org.micks.champmaker.auth.google;

import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import lombok.extern.slf4j.Slf4j;
import org.micks.champmaker.auth.exceptions.UserLoginFailedException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.List;

@Service
@Slf4j
public class GoogleIdTokenVerifierService implements GoogleTokenVerifier {

    private final String googleClientId;
    private final GoogleIdTokenVerifier verifier;

    @Autowired
    public GoogleIdTokenVerifierService(@Value("${google.client-id:}") String googleClientId) {
        this.googleClientId = googleClientId != null ? googleClientId.trim() : "";
        if (this.googleClientId.isEmpty()) {
            this.verifier = null;
        } else {
            this.verifier = new GoogleIdTokenVerifier.Builder(
                    new NetHttpTransport(),
                    GsonFactory.getDefaultInstance()
            )
                    .setAudience(List.of(this.googleClientId))
                    .build();
        }
    }

    GoogleIdTokenVerifierService(String googleClientId, GoogleIdTokenVerifier verifier) {
        this.googleClientId = googleClientId != null ? googleClientId.trim() : "";
        this.verifier = verifier;
    }

    @Override
    public GoogleUserInfo verify(String idToken) throws UserLoginFailedException {
        if (googleClientId.isEmpty() || verifier == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Google login is not configured");
        }
        if (idToken == null || idToken.isBlank()) {
            throw new UserLoginFailedException("Missing Google ID token");
        }

        GoogleIdToken token;
        try {
            token = verifier.verify(idToken);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new UserLoginFailedException("Invalid Google ID token");
        } catch (IOException e) {
            log.error("Failed to fetch Google public keys while verifying ID token", e);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Failed to verify Google token");
        }

        if (token == null) {
            throw new UserLoginFailedException("Invalid or expired Google ID token");
        }

        GoogleIdToken.Payload payload = token.getPayload();
        String sub = payload.getSubject();
        String email = payload.getEmail();
        Boolean emailVerified = payload.getEmailVerified();

        if (!Boolean.TRUE.equals(emailVerified)) {
            throw new UserLoginFailedException("Google account email is not verified");
        }
        if (sub == null || sub.isBlank() || email == null || email.isBlank()) {
            throw new UserLoginFailedException("Google ID token is missing required user claims");
        }

        return new GoogleUserInfo(sub.trim(), email.trim());
    }
}
