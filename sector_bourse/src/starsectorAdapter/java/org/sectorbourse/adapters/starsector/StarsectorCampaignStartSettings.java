/*
 * 职责：把当前设置解析为一份不可变开局配置，并按存档冻结值校验估值策略版本与哈希。
 * 边界：只读取显式开局字段，不读取显示、最大杠杆、订单容量等中途可改设置。
 * 失败语义：估值模型版本或哈希不匹配时拒绝恢复。
 */
package org.sectorbourse.adapters.starsector;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.market.StarsectorNpcEquityBootstrapValuationPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapValuationPortV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;

/** Starsector 设置到存档冻结开局配置的窄适配器。 */
public final class StarsectorCampaignStartSettings {
  private StarsectorCampaignStartSettings() {}

  /** 从当前设置生成仅用于新战役及其首次保存的开局配置。 */
  public static CampaignStartConfigurationV1 loadCurrent() {
    StarsectorMarketRuntimeSettings.InstrumentScopeV1 marketScope =
        StarsectorMarketRuntimeSettings.loadInstrumentScope();
    EconomyCompanyProjectionPolicyV1 companyPolicy =
        StarsectorCompanySettings.loadProjectionPolicy();
    NpcEquityBootstrapValuationPortV1 valuationPort =
        StarsectorCompanySettings.loadBootstrapValuationPolicy();
    NpcEquityBootstrapValuationPortV1.PolicyV1 valuationPolicy = valuationPort.policy();
    Price fallbackPrice = StarsectorCompanySettings.loadBootstrapFallbackPrice();
    return new CampaignStartConfigurationV1(
        StarsectorMarketRuntimeSettings.loadTicksPerDay(),
        StarsectorMarketRuntimeSettings.loadBoardLotSize(),
        StarsectorCompanySettings.loadBootstrapSharesOutstanding(),
        fallbackPrice,
        marketScope.multiInstrumentEnabled(),
        marketScope.maximumInstrumentCount(),
        companyPolicy,
        valuationPolicy.policyVersion(),
        valuationPolicy.minimumMarketCapCredits(),
        valuationPolicy.maximumMarketCapCredits(),
        valuationPolicy.policyHash());
  }

  /**
   * 按存档中的模型版本和参数重建估值策略，并校验规范哈希。
   *
   * @param configuration 存档开局配置
   * @return 已验证估值策略
   * @throws IllegalArgumentException 模型版本不支持或哈希不匹配时抛出
   */
  public static NpcEquityBootstrapValuationPortV1 resolveValuationPolicy(
      CampaignStartConfigurationV1 configuration) {
    Objects.requireNonNull(configuration, "configuration");
    NpcEquityBootstrapValuationPortV1 policy =
        new StarsectorNpcEquityBootstrapValuationPortV1(
            configuration.minimumMarketCapCredits(), configuration.maximumMarketCapCredits());
    if (!policy.policy().policyVersion().equals(configuration.valuationPolicyVersion())) {
      throw new IllegalArgumentException(
          "unsupported valuation policy version: " + configuration.valuationPolicyVersion());
    }
    if (!policy.policy().policyHash().equals(configuration.valuationPolicyHash())) {
      throw new IllegalArgumentException("frozen valuation policy hash mismatch");
    }
    return policy;
  }

  /**
   * 编码随 committed 快照冻结的开局配置。
   *
   * @param configuration 已校验的开局配置
   * @return 字段顺序稳定的 JSON 对象文本
   */
  public static String encodeFrozen(CampaignStartConfigurationV1 configuration) {
    Objects.requireNonNull(configuration, "configuration");
    EconomyCompanyProjectionPolicyV1 policy = configuration.companyProjectionPolicy();
    Map<String, Object> policyFields = new LinkedHashMap<String, Object>();
    policyFields.put("policyVersion", policy.policyVersion());
    List<Object> roles = new ArrayList<Object>();
    for (EconomySectorRoleV1 role : policy.eligibleRoles()) {
      roles.add(role.name());
    }
    policyFields.put("eligibleRoles", roles);
    List<Object> kinds = new ArrayList<Object>();
    for (EconomyIndustryKindV1 kind : policy.eligibleKinds()) {
      kinds.add(kind.name());
    }
    policyFields.put("eligibleKinds", kinds);
    policyFields.put("allowPlayerOwned", Boolean.valueOf(policy.allowPlayerOwned()));
    policyFields.put("allowNonFunctional", Boolean.valueOf(policy.allowNonFunctional()));
    policyFields.put("allowBuilding", Boolean.valueOf(policy.allowBuilding()));
    policyFields.put("allowUpgrading", Boolean.valueOf(policy.allowUpgrading()));
    policyFields.put("policyHash", policy.policyHash());

    Map<String, Object> fields = new LinkedHashMap<String, Object>();
    fields.put("schemaVersion", Integer.valueOf(CampaignStartConfigurationV1.SCHEMA_VERSION));
    fields.put("ticksPerDay", Integer.valueOf(configuration.ticksPerDay()));
    fields.put("boardLotSize", Long.valueOf(configuration.boardLotSize()));
    fields.put(
        "bootstrapSharesOutstandingUnits",
        Long.valueOf(configuration.bootstrapSharesOutstandingUnits()));
    fields.put(
        "bootstrapFallbackPriceRaw", Long.valueOf(configuration.bootstrapFallbackPrice().raw()));
    fields.put("multiInstrumentEnabled", Boolean.valueOf(configuration.multiInstrumentEnabled()));
    fields.put("maximumInstrumentCount", Integer.valueOf(configuration.maximumInstrumentCount()));
    fields.put("companyProjectionPolicy", policyFields);
    fields.put("valuationPolicyVersion", configuration.valuationPolicyVersion());
    fields.put("minimumMarketCapCredits", Long.valueOf(configuration.minimumMarketCapCredits()));
    fields.put("maximumMarketCapCredits", Long.valueOf(configuration.maximumMarketCapCredits()));
    fields.put("valuationPolicyHash", configuration.valuationPolicyHash());
    fields.put("configurationHash", configuration.configurationHash());
    return LiveRuntimeJsonWriteV1.write(fields);
  }

