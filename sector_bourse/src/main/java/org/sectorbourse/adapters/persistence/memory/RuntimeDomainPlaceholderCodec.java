/*
 * 职责：为尚未归属业务模块的 runtime generation domain 提供 canonical 空域标记。
 * 边界：只表示显式空状态，不接受隐含默认值，也不替代任何业务 owner 的真实快照。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.sectorbourse.contracts.persistence.GenerationDomain;

/** 尚未归属模块的 runtime 域使用的严格 canonical 空域标记。 */
final class RuntimeDomainPlaceholderCodec {
  private static final int SCHEMA_VERSION = 1;
  private static final int CANONICAL_ENCODING_VERSION = 1;
  private static final String HASH_DOMAIN = "SXB_RUNTIME_DOMAIN_PLACEHOLDER_V1";
  private static final Set<String> ROOT_KEYS =
      CanonicalSnapshotJson.keys(
          "schema_version", "canonical_encoding_version", "domain", "state_hash");

  private RuntimeDomainPlaceholderCodec() {}

  static String encode(GenerationDomain domain) {
    Objects.requireNonNull(domain, "domain");
    StringBuilder result = new StringBuilder(256);
    result.append('{');
    CanonicalSnapshotJson.appendInt(result, "schema_version", SCHEMA_VERSION, true);
    CanonicalSnapshotJson.appendInt(
        result, "canonical_encoding_version", CANONICAL_ENCODING_VERSION, false);
    CanonicalSnapshotJson.appendString(result, "domain", domain.keySuffix(), false);
    CanonicalSnapshotJson.appendString(result, "state_hash", computeHash(domain), false);
    result.append('}');
    return result.toString();
  }

  static void verify(String source, GenerationDomain expectedDomain) {
    Objects.requireNonNull(source, "source");
    Objects.requireNonNull(expectedDomain, "expectedDomain");
    Map<String, Object> root = StrictJson.parseObject(source);
    CanonicalSnapshotJson.requireExactKeys(root, ROOT_KEYS, "runtime domain placeholder");
    requireVersion(root, "schema_version", SCHEMA_VERSION);
    requireVersion(root, "canonical_encoding_version", CANONICAL_ENCODING_VERSION);
    String domain = CanonicalSnapshotJson.requireString(root.get("domain"), "domain");
    if (!expectedDomain.keySuffix().equals(domain)) {
      throw new IllegalArgumentException("runtime domain placeholder mismatch");
    }
    if (!computeHash(expectedDomain)
        .equals(CanonicalSnapshotJson.requireString(root.get("state_hash"), "state_hash"))) {
      throw new IllegalArgumentException("runtime domain placeholder hash mismatch");
    }
    if (!encode(expectedDomain).equals(source)) {
      throw new IllegalArgumentException("runtime domain placeholder is not canonical");
    }
  }

  private static String computeHash(GenerationDomain domain) {
    return CanonicalPersistenceCodec.hashText(
        HASH_DOMAIN
            + "|"
            + domain.keySuffix()
            + "|"
            + SCHEMA_VERSION
            + "|"
            + CANONICAL_ENCODING_VERSION);
  }

  private static void requireVersion(Map<String, Object> root, String key, int expected) {
    int actual = CanonicalSnapshotJson.requireInt(root.get(key), key);
    if (actual != expected) {
      throw new IllegalArgumentException(key + " mismatch");
    }
  }
}
