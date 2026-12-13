package org.micks.champmaker.auth.util;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.micks.champmaker.auth.connection.DiscGolfDbConnection;
import org.micks.champmaker.auth.connection.PasswordService;
import org.micks.champmaker.auth.exceptions.UserLoginFailedException;
import org.micks.champmaker.auth.google.GoogleTokenVerifier;
import org.micks.champmaker.auth.google.GoogleUserInfo;
import org.micks.champmaker.auth.jwt.JwtService;
import org.micks.champmaker.auth.user.LoginRequest;
import org.micks.champmaker.auth.user.UserPersistApi;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuthServiceGoogleLoginTest {

    private DiscGolfDbConnection dbConnection;
    private PasswordService passwordService;
    private JwtService jwtService;
    private EmailNotificationService emailNotificationService;
    private GoogleTokenVerifier googleTokenVerifier;
    private AuthService authService;

    @BeforeEach
    void setUp() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:auth_test_" + UUID.randomUUID() + ";MODE=MariaDB;DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        dataSource.setPassword("");

        dbConnection = new DiscGolfDbConnection();
        ReflectionTestUtils.setField(dbConnection, "dataSource", dataSource);

        try (Connection conn = dbConnection.connect(); Statement stmt = conn.createStatement()) {
            stmt.execute("""
                    CREATE TABLE users (
                        user_id CHAR(36) NOT NULL PRIMARY KEY,
                        email VARCHAR(255) NOT NULL UNIQUE,
                        password_hash VARCHAR(255) NULL,
                        created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                        role VARCHAR(16) DEFAULT 'PLAYER'
                    )
                    """);
            stmt.execute("""
                    CREATE TABLE user_oauth_accounts (
                        id CHAR(36) NOT NULL PRIMARY KEY,
                        user_id CHAR(36) NOT NULL,
                        provider VARCHAR(32) NOT NULL,
                        provider_user_id VARCHAR(255) NOT NULL,
                        created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                        UNIQUE (provider, provider_user_id),
                        UNIQUE (user_id, provider),
                        FOREIGN KEY (user_id) REFERENCES users (user_id) ON DELETE CASCADE
                    )
                    """);
        }

        passwordService = new PasswordService();
        jwtService = new JwtService();
        emailNotificationService = mock(EmailNotificationService.class);
        googleTokenVerifier = mock(GoogleTokenVerifier.class);
        UserPersistApi userPersistApi = mock(UserPersistApi.class);

        authService = new AuthService(
                passwordService,
                userPersistApi,
                dbConnection,
                jwtService,
                emailNotificationService,
                googleTokenVerifier
        );
    }

    @Test
    void createsNewPlayerAccountAndSendsWelcomeEmailOnFirstGoogleLogin() throws Exception {
        when(googleTokenVerifier.verify("google-id-token"))
                .thenReturn(new GoogleUserInfo("sub-new-1", "newplayer@example.test"));

        String jwt = authService.loginWithGoogle("google-id-token");
        String userId = jwtService.getSubject(jwt);

        assertThat(userId).isNotBlank();
        verify(emailNotificationService, times(1)).sendWelcomeEmail("newplayer@example.test");

        try (Connection conn = dbConnection.connect();
             PreparedStatement stmt = conn.prepareStatement("SELECT email, password_hash, role FROM users WHERE user_id = ?")) {
            stmt.setString(1, userId);
            try (ResultSet rs = stmt.executeQuery()) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("email")).isEqualTo("newplayer@example.test");
                assertThat(rs.getString("password_hash")).isNull();
                assertThat(rs.getString("role")).isEqualTo("PLAYER");
            }
        }
    }

    @Test
    void logsInReturningGoogleUserBySubWithoutSendingDuplicateWelcomeEmail() throws Exception {
        when(googleTokenVerifier.verify("token-1"))
                .thenReturn(new GoogleUserInfo("sub-returning-1", "returning@example.test"));
        String firstJwt = authService.loginWithGoogle("token-1");
        String firstUserId = jwtService.getSubject(firstJwt);

        when(googleTokenVerifier.verify("token-2"))
                .thenReturn(new GoogleUserInfo("sub-returning-1", "renamed@example.test"));
        String secondJwt = authService.loginWithGoogle("token-2");
        String secondUserId = jwtService.getSubject(secondJwt);

        assertThat(secondUserId).isEqualTo(firstUserId);
        verify(emailNotificationService, times(1)).sendWelcomeEmail("returning@example.test");
        verify(emailNotificationService, never()).sendWelcomeEmail("renamed@example.test");
    }

    @Test
    void linksGoogleAccountToExistingAdminAccountPreservingRoleAndPassword() throws Exception {
        String existingAdminId = "00000000-0000-0000-0000-000000000001";
        String hashedPassword = passwordService.hashPassword("adminSecret123");
        try (Connection conn = dbConnection.connect();
             PreparedStatement stmt = conn.prepareStatement(
                     "INSERT INTO users (user_id, email, password_hash, role) VALUES (?, ?, ?, 'ADMIN')")) {
            stmt.setString(1, existingAdminId);
            stmt.setString(2, "admin@example.test");
            stmt.setString(3, hashedPassword);
            stmt.executeUpdate();
        }

        when(googleTokenVerifier.verify("admin-google-token"))
                .thenReturn(new GoogleUserInfo("sub-admin-99", "admin@example.test"));

        String googleJwt = authService.loginWithGoogle("admin-google-token");
        assertThat(jwtService.getSubject(googleJwt)).isEqualTo(existingAdminId);
        verify(emailNotificationService, never()).sendWelcomeEmail("admin@example.test");

        String passwordJwt = authService.loginUser(new LoginRequest("admin@example.test", "adminSecret123"));
        assertThat(jwtService.getSubject(passwordJwt)).isEqualTo(existingAdminId);

        try (Connection conn = dbConnection.connect();
             PreparedStatement stmt = conn.prepareStatement("SELECT role FROM users WHERE user_id = ?")) {
            stmt.setString(1, existingAdminId);
            try (ResultSet rs = stmt.executeQuery()) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("role")).isEqualTo("ADMIN");
            }
        }
    }

    @Test
    void rejectsGoogleLoginWhenEmailIsAlreadyLinkedToDifferentGoogleSub() throws Exception {
        when(googleTokenVerifier.verify("token-sub-a"))
                .thenReturn(new GoogleUserInfo("sub-a", "conflict@example.test"));
        authService.loginWithGoogle("token-sub-a");

        when(googleTokenVerifier.verify("token-sub-b"))
                .thenReturn(new GoogleUserInfo("sub-b", "conflict@example.test"));

        assertThatThrownBy(() -> authService.loginWithGoogle("token-sub-b"))
                .isInstanceOf(UserLoginFailedException.class);
    }

    @Test
    void rejectsPasswordLoginForGoogleOnlyUserWithNullPasswordHash() throws Exception {
        when(googleTokenVerifier.verify("google-only-token"))
                .thenReturn(new GoogleUserInfo("sub-google-only", "googleonly@example.test"));
        authService.loginWithGoogle("google-only-token");

        assertThatThrownBy(() -> authService.loginUser(new LoginRequest("googleonly@example.test", "any-password")))
                .isInstanceOf(UserLoginFailedException.class);
    }
}
