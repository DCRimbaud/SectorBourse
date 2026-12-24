/*
 * 职责：把宿主合并设置映射为生成 typed ABI130 请求，并把 Rust 返回的配置/估值政策 DTO 映射为领域值对象。
 * 边界：只复制明确字段；默认值、范围、枚举归一、哈希与二进制快照均由 Rust 持有。
 * 失败语义：设置类型错误、Rust 拒绝、响应缺表或哈希/枚举异常均 fail closed，不产生半份配置。
 */
package org.sectorbourse.adapters.starsector.settings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientException;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedCallV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.SxbCampaignStartConfigurationCampaignStartCompanySettingsInputV1T;
import sxb.protocol.SxbCampaignStartConfigurationCampaignStartMarketSettingsInputV1T;
import sxb.protocol.SxbCampaignStartConfigurationCampaignStartSettingsInputV1T;
import sxb.protocol.SxbCampaignStartConfigurationConfigurationViewV1T;
import sxb.protocol.SxbCampaignStartConfigurationProjectionPolicyViewV1T;
import sxb.protocol.SxbCampaignStartConfigurationValuationPolicyViewV1T;
import sxb.protocol.SxbNpcEquityBootstrapPlanValuationPolicyViewV1T;
import sxb.protocol.SxbOp130CampaignStartConfigurationRequestV1T;
import sxb.protocol.SxbOp130CampaignStartConfigurationResultV1T;

/** 战役开局冻结配置的 Rust ABI130 typed 投影器。 */
public final class StarsectorCampaignStartConfigurationProjectionV1 {
  private static final String OPERATION_FREEZE = "FREEZE";
  private static final String OPERATION_ENCODE = "ENCODE";
  private static final String OPERATION_DECODE = "DECODE";
  private static final String OPERATION_RESOLVE_VALUATION_POLICY = "RESOLVE_VALUATION_POLICY";
  private static final long SCHEMA_VERSION = 1L;

  /** 生产单例，全部调用经 typed ABI130。 */
  public static final StarsectorCampaignStartConfigurationProjectionV1 INSTANCE =
      new StarsectorCampaignStartConfigurationProjectionV1(LiveRuntimeTypedCallV1.nativeCall());

  private final LiveRuntimeTypedCallV1 typedCall;

  /** 使用显式 typed 调用端口创建投影器。 */
  public StarsectorCampaignStartConfigurationProjectionV1(LiveRuntimeTypedCallV1 typedCall) {
    this.typedCall = Objects.requireNonNull(typedCall, "typedCall");
  }

  /** 从已合并的宿主设置冻结新战役开局配置。 */
  public FreezeResultV1 freezeCurrent(String mergedSettingsJson) {
    Objects.requireNonNull(mergedSettingsJson, "mergedSettingsJson");
    SxbCampaignStartConfigurationCampaignStartSettingsInputV1T settings =
        parseSettings(mergedSettingsJson);
    SxbOp130CampaignStartConfigurationRequestV1T request =
        new SxbOp130CampaignStartConfigurationRequestV1T();
    request.setOperation(OPERATION_FREEZE);
    request.setSettings(settings);
    ResultV1 result = invoke(request, "abi130-freeze");
    if (result.configuration == null || result.valuationPolicy != null) {
      throw new IllegalStateException("campaign start configuration payload is incomplete");
    }
    return new FreezeResultV1(parseConfiguration(result.configuration), result.warnings);
  }

