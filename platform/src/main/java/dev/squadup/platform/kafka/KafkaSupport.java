package dev.squadup.platform.kafka;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

/** Topic and error-handling conventions shared by every service. */
public final class KafkaSupport {

    public static final int PARTITIONS = 6;

    private KafkaSupport() {
    }

    public static NewTopic topic(String name) {
        return TopicBuilder.name(name).partitions(PARTITIONS).replicas(1).build();
    }

    public static String deadLetterTopic(String topic) {
        return topic + ".dlq";
    }

    /**
     * Retries a failing record a few times with backoff, then parks it on {@code <topic>.dlq}, same
     * partition and key, for admin tooling. The consumer then moves on instead of blocking the squad.
     */
    public static DefaultErrorHandler deadLetterErrorHandler(KafkaOperations<?, ?> template) {
        var recoverer = new DeadLetterPublishingRecoverer(template,
                (record, exception) -> new TopicPartition(deadLetterTopic(record.topic()), record.partition()));
        ExponentialBackOff backOff = new ExponentialBackOff(200, 2.0);
        backOff.setMaxAttempts(4);
        return new DefaultErrorHandler(recoverer, backOff);
    }
}
