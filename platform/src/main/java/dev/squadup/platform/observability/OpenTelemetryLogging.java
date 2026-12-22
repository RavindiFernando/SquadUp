package dev.squadup.platform.observability;

import org.springframework.beans.factory.InitializingBean;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;

/**
 * Connects the {@code OPENTELEMETRY} logback appender (see each service's {@code logback-spring.xml})
 * to the SDK that Spring Boot configures. Register the result as a bean in each service.
 */
public final class OpenTelemetryLogging {

    private OpenTelemetryLogging() {
    }

    public static InitializingBean installAppender(OpenTelemetry openTelemetry) {
        return () -> OpenTelemetryAppender.install(openTelemetry);
    }
}
