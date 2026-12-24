/*
 * 职责：离线验证宿主适配器证据覆盖全部条目、内部类、宿主引用和语义档案，并加载每个编译类。
 * 边界：只读证据文件并做不初始化类的加载探针，不启动游戏、不读取正式存档、不调用本地 DLL。
 */
package org.sectorbourse.adapters.starsector;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.StrictJson;

class HostAdapterOfflineEvidenceTest {
  private static final Path EVIDENCE =
      Path.of("docs", "verification", "host-adapter-evidence.json");
  private static final String CENTRAL_PROBE =
      "src/saveProbeTest/java/org/sectorbourse/adapters/starsector/"
          + "HostAdapterOfflineEvidenceTest.java";
  private static final Set<String> RETIRED_ADAPTER_SOURCES =
      Set.of(
          "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/market/"
              + "MarketClockMutationHookV1.java",
          "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/market/"
              + "StarsectorMarketClockCatchUpV1.java");
  private static final String SHA256_PATTERN = "[0-9a-f]{64}";

  @Test
  void everyRetainedHostAdapterLoadsAndCarriesBytecodeEvidence() throws IOException {
    Assumptions.assumeTrue(
        Files.isRegularFile(EVIDENCE),
        "shared host-adapter evidence is not present in this isolated worktree");
    Map<String, Object> root =
        StrictJson.parseObject(Files.readString(EVIDENCE, StandardCharsets.UTF_8));
    assertTrue(requireLong(root.get("schemaVersion"), "schemaVersion") >= 2L);
    assertFalse(requireString(root.get("gameVersion"), "gameVersion").trim().isEmpty());

    List<Object> jars = requireList(root.get("jarEvidence"), "jarEvidence");
    assertTrue(jars.size() >= 7, "jarEvidence must cover the complete WP0 host baseline");
    for (int index = 0; index < jars.size(); index++) {
      Map<String, Object> jar = asObject(jars.get(index), "jarEvidence[" + index + "]");
      requireHashes(jar, "jarEvidence[" + index + "]");
    }

    Map<String, Object> profiles = asObject(root.get("semanticsProfiles"), "semanticsProfiles");
    assertFalse(profiles.isEmpty(), "semanticsProfiles");
    for (Map.Entry<String, Object> entry : profiles.entrySet()) {
      Map<String, Object> profile =
          asObject(entry.getValue(), "semanticsProfiles." + entry.getKey());
      requireNonEmpty(profile, "threadModel", entry.getKey());
      requireNonEmpty(profile, "lifecycle", entry.getKey());
      requireNonEmpty(profile, "failureSemantics", entry.getKey());
    }

    List<Object> adapters = requireList(root.get("adapters"), "adapters");
    assertTrue(adapters.size() >= 36, "adapters must cover every host-required class");
    Set<String> seenAdapters = new HashSet<String>();
    int compiledClassCount = 0;
    int activeAdapterCount = 0;
    for (int index = 0; index < adapters.size(); index++) {
      Map<String, Object> adapter = asObject(adapters.get(index), "adapters[" + index + "]");
      String label = "adapters[" + index + "]";
      String className = requireString(adapter.get("className"), label + ".className");
      assertTrue(seenAdapters.add(className), "duplicate host adapter: " + className);

      String profileName =
          requireString(adapter.get("semanticsProfile"), label + ".semanticsProfile");
      assertTrue(profiles.containsKey(profileName), className + " profile: " + profileName);
      String sourcePath = requireString(adapter.get("sourcePath"), label + ".sourcePath");
      if (RETIRED_ADAPTER_SOURCES.contains(sourcePath)) {
        assertFalse(
            Files.exists(Path.of(sourcePath)), "retired source still exists: " + sourcePath);
        continue;
      }
      assertTrue(Files.isRegularFile(Path.of(sourcePath)), "missing source: " + sourcePath);
      activeAdapterCount++;
      requireHash(adapter.get("sourceSha256"), label + ".sourceSha256");

      List<Object> compiledClasses =
          requireList(adapter.get("compiledClasses"), label + ".compiledClasses");
      assertFalse(compiledClasses.isEmpty(), className + " compiledClasses");
      boolean hasOuterClass = false;
      for (int classIndex = 0; classIndex < compiledClasses.size(); classIndex++) {
        Map<String, Object> compiled =
            asObject(
                compiledClasses.get(classIndex), label + ".compiledClasses[" + classIndex + "]");
        String binaryName =
            requireString(
                compiled.get("binaryName"),
                label + ".compiledClasses[" + classIndex + "].binaryName");
        requireHash(compiled.get("sha256"), label + ".compiledClasses[" + classIndex + "].sha256");
        Class<?> loaded = loadWithoutInitialization(binaryName);
        assertTrue(loaded.getName().equals(binaryName), binaryName);
        hasOuterClass |= binaryName.equals(className);
        compiledClassCount++;
      }
      assertTrue(hasOuterClass, className + " must include its outer class");

      requireList(adapter.get("hostApiMethodRefs"), label + ".hostApiMethodRefs");
      requireList(adapter.get("hostApiFieldRefs"), label + ".hostApiFieldRefs");
      requireList(adapter.get("internalMethodRefs"), label + ".internalMethodRefs");
      requireList(adapter.get("internalFieldRefs"), label + ".internalFieldRefs");
      List<Object> probes = requireList(adapter.get("offlineProbes"), label + ".offlineProbes");
      assertTrue(probes.contains(CENTRAL_PROBE), className + " central offline probe");
      for (Object probe : probes) {
        assertTrue(probe instanceof String, className + " offline probe path");
        assertTrue(Files.isRegularFile(Path.of((String) probe)), className + " probe missing");
      }
    }
    assertTrue(
        compiledClassCount > activeAdapterCount, "nested host-adapter classes must be covered");
  }

  private static Class<?> loadWithoutInitialization(String className) {
    try {
      return Class.forName(className, false, HostAdapterOfflineEvidenceTest.class.getClassLoader());
    } catch (ClassNotFoundException failure) {
      throw new AssertionError("Host adapter class does not load: " + className, failure);
    }
  }

  private static long requireLong(Object value, String label) {
    assertTrue(value instanceof Long, label + " must be an integer");
    return ((Long) value).longValue();
  }

  private static String requireString(Object value, String label) {
    assertTrue(value instanceof String, label + " must be a string");
    return (String) value;
  }

  private static void requireNonEmpty(Map<String, Object> object, String field, String label) {
    assertFalse(requireString(object.get(field), label + "." + field).trim().isEmpty());
  }

  private static void requireHashes(Map<String, Object> object, String label) {
    requireNonEmpty(object, "id", label);
    requireNonEmpty(object, "path", label);
    requireHash(object.get("sha256"), label + ".sha256");
  }

  private static void requireHash(Object value, String label) {
    assertTrue(requireString(value, label).matches(SHA256_PATTERN), label);
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> asObject(Object value, String label) {
    assertTrue(value instanceof Map, label + " must be an object");
    return (Map<String, Object>) value;
  }

  @SuppressWarnings("unchecked")
  private static List<Object> requireList(Object value, String label) {
    assertTrue(value instanceof List, label + " must be an array");
    return (List<Object>) value;
  }
}
