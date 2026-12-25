package com.transferlimits.infrastructure.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/** El contrato se escribe a mano: comprueba que ninguna referencia interna quede rota. */
class OpenApiContractTest {

  @Test
  void everyReferenceResolves() throws IOException {
    Map<String, Object> contract;
    try (InputStream yaml = getClass().getResourceAsStream("/static/openapi/openapi.yaml")) {
      contract = new Yaml().load(yaml);
    }
    List<String> references = new ArrayList<>();
    collectReferences(contract, references);

    assertThat(references)
        .isNotEmpty()
        .allSatisfy(reference -> assertThat(resolve(contract, reference)).isNotNull());
  }

  private static void collectReferences(Object node, List<String> references) {
    if (node instanceof Map<?, ?> map) {
      if (map.get("$ref") instanceof String reference) {
        references.add(reference);
      }
      map.values().forEach(value -> collectReferences(value, references));
    } else if (node instanceof Collection<?> items) {
      items.forEach(item -> collectReferences(item, references));
    }
  }

  private static Object resolve(Map<String, Object> contract, String reference) {
    Object node = contract;
    for (String key : reference.substring("#/".length()).split("/")) {
      node = node instanceof Map<?, ?> map ? map.get(key) : null;
    }
    return node;
  }
}
