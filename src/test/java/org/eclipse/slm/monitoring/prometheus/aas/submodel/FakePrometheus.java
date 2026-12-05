package org.eclipse.slm.monitoring.prometheus.aas.submodel;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A minimal stand-in for the Prometheus query API: answers {@code /api/v1/query} with canned results for the three
 * queries the provider sends and records the queries it received.
 */
public class FakePrometheus implements AutoCloseable {

    public static final String RESOURCE_ID = "3b2f1c34-6a0e-4d3b-9a4c-2f6a1d0b7e11";

    private final HttpServer server;
    private final List<String> queries = Collections.synchronizedList(new ArrayList<>());
    private final boolean withMetrics;

    public FakePrometheus(boolean withMetrics) {
        this.withMetrics = withMetrics;
        try {
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        this.server.createContext("/api/v1/query", exchange -> {
            var raw = exchange.getRequestURI().getRawQuery();
            var query = URLDecoder.decode(raw.substring("query=".length()), StandardCharsets.UTF_8);
            queries.add(query);
            var body = respond(query).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        this.server.createContext("/api/v1/label/resource_id/values", exchange -> {
            queries.add("label/resource_id/values");
            var body = (withMetrics
                    ? "{\"status\":\"success\",\"data\":[\"" + RESOURCE_ID + "\",\"not-a-uuid\"]}"
                    : "{\"status\":\"success\",\"data\":[]}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        this.server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public List<String> queries() {
        return List.copyOf(queries);
    }

    private String respond(String query) {
        if (!withMetrics) {
            return "{\"status\":\"success\",\"data\":{\"resultType\":\"vector\",\"result\":[]}}";
        }
        if (query.startsWith("node_memory_MemAvailable_bytes")) {
            return range("[[1, \"2000000\"], [2, \"4000000\"]]");
        }
        if (query.startsWith("(100-(avg(irate(node_cpu_seconds_total")) {
            return range("[[1, \"10.5\"], [2, \"20.5\"]]");
        }
        return "{\"status\":\"success\",\"data\":{\"resultType\":\"vector\",\"result\":["
                + "{\"metric\":{\"__name__\":\"node_os_info\",\"pretty_name\":\"Ubuntu 22.04\"},\"value\":[1,\"1\"]},"
                + "{\"metric\":{\"__name__\":\"node_uname_info\",\"machine\":\"x86_64\"},\"value\":[1,\"1\"]},"
                + "{\"metric\":{\"__name__\":\"node_memory_MemTotal_bytes\"},\"value\":[1,\"8000000\"]}]}}";
    }

    private static String range(String values) {
        return "{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":[{\"metric\":{},\"values\":"
                + values + "}]}}";
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
