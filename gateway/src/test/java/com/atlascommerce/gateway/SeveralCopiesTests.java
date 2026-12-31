package com.atlascommerce.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** The first copy of the core has stopped. All other services have one copy. */
@SpringBootTest(
    properties = {
      "atlas.protection.enabled=true",
      "spring.data.redis.port=1",
      "spring.http.clients.read-timeout=200ms",
      "atlas.gateway.core-url=http://core",
      "atlas.gateway.notification-service-url=http://localhost:1",
      "atlas.gateway.payment-service-url=http://localhost:1",
      "atlas.gateway.fulfillment-service-url=http://localhost:1",
      "atlas.gateway.catalog-service-url=http://localhost:1",
      "atlas.gateway.inventory-service-url=http://localhost:1",
      "atlas.gateway.identity-service-url=http://localhost:1"
    })
@AutoConfigureMockMvc
@Import(SeveralCopiesTests.Copies.class)
class SeveralCopiesTests {

  private static final FakeService SECOND = new FakeService("second");
  private static final FakeService THIRD = new FakeService("third");
  private static final List<URI> FIRST_STOPPED =
      List.of(URI.create("http://localhost:1"), URI.create(SECOND.url()));

  private static volatile List<URI> core = FIRST_STOPPED;

  @TestConfiguration(proxyBeanMethods = false)
  static class Copies {

    @Bean
    @Primary
    ServiceCopies stoppedAndRunning() {
      return new ServiceCopies() {

        @Override
        List<URI> of(URI address) {
          return "core".equals(address.getHost()) ? core : List.of(address);
        }
      };
    }
  }

  @Autowired private MockMvcTester mvc;

  @Test
  void clientsDoNotNoticeACopyThatHasStopped() {
    for (int i = 0; i < 15; i++) {
      var answer =
          mvc.post()
              .uri("/api/v1/orders")
              .contentType(MediaType.APPLICATION_JSON)
              .content("{\"number\": " + i + "}")
              .exchange();

      assertThat(answer).hasStatusOk();
      assertThat(SECOND.lastRequest().body()).isEqualTo("{\"number\": " + i + "}");
    }
    assertThat(SECOND.count()).isEqualTo(15);
  }

  @Test
  void doesNotRepeatARequestThatACopyMayHaveDone() {
    int before = SECOND.count();
    core = List.of(URI.create(SECOND.url()), URI.create(THIRD.url()));
    try {
      assertThat(mvc.post().uri("/api/v1/orders/slow")).hasStatus(504);
    } finally {
      core = FIRST_STOPPED;
    }

    assertThat(SECOND.count()).isEqualTo(before + 1);
    assertThat(THIRD.count()).isZero();
  }
}
