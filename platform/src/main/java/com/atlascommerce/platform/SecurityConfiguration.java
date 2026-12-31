package com.atlascommerce.platform;

import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import jakarta.servlet.DispatcherType;
import java.net.URL;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Checks access tokens on every request.
 *
 * <p>There are two layers: the rules here require a token for everything that is not listed, and
 * {@code @PreAuthorize} on each endpoint checks the permission.
 */
@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
class SecurityConfiguration {

  @Bean
  SecurityFilterChain apiSecurity(
      HttpSecurity http, @Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors) {
    return http.authorizeHttpRequests(requests ->
            requests
                .dispatcherTypeMatchers(DispatcherType.ERROR)
                .permitAll()
                .requestMatchers("/actuator/health/**", "/api/v1/auth/**")
                .permitAll()
                // For other services: the public key, and how they get their own tokens.
                .requestMatchers("/.well-known/jwks.json", "/internal/v1/service-tokens")
                .permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/products/**", "/api/v1/categories/**")
                .permitAll()
                // Switched off in production.
                .requestMatchers("/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**")
                .permitAll()
                .anyRequest()
                .authenticated())
        .oauth2ResourceServer(server ->
            server
                .withObjectPostProcessor(answerWithoutKey(errors))
                .jwt(jwt -> jwt.jwtAuthenticationConverter(permissions()))
                .authenticationEntryPoint(
                    (request, response, e) -> errors.resolveException(request, response, null, e)))
        .exceptionHandling(handling ->
            handling.accessDeniedHandler(
                (request, response, e) -> errors.resolveException(request, response, null, e)))
        // Browsers never send our tokens automatically, so forged requests are not possible.
        .csrf(AbstractHttpConfigurer::disable)
        .sessionManagement(
            session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .build();
  }

  /**
   * Checks tokens with the public key of the identity service, which has its own decoder. It is
   * loaded with the first token, every 5 minutes, and when a token has an unknown key. If the
   * identity service is down, the last key still counts for an hour.
   */
  @Bean
  @ConditionalOnProperty("atlas.security.key-url")
  JwtDecoder remoteKeyDecoder(@Value("${atlas.security.key-url}") URL keyUrl) {
    var decoder =
        NimbusJwtDecoder.withJwkSource(
                JWKSourceBuilder.create(keyUrl, new DefaultResourceRetriever(2000, 2000))
                    // A limit would refuse good tokens after somebody has sent bad ones.
                    .rateLimited(false)
                    .outageTolerant(Duration.ofHours(1).toMillis())
                    .build())
            .jwsAlgorithm(SignatureAlgorithm.RS256)
            .build();
    decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer("atlas-commerce"));
    return decoder;
  }

  /** If we cannot load the public key, Spring Security would answer as if we had a bug. */
  private static ObjectPostProcessor<BearerTokenAuthenticationFilter> answerWithoutKey(
      HandlerExceptionResolver errors) {
    return new ObjectPostProcessor<>() {
      @Override
      public <F extends BearerTokenAuthenticationFilter> F postProcess(F filter) {
        filter.setAuthenticationFailureHandler(
            (request, response, e) -> errors.resolveException(request, response, null, e));
        return filter;
      }
    };
  }

  private static JwtAuthenticationConverter permissions() {
    var authorities = new JwtGrantedAuthoritiesConverter();
    authorities.setAuthoritiesClaimName("permissions");
    authorities.setAuthorityPrefix("");
    var converter = new JwtAuthenticationConverter();
    converter.setJwtGrantedAuthoritiesConverter(authorities);
    return converter;
  }
}
