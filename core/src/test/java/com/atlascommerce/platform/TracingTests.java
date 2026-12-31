package com.atlascommerce.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.atlascommerce.RecordedSpans;
import com.atlascommerce.TestcontainersConfiguration;
import com.atlascommerce.orders.internal.application.OrderTracing;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Tracer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.task.TaskDecorator;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.transaction.support.TransactionTemplate;

/** One request must stay one trace, wherever its work continues. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, OrderTracing.class, TracingTests.Configuration.class})
class TracingTests {

  private static final String TOPIC = "test.traces";
  private static final String NAME = "test-traces";

  private record Happened(UUID key) implements DomainEvent {

    @Override
    public String topic() {
      return TOPIC;
    }

    @Override
    public String type() {
      return "test.happened.v1";
    }
  }

  /** Tells in which trace it handled each event. */
  static class Consumer implements EventConsumer {

    private final BlockingQueue<String> traces = new LinkedBlockingQueue<>();
    private final EventInbox inbox;
    private final Tracer tracer;

    Consumer(EventInbox inbox, Tracer tracer) {
      this.inbox = inbox;
      this.tracer = tracer;
    }

    @KafkaListener(id = NAME, topics = TOPIC)
    void receive(ConsumerRecord<String, String> message) {
      inbox.receive(this, message);
    }

    @Override
    public String name() {
      return NAME;
    }

    @Override
    public List<String> topics() {
      return List.of(TOPIC);
    }

    @Override
    public void handle(ReceivedEvent event) {
      traces.add(traceId(tracer));
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Configuration {

    @Bean
    NewTopic traceTopic() {
      return EventOutbox.topic(TOPIC);
    }

    @Bean
    Consumer traceConsumer(EventInbox inbox, Tracer tracer) {
      return new Consumer(inbox, tracer);
    }

    @Bean
    RecordedSpans recordedSpans() {
      return new RecordedSpans();
    }
  }

  @Autowired private ObservationRegistry observations;
  @Autowired private Tracer tracer;
  @Autowired private TraceParent traceParent;
  @Autowired private RecordedSpans spans;
  @Autowired private EventOutbox outbox;
  @Autowired private EventRelay relay;
  @Autowired private Consumer consumer;
  @Autowired private KafkaListenerEndpointRegistry listeners;
  @Autowired private ServiceClients clients;
  @Autowired private TaskDecorator decorator;
  @Autowired private TransactionTemplate transaction;
  @Autowired private OrderTracing orders;
  @LocalServerPort private int port;

  @Test
  void anEventContinuesTheTraceOfItsRequest() throws Exception {
    UUID key = UUID.randomUUID();
    String trace =
        inTrace(() -> {
          try (var ignored = MDC.putCloseable(CorrelationIdFilter.MDC_KEY, "request-" + key)) {
            transaction.executeWithoutResult(status -> outbox.publish(new Happened(key)));
          }
        });

    // A job sends it later, outside the trace.
    relay.sendNew();
    listeners.getListenerContainer(NAME).start();
    try {
      assertThat(consumer.traces.poll(30, TimeUnit.SECONDS)).isEqualTo(trace);
    } finally {
      listeners.getListenerContainer(NAME).stop();
    }

    var found = spans.with("event.key", key.toString());
    assertThat(found)
        .singleElement()
        .satisfies(span -> {
          assertThat(span.getTraceId()).isEqualTo(trace);
          assertThat(span.getAttributes().asMap().toString())
              .contains("test.happened.v1", "request-" + key);
        });
  }

  @Test
  void outsideATraceThereIsNothingToPassOn() {
    assertThat(traceParent.current()).isNull();
  }

  @Test
  void aCallToAnotherServiceContinuesTheTrace() throws Exception {
    var received = new LinkedBlockingQueue<String>();
    var service = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    service.createContext(
        "/",
        exchange -> {
          received.add(String.valueOf(exchange.getRequestHeaders().getFirst(TraceParent.HEADER)));
          exchange.sendResponseHeaders(204, -1);
          exchange.close();
        });
    service.start();
    try {
      var client =
          clients
              .builder(
                  "test",
                  URI.create("http://localhost:" + service.getAddress().getPort()),
                  Duration.ofSeconds(5))
              .build();

      String trace = inTrace(() -> client.get().uri("/x").retrieve().toBodilessEntity());

      assertThat(received.poll(5, TimeUnit.SECONDS)).contains(trace);
    } finally {
      service.stop(0);
    }
  }

  @Test
  void backgroundWorkContinuesTheTrace() {
    var found = new LinkedBlockingQueue<String>();

    String trace =
        inTrace(() -> join(new Thread(decorator.decorate(() -> found.add(traceId(tracer))))));

    assertThat(found).containsExactly(trace);
  }

  @Test
  void aRequestIsFoundWithItsCorrelationId() throws Exception {
    String id = "find-" + UUID.randomUUID();

    get("/api/v1/orders", id);

    await(() -> !spans.with(CorrelationIdInTraces.ATTRIBUTE, id).isEmpty());
  }

  @Test
  void healthChecksAreNotTraced() throws Exception {
    String id = "health-" + UUID.randomUUID();
    String next = "next-" + UUID.randomUUID();

    get("/actuator/health", id);
    get("/api/v1/orders", next);

    await(() -> !spans.with(CorrelationIdInTraces.ATTRIBUTE, next).isEmpty());
    assertThat(spans.with(CorrelationIdInTraces.ATTRIBUTE, id)).isEmpty();
  }

  @Test
  void anOrderIsFoundWithItsId() {
    UUID unknown = UUID.randomUUID();

    assertThatExceptionOfType(RuntimeException.class).isThrownBy(() -> orders.resume(unknown));

    assertThat(spans.with("order.id", unknown.toString())).hasSize(1);
  }

  /** Returns the ID of the trace. */
  private String inTrace(Runnable work) {
    return Observation.createNotStarted("test", observations)
        .observe(() -> {
          work.run();
          return traceId(tracer);
        });
  }

  private static String traceId(Tracer tracer) {
    var context = tracer.currentTraceContext().context();
    return context == null ? "none" : context.traceId();
  }

  private void get(String path, String correlationId) throws Exception {
    try (var http = HttpClient.newHttpClient()) {
      var request =
          HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
              .header(CorrelationIdFilter.HEADER, correlationId)
              .build();
      http.send(request, BodyHandlers.discarding());
    }
  }

  private static void join(Thread thread) {
    thread.start();
    try {
      thread.join(5000);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private static void await(BooleanSupplier condition) throws Exception {
    for (int i = 0; i < 100 && !condition.getAsBoolean(); i++) {
      Thread.sleep(50);
    }
    assertThat(condition.getAsBoolean()).isTrue();
  }
}
