/*
 * 职责：把合并设置 JSON 转发给无状态 Rust ABI129，并严格投影玩家运行时策略 DTO。
 * 边界：只选择操作名、序列化请求、校验协议字段并构造既有 DTO，不选择默认值或校验业务范围。
 * 失败语义：Rust 拒绝、协议字段非规范或 DTO 构造失败时 fail-closed，禁止回退到 Java 默认策略。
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
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.order.OrderCapacityPolicyV1;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.runtime.NpcEquityBootstrapValuationPolicyV1;
import org.sectorbourse.contracts.runtime.TerminalTradingSettingsV1;
import org.sectorbourse.modules.index.ProductIndexDefinitionPolicyV1;

/** 玩家运行时设置策略的 Rust ABI129 投影器。 */
public final class StarsectorPlayerSettingsPolicyProjectionV1 {
  static final String OPERATION_MARKET_RUNTIME = "MARKET_RUNTIME";
  static final String OPERATION_COMPANY = "COMPANY";
  static final String OPERATION_ORDER = "ORDER";
  static final String OPERATION_PRODUCT_INDEX = "PRODUCT_INDEX";
  static final String OPERATION_TERMINAL_TRADING = "TERMINAL_TRADING";
  static final String OPERATION_COMMODITY_CONTRACT = "COMMODITY_CONTRACT";
  static final String OPERATION_COMPANY_DISPLAY_NAME_OVERRIDES = "COMPANY_DISPLAY_NAME_OVERRIDES";
  static final String OPERATION_COMPANY_CATALOG_OVERRIDES = "COMPANY_CATALOG_OVERRIDES";
  static final String OPERATION_STOCK_ONLY_PRODUCT_SCOPE = "STOCK_ONLY_PRODUCT_SCOPE";

  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> ROOT_FIELDS =
      fields("schemaVersion", "status", "operation", "result", "warnings", "diagnosticCode");
  private static final Set<String> MARKET_RUNTIME_FIELDS =
      fields(
          "multiInstrumentEnabled",
          "maximumInstrumentCount",
          "synchronizedClockRequired",
          "dynamicInstrumentRegistrationEnabled",
          "ticksPerDay",
          "maximumCatchUpTicksPerFrame",
          "boardLotSize");
  private static final Set<String> COMPANY_FIELDS =
      fields(
          "projectionPolicy",
          "bootstrapSharesOutstandingUnits",
          "valuationPolicy",
          "bootstrapFallbackPriceRaw");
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
  private static final Set<String> ORDER_FIELDS = fields("reservationPolicy", "capacityPolicy");
  private static final Set<String> RESERVATION_POLICY_FIELDS =
      fields(
          "policyId",
          "priceBufferBpsMinorUnits",
          "impactBufferBpsMinorUnits",
          "feeRateBpsMinorUnits",
          "minimumFeeMinorUnits",
          "policyHash");
  private static final Set<String> CAPACITY_POLICY_FIELDS =
      fields("policyId", "maximumActiveOrdersPerAccount");
  private static final Set<String> PRODUCT_INDEX_FIELDS =
      fields(
          "compositeEnabled",
          "industryEnabled",
          "factionReadOnlyEnabled",
          "minimumGroupComponents",
          "maximumIndustryIndices",
          "maximumFactionIndices");
  private static final Set<String> TERMINAL_TRADING_FIELDS =
      fields(
          "walletDepositCredits",
          "walletWithdrawalCredits",
          "primaryOrderQuantity",
          "secondaryOrderQuantity",
          "marginLongEnabled",
          "shortSellingEnabled",
          "maximumMarginLeverageHalfUnits",
          "defaultTimeInForce",
          "stopTriggerDiscountMinorUnits",
          "stopProtectionMinorUnits");
  private static final Set<String> COMMODITY_CONTRACT_FIELDS = fields("enabled", "policyJson");
  private static final Set<String> COMMODITY_POLICY_JSON_FIELDS =
      fields(
          "policyId",
          "cycleGameDays",
          "settlementWindowGameDays",
          "multiplierUnits",
          "marginPolicyId");
  private static final Set<String> DISPLAY_NAME_FIELDS = fields("chinese", "english");
  private static final Set<String> CATALOG_OVERRIDE_FIELDS = fields("overrides");
  private static final Set<String> STOCK_ONLY_PRODUCT_SCOPE_FIELDS = fields("stockOnlyMode");

