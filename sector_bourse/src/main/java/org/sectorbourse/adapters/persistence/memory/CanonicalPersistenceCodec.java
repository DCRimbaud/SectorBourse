/*
 * 文件职责：实现 StateStore canonical JSON 编解码、schema 字段顺序和精确源 String 哈希。
 * 关键契约：字段序列由 schema 固定；manifest domain 按字典序，root 按 canonical 01/02 envelope。
 * 失败语义：哈希、字段、版本或 canonical 文本不一致时 fail closed，不静默修复持久化状态。
 * 最近修改：2026-12-05。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.sectorbourse.contracts.persistence.CompatibilitySeal;
import org.sectorbourse.contracts.persistence.DiagnosticsSummary;
import org.sectorbourse.contracts.persistence.EconomySampleSeal;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.persistence.GenerationManifest;
import org.sectorbourse.contracts.persistence.PartDescriptor;
import org.sectorbourse.contracts.persistence.RecoveryRef;
import org.sectorbourse.contracts.persistence.RiskPolicy;
import org.sectorbourse.contracts.persistence.RootCommitId;
import org.sectorbourse.contracts.persistence.RootEnvelope;
import org.sectorbourse.contracts.persistence.RootMetadata;
import org.sectorbourse.contracts.persistence.TerminalState;

/**
 * canonical JSON 编解码与精确源 String 哈希计算。
 *
 * <p>全部字段序列由 schema 固定，而非调用方插入顺序。Manifest domain 按字典序编码，root 字段 遵循 canonical 01 envelope 顺序。
 */
final class CanonicalPersistenceCodec {
  /** 所有持久化摘要共用的哈希前缀。 */
  static final String SHA256_PREFIX = "sha256:";

  /** 仅在构造先值后哈希对象时使用的占位符。 */
  static final String ZERO_SHA256 =
      "sha256:0000000000000000000000000000000000000000000000000000000000000000";

  /** Manifest domain 按字典序排列，与 enum 声明顺序无关。 */
  private static final GenerationDomain[] MANIFEST_DOMAIN_ORDER = {
    GenerationDomain.ACCOUNTS,
    GenerationDomain.COMPANIES,
    GenerationDomain.CORPORATE,
    GenerationDomain.HISTORY,
    GenerationDomain.JOURNAL,
    GenerationDomain.MARKET
  };

  /** 旧 schema 1 的 canonical root 字段名。 */
  private static final Set<String> ROOT_KEYS_V1 =
      keys(
          "root_schema_version",
          "state_schema_version",
          "minimum_reader_root_schema_version",
          "minimum_reader_state_schema_version",
          "root_commit_sequence",
          "root_commit_id",
          "producer_mod_version",
          "lineage_id",
          "branch_id",
          "extension_schema",
          "active_generation",
          "previous_generation",
          "recovery_ref",
          "compatibility",
          "risk_policy",
          "economy_sample",
          "diagnostics_summary",
          "written_at_game_day",
          "terminal");

  /** 当前 schema 2 的 canonical root 字段名。 */
  private static final Set<String> ROOT_KEYS_V2 =
      keys(
          "root_schema_version",
          "state_schema_version",
          "minimum_reader_root_schema_version",
          "minimum_reader_state_schema_version",
          "root_commit_sequence",
          "root_commit_id",
          "producer_mod_version",
          "lineage_id",
          "branch_id",
          "opening_basis_id",
          "extension_schema",
          "active_generation",
          "previous_generation",
          "recovery_ref",
          "compatibility",
          "risk_policy",
          "economy_sample",
          "diagnostics_summary",
          "written_at_game_day",
          "terminal");

  /** 创建无状态 codec 辅助实例。 */
  private CanonicalPersistenceCodec() {}

