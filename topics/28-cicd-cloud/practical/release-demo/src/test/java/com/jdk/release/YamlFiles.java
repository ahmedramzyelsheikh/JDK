package com.jdk.release;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.Yaml;

/** Reads the practical's YAML files (k8s/, github/) so tests can check them. Paths are relative to the module. */
final class YamlFiles {

    static final Path PRACTICAL = Path.of("..");

    private YamlFiles() {
    }

    static Map<String, Object> load(String relativePath) {
        try (Reader reader = Files.newBufferedReader(PRACTICAL.resolve(relativePath))) {
            return new Yaml().load(reader);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Navigates "spec.template.spec" style paths; a number selects a list element. */
    @SuppressWarnings("unchecked")
    static <T> T at(Object node, String path) {
        Object current = node;
        for (String part : path.split("\\.")) {
            current = part.matches("\\d+")
                    ? ((List<Object>) current).get(Integer.parseInt(part))
                    : ((Map<String, Object>) current).get(part);
            if (current == null) {
                throw new AssertionError("missing '" + part + "' in path " + path);
            }
        }
        return (T) current;
    }
}