  public static final StarsectorPlayerSettingsPolicyProjectionV1 INSTANCE =
      new StarsectorPlayerSettingsPolicyProjectionV1(
          SectorBourseNativeBridge::resolvePlayerSettingsPolicy);

  private final UnaryOperator<String> nativeCall;

  /** 使用显式原生调用端口创建投影器，供生产桥接和离线协议测试复用。 */
  public StarsectorPlayerSettingsPolicyProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  /** 归一市场运行时设置。 */
  public MarketRuntimePolicyV1 resolveMarketRuntime(String mergedSettingsJson) {
    ResolvedResponseV1 response = resolve(OPERATION_MARKET_RUNTIME, mergedSettingsJson);
    Map<String, Object> result = response.requireResult(MARKET_RUNTIME_FIELDS, "market runtime");
    return new MarketRuntimePolicyV1(
        requireBoolean(result.get("multiInstrumentEnabled"), "multiInstrumentEnabled"),
        requireInt(result.get("maximumInstrumentCount"), "maximumInstrumentCount", 1, 256),
        requireBoolean(result.get("synchronizedClockRequired"), "synchronizedClockRequired"),
        requireBoolean(
            result.get("dynamicInstrumentRegistrationEnabled"),
            "dynamicInstrumentRegistrationEnabled"),
        requireInt(result.get("ticksPerDay"), "ticksPerDay", 1, 4096),
        requireInt(result.get("maximumCatchUpTicksPerFrame"), "maximumCatchUpTicksPerFrame", 1, 32),
        requireLong(result.get("boardLotSize"), "boardLotSize", 1L, 1_000_000L),
        response.warnings);
  }

  /** 归一公司投影、bootstrap 股本、估值政策和回退价格设置。 */
  public CompanyPolicyV1 resolveCompany(String mergedSettingsJson) {
    ResolvedResponseV1 response = resolve(OPERATION_COMPANY, mergedSettingsJson);
    Map<String, Object> result = response.requireResult(COMPANY_FIELDS, "company");
    Map<String, Object> projection = requireMap(result.get("projectionPolicy"), "projectionPolicy");
    requireExactFields(projection, PROJECTION_POLICY_FIELDS, "projectionPolicy");
    EnumSet<EconomySectorRoleV1> roles =
        requireEnumSet(projection.get("eligibleRoles"), EconomySectorRoleV1.class, "eligibleRoles");
    EnumSet<EconomyIndustryKindV1> kinds =
        requireEnumSet(
            projection.get("eligibleKinds"), EconomyIndustryKindV1.class, "eligibleKinds");
    EconomyCompanyProjectionPolicyV1 projectionPolicy =
        construct(
            "projectionPolicy",
            () ->
                new EconomyCompanyProjectionPolicyV1(
                    requireText(projection.get("policyVersion"), "policyVersion"),
                    roles,
                    kinds,
                    requireBoolean(projection.get("allowPlayerOwned"), "allowPlayerOwned"),
                    requireBoolean(projection.get("allowNonFunctional"), "allowNonFunctional"),
                    requireBoolean(projection.get("allowBuilding"), "allowBuilding"),
                    requireBoolean(projection.get("allowUpgrading"), "allowUpgrading"),
                    requireSha256(projection.get("policyHash"), "policyHash")));

    Map<String, Object> valuation = requireMap(result.get("valuationPolicy"), "valuationPolicy");
    requireExactFields(valuation, VALUATION_POLICY_FIELDS, "valuationPolicy");
    NpcEquityBootstrapValuationPolicyV1 valuationPolicy =
        construct(
            "valuationPolicy",
            () ->
                new NpcEquityBootstrapValuationPolicyV1(
                    requireText(valuation.get("policyVersion"), "policyVersion"),
                    requireLong(
                        valuation.get("minimumMarketCapCredits"),
                        "minimumMarketCapCredits",
                        Long.MIN_VALUE,
                        Long.MAX_VALUE),
                    requireLong(
                        valuation.get("maximumMarketCapCredits"),
                        "maximumMarketCapCredits",
                        Long.MIN_VALUE,
                        Long.MAX_VALUE),
                    requireSha256(valuation.get("policyHash"), "policyHash")));
    Price fallbackPrice =
        construct(
            "bootstrapFallbackPriceRaw",
            () ->
                Price.ofRaw(
                    requireLong(
                        result.get("bootstrapFallbackPriceRaw"),
                        "bootstrapFallbackPriceRaw",
                        1L,
                        Long.MAX_VALUE)));
    return new CompanyPolicyV1(
        projectionPolicy,
        requireLong(
            result.get("bootstrapSharesOutstandingUnits"),
            "bootstrapSharesOutstandingUnits",
            1L,
            Long.MAX_VALUE),
        valuationPolicy,
        fallbackPrice,
        response.warnings);
  }

