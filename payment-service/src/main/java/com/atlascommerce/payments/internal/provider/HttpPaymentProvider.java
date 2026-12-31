package com.atlascommerce.payments.internal.provider;

import com.atlascommerce.payments.internal.application.PaymentProvider;
import com.atlascommerce.platform.Money;
import com.atlascommerce.platform.Protections;
import com.atlascommerce.platform.UnavailableException;
import io.micrometer.observation.ObservationRegistry;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** Calls the provider over HTTP. Everything except a clear answer means "unknown". */
@Component
@EnableConfigurationProperties(ProviderSettings.class)
class HttpPaymentProvider implements PaymentProvider {

  private record Reply(String status, String id, String reason) {}

  private static final MultiValueMap<String, String> NOTHING =
      MultiValueMap.fromSingleValue(Map.of());

  private static final Logger log = LoggerFactory.getLogger(HttpPaymentProvider.class);

  private final RestClient http;

  HttpPaymentProvider(
      ProviderSettings settings, ObservationRegistry observations, Protections protections) {
    var client = HttpClient.newBuilder().connectTimeout(settings.timeout()).build();
    var requests = new JdkClientHttpRequestFactory(client);
    requests.setReadTimeout(settings.timeout());
    this.http =
        RestClient.builder()
            .baseUrl(settings.url().toString())
            .requestFactory(requests)
            .observationRegistry(observations)
            .requestInterceptor((request, body, execution) -> {
              // Another company does not need to know our traces.
              request.getHeaders().remove("traceparent");
              request.getHeaders().remove("tracestate");
              return execution.execute(request, body);
            })
            .requestInterceptor(protections.forCallsTo("payment-provider"))
            .build();
  }

  @Override
  public Answer authorize(UUID key, UUID orderId, Money amount, String token) {
    var body = new LinkedMultiValueMap<String, String>();
    body.add("reference", orderId.toString());
    body.add("amount", amount.amount().toPlainString());
    body.add("currency", amount.currency());
    body.add("token", token);
    return send(key, body, "/v1/authorizations");
  }

  @Override
  public Answer capture(UUID key, String authorizationId) {
    return send(key, NOTHING, "/v1/authorizations/{id}/capture", authorizationId);
  }

  @Override
  public Answer cancelAuthorization(UUID key, String authorizationId) {
    return send(key, NOTHING, "/v1/authorizations/{id}/void", authorizationId);
  }

  @Override
  public Answer refund(UUID key, String authorizationId, Money amount) {
    var body = new LinkedMultiValueMap<String, String>();
    body.add("amount", amount.amount().toPlainString());
    return send(key, body, "/v1/authorizations/{id}/refund", authorizationId);
  }

  @Override
  public List<ProviderRecord> findChangedSince(Instant since) {
    try {
      return http.get()
          .uri("/v1/authorizations?changedSince={since}", since)
          .retrieve()
          .requiredBody(new ParameterizedTypeReference<>() {});
    } catch (RestClientException e) {
      throw new UnavailableException("The payment provider gave no usable answer.", e);
    }
  }

  private Answer send(
      UUID key, MultiValueMap<String, String> body, String path, Object... pathVariables) {
    Reply reply;
    try {
      reply =
          http.post()
              .uri(path, pathVariables)
              .header("Idempotency-Key", key.toString())
              .contentType(MediaType.APPLICATION_FORM_URLENCODED)
              .body(body)
              .retrieve()
              .body(Reply.class);
    } catch (RestClientException e) {
      // The provider may have done it anyway, so this must never count as a refusal.
      log.warn("No answer from the payment provider for operation {}: {}", key, e.toString());
      return new Unknown();
    }
    if (reply != null && "APPROVED".equals(reply.status()) && reply.id() != null) {
      return new Approved(reply.id());
    }
    if (reply != null && "DECLINED".equals(reply.status())) {
      return new Declined(reply.reason());
    }
    log.error("The payment provider sent an unexpected answer for operation {}", key);
    return new Unknown();
  }
}
