package com.example.search;

import io.grpc.Server;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import org.slf4j.bridge.SLF4JBridgeHandler;


import java.net.InetSocketAddress;

public class SearchServer {
    static {
        SLF4JBridgeHandler.removeHandlersForRootLogger();
        SLF4JBridgeHandler.install();
    }
    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(System.getenv().getOrDefault("GRPC_PORT", "9090"));
        String redisUrl = System.getenv().getOrDefault("REDIS_URL", "redis://redis:6379");
        String osHost = System.getenv().getOrDefault("OS_HOST", "opensearch");
        int osPort = Integer.parseInt(System.getenv().getOrDefault("OS_PORT", "9200"));

        var os = OpenSearchClientFactory.create(osHost, osPort);
        var cache = new RedisCache(redisUrl);

        Server server = NettyServerBuilder.forAddress(new InetSocketAddress("0.0.0.0", port))
                .addService(new SearchServiceImpl(os, cache))
                .permitKeepAliveTime(60, java.util.concurrent.TimeUnit.SECONDS)
                .permitKeepAliveWithoutCalls(true)
                .maxInboundMessageSize(8 * 1024 * 1024)
                .build()
                .start();

        System.out.println("gRPC Search server started on port " + port);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("Shutting down...");
            try { server.shutdownNow(); os.close(); cache.close(); } catch (Exception ignored) {}
        }));

        server.awaitTermination();
    }
}