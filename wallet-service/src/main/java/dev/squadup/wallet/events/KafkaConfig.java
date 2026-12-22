package dev.squadup.wallet.events;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.transaction.support.TransactionTemplate;

import dev.squadup.platform.events.ProcessedEvents;
import dev.squadup.platform.kafka.KafkaSupport;
import dev.squadup.platform.outbox.OutboxRelay;
import dev.squadup.platform.outbox.OutboxWriter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.tracing.Tracer;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
public class KafkaConfig {

    public static final String LEDGER_TOPIC = "ledger.transactions";
    public static final String SQUAD_TOPIC = "squad.events";

    @Bean
    NewTopic ledgerTopic() {
        return KafkaSupport.topic(LEDGER_TOPIC);
    }

    @Bean
    NewTopic squadTopic() {
        return KafkaSupport.topic(SQUAD_TOPIC);
    }

    @Bean
    NewTopic squadDeadLetterTopic() {
        return KafkaSupport.topic(KafkaSupport.deadLetterTopic(SQUAD_TOPIC));
    }

    @Bean
    CommonErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template, MeterRegistry meters) {
        return KafkaSupport.deadLetterErrorHandler(template, meters);
    }

    @Bean
    OutboxRelay outboxRelay(JdbcClient jdbc, KafkaTemplate<String, String> kafka, JsonMapper json, TransactionTemplate tx) {
        return new OutboxRelay(jdbc, kafka, json, tx, "wallet", LEDGER_TOPIC, 100);
    }

    @Bean
    OutboxWriter outboxWriter(JdbcClient jdbc, JsonMapper json, MeterRegistry meters, ObjectProvider<Tracer> tracer) {
        return new OutboxWriter(jdbc, json, meters, tracer.getIfAvailable(), "wallet");
    }

    @Bean
    ProcessedEvents squadEventsProcessed(JdbcClient jdbc) {
        return new ProcessedEvents(jdbc, "wallet.squad-events");
    }
}
