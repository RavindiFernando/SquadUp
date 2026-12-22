package dev.squadup.squad.auth;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.stereotype.Service;

import dev.squadup.platform.security.JwtProperties;
import dev.squadup.platform.security.JwtSupport;
import dev.squadup.squad.SquadExceptions.BadCredentials;
import dev.squadup.squad.SquadExceptions.Conflict;

/** Sign-up and sign-in. Passwords are stored as bcrypt hashes; a successful sign-in returns a signed JWT. */
@Service
public class AuthService {

    public record Session(UUID userId, String displayName, String token) {
    }

    private record UserRow(UUID id, String displayName, String passwordHash, String roles) {
    }

    private final JdbcClient jdbc;
    private final JwtEncoder encoder;
    private final JwtProperties jwt;
    private final PasswordEncoder passwords = PasswordEncoderFactories.createDelegatingPasswordEncoder();

    public AuthService(JdbcClient jdbc, JwtEncoder encoder, JwtProperties jwt) {
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.jwt = jwt;
    }

    public Session signUp(String email, String password, String displayName) {
        if (email == null || !email.contains("@")) {
            throw new IllegalArgumentException("A valid email is required");
        }
        if (password == null || password.length() < 8) {
            throw new IllegalArgumentException("Passwords need at least 8 characters");
        }
        if (displayName == null || displayName.isBlank()) {
            throw new IllegalArgumentException("A display name is required");
        }
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("INSERT INTO users (id, email, display_name, password_hash) VALUES (:id, :email, :name, :hash)")
                    .param("id", id)
                    .param("email", normalise(email))
                    .param("name", displayName.trim())
                    .param("hash", passwords.encode(password))
                    .update();
        } catch (DuplicateKeyException e) {
            throw new Conflict("An account with this email already exists");
        }
        return session(id, displayName.trim(), List.of());
    }

    public Session signIn(String email, String password) {
        UserRow user = jdbc.sql("SELECT id, display_name, password_hash, roles FROM users WHERE email = :email")
                .param("email", normalise(email == null ? "" : email))
                .query((rs, n) -> new UserRow(rs.getObject("id", UUID.class), rs.getString("display_name"),
                        rs.getString("password_hash"), rs.getString("roles")))
                .optional()
                .orElseThrow(BadCredentials::new);
        if (password == null || !passwords.matches(password, user.passwordHash())) {
            throw new BadCredentials();
        }
        List<String> roles = Arrays.stream(user.roles().split(",")).map(String::trim).filter(r -> !r.isEmpty()).toList();
        return session(user.id(), user.displayName(), roles);
    }

    private Session session(UUID userId, String displayName, List<String> roles) {
        return new Session(userId, displayName, JwtSupport.issue(encoder, userId, displayName, roles, jwt.ttl()));
    }

    private static String normalise(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }
}
