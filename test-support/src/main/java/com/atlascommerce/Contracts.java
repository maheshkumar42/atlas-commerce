package com.atlascommerce;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.TreeMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads the examples in the folder "contracts". */
public final class Contracts {

  private static final Path FOLDER = Path.of("..", "contracts");
  private static final JsonMapper JSON = JsonMapper.shared();

  private Contracts() {}

  public static JsonNode event(String type) {
    return read("events", type);
  }

  /** The types of all events, so that a test cannot forget a new one. */
  public static List<String> eventTypes() {
    try (var files = Files.list(FOLDER.resolve("events"))) {
      return files
          .map(file -> file.getFileName().toString())
          .filter(name -> name.endsWith(".json"))
          .map(name -> name.substring(0, name.length() - ".json".length()))
          .sorted()
          .toList();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public static JsonNode http(String name) {
    return read("http", name);
  }

  /**
   * Describes the fields and types of some JSON, but not its values. For a list, it describes the
   * last element.
   */
  public static String shape(JsonNode node) {
    if (node.isObject()) {
      var fields = new TreeMap<String, String>();
      node.properties().forEach(field -> fields.put(field.getKey(), shape(field.getValue())));
      return fields.toString();
    }
    if (node.isArray()) {
      return "[" + (node.isEmpty() ? "" : shape(node.get(node.size() - 1))) + "]";
    }
    return node.getNodeType().toString();
  }

  private static JsonNode read(String folder, String name) {
    return JSON.readTree(FOLDER.resolve(folder).resolve(name + ".json").toFile());
  }
}