  /** 归一现金订单预占和活跃订单容量设置。 */
  public OrderPolicyV1 resolveOrder(String mergedSettingsJson) {
    ResolvedResponseV1 response = resolve(OPERATION_ORDER, mergedSettingsJson);
    Map<String, Object> result = response.requireResult(ORDER_FIELDS, "order");
    Map<String, Object> reservation =
        requireMap(result.get("reservationPolicy"), "reservationPolicy");
    requireExactFields(reservation, RESERVATION_POLICY_FIELDS, "reservationPolicy");
    OrderReservationPolicyV1 reservationPolicy =
        construct(
            "reservationPolicy",
            () ->
                new OrderReservationPolicyV1(
                    requireText(reservation.get("policyId"), "policyId"),
                    RateBps.ofMinorUnits(
                        requireLong(
                            reservation.get("priceBufferBpsMinorUnits"),
                            "priceBufferBpsMinorUnits",
                            RateBps.MIN_MINOR_UNITS,
                            RateBps.MAX_MINOR_UNITS)),
                    RateBps.ofMinorUnits(
                        requireLong(
                            reservation.get("impactBufferBpsMinorUnits"),
                            "impactBufferBpsMinorUnits",
                            RateBps.MIN_MINOR_UNITS,
                            RateBps.MAX_MINOR_UNITS)),
                    RateBps.ofMinorUnits(
                        requireLong(
                            reservation.get("feeRateBpsMinorUnits"),
                            "feeRateBpsMinorUnits",
                            RateBps.MIN_MINOR_UNITS,
                            RateBps.MAX_MINOR_UNITS)),
                    Money.ofMinorUnits(
                        requireLong(
                            reservation.get("minimumFeeMinorUnits"),
                            "minimumFeeMinorUnits",
                            0L,
                            Long.MAX_VALUE))));
    if (!reservationPolicy
        .policyHash()
        .equals(requireSha256(reservation.get("policyHash"), "policyHash"))) {
      throw new IllegalStateException("reservation policy hash does not match Java projection");
    }

    Map<String, Object> capacity = requireMap(result.get("capacityPolicy"), "capacityPolicy");
    requireExactFields(capacity, CAPACITY_POLICY_FIELDS, "capacityPolicy");
    OrderCapacityPolicyV1 capacityPolicy =
        construct(
            "capacityPolicy",
            () ->
                new OrderCapacityPolicyV1(
                    requireText(capacity.get("policyId"), "policyId"),
                    requireInt(
                        capacity.get("maximumActiveOrdersPerAccount"),
                        "maximumActiveOrdersPerAccount",
                        1,
                        OrderCapacityPolicyV1.MAX_SUPPORTED_ACTIVE_ORDERS)));
    return new OrderPolicyV1(reservationPolicy, capacityPolicy, response.warnings);
  }