  /** 将 Rust 生成的版本化二进制快照重新交给 Rust 规范校验并返回规范化快照。 */
  public byte[] encodeFrozen(CampaignStartConfigurationV1 configuration) {
    Objects.requireNonNull(configuration, "configuration");
    SxbOp130CampaignStartConfigurationRequestV1T request =
        snapshotRequest(OPERATION_ENCODE, configuration.canonicalSnapshot());
    ResultV1 result = invoke(request, "abi130-encode");
    if (result.configuration == null
        || result.valuationPolicy != null
        || !result.warnings.isEmpty()) {
      throw new IllegalStateException("campaign start configuration encode payload is invalid");
    }
    CampaignStartConfigurationV1 encoded = parseConfiguration(result.configuration);
    if (!configuration.configurationHash().equals(encoded.configurationHash())) {
      throw new IllegalStateException("encoded campaign start configuration hash changed");
    }
    return encoded.canonicalSnapshot();
  }

  /** 将存档或快照中的版本化二进制开局配置交给 Rust 严格解码与校验。 */
  public CampaignStartConfigurationV1 decodeFrozen(byte[] source) {
    Objects.requireNonNull(source, "source");
    ResultV1 result = invoke(snapshotRequest(OPERATION_DECODE, source), "abi130-decode");
    if (result.configuration == null
        || result.valuationPolicy != null
        || !result.warnings.isEmpty()) {
      throw new IllegalStateException("campaign start configuration decode payload is invalid");
    }
    return parseConfiguration(result.configuration);
  }

  /** 核对冻结配置中的估值政策版本与哈希，并返回 Rust 重建的只读政策。 */
  public SxbNpcEquityBootstrapPlanValuationPolicyViewV1T resolveValuationPolicy(
      CampaignStartConfigurationV1 configuration) {
    Objects.requireNonNull(configuration, "configuration");
    ResultV1 result =
        invoke(
            snapshotRequest(OPERATION_RESOLVE_VALUATION_POLICY, configuration.canonicalSnapshot()),
            "abi130-valuation-policy");
    if (result.configuration != null
        || result.valuationPolicy == null
        || !result.warnings.isEmpty()) {
      throw new IllegalStateException("campaign start valuation policy payload is invalid");
    }
    return parseValuationPolicy(result.valuationPolicy);
  }

  private ResultV1 invoke(SxbOp130CampaignStartConfigurationRequestV1T request, String logicalKey) {
    try {
      SxbOp130CampaignStartConfigurationResultV1T result =
          GeneratedLiveOperationBindingsV1.requireResultOp130(
              typedCall.invoke(
                  LiveOperation.CAMPAIGN_START_CONFIGURATION,
                  request,
                  LiveRuntimeOperationContextV1.Origin.LOAD,
                  logicalKey));
      String[] warnings = result.getWarnings();
      if (warnings == null) {
        throw new IllegalStateException("campaign start configuration warnings are missing");
      }
      List<String> warningList = new ArrayList<String>(warnings.length);
      for (String warning : warnings) {
        if (warning == null || warning.trim().isEmpty()) {
          throw new IllegalStateException("campaign start configuration warning is empty");
        }
        warningList.add(warning);
      }
      return new ResultV1(
          result.getConfiguration(),
          result.getValuationPolicy(),
          Collections.unmodifiableList(warningList));
    } catch (LiveRuntimeClientException failure) {
      String diagnostic = failure.diagnosticCode();
      throw new IllegalArgumentException(diagnostic, failure);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("campaign start configuration native call failed", failure);
    }
  }

  private static SxbOp130CampaignStartConfigurationRequestV1T snapshotRequest(
      String operation, byte[] snapshot) {
    SxbOp130CampaignStartConfigurationRequestV1T request =
        new SxbOp130CampaignStartConfigurationRequestV1T();
    request.setOperation(operation);
    request.setConfigurationSnapshot(toUnsignedInts(snapshot));
    return request;
  }

