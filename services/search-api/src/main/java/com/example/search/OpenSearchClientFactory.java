package com.example.search;

import org.apache.http.HttpHost;
import org.opensearch.client.*;

public class OpenSearchClientFactory {
    public static RestHighLevelClient create(String host, int port) {
        return new RestHighLevelClient(RestClient.builder(new HttpHost(host, port, "http")));
    }
}