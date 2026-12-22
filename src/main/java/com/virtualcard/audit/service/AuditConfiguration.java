package com.virtualcard.audit.service;

import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ProducerListener;
import org.springframework.util.backoff.ExponentialBackOff;
import tools.jackson.core.JacksonException;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AuditProperties.class)
class AuditConfiguration {

    private static final Logger log = LoggerFactory.getLogger(AuditConfiguration.class);

    /** Replaces the default, which logs an error with the payload for every event that fails during an outage. */
    @Bean
    ProducerListener<Object, Object> producerListener() {
        return new ProducerListener<>() {};
    }

    /**
     * Moves a message that cannot be processed to the dead-letter topic, so it does not block the ones behind it.
     * Retries first, in case the cause is temporary, such as the database being down: about two minutes with the
     * default {@code audit.kafka.consumer-retry}. Messages that can never succeed are moved at once.
     */
    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaOperations<?, ?> kafka, AuditProperties properties) {
        // A negative partition lets the producer choose it from the key
        DeadLetterPublishingRecoverer deadLetters = new DeadLetterPublishingRecoverer(
                kafka,
                (message, failure) -> new TopicPartition(properties.kafka().deadLetterTopic(), -1));

        AuditProperties.ConsumerRetry retry = properties.kafka().consumerRetry();
        ExponentialBackOff backOff = new ExponentialBackOff(retry.initialBackoff().toMillis(), 2);
        backOff.setMaxInterval(retry.maxBackoff().toMillis());
        backOff.setMaxAttempts(retry.maxAttempts());

        DefaultErrorHandler handler = new DefaultErrorHandler(
                (message, failure) -> {
                    deadLetters.accept(message, failure);
                    // Only the type: the cause's message may quote the event
                    log.error(
                            "Message moved to dead-letter topic: topic={} partition={} offset={} cause={}",
                            message.topic(),
                            message.partition(),
                            message.offset(),
                            NestedExceptionUtils.getMostSpecificCause(failure)
                                    .getClass()
                                    .getName());
                },
                backOff);
        handler.addNotRetryableExceptions(JacksonException.class, DataIntegrityViolationException.class);
        return handler;
    }
}
