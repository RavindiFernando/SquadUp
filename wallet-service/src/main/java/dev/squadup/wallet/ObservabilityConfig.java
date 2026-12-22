package dev.squadup.wallet;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import dev.squadup.platform.observability.OpenTelemetryLogging;
import io.opentelemetry.api.OpenTelemetry;

/** Sends log lines to the OpenTelemetry SDK, which exports them with the traces and metrics. */
@Configuration(proxyBeanMethods = false)
class ObservabilityConfig {

    @Bean
    InitializingBean openTelemetryLogAppender(OpenTelemetry openTelemetry) {
        return OpenTelemetryLogging.installAppender(openTelemetry);
    }
}
