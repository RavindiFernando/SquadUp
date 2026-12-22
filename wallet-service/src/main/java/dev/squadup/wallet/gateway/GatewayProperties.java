package dev.squadup.wallet.gateway;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("squadup.gateway")
public record GatewayProperties(String webhookSecret) {
}
