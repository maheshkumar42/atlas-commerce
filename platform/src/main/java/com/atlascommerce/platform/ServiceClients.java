package com.atlascommerce.platform;

import io.micrometer.observation.ObservationRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import org.slf4j.MDC;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Creates HTTP clients for calls from one service to another. */
@Component
public class ServiceClients {

  /** Short, because there may be another copy that works. */
  private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);

  private final ObservationRegistry observations;
  private final Protections protections;

  public ServiceClients(ObservationRegistry observations, Protections protections) {
    this.observations = observations;
    this.protections = protections;
  }

  /**
   * Passes on the trace, so that both services appear in it, and the correlation ID, so that their
   * logs belong together.
   *
   * @param name of the other service, for its circuit breaker
   * @param timeout for the answer
   */
  public RestClient.Builder builder(String name, URI service, Duration timeout) {
    var requests =
        new JdkClientHttpRequestFactory(
            HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build());
    requests.setReadTimeout(timeout);
    return RestClient.builder()
        .baseUrl(service.toString())
        .requestFactory(requests)
        .observationRegistry(observations)
        .requestInterceptor((request, body, execution) -> {
          String correlationId = MDC.get(CorrelationIdFilter.MDC_KEY);
          if (correlationId != null) {
            request.getHeaders().set(CorrelationIdFilter.HEADER, correlationId);
          }
          return execution.execute(request, body);
        })
        .requestInterceptor(protections.forCallsTo(name));
  }
}
