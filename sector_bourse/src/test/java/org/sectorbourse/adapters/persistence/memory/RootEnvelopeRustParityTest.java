/*
 * 测试职责：比对 Java 与 Rust root envelope 的 canonical 字段和哈希。
 * 边界：验证解析与身份，不发布 root，也不改变 StateStore 写锁状态。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.persistence.RootEnvelope;

/** root envelope 冻结夹具检查。 */
class RootEnvelopeRustParityTest {
  @Test
  void activeRootMatchesSharedRustIdentityAndGenerations() throws IOException {
    Properties fixture = loadFixture("rust/fixtures/statestore/root-envelope-v1.properties");
    String source = loadText("rust/fixtures/statestore/root-envelope-v1.json");
    RootEnvelope root = CanonicalPersistenceCodec.decodeRoot(source);

    assertEquals(fixture.getProperty("RootCommitId"), root.rootCommitId().value());
    assertEquals(
        fixture.getProperty("ActiveGenerationId"),
        root.activeGeneration().orElseThrow(IllegalStateException::new).generationId().value());
    assertEquals(
        fixture.getProperty("PreviousGenerationId"),
        root.previousGeneration().orElseThrow(IllegalStateException::new).generationId().value());
    assertEquals(
        fixture.getProperty("ActiveManifestSha256"),
        root.activeGeneration().orElseThrow(IllegalStateException::new).manifestSha256());
    assertTrue(root.recoveryRef().isPresent());
    assertEquals(source, CanonicalPersistenceCodec.encodeRoot(root));
  }

  @Test
  void terminalRootMatchesSharedRustIdentityAndRoundTrips() throws IOException {
    Properties fixture = loadFixture("rust/fixtures/statestore/root-envelope-v1.properties");
    String source = loadText("rust/fixtures/statestore/root-envelope-terminal-v1.json");
    RootEnvelope root = CanonicalPersistenceCodec.decodeRoot(source);

    assertEquals(fixture.getProperty("TerminalRootCommitId"), root.rootCommitId().value());
    assertTrue(root.terminal().isPresent());
    assertFalse(root.activeGeneration().isPresent());
    assertFalse(root.previousGeneration().isPresent());
    assertEquals(source, CanonicalPersistenceCodec.encodeRoot(root));
  }

  @Test
  void legacyRootRemainsReadableAndCanonical() throws IOException {
    Properties fixture = loadFixture("rust/fixtures/statestore/root-envelope-v1.properties");
    String source = loadText("rust/fixtures/statestore/root-envelope-legacy-v1.json");
    RootEnvelope root = CanonicalPersistenceCodec.decodeRoot(source);

    assertEquals(fixture.getProperty("LegacyRootCommitId"), root.rootCommitId().value());
    assertEquals(1, root.rootSchemaVersion());
    assertTrue(root.activeGeneration().isPresent());
    assertEquals(source, CanonicalPersistenceCodec.encodeRoot(root));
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