  private static SxbCampaignStartConfigurationCampaignStartSettingsInputV1T parseSettings(
      String source) {
    Map<String, Object> root;
    try {
      root = StarsectorMergedSettingsJsonV1.parseObject(source);
    } catch (RuntimeException failure) {
      throw new IllegalArgumentException("campaign start settings are not strict JSON", failure);
    }
    Object marketValue = root.get("market");
    Object companyValue = root.get("company");
    if (marketValue != null && !(marketValue instanceof Map)) {
      throw new IllegalArgumentException("campaign start market settings must be an object");
    }
    if (companyValue != null && !(companyValue instanceof Map)) {
      throw new IllegalArgumentException("campaign start company settings must be an object");
    }
    SxbCampaignStartConfigurationCampaignStartSettingsInputV1T output =
        new SxbCampaignStartConfigurationCampaignStartSettingsInputV1T();
    if (marketValue != null) {
      output.setMarket(parseMarketSettings(castMap(marketValue)));
    }
    if (companyValue != null) {
      output.setCompany(parseCompanySettings(castMap(companyValue)));
    }
    return output;
  }

  private static SxbCampaignStartConfigurationCampaignStartMarketSettingsInputV1T
      parseMarketSettings(Map<String, Object> source) {
    SxbCampaignStartConfigurationCampaignStartMarketSettingsInputV1T output =
        new SxbCampaignStartConfigurationCampaignStartMarketSettingsInputV1T();
    if (source.containsKey("multiInstrumentEnabled")) {
      output.setHasMultiInstrumentEnabled(true);
      output.setMultiInstrumentEnabled(requireBoolean(source, "multiInstrumentEnabled"));
    }
    if (source.containsKey("maximumInstrumentCount")) {
      output.setHasMaximumInstrumentCount(true);
      output.setMaximumInstrumentCount(requireLong(source, "maximumInstrumentCount"));
    }
    if (source.containsKey("ticksPerDay")) {
      output.setHasTicksPerDay(true);
      output.setTicksPerDay(requireLong(source, "ticksPerDay"));
    }
    if (source.containsKey("maximumCatchUpTicksPerFrame")) {
      output.setHasMaximumCatchUpTicksPerFrame(true);
      output.setMaximumCatchUpTicksPerFrame(requireLong(source, "maximumCatchUpTicksPerFrame"));
    }
    if (source.containsKey("boardLotSize")) {
      output.setHasBoardLotSize(true);
      output.setBoardLotSize(requireLong(source, "boardLotSize"));
    }
    return output;
  }

  private static SxbCampaignStartConfigurationCampaignStartCompanySettingsInputV1T
      parseCompanySettings(Map<String, Object> source) {
    SxbCampaignStartConfigurationCampaignStartCompanySettingsInputV1T output =
        new SxbCampaignStartConfigurationCampaignStartCompanySettingsInputV1T();
    if (source.containsKey("includePlayerOwned")) {
      output.setHasIncludePlayerOwned(true);
      output.setIncludePlayerOwned(requireBoolean(source, "includePlayerOwned"));
    }
    if (source.containsKey("includeNonFunctional")) {
      output.setHasIncludeNonFunctional(true);
      output.setIncludeNonFunctional(requireBoolean(source, "includeNonFunctional"));
    }
    if (source.containsKey("includeBuilding")) {
      output.setHasIncludeBuilding(true);
      output.setIncludeBuilding(requireBoolean(source, "includeBuilding"));
    }
    if (source.containsKey("includeUpgrading")) {
      output.setHasIncludeUpgrading(true);
      output.setIncludeUpgrading(requireBoolean(source, "includeUpgrading"));
    }
    if (source.containsKey("bootstrapSharesOutstandingBillions")) {
      output.setBootstrapSharesOutstandingBillionsPresent(true);
      output.setHasBootstrapSharesOutstandingBillions(true);
      output.setBootstrapSharesOutstandingBillions(
          requireDouble(source, "bootstrapSharesOutstandingBillions"));
    }
    if (source.containsKey("bootstrapSharesOutstanding")) {
      output.setHasBootstrapSharesOutstanding(true);
      output.setBootstrapSharesOutstanding(requireLong(source, "bootstrapSharesOutstanding"));
    }
    if (source.containsKey("bootstrapMinimumMarketCapBillions")) {
      output.setHasBootstrapMinimumMarketCapBillions(true);
      output.setBootstrapMinimumMarketCapBillions(
          requireDouble(source, "bootstrapMinimumMarketCapBillions"));
    }
    if (source.containsKey("bootstrapMaximumMarketCapBillions")) {
      output.setHasBootstrapMaximumMarketCapBillions(true);
      output.setBootstrapMaximumMarketCapBillions(
          requireDouble(source, "bootstrapMaximumMarketCapBillions"));
    }
    if (source.containsKey("bootstrapFallbackPriceCredits")) {
      output.setHasBootstrapFallbackPriceCredits(true);
      output.setBootstrapFallbackPriceCredits(
          requireDouble(source, "bootstrapFallbackPriceCredits"));
    }
    return output;
  }

