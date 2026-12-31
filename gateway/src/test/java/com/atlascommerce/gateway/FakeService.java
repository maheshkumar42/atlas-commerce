package com.atlascommerce.gateway;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/** Remembers its requests, and answers with its name. */
class FakeService {

  record Request(String method, String path, String correlationId, String token, String body) {}

  private final String name;
  private final HttpServer server;
  private final List<Request> requests = new CopyOnWriteArrayList<>();
  private volatile Map<String, List<String>> lastHeaders = Map.of();

  FakeService(String name) {
    this.name = name;
    try {
      server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext(
        "/",
        exchange -> {
          var headers = exchange.getRequestHeaders();
          lastHeaders = headers;
          requests.add(
              new Request(
                  exchange.getRequestMethod(),
                  exchange.getRequestURI().toString(),
                  headers.getFirst(CorrelationIdFilter.HEADER),
                  headers.getFirst("Authorization"),
                  new String(exchange.getRequestBody().readAllBytes())));
          if (exchange.getRequestURI().getPath().endsWith("/slow")) {
            sleep();
          }
          boolean conflict = exchange.getRequestURI().getPath().endsWith("/conflict");
          exchange.getResponseHeaders().add(CorrelationIdFilter.HEADER, "set-by-the-service");
          exchange.getResponseHeaders().add("ETag", "\"7\"");
          byte[] answer = name.getBytes();
          exchange.sendResponseHeaders(conflict ? 409 : 200, answer.length);
          try (var body = exchange.getResponseBody()) {
            body.write(answer);
          }
        });
    server.start();
  }

  String url() {
    return "http://localhost:" + server.getAddress().getPort();
  }

  Request lastRequest() {
    return requests.getLast();
  }

  /** Returns null if the last request did not have the header. */
  String lastHeader(String name) {
    return lastHeaders.entrySet().stream()
        .filter(header -> header.getKey().equalsIgnoreCase(name))
        .map(header -> header.getValue().getFirst())
        .findFirst()
        .orElse(null);
  }

  int count() {
    return requests.size();
  }

  private static void sleep() {
    try {
      Thread.sleep(3000);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