  /** 归一产品指数功能开关和软预算设置。 */
  public ProductIndexPolicyV1 resolveProductIndex(String mergedSettingsJson) {
    ResolvedResponseV1 response = resolve(OPERATION_PRODUCT_INDEX, mergedSettingsJson);
    Map<String, Object> result = response.requireResult(PRODUCT_INDEX_FIELDS, "product index");
    ProductIndexDefinitionPolicyV1 policy =
        construct(
            "productIndex",
            () ->
                new ProductIndexDefinitionPolicyV1(
                    requireBoolean(result.get("compositeEnabled"), "compositeEnabled"),
                    requireBoolean(result.get("industryEnabled"), "industryEnabled"),
                    requireBoolean(result.get("factionReadOnlyEnabled"), "factionReadOnlyEnabled"),
                    requireInt(
                        result.get("minimumGroupComponents"), "minimumGroupComponents", 1, 32),
                    requireInt(
                        result.get("maximumIndustryIndices"), "maximumIndustryIndices", 0, 32),
                    requireInt(
                        result.get("maximumFactionIndices"), "maximumFactionIndices", 0, 32)));
    return new ProductIndexPolicyV1(policy, response.warnings);
  }

  /** 归一终端默认交易设置。 */
  public TerminalTradingPolicyV1 resolveTerminalTrading(String mergedSettingsJson) {
    ResolvedResponseV1 response = resolve(OPERATION_TERMINAL_TRADING, mergedSettingsJson);
    Map<String, Object> result =
        response.requireResult(TERMINAL_TRADING_FIELDS, "terminal trading");
    TerminalTradingSettingsV1 settings =
        construct(
            "terminalTrading",
            () ->
                new TerminalTradingSettingsV1(
                    requireLong(
                        result.get("walletDepositCredits"),
                        "walletDepositCredits",
                        1L,
                        Money.MAX_WHOLE_CREDITS),
                    requireLong(
                        result.get("walletWithdrawalCredits"),
                        "walletWithdrawalCredits",
                        1L,
                        Money.MAX_WHOLE_CREDITS),
                    requireLong(
                        result.get("primaryOrderQuantity"),
                        "primaryOrderQuantity",
                        1L,
                        TerminalTradingSettingsV1.MAX_ORDER_QUANTITY),
                    requireLong(
                        result.get("secondaryOrderQuantity"),
                        "secondaryOrderQuantity",
                        1L,
                        TerminalTradingSettingsV1.MAX_ORDER_QUANTITY),
                    requireBoolean(result.get("marginLongEnabled"), "marginLongEnabled"),
                    requireBoolean(result.get("shortSellingEnabled"), "shortSellingEnabled"),
                    requireInt(
                        result.get("maximumMarginLeverageHalfUnits"),
                        "maximumMarginLeverageHalfUnits",
                        MarginLeverageV1.MIN_HALF_UNITS,
                        MarginLeverageV1.MAX_HALF_UNITS),
                    parseTimeInForce(
                        requireText(result.get("defaultTimeInForce"), "defaultTimeInForce")),
                    RateBps.ofMinorUnits(
                        requireLong(
                            result.get("stopTriggerDiscountMinorUnits"),
                            "stopTriggerDiscountMinorUnits",
                            RateBps.MIN_MINOR_UNITS,
                            RateBps.MAX_MINOR_UNITS)),
                    RateBps.ofMinorUnits(
                        requireLong(
                            result.get("stopProtectionMinorUnits"),
                            "stopProtectionMinorUnits",
                            RateBps.MIN_MINOR_UNITS,
                            RateBps.MAX_MINOR_UNITS))));
    return new TerminalTradingPolicyV1(settings, response.warnings);
  }

