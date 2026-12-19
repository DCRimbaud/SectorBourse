/*
 * 测试职责：校验 ABI generation assembly shadow 的跨语言共享 fixture。
 * 边界：标准测试只读 fixture，不加载真实 DLL、不写 map、不切换权威。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/** native probe ABI-3 共享夹具的标准测试守卫。 */
class GenerationAssemblyShadowFixtureTest {
  private static final int MAX_SHADOW_JSON_UTF8_BYTES = 8 * 1024 * 1024;

  @Test
  void requestAndExpectedFixturesStayBoundedCanonicalAndRootLast() throws IOException {
    Path fixtureDirectory = Paths.get("rust", "fixtures", "abi");
    String request =
        new String(
            Files.readAllBytes(
                fixtureDirectory.resolve("generation-assembly-shadow-request-v1.json")),
            StandardCharsets.UTF_8);
    Properties expected = new Properties();
    try (InputStream input =
        Files.newInputStream(
            fixtureDirectory.resolve("generation-assembly-shadow-expected-v1.properties"))) {
      expected.load(input);
    }

    assertTrue(request.length() > 0);
    assertTrue(request.getBytes(StandardCharsets.UTF_8).length <= MAX_SHADOW_JSON_UTF8_BYTES);
    assertTrue(request.contains("\"generation\": \"0000000001\""));
    assertTrue(request.contains("\"save_attempt_id\": \"save-attempt-abi3\""));
    for (String domain :
        new String[] {"market", "accounts", "companies", "corporate", "history", "journal"}) {
      assertTrue(request.contains("\"" + domain + "\": \""), domain);
    }
    assertEquals("ASSEMBLED", expected.getProperty("status"));
    assertEquals("0000000001", expected.getProperty("generation_id"));
    assertEquals("save-attempt-abi3", expected.getProperty("save_attempt_id"));
    assertTrue(expected.getProperty("manifest_sha256").matches("sha256:[0-9a-f]{64}"));
    assertTrue(expected.getProperty("root_commit_id").matches("sha256:[0-9a-f]{64}"));
    assertEquals("7", expected.getProperty("write_count"));
    assertEquals("sector_bourse.root", expected.getProperty("last_write_key"));
  }
}
