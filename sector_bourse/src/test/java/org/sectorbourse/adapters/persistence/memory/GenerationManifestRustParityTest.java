/*
 * 测试职责：比对 Java 与 Rust generation manifest fixture 的字段和哈希。
 * 边界：只读 fixture，不发布 root，也不访问游戏或文件系统存档。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.EnumMap;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.persistence.GenerationManifest;
import org.sectorbourse.contracts.persistence.PartDescriptor;

/** generation manifest 冻结夹具检查。 */
class GenerationManifestRustParityTest {
  @Test
  void requiredAndOptionalManifestHashesMatchSharedRustFixture() throws IOException {
    Properties fixture = loadFixture("rust/fixtures/statestore/generation-manifest-v1.properties");
    GenerationId generation = new GenerationId(fixture.getProperty("GenerationId"));
    Map<GenerationDomain, PartDescriptor> required = parts(generation, false);
    GenerationManifest requiredManifest =
        CanonicalPersistenceCodec.buildManifest(
            generation, fixture.getProperty("SaveAttemptId"), required);
    GenerationManifest allManifest =
        CanonicalPersistenceCodec.buildManifest(
            generation, fixture.getProperty("SaveAttemptId"), parts(generation, true));
    PartDescriptor companies = required.get(GenerationDomain.COMPANIES);

    assertEquals(fixture.getProperty("ManifestSha256"), requiredManifest.manifestSha256());
    assertEquals(fixture.getProperty("AllSixManifestSha256"), allManifest.manifestSha256());
    assertEquals(fixture.getProperty("CompaniesKey"), companies.key());
    assertEquals(fixture.getProperty("CompaniesSha256"), companies.sha256Utf8());
    assertEquals(Long.parseLong(fixture.getProperty("CompaniesJavaChars")), companies.javaChars());
    assertEquals(Long.parseLong(fixture.getProperty("CompaniesUtf8Bytes")), companies.utf8Bytes());
    assertEquals(
        loadText("rust/fixtures/statestore/generation-manifest-v1.json"),
        CanonicalPersistenceCodec.encodeManifest(requiredManifest));
    assertEquals(
        loadText("rust/fixtures/statestore/generation-manifest-all-six-v1.json"),
        CanonicalPersistenceCodec.encodeManifest(allManifest));
  }

  @Test
  void missingRequiredDomainIsRejected() {
    GenerationId generation = new GenerationId("0000000007");
    Map<GenerationDomain, PartDescriptor> incomplete = parts(generation, false);
    incomplete.remove(GenerationDomain.MARKET);
    assertThrows(
        IllegalArgumentException.class,
        () -> CanonicalPersistenceCodec.buildManifest(generation, "save-attempt-7", incomplete));
  }

  private static Map<GenerationDomain, PartDescriptor> parts(
      GenerationId generation, boolean includeHistory) {
    Map<GenerationDomain, String> texts =
        new EnumMap<GenerationDomain, String>(GenerationDomain.class);
    texts.put(GenerationDomain.ACCOUNTS, "{\"payload\":\"accounts\"}");
    texts.put(GenerationDomain.COMPANIES, "{\"payload\":\"公司🙂\"}");
    texts.put(GenerationDomain.CORPORATE, "{\"payload\":\"corporate\"}");
    texts.put(GenerationDomain.JOURNAL, "{\"payload\":\"journal\"}");
    texts.put(GenerationDomain.MARKET, "{\"payload\":\"market\"}");
    if (includeHistory) {
      texts.put(GenerationDomain.HISTORY, "{\"payload\":\"history\"}");
    }
    Map<GenerationDomain, PartDescriptor> result =
        new EnumMap<GenerationDomain, PartDescriptor>(GenerationDomain.class);
    for (Map.Entry<GenerationDomain, String> entry : texts.entrySet()) {
      result.put(
          entry.getKey(),
          CanonicalPersistenceCodec.describe(generation, entry.getKey(), entry.getValue()));
    }
    return result;
  }

  private static Properties loadFixture(String path) throws IOException {
    Properties properties = new Properties();
    try (InputStream input = Files.newInputStream(Paths.get(path))) {
      properties.load(input);
    }
    return properties;
  }

  private static String loadText(String path) throws IOException {
    return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8)
        .replaceFirst("\\s+$", "");
  }
}
