package com.example.indexer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.http.HttpHost;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.opensearch.action.bulk.*;
import org.opensearch.action.delete.DeleteRequest;
import org.opensearch.action.index.IndexRequest;
import org.opensearch.client.*;
import org.opensearch.client.indices.GetIndexRequest;
import org.opensearch.common.xcontent.XContentType;

import java.time.Duration;
import java.util.*;

public class IndexerApp {
    public static void main(String[] args) throws Exception {
        String kafkaBootstrap = env("KAFKA_BOOTSTRAP", "kafka:9092");
        String topic = env("KAFKA_TOPIC", "dbserver1.public.products");
        String osHost = env("OS_HOST", "opensearch");
        int osPort = Integer.parseInt(env("OS_PORT", "9200"));
        String writeAlias = env("OS_INDEX_ALIAS", "products_write");

        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafkaBootstrap);
        props.put(ConsumerConfig.GROUP_ID_CONFIG, env("GROUP_ID", "indexer"));
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, env("AUTO_OFFSET_RESET", "earliest"));
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");

        ObjectMapper mapper = new ObjectMapper();

        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props);
             RestHighLevelClient os = new RestHighLevelClient(RestClient.builder(new HttpHost(osHost, osPort, "http")))) {

            // Sanity: alias exists?
            if (!os.indices().exists(new GetIndexRequest(writeAlias), RequestOptions.DEFAULT)) {
                System.err.println("WARNING: write alias " + writeAlias + " does not exist yet.");
            }

            consumer.subscribe(Collections.singletonList(topic));
            System.out.println("Indexer started. Consuming from topic: " + topic);

            long lastFlush = System.currentTimeMillis();
            BulkRequest bulk = new BulkRequest();

            while (true) {
                ConsumerRecords<String, String> records = consumer.poll(Duration.ofMillis(500));
                for (ConsumerRecord<String, String> rec : records) {
                    String id = rec.key();
                    String json = rec.value();
                    if (id == null) continue; // skip bad key

                    try {
                        if (json == null || json.isEmpty()) {
                            bulk.add(new DeleteRequest(writeAlias, id));
                            continue;
                        }
                        JsonNode node = mapper.readTree(json);
                        if (node.has("__deleted") && node.get("__deleted").asText().equalsIgnoreCase("true")) {
                            bulk.add(new DeleteRequest(writeAlias, id));
                        } else {
                            bulk.add(new IndexRequest(writeAlias).id(id).source(json, XContentType.JSON));
                        }
                    } catch (Exception e) {
                        System.err.println("Skipping record due to parse/index error: " + e.getMessage());
                    }
                }

                long now = System.currentTimeMillis();
                if (bulk.numberOfActions() >= 1000 || (now - lastFlush) > 1000) {
                    if (bulk.numberOfActions() > 0) {
                        BulkResponse resp = os.bulk(bulk, RequestOptions.DEFAULT);
                        if (resp.hasFailures()) {
                            System.err.println("Bulk failures: " + resp.buildFailureMessage());
                        }
                        bulk = new BulkRequest();
                        consumer.commitSync();
                    }
                    lastFlush = now;
                }
            }
        }
    }

    private static String env(String k, String def) {
        String v = System.getenv(k);
        return v != null ? v : def;
    }
}