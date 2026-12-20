package com.upc.computer.modules.cluster;
import com.upc.computer.modules.observability.TeachingLog;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.upc.computer.common.BusinessException;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.concurrent.*;

/** Private endpoints. Never forward user tokens or follow redirects. */
public final class InternalHttp {
    public static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(1)).build();
    private final URI base;
    private final String token;
    private final Duration timeout;

    public InternalHttp(String url, String secret, int seconds) {
        base = URI.create(url);
        if (base.getHost() == null || base.getUserInfo() != null ||
                !("http".equals(base.getScheme()) || "https".equals(base.getScheme())))
            throw new IllegalArgumentException("Invalid internal service URL");
        token = bearer(secret);
        timeout = Duration.ofSeconds(seconds);
    }

    private static String bearer(String secret) {
        if (secret == null || !secret.matches("[a-zA-Z0-9._~+/=-]{32,256}"))
            throw new IllegalArgumentException("Missing or invalid internal service token");
        return "Bearer " + secret;
    }

    public <T> T post(String path, Object input, Class<T> type) {
        long start = System.nanoTime();
        try {
            var request = HttpRequest.newBuilder(base.resolve(path)).timeout(timeout)
                    .header("Authorization", token).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(input))).build();
            var reply = CLIENT.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (reply.statusCode() == 404) throw new BusinessException(404, "文件已过期或不可用");
            if (reply.statusCode() == 413) throw new BusinessException(413, "文件过大");
            if (reply.statusCode() != 200) throw new IOException();
            T result = JSON.readValue(reply.body(), type);
            if (result != null) {
                String operation = switch(path) {
                    case "/customer/save" -> "共享文件写入";
                    case "/customer/read" -> "共享文件读取";
                    case "/list", "/options", "/detail" -> "库存联查";
                    default -> "内部调用";
                };
                TeachingLog.LOG.info("[MES][微服务] {} HTTP状态={} 响应={}字节 耗时={} ms",
                        operation,reply.statusCode(),reply.body().length,TeachingLog.ms(start));
                return result;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException unavailable) {
            // Do not expose internal addresses or RPC payloads.
        }
        throw new BusinessException(503, "内部服务暂不可用，请稍后重试");
    }

    public interface Routes {
        Object handle(String path, byte[] body) throws IOException;
    }

    public static final class Server implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService workers;
        private final byte[] expected;
        private final Routes routes;
        private final int limit;

        public Server(InetSocketAddress address, String secret, int limit, int threads, Routes routes) throws IOException {
            this.expected = bearer(secret).getBytes(StandardCharsets.UTF_8);
            this.limit = limit;
            this.routes = routes;
            server = HttpServer.create(address, 32);
            workers = new ThreadPoolExecutor(threads, threads, 0L, TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(16), new ThreadPoolExecutor.CallerRunsPolicy());
            server.setExecutor(workers);
            server.createContext("/", this::serve);
            server.start();
        }

        public int port() { return server.getAddress().getPort(); }

        private void serve(HttpExchange exchange) throws IOException {
            try (exchange) {
                String path = exchange.getRequestURI().getRawPath();
                boolean health = "/health".equals(path) && "GET".equals(exchange.getRequestMethod());
                if (!health) {
                    String auth = exchange.getRequestHeaders().getFirst("Authorization");
                    if (auth == null || !MessageDigest.isEqual(expected, auth.getBytes(StandardCharsets.UTF_8))) {
                        exchange.sendResponseHeaders(401, -1);
                        return;
                    }
                    if (!"POST".equals(exchange.getRequestMethod()) || "/health".equals(path)) {
                        exchange.sendResponseHeaders(405, -1);
                        return;
                    }
                }
                byte[] bytes;
                try {
                    byte[] input = health ? new byte[0] : exchange.getRequestBody().readNBytes(limit + 1);
                    if (input.length > limit) throw new BusinessException(413, "Request too large");
                    bytes = JSON.writeValueAsBytes(routes.handle(path, input));
                } catch (BusinessException error) {
                    exchange.sendResponseHeaders(error.getCode(), -1);
                    return;
                } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                } catch (Exception unavailable) {
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.getResponseHeaders().set("Cache-Control", "no-store");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        }

        @Override public void close() {
            server.stop(1);
            workers.shutdownNow();
        }
    }
}