  /** 归一商品合约开关和策略 JSON。 */
  public CommodityContractPolicyV1 resolveCommodityContract(String mergedSettingsJson) {
    ResolvedResponseV1 response = resolve(OPERATION_COMMODITY_CONTRACT, mergedSettingsJson);
    Map<String, Object> result =
        response.requireResult(COMMODITY_CONTRACT_FIELDS, "commodity contract");
    boolean enabled = requireBoolean(result.get("enabled"), "enabled");
    String policyJson = requireText(result.get("policyJson"), "policyJson");
    Map<String, Object> policy = parseObject(policyJson, "commodity policy");
    requireExactFields(policy, COMMODITY_POLICY_JSON_FIELDS, "commodity policy");
    requireText(policy.get("policyId"), "policyId");
    requireLong(policy.get("cycleGameDays"), "cycleGameDays", 1L, Long.MAX_VALUE);
    requireLong(
        policy.get("settlementWindowGameDays"), "settlementWindowGameDays", 1L, Long.MAX_VALUE);
    requireLong(policy.get("multiplierUnits"), "multiplierUnits", 1L, Long.MAX_VALUE);
    requireText(policy.get("marginPolicyId"), "marginPolicyId");
    return new CommodityContractPolicyV1(enabled, policyJson, response.warnings);
  }

  /** 解析中英文公司显示名覆盖表。 */
  public CompanyDisplayNamePolicyV1 resolveCompanyDisplayNames(String mergedSettingsJson) {
    ResolvedResponseV1 response =
        resolve(OPERATION_COMPANY_DISPLAY_NAME_OVERRIDES, mergedSettingsJson);
    Map<String, Object> result =
        response.requireResult(DISPLAY_NAME_FIELDS, "company display names");
    return new CompanyDisplayNamePolicyV1(
        requireStringMap(result.get("chinese"), "chinese"),
        requireStringMap(result.get("english"), "english"));
  }

  /** 解析五个内置玩家公司目录名称覆盖。 */
  public CompanyCatalogOverridesPolicyV1 resolveCompanyCatalogOverrides(String mergedSettingsJson) {
    ResolvedResponseV1 response = resolve(OPERATION_COMPANY_CATALOG_OVERRIDES, mergedSettingsJson);
    Map<String, Object> result =
        response.requireResult(CATALOG_OVERRIDE_FIELDS, "company catalog overrides");
    return new CompanyCatalogOverridesPolicyV1(
        requireStringMap(result.get("overrides"), "overrides"), response.warnings);
  }

  /** 解析股票优先产品范围开关。 */
  public boolean resolveStockOnlyProductScope(String mergedSettingsJson) {
    ResolvedResponseV1 response = resolve(OPERATION_STOCK_ONLY_PRODUCT_SCOPE, mergedSettingsJson);
    Map<String, Object> result =
        response.requireResult(STOCK_ONLY_PRODUCT_SCOPE_FIELDS, "stock-only product scope");
    return requireBoolean(result.get("stockOnlyMode"), "stockOnlyMode");
  }