  /**
   * 解码并严格校验 committed 快照中的冻结开局配置。
   *
   * @param source 严格 JSON 对象文本
   * @return 已重建且摘要一致的开局配置
   * @throws IllegalArgumentException JSON 结构、范围或摘要不一致时抛出
   */
  public static CampaignStartConfigurationV1 decodeFrozen(String source) {
    Map<String, Object> root = StrictJson.parseObject(Objects.requireNonNull(source, "source"));
    requireExactKeys(
        root,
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
        "configurationHash");
    Map<String, Object> policy =
        requireObject(root.get("companyProjectionPolicy"), "companyProjectionPolicy");
    requireExactKeys(
        policy,
        "policyVersion",
        "eligibleRoles",
        "eligibleKinds",
        "allowPlayerOwned",
        "allowNonFunctional",
        "allowBuilding",
        "allowUpgrading",
        "policyHash");
    Set<EconomySectorRoleV1> roles = EnumSet.noneOf(EconomySectorRoleV1.class);
    for (String role : requireStringList(policy.get("eligibleRoles"), "eligibleRoles")) {
      roles.add(EconomySectorRoleV1.valueOf(role));
    }
    Set<EconomyIndustryKindV1> kinds = EnumSet.noneOf(EconomyIndustryKindV1.class);
    for (String kind : requireStringList(policy.get("eligibleKinds"), "eligibleKinds")) {
      kinds.add(EconomyIndustryKindV1.valueOf(kind));
    }
    EconomyCompanyProjectionPolicyV1 projectionPolicy =
        new EconomyCompanyProjectionPolicyV1(
            requiredText(policy.get("policyVersion"), "policyVersion"),
            roles,
            kinds,
            requiredBoolean(policy.get("allowPlayerOwned"), "allowPlayerOwned"),
            requiredBoolean(policy.get("allowNonFunctional"), "allowNonFunctional"),
            requiredBoolean(policy.get("allowBuilding"), "allowBuilding"),
            requiredBoolean(policy.get("allowUpgrading"), "allowUpgrading"),
            requiredText(policy.get("policyHash"), "policyHash"));
    if (requiredLong(root.get("schemaVersion"), "schemaVersion")
        != CampaignStartConfigurationV1.SCHEMA_VERSION) {
      throw new IllegalArgumentException("unsupported campaign start configuration schema");
    }
    CampaignStartConfigurationV1 configuration =
        new CampaignStartConfigurationV1(
            Math.toIntExact(requiredLong(root.get("ticksPerDay"), "ticksPerDay")),
            requiredLong(root.get("boardLotSize"), "boardLotSize"),
            requiredLong(
                root.get("bootstrapSharesOutstandingUnits"), "bootstrapSharesOutstandingUnits"),
            Price.ofRaw(
                requiredLong(root.get("bootstrapFallbackPriceRaw"), "bootstrapFallbackPriceRaw")),
            requiredBoolean(root.get("multiInstrumentEnabled"), "multiInstrumentEnabled"),
            Math.toIntExact(
                requiredLong(root.get("maximumInstrumentCount"), "maximumInstrumentCount")),
            projectionPolicy,
            requiredText(root.get("valuationPolicyVersion"), "valuationPolicyVersion"),
            requiredLong(root.get("minimumMarketCapCredits"), "minimumMarketCapCredits"),
            requiredLong(root.get("maximumMarketCapCredits"), "maximumMarketCapCredits"),
            requiredText(root.get("valuationPolicyHash"), "valuationPolicyHash"));
    String storedHash = requiredText(root.get("configurationHash"), "configurationHash");
    if (!storedHash.equals(configuration.configurationHash())) {
      throw new IllegalArgumentException("campaign start configuration hash mismatch");
    }
    return configuration;
  }

  private static void requireExactKeys(Map<String, Object> value, String... expected) {
    if (value.size() != expected.length) {
      throw new IllegalArgumentException("unexpected campaign start configuration fields");
    }
    for (String key : expected) {
      if (!value.containsKey(key)) {
        throw new IllegalArgumentException("campaign start configuration is missing " + key);
      }
    }
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> requireObject(Object value, String field) {
    if (!(value instanceof Map)) {
      throw new IllegalArgumentException(field + " must be an object");
    }
    return (Map<String, Object>) value;
  }

  private static long requiredLong(Object value, String field) {
    if (!(value instanceof Long)) {
      throw new IllegalArgumentException(field + " must be an integer");
    }
    return ((Long) value).longValue();
  }

  private static boolean requiredBoolean(Object value, String field) {
    if (!(value instanceof Boolean)) {
      throw new IllegalArgumentException(field + " must be a boolean");
    }
    return ((Boolean) value).booleanValue();
  }

  private static String requiredText(Object value, String field) {
    if (!(value instanceof String) || ((String) value).isEmpty()) {
      throw new IllegalArgumentException(field + " must be a non-empty string");
    }
    return (String) value;
  }

  private static List<String> requireStringList(Object value, String field) {
    if (!(value instanceof List)) {
      throw new IllegalArgumentException(field + " must be an array");
    }
    List<String> result = new ArrayList<String>();
    for (Object item : (List<?>) value) {
      if (!(item instanceof String)) {
        throw new IllegalArgumentException(field + " entries must be strings");
      }
      result.add((String) item);
    }
    return result;
  }
}