  static String hashText(String text) {
    if (text == null) {
      throw new NullPointerException("text");
    }
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return SHA256_PREFIX + toHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 algorithm is unavailable", exception);
    }
  }

  static PartDescriptor describe(GenerationId generationId, GenerationDomain domain, String text) {
    byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
    return new PartDescriptor(
        domain.key(generationId), hashText(text), text.length(), bytes.length, domain.isRequired());
  }

  static GenerationManifest buildManifest(
      GenerationId generationId,
      String saveAttemptId,
      Map<GenerationDomain, PartDescriptor> parts) {
    GenerationManifest draft =
        new GenerationManifest(generationId, saveAttemptId, ZERO_SHA256, parts);
    return draft.withManifestSha256(hashManifest(draft));
  }

  static String hashManifest(GenerationManifest manifest) {
    StringBuilder json = new StringBuilder();
    appendParts(json, manifest);
    return hashText(json.toString());
  }

  static String encodeManifest(GenerationManifest manifest) {
    StringBuilder json = new StringBuilder();
    appendManifest(json, manifest);
    return json.toString();
  }

  static RootEnvelope bindRootCommit(RootEnvelope draft) {
    return draft.withRootCommitId(computeRootCommitId(draft));
  }

  static RootCommitId computeRootCommitId(RootEnvelope root) {
    return RootCommitId.parse(hashText(encodeRoot(root, false)));
  }

  static String encodeRoot(RootEnvelope root) {
    return encodeRoot(root, true);
  }

  static RootEnvelope decodeRoot(String source) {
    Map<String, Object> object = StrictJson.parseObject(source);
    int rootSchemaVersion = requireInt(object.get("root_schema_version"), "root_schema_version");
    requireExactKeys(
        object,
        rootSchemaVersion >= RootEnvelope.ROOT_SCHEMA_VERSION ? ROOT_KEYS_V2 : ROOT_KEYS_V1);
    RootEnvelope root =
        new RootEnvelope(
            rootSchemaVersion,
            requireInt(object.get("state_schema_version"), "state_schema_version"),
            requireInt(
                object.get("minimum_reader_root_schema_version"),
                "minimum_reader_root_schema_version"),
            requireInt(
                object.get("minimum_reader_state_schema_version"),
                "minimum_reader_state_schema_version"),
            requireLong(object.get("root_commit_sequence"), "root_commit_sequence"),
            RootCommitId.parse(requireString(object.get("root_commit_id"), "root_commit_id")),
            decodeMetadata(object, rootSchemaVersion),
            decodeNullableGeneration(object.get("active_generation"), "active_generation"),
            decodeNullableGeneration(object.get("previous_generation"), "previous_generation"),
            decodeNullableRecoveryRef(object.get("recovery_ref")),
            decodeNullableTerminal(object.get("terminal")));
    if (!computeRootCommitId(root).equals(root.rootCommitId())) {
      throw new IllegalArgumentException("root_commit_id does not match canonical root payload");
    }
    return root;
  }

  static int recoverySchemaVersion(String source) {
    Map<String, Object> object = StrictJson.parseObject(source);
    return requireInt(object.get("recovery_schema_version"), "recovery_schema_version");
  }

  private static String encodeRoot(RootEnvelope root, boolean includeRootCommitId) {
    StringBuilder json = new StringBuilder();
    json.append('{');
    appendNamedLong(json, "root_schema_version", root.rootSchemaVersion(), true);
    appendNamedLong(json, "state_schema_version", root.stateSchemaVersion(), false);
    appendNamedLong(
        json, "minimum_reader_root_schema_version", root.minimumReaderRootSchemaVersion(), false);
    appendNamedLong(
        json, "minimum_reader_state_schema_version", root.minimumReaderStateSchemaVersion(), false);
    appendNamedLong(json, "root_commit_sequence", root.rootCommitSequence(), false);
    if (includeRootCommitId) {
      appendNamedString(json, "root_commit_id", root.rootCommitId().value(), false);
    }
    appendNamedString(json, "producer_mod_version", root.metadata().producerModVersion(), false);
    appendNamedString(json, "lineage_id", root.metadata().lineageId(), false);
    appendNamedString(json, "branch_id", root.metadata().branchId(), false);
    if (root.rootSchemaVersion() >= 2 && root.metadata().openingBasisId().isPresent()) {
      appendNamedString(json, "opening_basis_id", root.metadata().openingBasisId().get(), false);
    }
    json.append(",\"extension_schema\":");
    appendExtensionSchema(json, root.metadata());
    json.append(",\"active_generation\":");
    appendGeneration(json, root.activeGeneration().orElse(null));
    json.append(",\"previous_generation\":");
    appendGeneration(json, root.previousGeneration().orElse(null));
    json.append(",\"recovery_ref\":");
    appendRecoveryRef(json, root.recoveryRef().orElse(null));
    json.append(",\"compatibility\":");
    appendCompatibility(json, root.metadata().compatibility());
    json.append(",\"risk_policy\":");
    appendRiskPolicy(json, root.metadata().riskPolicy());
    json.append(",\"economy_sample\":");
    appendEconomySample(json, root.metadata().economySample());
    json.append(",\"diagnostics_summary\":");
    appendDiagnostics(json, root.metadata().diagnosticsSummary());
    appendNamedLong(json, "written_at_game_day", root.metadata().writtenAtGameDay(), false);
    json.append(",\"terminal\":");
    appendTerminal(json, root.terminal().orElse(null));
    json.append('}');
    return json.toString();
  }

  private static void appendParts(StringBuilder json, GenerationManifest manifest) {
    json.append('{');
    boolean first = true;
    for (GenerationDomain domain : MANIFEST_DOMAIN_ORDER) {
      PartDescriptor part = manifest.parts().get(domain);
      if (part == null) {
        continue;
      }
      if (!first) {
        json.append(',');
      }
      appendJsonString(json, domain.keySuffix());
      json.append(':');
      appendPart(json, part);
      first = false;
    }
    json.append('}');
  }

  private static void appendPart(StringBuilder json, PartDescriptor part) {
    json.append('{');
    appendNamedString(json, "key", part.key(), true);
    appendNamedString(json, "sha256_utf8", part.sha256Utf8(), false);
    appendNamedLong(json, "java_chars", part.javaChars(), false);
    appendNamedLong(json, "utf8_bytes", part.utf8Bytes(), false);
    json.append(",\"required\":").append(part.required());
    json.append('}');
  }

  private static void appendGeneration(StringBuilder json, GenerationManifest generation) {
    if (generation == null) {
      json.append("null");
      return;
    }
    appendManifest(json, generation);
  }

  private static void appendManifest(StringBuilder json, GenerationManifest generation) {
    json.append('{');
    appendNamedString(json, "generation_id", generation.generationId().value(), true);
    appendNamedString(json, "save_attempt_id", generation.saveAttemptId(), false);
    appendNamedString(json, "manifest_sha256", generation.manifestSha256(), false);
    json.append(",\"parts\":");
    appendParts(json, generation);
    json.append('}');
  }

  private static void appendRecoveryRef(StringBuilder json, RecoveryRef recoveryRef) {
    if (recoveryRef == null) {
      json.append("null");
      return;
    }
    json.append('{');
    appendNamedString(json, "key", recoveryRef.key(), true);
    appendNamedLong(json, "recovery_schema_version", recoveryRef.recoverySchemaVersion(), false);
    appendNamedString(json, "sha256_utf8", recoveryRef.sha256Utf8(), false);
    json.append('}');
  }

  private static void appendExtensionSchema(StringBuilder json, RootMetadata metadata) {
    json.append('{');
    boolean first = true;
    for (Map.Entry<String, Integer> entry : metadata.extensionSchema().entrySet()) {
      if (!first) {
        json.append(',');
      }
      appendJsonString(json, entry.getKey());
      json.append(':').append(entry.getValue().intValue());
      first = false;
    }
    json.append('}');
  }

  private static void appendCompatibility(StringBuilder json, CompatibilitySeal compatibility) {
    json.append('{');
    appendNamedLong(json, "extension_version", compatibility.extensionVersion(), true);
    appendNamedString(json, "decision", compatibility.decision(), false);
    appendNamedString(json, "host_version", compatibility.hostVersion(), false);
    appendNamedString(json, "environment_hash", compatibility.environmentHash(), false);
    appendNamedString(json, "mod_order_hash", compatibility.modOrderHash(), false);
    appendNamedString(json, "settings_hash", compatibility.settingsHash(), false);
    json.append('}');
  }

  private static void appendRiskPolicy(StringBuilder json, RiskPolicy riskPolicy) {
    json.append('{');
    appendNamedString(json, "policy_id", riskPolicy.policyId(), true);
    appendNamedLong(json, "default_max_leverage", riskPolicy.defaultMaxLeverage(), false);
    json.append(",\"experimental_20x_enabled\":").append(riskPolicy.experimental20xEnabled());
    json.append('}');
  }

  private static void appendEconomySample(StringBuilder json, EconomySampleSeal sample) {
    json.append('{');
    appendNamedString(json, "sample_id", sample.sampleId(), true);
    appendNamedLong(json, "game_day", sample.gameDay(), false);
    appendNamedString(json, "sha256", sample.sha256(), false);
    json.append('}');
  }

  private static void appendDiagnostics(StringBuilder json, DiagnosticsSummary diagnostics) {
    json.append('{');
    appendNamedLong(json, "extension_version", diagnostics.extensionVersion(), true);
    appendNamedString(json, "report_id", diagnostics.reportId(), false);
    appendNamedString(json, "report_sha256", diagnostics.reportSha256(), false);
    appendNamedLong(json, "game_day", diagnostics.gameDay(), false);
    json.append('}');
  }

  private static void appendTerminal(StringBuilder json, TerminalState terminal) {
    if (terminal == null) {
      json.append("null");
      return;
    }
    json.append('{');
    appendNamedString(json, "state", terminal.state().name(), true);
    appendNamedString(json, "uninstall_id", terminal.uninstallId(), false);
    appendNamedString(json, "root_commit_id", terminal.rootCommitId().value(), false);
    json.append('}');
  }

  private static RootMetadata decodeMetadata(Map<String, Object> root, int rootSchemaVersion) {
    Map<String, Object> extensionSchema =
        requireObject(root.get("extension_schema"), "extension_schema");
    Map<String, Integer> versions = new TreeMap<String, Integer>();
    for (Map.Entry<String, Object> entry : extensionSchema.entrySet()) {
      versions.put(entry.getKey(), Integer.valueOf(requireInt(entry.getValue(), entry.getKey())));
    }
    return new RootMetadata(
        requireString(root.get("producer_mod_version"), "producer_mod_version"),
        requireString(root.get("lineage_id"), "lineage_id"),
        requireString(root.get("branch_id"), "branch_id"),
        rootSchemaVersion >= RootEnvelope.ROOT_SCHEMA_VERSION
            ? requireString(root.get("opening_basis_id"), "opening_basis_id")
            : null,
        versions,
        decodeCompatibility(requireObject(root.get("compatibility"), "compatibility")),
        decodeRiskPolicy(requireObject(root.get("risk_policy"), "risk_policy")),
        decodeEconomySample(requireObject(root.get("economy_sample"), "economy_sample")),
        decodeDiagnostics(requireObject(root.get("diagnostics_summary"), "diagnostics_summary")),
        requireLong(root.get("written_at_game_day"), "written_at_game_day"));
  }

  private static CompatibilitySeal decodeCompatibility(Map<String, Object> object) {
    requireExactKeys(
        object,
        keys(
            "extension_version",
            "decision",
            "host_version",
            "environment_hash",
            "mod_order_hash",
            "settings_hash"));
    return new CompatibilitySeal(
        requireInt(object.get("extension_version"), "extension_version"),
        requireString(object.get("decision"), "decision"),
        requireString(object.get("host_version"), "host_version"),
        requireString(object.get("environment_hash"), "environment_hash"),
        requireString(object.get("mod_order_hash"), "mod_order_hash"),
        requireString(object.get("settings_hash"), "settings_hash"));
  }

  private static RiskPolicy decodeRiskPolicy(Map<String, Object> object) {
    requireExactKeys(object, keys("policy_id", "default_max_leverage", "experimental_20x_enabled"));
    return new RiskPolicy(
        requireString(object.get("policy_id"), "policy_id"),
        requireInt(object.get("default_max_leverage"), "default_max_leverage"),
        requireBoolean(object.get("experimental_20x_enabled"), "experimental_20x_enabled"));
  }

  private static EconomySampleSeal decodeEconomySample(Map<String, Object> object) {
    requireExactKeys(object, keys("sample_id", "game_day", "sha256"));
    return new EconomySampleSeal(
        requireString(object.get("sample_id"), "sample_id"),
        requireLong(object.get("game_day"), "game_day"),
        requireString(object.get("sha256"), "sha256"));
  }

  private static DiagnosticsSummary decodeDiagnostics(Map<String, Object> object) {
    requireExactKeys(object, keys("extension_version", "report_id", "report_sha256", "game_day"));
    return new DiagnosticsSummary(
        requireInt(object.get("extension_version"), "extension_version"),
        requireString(object.get("report_id"), "report_id"),
        requireString(object.get("report_sha256"), "report_sha256"),
        requireLong(object.get("game_day"), "game_day"));
  }

  private static GenerationManifest decodeNullableGeneration(Object value, String label) {
    if (value == null) {
      return null;
    }
    return decodeGeneration(requireObject(value, label));
  }

  private static GenerationManifest decodeGeneration(Map<String, Object> object) {
    requireExactKeys(object, keys("generation_id", "save_attempt_id", "manifest_sha256", "parts"));
    Map<String, Object> encodedParts = requireObject(object.get("parts"), "parts");
    EnumMap<GenerationDomain, PartDescriptor> parts =
        new EnumMap<GenerationDomain, PartDescriptor>(GenerationDomain.class);
    for (Map.Entry<String, Object> entry : encodedParts.entrySet()) {
      GenerationDomain domain = domainByKey(entry.getKey());
      parts.put(domain, decodePart(requireObject(entry.getValue(), entry.getKey())));
    }
    GenerationManifest manifest =
        new GenerationManifest(
            new GenerationId(requireString(object.get("generation_id"), "generation_id")),
            requireString(object.get("save_attempt_id"), "save_attempt_id"),
            requireString(object.get("manifest_sha256"), "manifest_sha256"),
            parts);
    if (!hashManifest(manifest).equals(manifest.manifestSha256())) {
      throw new IllegalArgumentException("manifest_sha256 does not match canonical parts");
    }
    return manifest;
  }

  private static PartDescriptor decodePart(Map<String, Object> object) {
    requireExactKeys(object, keys("key", "sha256_utf8", "java_chars", "utf8_bytes", "required"));
    return new PartDescriptor(
        requireString(object.get("key"), "key"),
        requireString(object.get("sha256_utf8"), "sha256_utf8"),
        requireLong(object.get("java_chars"), "java_chars"),
        requireLong(object.get("utf8_bytes"), "utf8_bytes"),
        requireBoolean(object.get("required"), "required"));
  }

  private static RecoveryRef decodeNullableRecoveryRef(Object value) {
    if (value == null) {
      return null;
    }
    Map<String, Object> object = requireObject(value, "recovery_ref");
    requireExactKeys(object, keys("key", "recovery_schema_version", "sha256_utf8"));
    return new RecoveryRef(
        requireString(object.get("key"), "key"),
        requireInt(object.get("recovery_schema_version"), "recovery_schema_version"),
        requireString(object.get("sha256_utf8"), "sha256_utf8"));
  }

  private static TerminalState decodeNullableTerminal(Object value) {
    if (value == null) {
      return null;
    }
    Map<String, Object> object = requireObject(value, "terminal");
    requireExactKeys(object, keys("state", "uninstall_id", "root_commit_id"));
    String state = requireString(object.get("state"), "state");
    if (!TerminalState.State.DECOMMISSIONED.name().equals(state)) {
      throw new IllegalArgumentException("unsupported terminal state");
    }
    return new TerminalState(
        TerminalState.State.DECOMMISSIONED,
        requireString(object.get("uninstall_id"), "uninstall_id"),
        RootCommitId.parse(requireString(object.get("root_commit_id"), "root_commit_id")));
  }

  private static GenerationDomain domainByKey(String key) {
    for (GenerationDomain domain : GenerationDomain.values()) {
      if (domain.keySuffix().equals(key)) {
        return domain;
      }
    }
    throw new IllegalArgumentException("unknown generation domain: " + key);
  }

  private static Map<String, Object> requireObject(Object value, String label) {
    if (value == null) {
      throw new IllegalArgumentException(label + " must be an object");
    }
    return StrictJson.asObject(value);
  }

  private static String requireString(Object value, String label) {
    if (!(value instanceof String)) {
      throw new IllegalArgumentException(label + " must be a string");
    }
    return (String) value;
  }

  private static boolean requireBoolean(Object value, String label) {
    if (!(value instanceof Boolean)) {
      throw new IllegalArgumentException(label + " must be a boolean");
    }
    return ((Boolean) value).booleanValue();
  }

  private static long requireLong(Object value, String label) {
    if (!(value instanceof Long)) {
      throw new IllegalArgumentException(label + " must be an integer");
    }
    return ((Long) value).longValue();
  }

  private static int requireInt(Object value, String label) {
    long numeric = requireLong(value, label);
    if (numeric < Integer.MIN_VALUE || numeric > Integer.MAX_VALUE) {
      throw new IllegalArgumentException(label + " is outside int range");
    }
    return (int) numeric;
  }

  private static void requireExactKeys(Map<String, Object> object, Set<String> expected) {
    if (!object.keySet().equals(expected)) {
      Set<String> missing = new HashSet<String>(expected);
      missing.removeAll(object.keySet());
      Set<String> unknown = new HashSet<String>(object.keySet());
      unknown.removeAll(expected);
      throw new IllegalArgumentException(
          "canonical schema mismatch, missing=" + missing + ", unknown=" + unknown);
    }
  }

  private static Set<String> keys(String... values) {
    return Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(values)));
  }

  private static void appendNamedString(
      StringBuilder json, String key, String value, boolean first) {
    if (!first) {
      json.append(',');
    }
    appendJsonString(json, key);
    json.append(':');
    appendJsonString(json, value);
  }

  private static void appendNamedLong(StringBuilder json, String key, long value, boolean first) {
    if (!first) {
      json.append(',');
    }
    appendJsonString(json, key);
    json.append(':').append(value);
  }

  private static void appendJsonString(StringBuilder json, String value) {
    json.append('"');
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      switch (character) {
        case '"':
          json.append("\\\"");
          break;
        case '\\':
          json.append("\\\\");
          break;
        case '\b':
          json.append("\\b");
          break;
        case '\f':
          json.append("\\f");
          break;
        case '\n':
          json.append("\\n");
          break;
        case '\r':
          json.append("\\r");
          break;
        case '\t':
          json.append("\\t");
          break;
        default:
          if (character < 0x20) {
            json.append("\\u");
            String hex = Integer.toHexString(character);
            for (int pad = hex.length(); pad < 4; pad++) {
              json.append('0');
            }
            json.append(hex);
          } else {
            json.append(character);
          }
          break;
      }
    }
    json.append('"');
  }

  private static String toHex(byte[] bytes) {
    char[] digits = "0123456789abcdef".toCharArray();
    char[] output = new char[bytes.length * 2];
    for (int index = 0; index < bytes.length; index++) {
      int value = bytes[index] & 0xff;
      output[index * 2] = digits[value >>> 4];
      output[index * 2 + 1] = digits[value & 0x0f];
    }
    return new String(output);
  }
}
