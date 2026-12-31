package com.atlascommerce.gateway;

import static org.springframework.cloud.gateway.server.mvc.filter.AfterFilterFunctions.removeResponseHeader;
import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.setPath;
import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.uri;
import static org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions.route;
import static org.springframework.cloud.gateway.server.mvc.handler.HandlerFunctions.http;
import static org.springframework.web.servlet.function.RequestPredicates.GET;
import static org.springframework.web.servlet.function.RequestPredicates.path;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.function.RequestPredicate;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * Decides which service answers a request. The first route that matches wins.
 *
 * <p>Everything that is not listed here cannot be reached from outside, such as "/internal". When a
 * module leaves the core, its paths get a route here, and clients notice nothing.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(Routes.Settings.class)
class Routes {

  @ConfigurationProperties("atlas.gateway")
  record Settings(
      URI coreUrl,
      URI notificationServiceUrl,
      URI paymentServiceUrl,
      URI fulfillmentServiceUrl,
      URI catalogServiceUrl,
      URI inventoryServiceUrl,
      URI identityServiceUrl) {}

  private final Protections protections;

  Routes(Protections protections) {
    this.protections = protections;
  }

  @Bean
  RouterFunction<ServerResponse> allRoutes(Settings services) {
    return to(
            "notification-service",
            services.notificationServiceUrl(),
            path("/api/v1/notifications/**").or(path("/api/v1/services/notifications/**")))
        .and(
            to(
                "payment-service",
                services.paymentServiceUrl(),
                path("/api/v1/payments/**")
                    .or(path("/api/v1/payment-reconciliations/**"))
                    .or(path("/api/v1/services/payments/**"))))
        .and(
            to(
                "fulfillment-service",
                services.fulfillmentServiceUrl(),
                path("/api/v1/shipments/**").or(path("/api/v1/services/fulfillment/**"))))
        .and(
            to(
                "catalog-service",
                services.catalogServiceUrl(),
                path("/api/v1/products/**")
                    .or(path("/api/v1/categories/**"))
                    .or(path("/api/v1/services/catalog/**"))))
        .and(
            to(
                "inventory-service",
                services.inventoryServiceUrl(),
                path("/api/v1/warehouses/**")
                    .or(path("/api/v1/stock/**"))
                    .or(path("/api/v1/services/inventory/**"))))
        .and(
            to(
                "identity-service",
                services.identityServiceUrl(),
                path("/api/v1/auth/**")
                    .or(path("/api/v1/users/**"))
                    .or(path("/api/v1/services/identity/**"))))
        .and(to("core", services.coreUrl(), path("/api/v1/**")))
        .and(docs("core", services.coreUrl()))
        .and(docs("notification-service", services.notificationServiceUrl()))
        .and(docs("payment-service", services.paymentServiceUrl()))
        .and(docs("fulfillment-service", services.fulfillmentServiceUrl()))
        .and(docs("catalog-service", services.catalogServiceUrl()))
        .and(docs("inventory-service", services.inventoryServiceUrl()))
        .and(docs("identity-service", services.identityServiceUrl()));
  }

  private RouterFunction<ServerResponse> to(String name, URI service, RequestPredicate requests) {
    return route()
        .route(requests, http())
        .filter(protections.forCallsTo(name))
        .before(uri(service))
        // The gateway has already set the same one.
        .after(removeResponseHeader(CorrelationIdFilter.HEADER))
        .build();
  }

  /** The page with the API documentation reads these. In production, the services have none. */
  private static RouterFunction<ServerResponse> docs(String name, URI service) {
    return route()
        .route(GET("/docs/" + name), http())
        .before(uri(service))
        .before(setPath("/v3/api-docs"))
        .after(removeResponseHeader(CorrelationIdFilter.HEADER))
        .build();
  }
}