  private static CampaignStartConfigurationV1 parseConfiguration(
      SxbCampaignStartConfigurationConfigurationViewV1T source) {
    Objects.requireNonNull(source, "configuration");
    if (source.getSchemaVersion() != SCHEMA_VERSION) {
      throw new IllegalStateException("campaign start configuration schema is unsupported");
    }
    SxbCampaignStartConfigurationProjectionPolicyViewV1T policyView =
        source.getCompanyProjectionPolicy();
    if (policyView == null) {
      throw new IllegalStateException("campaign start company projection policy is missing");
    }
    EnumSet<EconomySectorRoleV1> roles =
        parseEnumSet(policyView.getEligibleRoles(), EconomySectorRoleV1.class, "eligibleRoles");
    EnumSet<EconomyIndustryKindV1> kinds =
        parseEnumSet(policyView.getEligibleKinds(), EconomyIndustryKindV1.class, "eligibleKinds");
    EconomyCompanyProjectionPolicyV1 policy;
    try {
      policy =
          new EconomyCompanyProjectionPolicyV1(
              requireText(policyView.getPolicyVersion(), "policyVersion"),
              roles,
              kinds,
              policyView.getAllowPlayerOwned(),
              policyView.getAllowNonFunctional(),
              policyView.getAllowBuilding(),
              policyView.getAllowUpgrading(),
              requireHash(policyView.getPolicyHash(), "policyHash"));
      return CampaignStartConfigurationV1.fromRustValidated(
          Math.toIntExact(source.getTicksPerDay()),
          source.getBoardLotSize(),
          source.getBootstrapSharesOutstandingUnits(),
          Price.ofRaw(source.getBootstrapFallbackPriceRaw()),
          source.getMultiInstrumentEnabled(),
          Math.toIntExact(source.getMaximumInstrumentCount()),
          policy,
          requireText(source.getValuationPolicyVersion(), "valuationPolicyVersion"),
          source.getMinimumMarketCapCredits(),
          source.getMaximumMarketCapCredits(),
          requireHash(source.getValuationPolicyHash(), "valuationPolicyHash"),
          requireHash(source.getConfigurationHash(), "configurationHash"),
          requireBytes(source.getCanonicalSnapshot()));
    } catch (ArithmeticException | IllegalArgumentException failure) {
      throw new IllegalStateException(
          "campaign start configuration violates DTO contract", failure);
    }
  }

  private static SxbNpcEquityBootstrapPlanValuationPolicyViewV1T parseValuationPolicy(
      SxbCampaignStartConfigurationValuationPolicyViewV1T source) {
    Objects.requireNonNull(source, "valuationPolicy");
    SxbNpcEquityBootstrapPlanValuationPolicyViewV1T output =
        new SxbNpcEquityBootstrapPlanValuationPolicyViewV1T();
    output.setPolicyVersion(requireText(source.getPolicyVersion(), "policyVersion"));
    output.setMinimumMarketCapCredits(source.getMinimumMarketCapCredits());
    output.setMaximumMarketCapCredits(source.getMaximumMarketCapCredits());
    output.setPolicyHash(requireHash(source.getPolicyHash(), "policyHash"));
    return output;
  }

