/*
 * 职责：把当前合并设置或冻结配置文本转发给无状态 Rust ABI130，并严格投影配置、警告与估值政策 DTO。
 * 边界：只构造协议请求、核对闭合响应字段并映射既有 DTO，不选择默认值、不计算配置摘要、不核对业务范围或估值政策哈希。
 * 失败语义：Rust 拒绝、响应畸形、字段缺失/多余或 DTO 形状不闭合时 fail-closed，禁止回退到 Java 本地计算。
 */
package org.sectorbourse.adapters.starsector.settings;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.runtime.NpcEquityBootstrapValuationPolicyV1;

/** 战役开局冻结配置的 Rust ABI130 投影器。 */
public final class StarsectorCampaignStartConfigurationProjectionV1 {
  static final String OPERATION_FREEZE = "FREEZE";
  static final String OPERATION_ENCODE = "ENCODE";
  static final String OPERATION_DECODE = "DECODE";
  static final String OPERATION_RESOLVE_VALUATION_POLICY = "RESOLVE_VALUATION_POLICY";

  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESPONSE_FIELDS =
      fields(
          "schemaVersion",
          "status",
          "diagnosticCode",
          "warnings",
          "configuration",
          "valuationPolicy");
  private static final Set<String> CONFIGURATION_FIELDS =
      fields(
          "schemaVersion",
          "ticksPerDay",
          "boardLotSize",
          "bootstrapSharesOutstandingUnits",
          "bootstrapFallbackPriceRaw",
          "multiInstrumentEnabled",
          "maximumInstrumentCount",
          "companyProjectionPolicy",
          "valuationPolicyVersion",
          "minimumMarketCapCredits",
          "maximumMarketCapCredits",
          "valuationPolicyHash",
          "configurationHash",
          "canonicalJson");
  private static final Set<String> PROJECTION_POLICY_FIELDS =
      fields(
          "policyVersion",
          "eligibleRoles",
          "eligibleKinds",
          "allowPlayerOwned",
          "allowNonFunctional",
          "allowBuilding",
          "allowUpgrading",
          "policyHash");
  private static final Set<String> VALUATION_POLICY_FIELDS =
      fields("policyVersion", "minimumMarketCapCredits", "maximumMarketCapCredits", "policyHash");

  /** 生产单例，全部调用经 ABI130。 */
  public static final StarsectorCampaignStartConfigurationProjectionV1 INSTANCE =
      new StarsectorCampaignStartConfigurationProjectionV1(
          SectorBourseNativeBridge::resolveCampaignStartConfiguration);

  private final UnaryOperator<String> nativeCall;

  /** 使用显式原生调用端口创建投影器，供生产桥接和离线协议测试复用。 */
  public StarsectorCampaignStartConfigurationProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  /** 从已合并的当前宿主设置冻结新战役开局配置。 */
  public FreezeResultV1 freezeCurrent(String mergedSettingsJson) {
    Objects.requireNonNull(mergedSettingsJson, "mergedSettingsJson");
    String request =
        "{\"operation\":\"" + OPERATION_FREEZE + "\",\"settings\":" + mergedSettingsJson + "}";
    ParsedResponseV1 response =
        resolve(OPERATION_FREEZE, request, ResponseShapeV1.CONFIGURATION, false);
    return new FreezeResultV1(parseConfiguration(response.configuration), response.warnings);
  }

  /** 将 Rust 已校验配置交给 Rust 重新规范编码并返回结果。 */
  public String encodeFrozen(CampaignStartConfigurationV1 configuration) {
    Objects.requireNonNull(configuration, "configuration");
    ParsedResponseV1 response =
        resolve(
            OPERATION_ENCODE,
            configurationRequest(OPERATION_ENCODE, configuration.canonicalJson()),
            ResponseShapeV1.CONFIGURATION,
            true);
    CampaignStartConfigurationV1 encoded = parseConfiguration(response.configuration);
    if (!configuration.configurationHash().equals(encoded.configurationHash())) {
      throw new IllegalStateException("encoded campaign start configuration hash changed");
    }
    return encoded.canonicalJson();
  }

