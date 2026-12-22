package dev.squadup.squad.events;

import org.apache.kafka.clients.admin.NewTopic;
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
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
public class KafkaConfig {

    public static final String SQUAD_TOPIC = "squad.events";
    public static final String LEDGER_TOPIC = "ledger.transactions";

    @Bean
    NewTopic squadTopic() {
        return KafkaSupport.topic(SQUAD_TOPIC);
    }

    @Bean
    NewTopic ledgerTopic() {
        return KafkaSupport.topic(LEDGER_TOPIC);
    }

    @Bean
    NewTopic ledgerDeadLetterTopic() {
        return KafkaSupport.topic(KafkaSupport.deadLetterTopic(LEDGER_TOPIC));
    }

    @Bean
    CommonErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template) {
        return KafkaSupport.deadLetterErrorHandler(template);
    }

    @Bean
    OutboxWriter outboxWriter(JdbcClient jdbc, JsonMapper json) {
        return new OutboxWriter(jdbc, json);
    }

    @Bean
    OutboxRelay outboxRelay(JdbcClient jdbc, KafkaTemplate<String, String> kafka, JsonMapper json, TransactionTemplate tx) {
        return new OutboxRelay(jdbc, kafka, json, tx, "squad", SQUAD_TOPIC, 100);
    }

    @Bean
    ProcessedEvents ledgerEventsProcessed(JdbcClient jdbc) {
        return new ProcessedEvents(jdbc, "squad.ledger-events");
    }
}
