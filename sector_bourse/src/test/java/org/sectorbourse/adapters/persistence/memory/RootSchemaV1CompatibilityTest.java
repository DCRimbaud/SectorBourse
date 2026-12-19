/*
 * 测试职责：验证 schema-1 root 可读而 schema-2 root 需要 opening basis。
 * 边界：只测试兼容裁决，不修复旧根，也不创建正式 save generation。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.EnumMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.persistence.GenerationManifest;
import org.sectorbourse.contracts.persistence.PartDescriptor;
import org.sectorbourse.contracts.persistence.RootCommitId;
import org.sectorbourse.contracts.persistence.RootEnvelope;

/** 证明 schema-1 root 仍可读，而 schema-2 root 必须带 opening basis。 */
class RootSchemaV1CompatibilityTest {
  @Test
  void legacyRootWithoutOpeningBasisRemainsReadable() {
    GenerationId generationId = GenerationId.of(1L);
    EnumMap<GenerationDomain, String> texts = StateStoreTestFixtures.standardParts("legacy");
    EnumMap<GenerationDomain, PartDescriptor> parts =
        new EnumMap<GenerationDomain, PartDescriptor>(GenerationDomain.class);
    for (Map.Entry<GenerationDomain, String> entry : texts.entrySet()) {
      parts.put(
          entry.getKey(),
          CanonicalPersistenceCodec.describe(generationId, entry.getKey(), entry.getValue()));
    }
    GenerationManifest manifest =
        CanonicalPersistenceCodec.buildManifest(generationId, "legacy-attempt", parts);
    RootEnvelope draft =
        new RootEnvelope(
            1,
            RootEnvelope.STATE_SCHEMA_VERSION,
            1,
            RootEnvelope.STATE_SCHEMA_VERSION,
            1L,
            RootCommitId.parse(CanonicalPersistenceCodec.ZERO_SHA256),
            StateStoreTestFixtures.legacyMetadata(42L),
            manifest,
            null,
            null,
            null);
    RootEnvelope root = CanonicalPersistenceCodec.bindRootCommit(draft);
    RootEnvelope decoded =
        CanonicalPersistenceCodec.decodeRoot(CanonicalPersistenceCodec.encodeRoot(root));

    assertEquals(root, decoded);
    assertFalse(decoded.metadata().openingBasisId().isPresent());
  }
}