  private ResolvedResponseV1 resolve(String operation, String mergedSettingsJson) {
    Objects.requireNonNull(mergedSettingsJson, "mergedSettingsJson");
    String request =
        "{\"operation\":\"" + operation + "\",\"settings\":" + mergedSettingsJson + "}";
    String response;
    try {
      response = nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("player settings native call failed", failure);
    }
    Map<String, Object> root = parseObject(response, "player settings response");
    requireExactFields(root, ROOT_FIELDS, "response");
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("player settings schema is unsupported");
    }
    Object status = root.get("status");
    Object operationValue = root.get("operation");
    Object resultValue = root.get("result");
    Object warningsValue = root.get("warnings");
    Object diagnosticValue = root.get("diagnosticCode");
    if (!(warningsValue instanceof List)) {
      throw new IllegalStateException("player settings warnings are invalid");
    }
    List<String> warnings = requireStringList(warningsValue, "warnings");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnosticValue instanceof String)
          || ((String) diagnosticValue).trim().isEmpty()
          || operationValue != null
          || resultValue != null
          || !warnings.isEmpty()) {
        throw new IllegalStateException("player settings failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnosticValue);
    }
    if (!"RESOLVED".equals(status)
        || diagnosticValue != null
        || !operation.equals(operationValue)
        || !(resultValue instanceof Map)) {
      throw new IllegalStateException("player settings success payload is inconsistent");
    }
    return new ResolvedResponseV1(requireMap(resultValue, "result"), warnings);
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

  private static Set<String> fields(String... names) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(names)));
  }

  private static void requireExactFields(
      Map<String, Object> value, Set<String> expected, String label) {
    if (!value.keySet().equals(expected)) {
      throw new IllegalStateException(label + " fields are not canonical");
    }
  }

  private static Map<String, Object> requireMap(Object value, String label) {
    if (!(value instanceof Map)) {
      throw new IllegalStateException(label + " is not an object");
    }
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
      if (!(entry.getKey() instanceof String)) {
        throw new IllegalStateException(label + " has a non-string field");
      }
      result.put((String) entry.getKey(), entry.getValue());
    }
    return result;
  }

  private static boolean requireBoolean(Object value, String label) {
    if (!(value instanceof Boolean)) {
      throw new IllegalStateException(label + " must be a boolean");
    }
    return ((Boolean) value).booleanValue();
  }

  private static long requireLong(Object value, String label, long minimum, long maximum) {
    if (!(value instanceof Long)) {
      throw new IllegalStateException(label + " must be an integer");
    }
    long parsed = ((Long) value).longValue();
    if (parsed < minimum || parsed > maximum) {
      throw new IllegalStateException(label + " is out of range");
    }
    return parsed;
  }

  private static int requireInt(Object value, String label, int minimum, int maximum) {
    long parsed = requireLong(value, label, minimum, maximum);
    return Math.toIntExact(parsed);
  }

  private static String requireText(Object value, String label) {
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException(label + " must be a non-empty string");
    }
    return (String) value;
  }

  private static String requireSha256(Object value, String label) {
    String text = requireText(value, label);
    if (!text.matches("[0-9a-f]{64}")) {
      throw new IllegalStateException(label + " must be a lower-case SHA-256 hash");
    }
    return text;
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

  private static Map<String, String> requireStringMap(Object value, String label) {
    if (!(value instanceof Map)) {
      throw new IllegalStateException(label + " must be an object");
    }
    Map<String, String> result = new LinkedHashMap<String, String>();
    for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
      String key = requireText(entry.getKey(), label + " key");
      String text = requireText(entry.getValue(), label + " value");
      if (result.put(key, text) != null) {
        throw new IllegalStateException(label + " contains a duplicate key");
      }
    }
    return Collections.unmodifiableMap(result);
  }

  private static <E extends Enum<E>> EnumSet<E> requireEnumSet(
      Object value, Class<E> type, String label) {
    List<String> items = requireStringList(value, label);
    if (items.isEmpty()) {
      throw new IllegalStateException(label + " must not be empty");
    }
    EnumSet<E> result = EnumSet.noneOf(type);
    for (String item : items) {
      try {
        if (!result.add(Enum.valueOf(type, item))) {
          throw new IllegalStateException(label + " contains a duplicate value");
        }
      } catch (IllegalArgumentException failure) {
        throw new IllegalStateException(label + " contains an unknown value", failure);
      }
    }
    return result;
  }

  private static TimeInForce parseTimeInForce(String value) {
    try {
      return TimeInForce.valueOf(value);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("player settings time in force is unknown", failure);
    }
  }

  private static <T> T construct(String label, Factory<T> factory) {
    try {
      return factory.create();
    } catch (IllegalArgumentException | NullPointerException failure) {
      throw new IllegalStateException("player settings " + label + " is invalid", failure);
    }
  }

  private interface Factory<T> {
    T create();
  }

  private static final class ResolvedResponseV1 {
    private final Map<String, Object> result;
    private final List<String> warnings;

    private ResolvedResponseV1(Map<String, Object> result, List<String> warnings) {
      this.result = result;
      this.warnings = warnings;
    }

    private Map<String, Object> requireResult(Set<String> expected, String label) {
      requireExactFields(result, expected, label);
      return result;
    }
  }

  /** 市场运行时与追赶节奏设置。 */
  public static final class MarketRuntimePolicyV1 {
    private final boolean multiInstrumentEnabled;
    private final int maximumInstrumentCount;
    private final boolean synchronizedClockRequired;
    private final boolean dynamicInstrumentRegistrationEnabled;
    private final int ticksPerDay;
    private final int maximumCatchUpTicksPerFrame;
    private final long boardLotSize;
    private final List<String> warnings;

    private MarketRuntimePolicyV1(
        boolean multiInstrumentEnabled,
        int maximumInstrumentCount,
        boolean synchronizedClockRequired,
        boolean dynamicInstrumentRegistrationEnabled,
        int ticksPerDay,
        int maximumCatchUpTicksPerFrame,
        long boardLotSize,
        List<String> warnings) {
      this.multiInstrumentEnabled = multiInstrumentEnabled;
      this.maximumInstrumentCount = maximumInstrumentCount;
      this.synchronizedClockRequired = synchronizedClockRequired;
      this.dynamicInstrumentRegistrationEnabled = dynamicInstrumentRegistrationEnabled;
      this.ticksPerDay = ticksPerDay;
      this.maximumCatchUpTicksPerFrame = maximumCatchUpTicksPerFrame;
      this.boardLotSize = boardLotSize;
      this.warnings = warnings;
    }

    public boolean multiInstrumentEnabled() {
      return multiInstrumentEnabled;
    }

    public int maximumInstrumentCount() {
      return maximumInstrumentCount;
    }

    public boolean synchronizedClockRequired() {
      return synchronizedClockRequired;
    }

    public boolean dynamicInstrumentRegistrationEnabled() {
      return dynamicInstrumentRegistrationEnabled;
    }

    public int ticksPerDay() {
      return ticksPerDay;
    }

    public int maximumCatchUpTicksPerFrame() {
      return maximumCatchUpTicksPerFrame;
    }

    public long boardLotSize() {
      return boardLotSize;
    }

    public List<String> warnings() {
      return warnings;
    }
  }

  /** 公司投影、bootstrap 股本、估值政策与回退价格。 */
  public static final class CompanyPolicyV1 {
    private final EconomyCompanyProjectionPolicyV1 projectionPolicy;
    private final long bootstrapSharesOutstandingUnits;
    private final NpcEquityBootstrapValuationPolicyV1 valuationPolicy;
    private final Price bootstrapFallbackPrice;
    private final List<String> warnings;

    private CompanyPolicyV1(
        EconomyCompanyProjectionPolicyV1 projectionPolicy,
        long bootstrapSharesOutstandingUnits,
        NpcEquityBootstrapValuationPolicyV1 valuationPolicy,
        Price bootstrapFallbackPrice,
        List<String> warnings) {
      this.projectionPolicy = projectionPolicy;
      this.bootstrapSharesOutstandingUnits = bootstrapSharesOutstandingUnits;
      this.valuationPolicy = valuationPolicy;
      this.bootstrapFallbackPrice = bootstrapFallbackPrice;
      this.warnings = warnings;
    }

    public EconomyCompanyProjectionPolicyV1 projectionPolicy() {
      return projectionPolicy;
    }

    public long bootstrapSharesOutstandingUnits() {
      return bootstrapSharesOutstandingUnits;
    }

    public NpcEquityBootstrapValuationPolicyV1 valuationPolicy() {
      return valuationPolicy;
    }

    public Price bootstrapFallbackPrice() {
      return bootstrapFallbackPrice;
    }

    public List<String> warnings() {
      return warnings;
    }
  }

  /** 现金订单预占策略与活跃订单容量策略。 */
  public static final class OrderPolicyV1 {
    private final OrderReservationPolicyV1 reservationPolicy;
    private final OrderCapacityPolicyV1 capacityPolicy;
    private final List<String> warnings;

    private OrderPolicyV1(
        OrderReservationPolicyV1 reservationPolicy,
        OrderCapacityPolicyV1 capacityPolicy,
        List<String> warnings) {
      this.reservationPolicy = reservationPolicy;
      this.capacityPolicy = capacityPolicy;
      this.warnings = warnings;
    }

    public OrderReservationPolicyV1 reservationPolicy() {
      return reservationPolicy;
    }

    public OrderCapacityPolicyV1 capacityPolicy() {
      return capacityPolicy;
    }

    public List<String> warnings() {
      return warnings;
    }
  }

  /** 产品指数功能开关与软预算。 */
  public static final class ProductIndexPolicyV1 {
    private final ProductIndexDefinitionPolicyV1 policy;
    private final List<String> warnings;

    private ProductIndexPolicyV1(ProductIndexDefinitionPolicyV1 policy, List<String> warnings) {
      this.policy = policy;
      this.warnings = warnings;
    }

    public ProductIndexDefinitionPolicyV1 policy() {
      return policy;
    }

    public List<String> warnings() {
      return warnings;
    }
  }

  /** 终端默认交易设置。 */
  public static final class TerminalTradingPolicyV1 {
    private final TerminalTradingSettingsV1 settings;
    private final List<String> warnings;

    private TerminalTradingPolicyV1(TerminalTradingSettingsV1 settings, List<String> warnings) {
      this.settings = settings;
      this.warnings = warnings;
    }

    public TerminalTradingSettingsV1 settings() {
      return settings;
    }

    public List<String> warnings() {
      return warnings;
    }
  }

  /** 商品合约开关与规范策略 JSON。 */
  public static final class CommodityContractPolicyV1 {
    private final boolean enabled;
    private final String policyJson;
    private final List<String> warnings;

    private CommodityContractPolicyV1(boolean enabled, String policyJson, List<String> warnings) {
      this.enabled = enabled;
      this.policyJson = policyJson;
      this.warnings = warnings;
    }

    public boolean enabled() {
      return enabled;
    }

    public String policyJson() {
      return policyJson;
    }

    public List<String> warnings() {
      return warnings;
    }
  }

  /** 已校验的中英文公司显示名覆盖表。 */
  public static final class CompanyDisplayNamePolicyV1 {
    private final Map<String, String> chinese;
    private final Map<String, String> english;

    private CompanyDisplayNamePolicyV1(Map<String, String> chinese, Map<String, String> english) {
      this.chinese = chinese;
      this.english = english;
    }

    public Map<String, String> chinese() {
      return chinese;
    }

    public Map<String, String> english() {
      return english;
    }
  }

  /** 五个内置玩家公司的目录显示名覆盖。 */
  public static final class CompanyCatalogOverridesPolicyV1 {
    private final Map<String, String> overrides;
    private final List<String> warnings;

    private CompanyCatalogOverridesPolicyV1(Map<String, String> overrides, List<String> warnings) {
      this.overrides = overrides;
      this.warnings = warnings;
    }

    public Map<String, String> overrides() {
      return overrides;
    }

    public List<String> warnings() {
      return warnings;
    }
  }
}
