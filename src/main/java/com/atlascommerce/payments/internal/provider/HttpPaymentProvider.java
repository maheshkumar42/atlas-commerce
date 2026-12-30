package com.atlascommerce.payments.internal.provider;

import com.atlascommerce.payments.internal.application.PaymentProvider;
import com.atlascommerce.platform.Money;
import java.net.http.HttpClient;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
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

  private static final Logger log = LoggerFactory.getLogger(HttpPaymentProvider.class);

  private final RestClient http;

  HttpPaymentProvider(ProviderSettings settings) {
    var client = HttpClient.newBuilder().connectTimeout(settings.timeout()).build();
    var requests = new JdkClientHttpRequestFactory(client);
    requests.setReadTimeout(settings.timeout());
    this.http =
        RestClient.builder().baseUrl(settings.url().toString()).requestFactory(requests).build();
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
  public Answer cancelAuthorization(UUID key, String authorizationId) {
    var nothing = new LinkedMultiValueMap<String, String>();
    return send(key, nothing, "/v1/authorizations/{id}/void", authorizationId);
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
