package com.atlascommerce;

import java.nio.file.Path;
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
