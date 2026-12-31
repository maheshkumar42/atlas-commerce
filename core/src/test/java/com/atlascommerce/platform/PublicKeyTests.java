package com.atlascommerce.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.InstanceOfAssertFactories.type;

import com.atlascommerce.TestTokens;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

/** Every service depends on the public key, so it must survive an outage and a change. */
class PublicKeyTests {

  private final RSAKey newKey = TestTokens.newKey();
  private volatile JWKSet published = new JWKSet(TestTokens.KEY);
  private HttpServer server;
  private JwtDecoder decoder;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          byte[] keys = published.toString(true).getBytes();
          exchange.sendResponseHeaders(200, keys.length);
          exchange.getResponseBody().write(keys);
          exchange.close();
        });
    server.start();
    var url = URI.create("http://localhost:" + server.getAddress().getPort() + "/keys").toURL();
    decoder = new SecurityConfiguration().remoteKeyDecoder(url);
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  @Test
  void remembersTheKeyWhileTheIdentityServiceIsDown() {
    check(TestTokens.KEY);
    server.stop(0);

    // An unknown key makes the decoder load the keys again, which fails.
    assertThatExceptionOfType(BadJwtException.class).isThrownBy(() -> check(newKey));

    check(TestTokens.KEY);
  }

  @Test
  void findsANewKeyByItself() {
    check(TestTokens.KEY);
    published = new JWKSet(newKey);

    check(newKey);
  }

  /** The difference between "sign in again" and "try again soon". */
  @Test
  void withoutAnyKeyItDoesNotCallTheTokenWrong() {
    server.stop(0);

    assertThatExceptionOfType(JwtException.class)
        .isThrownBy(() -> check(TestTokens.KEY))
        .asInstanceOf(type(JwtException.class))
        .isNotInstanceOf(BadJwtException.class);
  }

  private void check(RSAKey key) {
    String token = TestTokens.create(key, "atlas-commerce", "ana", Duration.ofMinutes(5), "a:b");
    assertThat(decoder.decode(token).getSubject()).isEqualTo("ana");
  }
}
