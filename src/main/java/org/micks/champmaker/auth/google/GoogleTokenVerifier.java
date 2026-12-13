package org.micks.champmaker.auth.google;

import org.micks.champmaker.auth.exceptions.UserLoginFailedException;

public interface GoogleTokenVerifier {

    GoogleUserInfo verify(String idToken) throws UserLoginFailedException;
}
