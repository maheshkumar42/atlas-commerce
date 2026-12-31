package com.atlascommerce.gateway;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Finds all copies of a service. In Docker, and with a headless service in Kubernetes, the name of
 * a service has one address for each copy. The HTTP client of Java would only use the first one.
 */
@Component
class ServiceCopies {

  interface Names {

    InetAddress[] find(String host) throws UnknownHostException;
  }

  private final Names names;
  private final AtomicInteger calls = new AtomicInteger();

  @Autowired
  ServiceCopies() {
    // Java remembers the addresses for some seconds. The Dockerfile sets how long.
    this(InetAddress::getAllByName);
  }

  ServiceCopies(Names names) {
    this.names = names;
  }

  /** Returns the same address for each copy. Every call starts with another one. */
  List<URI> of(URI address) {
    // On a developer's computer, "localhost" can have two addresses, but there is one service.
    // With HTTPS, the certificate belongs to the name.
    if (!"http".equals(address.getScheme()) || "localhost".equals(address.getHost())) {
      return List.of(address);
    }
    List<InetAddress> found;
    try {
      found = oneForEachCopy(names.find(address.getHost()));
    } catch (UnknownHostException e) {
      // The call fails in the usual way.
      return List.of(address);
    }
    if (found.size() == 1) {
      return List.of(address);
    }
    var copies =
        found.stream().map(ServiceCopies::host).sorted().map(h -> replace(address, h)).toList();
    var rotated = new ArrayList<>(copies);
    Collections.rotate(rotated, calls.getAndIncrement());
    return rotated;
  }

  /** One server can have an address of each kind. Like Java, we prefer the older kind. */
  private static List<InetAddress> oneForEachCopy(InetAddress[] all) {
    var old = Arrays.stream(all).filter(Inet4Address.class::isInstance).toList();
    return old.isEmpty() ? List.of(all) : old;
  }

  private static String host(InetAddress address) {
    return address instanceof Inet6Address
        ? "[" + address.getHostAddress() + "]"
        : address.getHostAddress();
  }

  private static URI replace(URI address, String host) {
    return UriComponentsBuilder.fromUri(address).host(host).build(true).toUri();
  }
}
