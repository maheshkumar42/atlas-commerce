package com.atlascommerce.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import org.junit.jupiter.api.Test;

/** The core has the same test for the same class. */
class ServiceCopiesTests {

  private static final URI CORE = URI.create("http://core:8080/internal/x?name=a%20b");

  @Test
  void everyCallStartsWithAnotherCopy() {
    var copies = new ServiceCopies(host -> addresses("10.0.0.2", "10.0.0.1"));

    var first = copies.of(CORE);
    var second = copies.of(CORE);

    assertThat(first)
        .containsExactlyInAnyOrder(
            URI.create("http://10.0.0.1:8080/internal/x?name=a%20b"),
            URI.create("http://10.0.0.2:8080/internal/x?name=a%20b"));
    assertThat(second).containsExactly(first.getLast(), first.getFirst());
    assertThat(copies.of(CORE)).isEqualTo(first);
  }

  @Test
  void writesNewAddressesCorrectly() {
    var copies = new ServiceCopies(host -> addresses("fd00::1", "fd00::2"));

    assertThat(copies.of(URI.create("http://core:8080/")))
        .contains(URI.create("http://[fd00:0:0:0:0:0:0:1]:8080/"));
  }

  /** Such as "host.docker.internal". */
  @Test
  void aServerWithTwoKindsOfAddressesIsOneCopy() {
    var one = new ServiceCopies(host -> addresses("10.0.0.1", "fd00::1"));
    var two = new ServiceCopies(host -> addresses("10.0.0.1", "fd00::1", "10.0.0.2", "fd00::2"));

    assertThat(one.of(CORE)).containsExactly(CORE);
    assertThat(two.of(CORE)).hasSize(2).noneMatch(copy -> copy.toString().contains("["));
  }

  @Test
  void keepsTheNameWhenThereIsNothingToChoose() {
    var one = new ServiceCopies(host -> addresses("10.0.0.1"));
    var unknown =
        new ServiceCopies(host -> {
          throw new UnknownHostException(host);
        });
    var two = new ServiceCopies(host -> addresses("10.0.0.1", "10.0.0.2"));

    assertThat(one.of(CORE)).containsExactly(CORE);
    assertThat(unknown.of(CORE)).containsExactly(CORE);
    assertThat(two.of(URI.create("http://localhost:8082/")))
        .containsExactly(URI.create("http://localhost:8082/"));
    assertThat(two.of(URI.create("https://example.com/")))
        .containsExactly(URI.create("https://example.com/"));
  }

  private static InetAddress[] addresses(String... values) throws UnknownHostException {
    var addresses = new InetAddress[values.length];
    for (int i = 0; i < values.length; i++) {
      addresses[i] = InetAddress.getByName(values[i]);
    }
    return addresses;
  }
}
