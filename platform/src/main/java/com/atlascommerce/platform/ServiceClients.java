package com.atlascommerce.platform;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import org.slf4j.MDC;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** Creates HTTP clients for calls from one service to another. */
public final class ServiceClients {

  private ServiceClients() {}

  /**
   * Passes on the correlation ID, so that the logs of both services belong together.
   *
   * @param timeout for connecting, and again for the answer
   */
  public static RestClient.Builder builder(URI service, Duration timeout) {
    var requests =
        new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(timeout).build());
    requests.setReadTimeout(timeout);
    return RestClient.builder()
        .baseUrl(service.toString())
        .requestFactory(requests)
        .requestInterceptor((request, body, execution) -> {
          String correlationId = MDC.get(CorrelationIdFilter.MDC_KEY);
          if (correlationId != null) {
            request.getHeaders().set(CorrelationIdFilter.HEADER, correlationId);
          }
          return execution.execute(request, body);
        });
  }
}
