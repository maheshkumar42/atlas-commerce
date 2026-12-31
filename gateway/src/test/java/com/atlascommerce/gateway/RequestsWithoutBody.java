package com.atlascommerce.gateway;

import jakarta.servlet.Filter;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.stereotype.Component;
import org.springframework.test.web.servlet.setup.ConfigurableMockMvcBuilder;

/**
 * Makes MockMvc behave like Tomcat, which knows at once that a request has no body.
 *
 * <p>MockMvc does not, so the gateway sends an empty body to the service. Rarely, the HTTP client
 * of Java then fails with a NullPointerException, because the body ends before the client is ready.
 */
@Component
class RequestsWithoutBody implements MockMvcBuilderCustomizer {

  private static final ServletInputStream NOTHING =
      new ServletInputStream() {

        @Override
        public boolean isFinished() {
          return true;
        }

        @Override
        public boolean isReady() {
          return true;
        }

        @Override
        public void setReadListener(ReadListener listener) {
          throw new UnsupportedOperationException();
        }

        @Override
        public int read() {
          return -1;
        }
      };

  @Override
  public void customize(ConfigurableMockMvcBuilder<?> builder) {
    Filter filter =
        (request, response, chain) ->
            chain.doFilter(
                request.getContentLength() > 0
                    ? request
                    : new HttpServletRequestWrapper((HttpServletRequest) request) {

                      @Override
                      public ServletInputStream getInputStream() {
                        return NOTHING;
                      }
                    },
                response);
    builder.addFilters(filter);
  }
}
