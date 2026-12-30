package com.atlascommerce;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import org.springframework.web.client.RestClient;

/** Runs the payment simulator as a separate program, once for all tests. */
public final class PaymentSimulatorProcess {

  private static final URI URL = start();

  private PaymentSimulatorProcess() {}

  public static URI url() {
    return URL;
  }

  /** Returns the simulator's own records for an order, as JSON. */
  public static String recordsOf(String orderId) {
    return RestClient.create()
        .get()
        .uri(URL + "/v1/authorizations?reference={id}", orderId)
        .retrieve()
        .body(String.class);
  }

  private static URI start() {
    var java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    var builder = new ProcessBuilder(java, "../payment-simulator/PaymentSimulator.java");
    // The system chooses a free port, and the simulator prints it.
    builder.environment().put("SIMULATOR_PORT", "0");
    builder.redirectError(ProcessBuilder.Redirect.INHERIT);
    try {
      Process process = builder.start();
      Runtime.getRuntime().addShutdownHook(new Thread(process::destroy));
      String line = process.inputReader().readLine();
      if (line == null) {
        throw new IllegalStateException("The payment simulator did not start");
      }
      return URI.create("http://localhost:" + line.substring(line.lastIndexOf(' ') + 1));
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