  /** 将存档或快照中的严格 JSON 交给 Rust 解码、归一与校验。 */
  public CampaignStartConfigurationV1 decodeFrozen(String source) {
    Objects.requireNonNull(source, "source");
    ParsedResponseV1 response =
        resolve(
            OPERATION_DECODE,
            configurationRequest(OPERATION_DECODE, source),
            ResponseShapeV1.CONFIGURATION,
            true);
    return parseConfiguration(response.configuration);
  }

  /** 核对冻结配置中的估值政策版本与哈希，并返回 Rust 重建的只读政策。 */
  public NpcEquityBootstrapValuationPolicyV1 resolveValuationPolicy(
      CampaignStartConfigurationV1 configuration) {
    Objects.requireNonNull(configuration, "configuration");
    ParsedResponseV1 response =
        resolve(
            OPERATION_RESOLVE_VALUATION_POLICY,
            configurationRequest(OPERATION_RESOLVE_VALUATION_POLICY, configuration.canonicalJson()),
            ResponseShapeV1.VALUATION_POLICY,
            true);
    return parseValuationPolicy(response.valuationPolicy);
  }

  private ParsedResponseV1 resolve(
      String operation, String request, ResponseShapeV1 shape, boolean requireEmptyWarnings) {
    String response;
    try {
      response = nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException(
          "campaign start configuration " + operation + " native call failed", failure);
    }
    Map<String, Object> root = parseObject(response, "campaign start configuration response");
    requireExactFields(root, RESPONSE_FIELDS, "campaign start configuration response");
    if (requireLong(root.get("schemaVersion"), "schemaVersion") != SCHEMA_VERSION) {
      throw new IllegalStateException("campaign start configuration schema is unsupported");
    }
    List<String> warnings = requireStringList(root.get("warnings"), "warnings");
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Map<String, Object> configuration = nullableMap(root.get("configuration"), "configuration");
    Map<String, Object> valuationPolicy =
        nullableMap(root.get("valuationPolicy"), "valuationPolicy");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String)
          || ((String) diagnostic).trim().isEmpty()
          || !warnings.isEmpty()
          || configuration != null
          || valuationPolicy != null) {
        throw new IllegalStateException(
            "campaign start configuration failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"RESOLVED".equals(status) || diagnostic != null) {
      throw new IllegalStateException("campaign start configuration success payload is invalid");
    }
    if (requireEmptyWarnings && !warnings.isEmpty()) {
      throw new IllegalStateException(
          "campaign start configuration operation returned unexpected warnings");
    }
    if (shape == ResponseShapeV1.CONFIGURATION) {
      if (configuration == null || valuationPolicy != null) {
        throw new IllegalStateException("campaign start configuration payload is incomplete");
      }
    } else if (configuration != null || valuationPolicy == null) {
      throw new IllegalStateException("campaign start valuation policy payload is incomplete");
    }
    return new ParsedResponseV1(configuration, valuationPolicy, warnings);
  }

  private static CampaignStartConfigurationV1 parseConfiguration(Map<String, Object> values) {
    requireExactFields(values, CONFIGURATION_FIELDS, "configuration");
    if (requireLong(values.get("schemaVersion"), "schemaVersion") != SCHEMA_VERSION) {
      throw new IllegalStateException("campaign start configuration schema is unsupported");
    }
    int ticksPerDay = requireInt(values.get("ticksPerDay"), "ticksPerDay");
    long boardLotSize = requireLong(values.get("boardLotSize"), "boardLotSize");
    long bootstrapShares =
        requireLong(
            values.get("bootstrapSharesOutstandingUnits"), "bootstrapSharesOutstandingUnits");
    long fallbackPriceRaw =
        requireLong(values.get("bootstrapFallbackPriceRaw"), "bootstrapFallbackPriceRaw");
    boolean multiInstrumentEnabled =
        requireBoolean(values.get("multiInstrumentEnabled"), "multiInstrumentEnabled");
    int maximumInstrumentCount =
        requireInt(values.get("maximumInstrumentCount"), "maximumInstrumentCount");
    EconomyCompanyProjectionPolicyV1 projectionPolicy =
        parseProjectionPolicy(
            requireMap(values.get("companyProjectionPolicy"), "companyProjectionPolicy"));
    String valuationPolicyVersion =
        requireText(values.get("valuationPolicyVersion"), "valuationPolicyVersion");
    long minimumMarketCapCredits =
        requireLong(values.get("minimumMarketCapCredits"), "minimumMarketCapCredits");
    long maximumMarketCapCredits =
        requireLong(values.get("maximumMarketCapCredits"), "maximumMarketCapCredits");
    String valuationPolicyHash =
        requireSha256(values.get("valuationPolicyHash"), "valuationPolicyHash");
    String configurationHash = requireSha256(values.get("configurationHash"), "configurationHash");
    String canonicalJson = requireText(values.get("canonicalJson"), "canonicalJson");
    try {
      return CampaignStartConfigurationV1.fromRustValidated(
          ticksPerDay,
          boardLotSize,
          bootstrapShares,
          Price.ofRaw(fallbackPriceRaw),
          multiInstrumentEnabled,
          maximumInstrumentCount,
          projectionPolicy,
          valuationPolicyVersion,
          minimumMarketCapCredits,
          maximumMarketCapCredits,
          valuationPolicyHash,
          configurationHash,
          canonicalJson);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException(
          "campaign start configuration violates DTO contract", failure);
    }
  }

  private static EconomyCompanyProjectionPolicyV1 parseProjectionPolicy(
      Map<String, Object> values) {
    requireExactFields(values, PROJECTION_POLICY_FIELDS, "companyProjectionPolicy");
    EnumSet<EconomySectorRoleV1> roles =
        requireCanonicalEnumSet(
            values.get("eligibleRoles"), EconomySectorRoleV1.class, "eligibleRoles");
    EnumSet<EconomyIndustryKindV1> kinds =
        requireCanonicalEnumSet(
            values.get("eligibleKinds"), EconomyIndustryKindV1.class, "eligibleKinds");
    try {
      return new EconomyCompanyProjectionPolicyV1(
          requireText(values.get("policyVersion"), "policyVersion"),
          roles,
          kinds,
          requireBoolean(values.get("allowPlayerOwned"), "allowPlayerOwned"),
          requireBoolean(values.get("allowNonFunctional"), "allowNonFunctional"),
          requireBoolean(values.get("allowBuilding"), "allowBuilding"),
          requireBoolean(values.get("allowUpgrading"), "allowUpgrading"),
          requireSha256(values.get("policyHash"), "policyHash"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException(
          "campaign start company projection policy violates DTO contract", failure);
    }
  }

  private static NpcEquityBootstrapValuationPolicyV1 parseValuationPolicy(
      Map<String, Object> values) {
    requireExactFields(values, VALUATION_POLICY_FIELDS, "valuationPolicy");
    try {
      return new NpcEquityBootstrapValuationPolicyV1(
          requireText(values.get("policyVersion"), "policyVersion"),
          requireLong(values.get("minimumMarketCapCredits"), "minimumMarketCapCredits"),
          requireLong(values.get("maximumMarketCapCredits"), "maximumMarketCapCredits"),
          requireSha256(values.get("policyHash"), "policyHash"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException(
          "campaign start valuation policy violates DTO contract", failure);
    }
  }

  private static String configurationRequest(String operation, String source) {
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("operation", operation);
    request.put("configurationJson", source);
    return LiveRuntimeJsonWriteV1.write(request);
  }

  private static Map<String, Object> parseObject(String source, String label) {
    if (source == null) {
      throw new IllegalStateException(label + " is null");
    }
    try {
      return StrictJson.parseObject(source);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(label + " is not strict JSON", failure);
    }
  }

  private static Map<String, Object> nullableMap(Object value, String label) {
    if (value == null) {
      return null;
    }
    return requireMap(value, label);
  }

  private static Map<String, Object> requireMap(Object value, String label) {
    if (!(value instanceof Map)) {
      throw new IllegalStateException(label + " must be an object");
    }
    Map<?, ?> raw = (Map<?, ?>) value;
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    for (Map.Entry<?, ?> entry : raw.entrySet()) {
      if (!(entry.getKey() instanceof String)) {
        throw new IllegalStateException(label + " has a non-string field");
      }
      result.put((String) entry.getKey(), entry.getValue());
    }
    return result;
  }

  private static void requireExactFields(
      Map<String, Object> value, Set<String> expected, String label) {
    if (!value.keySet().equals(expected)) {
      throw new IllegalStateException(label + " fields are not canonical");
    }
  }

  private static long requireLong(Object value, String label) {
    if (!(value instanceof Long)) {
      throw new IllegalStateException(label + " must be an integer");
    }
    return ((Long) value).longValue();
  }

  private static int requireInt(Object value, String label) {
    long parsed = requireLong(value, label);
    if (parsed < Integer.MIN_VALUE || parsed > Integer.MAX_VALUE) {
      throw new IllegalStateException(label + " is outside int range");
    }
    return (int) parsed;
  }

  private static boolean requireBoolean(Object value, String label) {
    if (!(value instanceof Boolean)) {
      throw new IllegalStateException(label + " must be a boolean");
    }
    return ((Boolean) value).booleanValue();
  }

  private static String requireText(Object value, String label) {
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException(label + " must be a non-empty string");
    }
    return (String) value;
  }

  private static String requireSha256(Object value, String label) {
    String parsed = requireText(value, label);
    if (!parsed.matches("[0-9a-f]{64}")) {
      throw new IllegalStateException(label + " must be a lower-case SHA-256 digest");
    }
    return parsed;
  }

  private static List<String> requireStringList(Object value, String label) {
    if (!(value instanceof List)) {
      throw new IllegalStateException(label + " must be an array");
    }
    List<String> result = new ArrayList<String>();
    for (Object item : (List<?>) value) {
      result.add(requireText(item, label + " item"));
    }
    return Collections.unmodifiableList(result);
  }

  private static <E extends Enum<E>> EnumSet<E> requireCanonicalEnumSet(
      Object value, Class<E> type, String label) {
    List<String> items = requireStringList(value, label);
    if (items.isEmpty()) {
      throw new IllegalStateException(label + " must not be empty");
    }
    EnumSet<E> parsed = EnumSet.noneOf(type);
    for (String item : items) {
      E constant;
      try {
        constant = Enum.valueOf(type, item);
      } catch (IllegalArgumentException failure) {
        throw new IllegalStateException(label + " contains an unknown value", failure);
      }
      if (!parsed.add(constant)) {
        throw new IllegalStateException(label + " contains a duplicate value");
      }
    }
    List<String> canonical = new ArrayList<String>();
    for (E constant : parsed) {
      canonical.add(constant.name());
    }
    if (!canonical.equals(items)) {
      throw new IllegalStateException(label + " order is not canonical");
    }
    return parsed;
  }

  private static Set<String> fields(String... names) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(names)));
  }

  private enum ResponseShapeV1 {
    CONFIGURATION,
    VALUATION_POLICY
  }

  private static final class ParsedResponseV1 {
    private final Map<String, Object> configuration;
    private final Map<String, Object> valuationPolicy;
    private final List<String> warnings;

    private ParsedResponseV1(
        Map<String, Object> configuration,
        Map<String, Object> valuationPolicy,
        List<String> warnings) {
      this.configuration = configuration;
      this.valuationPolicy = valuationPolicy;
      this.warnings = warnings;
    }
  }

  /** 当前设置冻结结果及其逐项回退警告。 */
  public static final class FreezeResultV1 {
    private final CampaignStartConfigurationV1 configuration;
    private final List<String> warnings;

    private FreezeResultV1(CampaignStartConfigurationV1 configuration, List<String> warnings) {
      this.configuration = configuration;
      this.warnings = warnings;
    }

    public CampaignStartConfigurationV1 configuration() {
      return configuration;
    }

    public List<String> warnings() {
      return warnings;
    }
  }
}
