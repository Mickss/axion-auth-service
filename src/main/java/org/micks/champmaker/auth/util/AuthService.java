package org.micks.champmaker.auth.util;

import lombok.extern.slf4j.Slf4j;
import org.micks.champmaker.auth.connection.DiscGolfDbConnection;
import org.micks.champmaker.auth.connection.PasswordService;
import org.micks.champmaker.auth.exceptions.UserAlreadyExistsException;
import org.micks.champmaker.auth.exceptions.UserLoginFailedException;
import org.micks.champmaker.auth.google.GoogleTokenVerifier;
import org.micks.champmaker.auth.google.GoogleUserInfo;
import org.micks.champmaker.auth.jwt.JwtService;
import org.micks.champmaker.auth.jwt.ValidateTokenRequest;
import org.micks.champmaker.auth.user.CreateUserRequest;
import org.micks.champmaker.auth.user.LoginRequest;
import org.micks.champmaker.auth.user.UserPersistApi;
import org.mindrot.jbcrypt.BCrypt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

@Service
@Slf4j
public class AuthService {

    private static final String GOOGLE_PROVIDER = "GOOGLE";

    private final PasswordService passwordService;
    private final UserPersistApi userPersistApi;
    private final DiscGolfDbConnection discGolfDbConnection;
    private final JwtService jwtService;
    private final EmailNotificationService emailNotificationService;
    private final GoogleTokenVerifier googleTokenVerifier;

    @Autowired
    public AuthService(
            PasswordService passwordService,
            @Qualifier("userDbPersistService") UserPersistApi userPersistApi,
            DiscGolfDbConnection discGolfDbConnection,
            JwtService jwtService,
            EmailNotificationService emailNotificationService,
            GoogleTokenVerifier googleTokenVerifier
    ) {
        this.passwordService = passwordService;
        this.userPersistApi = userPersistApi;
        this.discGolfDbConnection = discGolfDbConnection;
        this.jwtService = jwtService;
        this.emailNotificationService = emailNotificationService;
        this.googleTokenVerifier = googleTokenVerifier;
    }

    public void createUser(CreateUserRequest createUserRequest) {
        log.info("Creating user {}", createUserRequest.getEmail());

        try (Connection connection = discGolfDbConnection.connect();
             PreparedStatement checkStatement = connection.prepareStatement("SELECT COUNT(*) FROM users WHERE email = ?")) {
            checkStatement.setString(1, createUserRequest.getEmail());
            try (ResultSet resultSet = checkStatement.executeQuery()) {
                if (resultSet.next() && resultSet.getInt(1) > 0) {
                    throw new UserAlreadyExistsException("Username already exist: " + createUserRequest.getEmail());
                }
            }
            String hashedPassword = passwordService.hashPassword(createUserRequest.getPassword());
            userPersistApi.storeUser(createUserRequest.getEmail(), hashedPassword);
            emailNotificationService.sendWelcomeEmail(createUserRequest.getEmail());
        } catch (SQLException e) {
            throw new RuntimeException("Database error during user creation", e);
        }
    }

    public String loginUser(LoginRequest loginRequest) throws UserLoginFailedException {
        String loginRequestEmail = loginRequest.getEmail();
        String loginRequestPassword = loginRequest.getPassword();
        if (loginRequestEmail == null || loginRequestPassword == null) {
            throw new UserLoginFailedException("Missing email or password");
        }
        try (Connection connection = discGolfDbConnection.connect();
             PreparedStatement statement = connection.prepareStatement("SELECT user_id, password_hash FROM users WHERE email = ?")) {
            statement.setString(1, loginRequestEmail);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (resultSet.next()) {
                    String userId = resultSet.getString("user_id");
                    String hash = resultSet.getString("password_hash");
                    if (hash == null || hash.isBlank() || !BCrypt.checkpw(loginRequestPassword, hash)) {
                        throw new UserLoginFailedException("Incorrect password " + loginRequestEmail);
                    }
                    return jwtService.generateJwtToken(userId);
                } else {
                    throw new UserLoginFailedException("Incorrect login " + loginRequestEmail);
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    public String loginWithGoogle(String idToken) throws UserLoginFailedException {
        GoogleUserInfo googleUser = googleTokenVerifier.verify(idToken);
        String sub = googleUser.sub();
        String email = googleUser.email();

        boolean isNewUser = false;
        String userId;

        try (Connection connection = discGolfDbConnection.connect()) {
            boolean previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                userId = findUserIdByOAuth(connection, GOOGLE_PROVIDER, sub);
                if (userId == null) {
                    userId = findUserIdByEmail(connection, email);
                    if (userId != null) {
                        if (hasOAuthProviderLinked(connection, userId, GOOGLE_PROVIDER)) {
                            throw new UserLoginFailedException("Account is already linked to a different Google profile");
                        }
                        linkOAuthAccount(connection, userId, GOOGLE_PROVIDER, sub);
                        log.info("Linked existing user {} with Google account", userId);
                    } else {
                        userId = UUID.randomUUID().toString();
                        insertGoogleUser(connection, userId, email);
                        linkOAuthAccount(connection, userId, GOOGLE_PROVIDER, sub);
                        isNewUser = true;
                        log.info("Created new user {} via Google login", userId);
                    }
                }
                connection.commit();
            } catch (UserLoginFailedException | SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            } finally {
                connection.setAutoCommit(previousAutoCommit);
            }
        } catch (SQLException e) {
            throw new RuntimeException("Database error during Google login", e);
        }

        if (isNewUser) {
            emailNotificationService.sendWelcomeEmail(email);
        }

        return jwtService.generateJwtToken(userId);
    }

    private String findUserIdByOAuth(Connection connection, String provider, String providerUserId) throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement(
                "SELECT user_id FROM user_oauth_accounts WHERE provider = ? AND provider_user_id = ?")) {
            stmt.setString(1, provider);
            stmt.setString(2, providerUserId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getString("user_id") : null;
            }
        }
    }

    private String findUserIdByEmail(Connection connection, String email) throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement(
                "SELECT user_id FROM users WHERE email = ?")) {
            stmt.setString(1, email);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getString("user_id") : null;
            }
        }
    }

    private boolean hasOAuthProviderLinked(Connection connection, String userId, String provider) throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement(
                "SELECT COUNT(*) FROM user_oauth_accounts WHERE user_id = ? AND provider = ?")) {
            stmt.setString(1, userId);
            stmt.setString(2, provider);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() && rs.getInt(1) > 0;
            }
        }
    }

    private void insertGoogleUser(Connection connection, String userId, String email) throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement(
                "INSERT INTO users (user_id, email, password_hash, role) VALUES (?, ?, NULL, 'PLAYER')")) {
            stmt.setString(1, userId);
            stmt.setString(2, email);
            stmt.executeUpdate();
        }
    }

    private void linkOAuthAccount(Connection connection, String userId, String provider, String providerUserId) throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement(
                "INSERT INTO user_oauth_accounts (id, user_id, provider, provider_user_id) VALUES (?, ?, ?, ?)")) {
            stmt.setString(1, UUID.randomUUID().toString());
            stmt.setString(2, userId);
            stmt.setString(3, provider);
            stmt.setString(4, providerUserId);
            stmt.executeUpdate();
        }
    }

    public void validateToken(ValidateTokenRequest validateTokenRequest) {
        jwtService.validateJwtToken(validateTokenRequest.getToken());
    }
}