  private static <E extends Enum<E>> EnumSet<E> parseEnumSet(
      String[] values, Class<E> type, String label) {
    if (values == null || values.length == 0) {
      throw new IllegalStateException(label + " is missing");
    }
    EnumSet<E> output = EnumSet.noneOf(type);
    for (String value : values) {
      E constant;
      try {
        constant = Enum.valueOf(type, requireText(value, label + " item"));
      } catch (IllegalArgumentException failure) {
        throw new IllegalStateException(label + " contains an unknown value", failure);
      }
      if (!output.add(constant)) {
        throw new IllegalStateException(label + " contains a duplicate value");
      }
    }
    return output;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> castMap(Object value) {
    return (Map<String, Object>) value;
  }

  private static boolean requireBoolean(Map<String, Object> source, String key) {
    Object value = source.get(key);
    if (!(value instanceof Boolean)) {
      throw new IllegalArgumentException("campaign start setting " + key + " must be boolean");
    }
    return ((Boolean) value).booleanValue();
  }

  private static long requireLong(Map<String, Object> source, String key) {
    Object value = source.get(key);
    if (!(value instanceof Long) && !(value instanceof Integer)) {
      throw new IllegalArgumentException("campaign start setting " + key + " must be integer");
    }
    return ((Number) value).longValue();
  }

  private static double requireDouble(Map<String, Object> source, String key) {
    Object value = source.get(key);
    if (!(value instanceof Number)) {
      throw new IllegalArgumentException("campaign start setting " + key + " must be numeric");
    }
    return ((Number) value).doubleValue();
  }

  private static String requireText(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalStateException(label + " is missing");
    }
    return value;
  }

  private static String requireHash(String value, String label) {
    String checked = requireText(value, label);
    if (!checked.matches("[0-9a-f]{64}")) {
      throw new IllegalStateException(label + " must be a lower-case SHA-256 digest");
    }
    return checked;
  }

  private static byte[] requireBytes(int[] source) {
    if (source == null || source.length == 0) {
      throw new IllegalStateException("canonicalSnapshot is missing");
    }
    return fromUnsignedInts(source);
  }

  private static int[] toUnsignedInts(byte[] source) {
    int[] output = new int[source.length];
    for (int index = 0; index < source.length; index++) {
      output[index] = source[index] & 0xff;
    }
    return output;
  }

  private static byte[] fromUnsignedInts(int[] source) {
    byte[] output = new byte[source.length];
    for (int index = 0; index < source.length; index++) {
      int value = source[index];
      if (value < 0 || value > 255) {
        throw new IllegalStateException("binary snapshot byte is outside u8 range");
      }
      output[index] = (byte) value;
    }
    return output;
  }

  /** 当前设置冻结结果及其逐项回退警告。 */
  public static final class FreezeResultV1 {
    private final CampaignStartConfigurationV1 configuration;
    private final List<String> warnings;

    private FreezeResultV1(CampaignStartConfigurationV1 configuration, List<String> warnings) {
      this.configuration = Objects.requireNonNull(configuration, "configuration");
      this.warnings = Objects.requireNonNull(warnings, "warnings");
    }

    public CampaignStartConfigurationV1 configuration() {
      return configuration;
    }

    public List<String> warnings() {
      return warnings;
    }
  }

  private static final class ResultV1 {
    final SxbCampaignStartConfigurationConfigurationViewV1T configuration;
    final SxbCampaignStartConfigurationValuationPolicyViewV1T valuationPolicy;
    final List<String> warnings;

    ResultV1(
        SxbCampaignStartConfigurationConfigurationViewV1T configuration,
        SxbCampaignStartConfigurationValuationPolicyViewV1T valuationPolicy,
        List<String> warnings) {
      this.configuration = configuration;
      this.valuationPolicy = valuationPolicy;
      this.warnings = warnings;
    }
  }
}
