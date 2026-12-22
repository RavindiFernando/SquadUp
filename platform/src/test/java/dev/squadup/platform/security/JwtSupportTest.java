package dev.squadup.platform.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;

class JwtSupportTest {

    private static final String SECRET = "a-test-secret-that-is-at-least-32-bytes";

    @Test
    void aTokenIssuedWithTheSecretVerifiesAndCarriesUserAndRoles() {
        UUID user = UUID.randomUUID();
        String token = JwtSupport.issue(JwtSupport.encoder(SECRET), user, "Amaya", List.of("ADMIN"), Duration.ofMinutes(5));

        Jwt jwt = JwtSupport.decoder(SECRET).decode(token);

        assertThat(jwt.getSubject()).isEqualTo(user.toString());
        assertThat(jwt.getClaimAsStringList("roles")).containsExactly("ADMIN");
        assertThat(JwtSupport.rolesConverter().convert(jwt).getAuthorities())
                .extracting(Object::toString).contains("ROLE_ADMIN").noneMatch(a -> a.startsWith("ROLE_") && !a.equals("ROLE_ADMIN"));
    }

    @Test
    void aTokenSignedWithAnotherSecretIsRejected() {
        String token = JwtSupport.issue(JwtSupport.encoder("another-secret-that-is-at-least-32-bytes"), UUID.randomUUID(),
                "x", List.of(), Duration.ofMinutes(5));

        assertThatThrownBy(() -> JwtSupport.decoder(SECRET).decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void shortSecretsAreRefused() {
        assertThatThrownBy(() -> JwtSupport.secretKey("too-short")).isInstanceOf(IllegalStateException.class);
    }
}
