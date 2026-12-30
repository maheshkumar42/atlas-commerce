package com.atlascommerce;

import com.nimbusds.jose.jwk.JWKSet;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;

/** Publishes the public key of {@link TestTokens}, as the core does. */
public final class PublicKeyServer {

  private static final String URL = start();

  private PublicKeyServer() {}

  public static String url() {
    return URL;
  }

  private static String start() {
    try {
      var server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
      byte[] keys = new JWKSet(TestTokens.KEY).toString(true).getBytes();
      server.createContext(
          "/",
          exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, keys.length);
            exchange.getResponseBody().write(keys);
            exchange.close();
          });
      server.start();
      return "http://localhost:" + server.getAddress().getPort() + "/.well-known/jwks.json";
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
