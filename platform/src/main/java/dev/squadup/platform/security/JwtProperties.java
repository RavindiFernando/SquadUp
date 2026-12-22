package dev.squadup.platform.security;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** {@code squadup.jwt.secret} must be the same in every service. */
@ConfigurationProperties("squadup.jwt")
public record JwtProperties(String secret, Duration ttl) {

    public JwtProperties {
        if (ttl == null) {
            ttl = Duration.ofHours(1);
        }
    }
}
