package com.virtualcard.audit.service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;

/** Reads the card-events topic from the beginning, the way another system would. */
final class CardEventsReader {

    private CardEventsReader() {}

    /** Returns the card's messages in order, once there are at least as many as expected. */
    static List<ConsumerRecord<String, String>> read(String bootstrapServers, UUID cardId, int expected) {
        Map<String, Object> config = Map.of(
                "bootstrap.servers", bootstrapServers,
                "group.id", UUID.randomUUID().toString(),
                "auto.offset.reset", "earliest");
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        try (var consumer = new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of("card-events"));
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (found.size() < expected && System.nanoTime() < deadline) {
                consumer.poll(Duration.ofMillis(250)).forEach(message -> {
                    if (cardId.toString().equals(message.key())) {
                        found.add(message);
                    }
                });
            }
        }
        return found;
    }
}
