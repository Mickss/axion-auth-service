package org.micks.champmaker.auth.google;

import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier;
import com.google.api.client.json.webtoken.JsonWebSignature;
import org.junit.jupiter.api.Test;
import org.micks.champmaker.auth.exceptions.UserLoginFailedException;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.security.GeneralSecurityException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GoogleIdTokenVerifierServiceTest {

    @Test
    void throwsServiceUnavailableWhenClientIdIsNotConfigured() {
        GoogleIdTokenVerifierService service = new GoogleIdTokenVerifierService("");

        assertThatThrownBy(() -> service.verify("some-token"))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void throwsUnauthorizedWhenTokenIsBlank() {
        GoogleIdTokenVerifier verifier = mock(GoogleIdTokenVerifier.class);
        GoogleIdTokenVerifierService service = new GoogleIdTokenVerifierService("client-id.apps.googleusercontent.com", verifier);

        assertThatThrownBy(() -> service.verify("   "))
                .isInstanceOf(UserLoginFailedException.class);
    }

    @Test
    void throwsUnauthorizedWhenVerifierRejectsToken() throws Exception {
        GoogleIdTokenVerifier verifier = mock(GoogleIdTokenVerifier.class);
        when(verifier.verify("invalid-token")).thenReturn(null);
        GoogleIdTokenVerifierService service = new GoogleIdTokenVerifierService("client-id.apps.googleusercontent.com", verifier);

        assertThatThrownBy(() -> service.verify("invalid-token"))
                .isInstanceOf(UserLoginFailedException.class);
    }

    @Test
    void throwsUnauthorizedWhenVerifierThrowsSecurityException() throws Exception {
        GoogleIdTokenVerifier verifier = mock(GoogleIdTokenVerifier.class);
        when(verifier.verify("malformed-token")).thenThrow(new GeneralSecurityException("Bad signature"));
        GoogleIdTokenVerifierService service = new GoogleIdTokenVerifierService("client-id.apps.googleusercontent.com", verifier);

        assertThatThrownBy(() -> service.verify("malformed-token"))
                .isInstanceOf(UserLoginFailedException.class);
    }

    @Test
    void throwsUnauthorizedWhenEmailIsNotVerified() throws Exception {
        GoogleIdTokenVerifier verifier = mock(GoogleIdTokenVerifier.class);
        GoogleIdToken.Payload payload = new GoogleIdToken.Payload();
        payload.setSubject("google-sub-123");
        payload.setEmail("player@example.test");
        payload.setEmailVerified(false);
        GoogleIdToken idToken = new GoogleIdToken(new JsonWebSignature.Header(), payload, new byte[0], new byte[0]);
        when(verifier.verify("unverified-token")).thenReturn(idToken);

        GoogleIdTokenVerifierService service = new GoogleIdTokenVerifierService("client-id.apps.googleusercontent.com", verifier);

        assertThatThrownBy(() -> service.verify("unverified-token"))
                .isInstanceOf(UserLoginFailedException.class)
                .hasMessageContaining("not verified");
    }

    @Test
    void returnsUserInfoWhenTokenIsValid() throws Exception {
        GoogleIdTokenVerifier verifier = mock(GoogleIdTokenVerifier.class);
        GoogleIdToken.Payload payload = new GoogleIdToken.Payload();
        payload.setSubject("google-sub-123");
        payload.setEmail("player@example.test");
        payload.setEmailVerified(true);
        GoogleIdToken idToken = new GoogleIdToken(new JsonWebSignature.Header(), payload, new byte[0], new byte[0]);
        when(verifier.verify("valid-token")).thenReturn(idToken);

        GoogleIdTokenVerifierService service = new GoogleIdTokenVerifierService("client-id.apps.googleusercontent.com", verifier);

        GoogleUserInfo userInfo = service.verify("valid-token");
        assertThat(userInfo.sub()).isEqualTo("google-sub-123");
        assertThat(userInfo.email()).isEqualTo("player@example.test");
    }
}
