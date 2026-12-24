/*
 * 职责：把合并设置 JSON 转发给无状态 Rust ABI129，并严格投影玩家运行时策略 DTO。
 * 边界：只选择操作名、序列化请求、校验协议字段并构造既有 DTO，不选择默认值或校验业务范围。
 * 失败语义：Rust 拒绝、协议字段非规范或 DTO 构造失败时 fail-closed，禁止回退到 Java 默认策略。
 */
package org.sectorbourse.adapters.starsector.settings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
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
import org.sectorbourse.contracts.runtime.TerminalTradingSettingsV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbCommodityContractPolicyResultV1T;
import sxb.protocol.SxbCommodityContractSettingsInputV1T;
import sxb.protocol.SxbCompanyCatalogOverridesPolicyResultV1T;
import sxb.protocol.SxbCompanyDisplayNamesPolicyResultV1T;
import sxb.protocol.SxbCompanyNamesSettingsInputV1T;
import sxb.protocol.SxbCompanyPolicyResultV1T;
import sxb.protocol.SxbCompanyProjectionPolicyResultV1T;
import sxb.protocol.SxbCompanySettingsInputV1T;
import sxb.protocol.SxbCompanyValuationPolicyResultV1T;
import sxb.protocol.SxbHandleCommodityContractPolicyDtoV1T;
import sxb.protocol.SxbMarketRuntimePolicyResultV1T;
import sxb.protocol.SxbMarketSettingsInputV1T;
import sxb.protocol.SxbMergedPlayerSettingsInputV1T;
import sxb.protocol.SxbNpcEquityBootstrapPlanValuationPolicyViewV1T;
import sxb.protocol.SxbOp129ResolvePlayerSettingsPolicyRequestV1T;
import sxb.protocol.SxbOrderCapacityPolicyResultV1T;
import sxb.protocol.SxbOrderPolicyResultV1T;
import sxb.protocol.SxbOrderReservationPolicyResultV1T;
import sxb.protocol.SxbOrderSettingsInputV1T;
import sxb.protocol.SxbPlayerSettingsEnvelopeResultV1T;
import sxb.protocol.SxbPlayerSettingsOperationV1;
import sxb.protocol.SxbPlayerSettingsResultUnion;
import sxb.protocol.SxbPlayerSettingsResultUnionUnion;
import sxb.protocol.SxbProductIndexPolicyResultV1T;
import sxb.protocol.SxbProductIndexSettingsInputV1T;
import sxb.protocol.SxbProductsSettingsInputV1T;
import sxb.protocol.SxbStockOnlyPolicyResultV1T;
import sxb.protocol.SxbStringMapEntryV1T;
import sxb.protocol.SxbTerminalTradingPolicyResultV1T;
import sxb.protocol.SxbTerminalTradingSettingsInputV1T;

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

  @FunctionalInterface
  interface Delivery {
    ResponseEnvelopeV1T invoke(SxbOp129ResolvePlayerSettingsPolicyRequestV1T request);
  }

  public static final StarsectorPlayerSettingsPolicyProjectionV1 INSTANCE =
      new StarsectorPlayerSettingsPolicyProjectionV1(
          request ->
              LiveRuntimeTypedInvocationV1.invoke(
                  LiveOperation.RESOLVE_PLAYER_SETTINGS_POLICY,
                  request,
                  LiveRuntimeOperationContextV1.Origin.LOAD,
                  "player-settings:" + request.getOperation()));

  private final Delivery delivery;

  /** 使用显式 typed 调用端口创建投影器，供生产桥接和离线协议测试复用。 */
  public StarsectorPlayerSettingsPolicyProjectionV1(Delivery delivery) {
    this.delivery = Objects.requireNonNull(delivery, "delivery");
  }

  /** 归一市场运行时设置。 */
  public MarketRuntimePolicyV1 resolveMarketRuntime(String mergedSettingsJson) {
    ResolvedResponseV1 response = resolve(OPERATION_MARKET_RUNTIME, mergedSettingsJson);
    SxbMarketRuntimePolicyResultV1T result = response.requireMarketRuntime();
    return new MarketRuntimePolicyV1(
        result.getMultiInstrumentEnabled(),
        checkedInt(result.getMaximumInstrumentCount(), "maximumInstrumentCount", 1, 256),
        result.getSynchronizedClockRequired(),
        result.getDynamicInstrumentRegistrationEnabled(),
        checkedInt(result.getTicksPerDay(), "ticksPerDay", 1, 4096),
        checkedInt(result.getMaximumCatchUpTicksPerFrame(), "maximumCatchUpTicksPerFrame", 1, 32),
        checkedLong(result.getBoardLotSize(), "boardLotSize", 1L, 1_000_000L),
        response.warnings);
  }

  /** 归一公司投影、bootstrap 股本、估值政策和回退价格设置。 */
  public CompanyPolicyV1 resolveCompany(String mergedSettingsJson) {
    ResolvedResponseV1 response = resolve(OPERATION_COMPANY, mergedSettingsJson);
    SxbCompanyPolicyResultV1T result = response.requireCompany();
    SxbCompanyProjectionPolicyResultV1T projection = result.getProjectionPolicy();
    SxbCompanyValuationPolicyResultV1T valuation = result.getValuationPolicy();
    if (projection == null || valuation == null) {
      throw new IllegalStateException("player settings company payload is incomplete");
    }
    EnumSet<EconomySectorRoleV1> roles =
        requireEnumSet(projection.getEligibleRoles(), EconomySectorRoleV1.class, "eligibleRoles");
    EnumSet<EconomyIndustryKindV1> kinds =
        requireEnumSet(projection.getEligibleKinds(), EconomyIndustryKindV1.class, "eligibleKinds");
    EconomyCompanyProjectionPolicyV1 projectionPolicy =
        construct(
            "projectionPolicy",
            () ->
                new EconomyCompanyProjectionPolicyV1(
                    requireText(projection.getPolicyVersion(), "policyVersion"),
                    roles,
                    kinds,
                    projection.getAllowPlayerOwned(),
                    projection.getAllowNonFunctional(),
                    projection.getAllowBuilding(),
                    projection.getAllowUpgrading(),
                    requireSha256(projection.getPolicyHash(), "policyHash")));
    SxbNpcEquityBootstrapPlanValuationPolicyViewV1T valuationPolicy =
        construct(
            "valuationPolicy",
            () -> {
              SxbNpcEquityBootstrapPlanValuationPolicyViewV1T copy =
                  new SxbNpcEquityBootstrapPlanValuationPolicyViewV1T();
              copy.setPolicyVersion(requireText(valuation.getPolicyVersion(), "policyVersion"));
              copy.setMinimumMarketCapCredits(valuation.getMinimumMarketCapCredits());
              copy.setMaximumMarketCapCredits(valuation.getMaximumMarketCapCredits());
              copy.setPolicyHash(requireSha256(valuation.getPolicyHash(), "policyHash"));
              return copy;
            });
    Price fallbackPrice =
        construct(
            "bootstrapFallbackPriceRaw",
            () ->
                Price.ofRaw(
                    checkedLong(
                        result.getBootstrapFallbackPriceRaw(),
                        "bootstrapFallbackPriceRaw",
                        1L,
                        Long.MAX_VALUE)));
    return new CompanyPolicyV1(
        projectionPolicy,
        checkedLong(
            result.getBootstrapSharesOutstandingUnits(),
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
    SxbOrderPolicyResultV1T result = response.requireOrder();
    SxbOrderReservationPolicyResultV1T reservation = result.getReservationPolicy();
    SxbOrderCapacityPolicyResultV1T capacity = result.getCapacityPolicy();
    if (reservation == null || capacity == null) {
      throw new IllegalStateException("player settings order payload is incomplete");
    }
    OrderReservationPolicyV1 reservationPolicy =
        construct(
            "reservationPolicy",
            () ->
                new OrderReservationPolicyV1(
                    requireText(reservation.getPolicyId(), "policyId"),
                    RateBps.ofMinorUnits(
                        checkedLong(
                            reservation.getPriceBufferBpsMinorUnits(),
                            "priceBufferBpsMinorUnits",
                            RateBps.MIN_MINOR_UNITS,
                            RateBps.MAX_MINOR_UNITS)),
                    RateBps.ofMinorUnits(
                        checkedLong(
                            reservation.getImpactBufferBpsMinorUnits(),
                            "impactBufferBpsMinorUnits",
                            RateBps.MIN_MINOR_UNITS,
                            RateBps.MAX_MINOR_UNITS)),
                    RateBps.ofMinorUnits(
                        checkedLong(
                            reservation.getFeeRateBpsMinorUnits(),
                            "feeRateBpsMinorUnits",
                            RateBps.MIN_MINOR_UNITS,
                            RateBps.MAX_MINOR_UNITS)),
                    Money.ofMinorUnits(
                        checkedLong(
                            reservation.getMinimumFeeMinorUnits(),
                            "minimumFeeMinorUnits",
                            0L,
                            Long.MAX_VALUE))));
    if (!reservationPolicy
        .policyHash()
        .equals(requireSha256(reservation.getPolicyHash(), "policyHash"))) {
      throw new IllegalStateException("reservation policy hash does not match Java projection");
    }
    OrderCapacityPolicyV1 capacityPolicy =
        construct(
            "capacityPolicy",
            () ->
                new OrderCapacityPolicyV1(
                    requireText(capacity.getPolicyId(), "policyId"),
                    checkedInt(
                        capacity.getMaximumActiveOrdersPerAccount(),
                        "maximumActiveOrdersPerAccount",
                        1,
                        OrderCapacityPolicyV1.MAX_SUPPORTED_ACTIVE_ORDERS)));
    return new OrderPolicyV1(reservationPolicy, capacityPolicy, response.warnings);
  }

  /** 归一产品指数功能开关和软预算设置。 */
  public ProductIndexPolicyV1 resolveProductIndex(String mergedSettingsJson) {
    ResolvedResponseV1 response = resolve(OPERATION_PRODUCT_INDEX, mergedSettingsJson);
    SxbProductIndexPolicyResultV1T source = response.requireProductIndex();
    SxbProductIndexPolicyResultV1T policy =
        construct(
            "productIndex",
            () -> {
              SxbProductIndexPolicyResultV1T copy = new SxbProductIndexPolicyResultV1T();
              copy.setCompositeEnabled(source.getCompositeEnabled());
              copy.setIndustryEnabled(source.getIndustryEnabled());
              copy.setFactionReadOnlyEnabled(source.getFactionReadOnlyEnabled());
              copy.setMinimumGroupComponents(
                  checkedInt(source.getMinimumGroupComponents(), "minimumGroupComponents", 1, 32));
              copy.setMaximumIndustryIndices(
                  checkedInt(source.getMaximumIndustryIndices(), "maximumIndustryIndices", 0, 32));
              copy.setMaximumFactionIndices(
                  checkedInt(source.getMaximumFactionIndices(), "maximumFactionIndices", 0, 32));
              return copy;
            });
    return new ProductIndexPolicyV1(policy, response.warnings);
  }

  /** 归一终端默认交易设置。 */
  public TerminalTradingPolicyV1 resolveTerminalTrading(String mergedSettingsJson) {
    ResolvedResponseV1 response = resolve(OPERATION_TERMINAL_TRADING, mergedSettingsJson);
    SxbTerminalTradingPolicyResultV1T result = response.requireTerminalTrading();
    TerminalTradingSettingsV1 settings =
        construct(
            "terminalTrading",
            () ->
                new TerminalTradingSettingsV1(
                    checkedLong(
                        result.getWalletDepositCredits(),
                        "walletDepositCredits",
                        1L,
                        Money.MAX_WHOLE_CREDITS),
                    checkedLong(
                        result.getWalletWithdrawalCredits(),
                        "walletWithdrawalCredits",
                        1L,
                        Money.MAX_WHOLE_CREDITS),
                    checkedLong(
                        result.getPrimaryOrderQuantity(),
                        "primaryOrderQuantity",
                        1L,
                        TerminalTradingSettingsV1.MAX_ORDER_QUANTITY),
                    checkedLong(
                        result.getSecondaryOrderQuantity(),
                        "secondaryOrderQuantity",
                        1L,
                        TerminalTradingSettingsV1.MAX_ORDER_QUANTITY),
                    result.getMarginLongEnabled(),
                    result.getShortSellingEnabled(),
                    checkedInt(
                        result.getMaximumMarginLeverageHalfUnits(),
                        "maximumMarginLeverageHalfUnits",
                        MarginLeverageV1.MIN_HALF_UNITS,
                        MarginLeverageV1.MAX_HALF_UNITS),
                    parseTimeInForce(
                        requireText(result.getDefaultTimeInForce(), "defaultTimeInForce")),
                    RateBps.ofMinorUnits(
                        checkedLong(
                            result.getStopTriggerDiscountMinorUnits(),
                            "stopTriggerDiscountMinorUnits",
                            RateBps.MIN_MINOR_UNITS,
                            RateBps.MAX_MINOR_UNITS)),
                    RateBps.ofMinorUnits(
                        checkedLong(
                            result.getStopProtectionMinorUnits(),
                            "stopProtectionMinorUnits",
                            RateBps.MIN_MINOR_UNITS,
                            RateBps.MAX_MINOR_UNITS))));
    return new TerminalTradingPolicyV1(settings, response.warnings);
  }

  /** 归一商品合约开关和策略 JSON。 */
  public CommodityContractPolicyV1 resolveCommodityContract(String mergedSettingsJson) {
    ResolvedResponseV1 response = resolve(OPERATION_COMMODITY_CONTRACT, mergedSettingsJson);
    SxbCommodityContractPolicyResultV1T result = response.requireCommodityContract();
    SxbHandleCommodityContractPolicyDtoV1T policy = new SxbHandleCommodityContractPolicyDtoV1T();
    policy.setPolicyId(requireText(result.getPolicyId(), "policyId"));
    policy.setCycleGameDays(
        checkedLong(result.getCycleGameDays(), "cycleGameDays", 1L, Long.MAX_VALUE));
    policy.setSettlementWindowGameDays(
        checkedLong(
            result.getSettlementWindowGameDays(), "settlementWindowGameDays", 1L, Long.MAX_VALUE));
    policy.setMultiplierUnits(
        checkedLong(result.getMultiplierUnits(), "multiplierUnits", 1L, Long.MAX_VALUE));
    policy.setMarginPolicyId(requireText(result.getMarginPolicyId(), "marginPolicyId"));
    return new CommodityContractPolicyV1(result.getEnabled(), policy, response.warnings);
  }

  /** 解析中英文公司显示名覆盖表。 */
  public CompanyDisplayNamePolicyV1 resolveCompanyDisplayNames(String mergedSettingsJson) {
    ResolvedResponseV1 response =
        resolve(OPERATION_COMPANY_DISPLAY_NAME_OVERRIDES, mergedSettingsJson);
    SxbCompanyDisplayNamesPolicyResultV1T result = response.requireCompanyDisplayNames();
    return new CompanyDisplayNamePolicyV1(
        requireStringMap(result.getChinese(), "chinese"),
        requireStringMap(result.getEnglish(), "english"));
  }

  /** 解析五个内置玩家公司目录名称覆盖。 */
  public CompanyCatalogOverridesPolicyV1 resolveCompanyCatalogOverrides(String mergedSettingsJson) {
    ResolvedResponseV1 response = resolve(OPERATION_COMPANY_CATALOG_OVERRIDES, mergedSettingsJson);
    SxbCompanyCatalogOverridesPolicyResultV1T result = response.requireCompanyCatalogOverrides();
    return new CompanyCatalogOverridesPolicyV1(
        requireStringMap(result.getOverrides(), "overrides"), response.warnings);
  }

  /** 解析股票优先产品范围开关。 */
  public boolean resolveStockOnlyProductScope(String mergedSettingsJson) {
    ResolvedResponseV1 response = resolve(OPERATION_STOCK_ONLY_PRODUCT_SCOPE, mergedSettingsJson);
    return response.requireStockOnly().getStockOnlyMode();
  }

  private ResolvedResponseV1 resolve(String operation, String mergedSettingsJson) {
    Objects.requireNonNull(mergedSettingsJson, "mergedSettingsJson");
    Map<String, Object> root;
    try {
      root = StarsectorMergedSettingsJsonV1.parseObject(mergedSettingsJson);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("player settings are not strict JSON", failure);
    }
    SxbOp129ResolvePlayerSettingsPolicyRequestV1T request =
        new SxbOp129ResolvePlayerSettingsPolicyRequestV1T();
    request.setOperation(operationCode(operation));
    request.setSettings(encodeSettings(root));
    final ResponseEnvelopeV1T response;
    try {
      response = Objects.requireNonNull(delivery.invoke(request), "player settings response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("player settings native call failed", failure);
    }
    if (response.getStatus() == LiveStatus.INVALID_INPUT) {
      String diagnostic = response.getDiagnosticCode();
      if (diagnostic == null || diagnostic.trim().isEmpty()) {
        diagnostic = response.getDiagnostic();
      }
      if (diagnostic == null || diagnostic.trim().isEmpty()) {
        throw new IllegalStateException("player settings failure payload is inconsistent");
      }
      throw new IllegalArgumentException(diagnostic);
    }
    if (response.getStatus() != LiveStatus.RESOLVED || response.getDiagnosticCode() != null) {
      throw new IllegalStateException("player settings success payload is inconsistent");
    }
    SxbPlayerSettingsEnvelopeResultV1T envelope =
        GeneratedLiveOperationBindingsV1.requireResultOp129(response).getEnvelope();
    if (envelope == null
        || envelope.getResult() == null
        || envelope.getResult().getType() == SxbPlayerSettingsResultUnion.NONE
        || envelope.getResult().getValue() == null
        || envelope.getWarnings() == null) {
      throw new IllegalStateException("player settings envelope is incomplete");
    }
    return new ResolvedResponseV1(
        envelope.getResult(), requireStringList(envelope.getWarnings(), "warnings"));
  }

  private static int operationCode(String operation) {
    switch (operation) {
      case OPERATION_MARKET_RUNTIME:
        return SxbPlayerSettingsOperationV1.MarketRuntime;
      case OPERATION_COMPANY:
        return SxbPlayerSettingsOperationV1.Company;
      case OPERATION_ORDER:
        return SxbPlayerSettingsOperationV1.Order;
      case OPERATION_PRODUCT_INDEX:
        return SxbPlayerSettingsOperationV1.ProductIndex;
      case OPERATION_TERMINAL_TRADING:
        return SxbPlayerSettingsOperationV1.TerminalTrading;
      case OPERATION_COMMODITY_CONTRACT:
        return SxbPlayerSettingsOperationV1.CommodityContract;
      case OPERATION_COMPANY_DISPLAY_NAME_OVERRIDES:
        return SxbPlayerSettingsOperationV1.CompanyDisplayNameOverrides;
      case OPERATION_COMPANY_CATALOG_OVERRIDES:
        return SxbPlayerSettingsOperationV1.CompanyCatalogOverrides;
      case OPERATION_STOCK_ONLY_PRODUCT_SCOPE:
        return SxbPlayerSettingsOperationV1.StockOnlyProductScope;
      default:
        throw new IllegalArgumentException("unsupported player settings operation");
    }
  }

  private static SxbMergedPlayerSettingsInputV1T encodeSettings(Map<String, Object> root) {
    SxbMergedPlayerSettingsInputV1T settings = new SxbMergedPlayerSettingsInputV1T();

    Map<String, Object> market = section(root, "market");
    SxbMarketSettingsInputV1T marketWire = new SxbMarketSettingsInputV1T();
    setBoolean(
        booleanValue(market, "multiInstrumentEnabled"),
        marketWire::setHasMultiInstrumentEnabled,
        marketWire::setMultiInstrumentEnabled);
    setLong(
        integerValue(market, "maximumInstrumentCount"),
        marketWire::setHasMaximumInstrumentCount,
        marketWire::setMaximumInstrumentCount);
    setLong(
        integerValue(market, "ticksPerDay"),
        marketWire::setHasTicksPerDay,
        marketWire::setTicksPerDay);
    setLong(
        integerValue(market, "maximumCatchUpTicksPerFrame"),
        marketWire::setHasMaximumCatchUpTicksPerFrame,
        marketWire::setMaximumCatchUpTicksPerFrame);
    setLong(
        integerValue(market, "boardLotSize"),
        marketWire::setHasBoardLotSize,
        marketWire::setBoardLotSize);
    settings.setMarket(marketWire);

    Map<String, Object> company = section(root, "company");
    SxbCompanySettingsInputV1T companyWire = new SxbCompanySettingsInputV1T();
    setBoolean(
        booleanValue(company, "includePlayerOwned"),
        companyWire::setHasIncludePlayerOwned,
        companyWire::setIncludePlayerOwned);
    setBoolean(
        booleanValue(company, "includeNonFunctional"),
        companyWire::setHasIncludeNonFunctional,
        companyWire::setIncludeNonFunctional);
    setBoolean(
        booleanValue(company, "includeBuilding"),
        companyWire::setHasIncludeBuilding,
        companyWire::setIncludeBuilding);
    setBoolean(
        booleanValue(company, "includeUpgrading"),
        companyWire::setHasIncludeUpgrading,
        companyWire::setIncludeUpgrading);
    setDouble(
        doubleValue(company, "bootstrapSharesOutstandingBillions"),
        companyWire::setHasBootstrapSharesOutstandingBillions,
        companyWire::setBootstrapSharesOutstandingBillions);
    setLong(
        integerValue(company, "bootstrapSharesOutstanding"),
        companyWire::setHasBootstrapSharesOutstandingUnits,
        companyWire::setBootstrapSharesOutstandingUnits);
    setDouble(
        doubleValue(company, "bootstrapMinimumMarketCapBillions"),
        companyWire::setHasBootstrapMinimumMarketCapBillions,
        companyWire::setBootstrapMinimumMarketCapBillions);
    setDouble(
        doubleValue(company, "bootstrapMaximumMarketCapBillions"),
        companyWire::setHasBootstrapMaximumMarketCapBillions,
        companyWire::setBootstrapMaximumMarketCapBillions);
    setDouble(
        doubleValue(company, "bootstrapFallbackPriceCredits"),
        companyWire::setHasBootstrapFallbackPriceCredits,
        companyWire::setBootstrapFallbackPriceCredits);
    setText(
        textValue(company, "displayNameOverridesZh"),
        companyWire::setHasDisplayNameOverridesZh,
        companyWire::setDisplayNameOverridesZh);
    setText(
        textValue(company, "displayNameOverridesEn"),
        companyWire::setHasDisplayNameOverridesEn,
        companyWire::setDisplayNameOverridesEn);
    settings.setCompany(companyWire);

    Map<String, Object> orders = section(root, "orders");
    SxbOrderSettingsInputV1T orderWire = new SxbOrderSettingsInputV1T();
    setLong(
        integerValue(orders, "maximumActiveOrdersPerAccount"),
        orderWire::setHasMaximumActiveOrdersPerAccount,
        orderWire::setMaximumActiveOrdersPerAccount);
    settings.setOrders(orderWire);

    Map<String, Object> index = section(root, "index");
    SxbProductIndexSettingsInputV1T indexWire = new SxbProductIndexSettingsInputV1T();
    setBoolean(
        booleanValue(index, "compositeEnabled"),
        indexWire::setHasCompositeEnabled,
        indexWire::setCompositeEnabled);
    setBoolean(
        booleanValue(index, "industryEnabled"),
        indexWire::setHasIndustryEnabled,
        indexWire::setIndustryEnabled);
    setBoolean(
        booleanValue(index, "factionReadOnlyEnabled"),
        indexWire::setHasFactionReadOnlyEnabled,
        indexWire::setFactionReadOnlyEnabled);
    setLong(
        integerValue(index, "minimumGroupComponents"),
        indexWire::setHasMinimumGroupComponents,
        indexWire::setMinimumGroupComponents);
    setLong(
        integerValue(index, "maximumIndustryIndices"),
        indexWire::setHasMaximumIndustryIndices,
        indexWire::setMaximumIndustryIndices);
    setLong(
        integerValue(index, "maximumFactionIndices"),
        indexWire::setHasMaximumFactionIndices,
        indexWire::setMaximumFactionIndices);
    settings.setIndex(indexWire);

    Map<String, Object> trading = section(root, "trading");
    SxbTerminalTradingSettingsInputV1T tradingWire = new SxbTerminalTradingSettingsInputV1T();
    setLong(
        integerValue(trading, "walletDepositCredits"),
        tradingWire::setHasWalletDepositCredits,
        tradingWire::setWalletDepositCredits);
    setLong(
        integerValue(trading, "walletWithdrawalCredits"),
        tradingWire::setHasWalletWithdrawalCredits,
        tradingWire::setWalletWithdrawalCredits);
    setLong(
        integerValue(trading, "primaryOrderQuantity"),
        tradingWire::setHasPrimaryOrderQuantity,
        tradingWire::setPrimaryOrderQuantity);
    setLong(
        integerValue(trading, "secondaryOrderQuantity"),
        tradingWire::setHasSecondaryOrderQuantity,
        tradingWire::setSecondaryOrderQuantity);
    setBoolean(
        booleanValue(trading, "marginLongEnabled"),
        tradingWire::setHasMarginLongEnabled,
        tradingWire::setMarginLongEnabled);
    setBoolean(
        booleanValue(trading, "shortSellingEnabled"),
        tradingWire::setHasShortSellingEnabled,
        tradingWire::setShortSellingEnabled);
    setDouble(
        doubleValue(trading, "maximumLeverage"),
        tradingWire::setHasMaximumLeverage,
        tradingWire::setMaximumLeverage);
    String timeInForce = textValue(trading, "defaultTimeInForce");
    if (timeInForce != null) {
      tradingWire.setDefaultTimeInForce(timeInForce);
    }
    setDouble(
        doubleValue(trading, "stopLossPercent"),
        tradingWire::setHasStopLossPercent,
        tradingWire::setStopLossPercent);
    setDouble(
        doubleValue(trading, "stopProtectionPercent"),
        tradingWire::setHasStopProtectionPercent,
        tradingWire::setStopProtectionPercent);
    settings.setTrading(tradingWire);

    Map<String, Object> contracts = section(root, "contracts");
    SxbCommodityContractSettingsInputV1T contractWire = new SxbCommodityContractSettingsInputV1T();
    setBoolean(
        booleanValue(contracts, "commodityContractsEnabled"),
        contractWire::setHasEnabled,
        contractWire::setEnabled);
    setLong(
        integerValue(contracts, "commodityContractCycleGameDays"),
        contractWire::setHasCycleGameDays,
        contractWire::setCycleGameDays);
    setLong(
        integerValue(contracts, "commodityContractSettlementWindowGameDays"),
        contractWire::setHasSettlementWindowGameDays,
        contractWire::setSettlementWindowGameDays);
    setLong(
        integerValue(contracts, "commodityContractMultiplierUnits"),
        contractWire::setHasMultiplierUnits,
        contractWire::setMultiplierUnits);
    settings.setContracts(contractWire);

    Map<String, Object> companyNames = objectSection(root, "companyNames");
    SxbCompanyNamesSettingsInputV1T namesWire = new SxbCompanyNamesSettingsInputV1T();
    setText(
        textValue(companyNames, "playerCivil"),
        namesWire::setHasPlayerCivil,
        namesWire::setPlayerCivil);
    setText(
        textValue(companyNames, "playerResources"),
        namesWire::setHasPlayerResources,
        namesWire::setPlayerResources);
    setText(
        textValue(companyNames, "playerIndustry"),
        namesWire::setHasPlayerIndustry,
        namesWire::setPlayerIndustry);
    setText(
        textValue(companyNames, "playerMedicalResearch"),
        namesWire::setHasPlayerMedicalResearch,
        namesWire::setPlayerMedicalResearch);
    setText(
        textValue(companyNames, "playerFrontier"),
        namesWire::setHasPlayerFrontier,
        namesWire::setPlayerFrontier);
    settings.setCompanyNames(namesWire);

    Map<String, Object> products = section(root, "products");
    SxbProductsSettingsInputV1T productWire = new SxbProductsSettingsInputV1T();
    setBoolean(
        booleanValue(products, "stockOnlyMode"),
        productWire::setHasStockOnlyMode,
        productWire::setStockOnlyMode);
    settings.setProducts(productWire);
    return settings;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> section(Map<String, Object> root, String name) {
    Object value = root.get(name);
    return value instanceof Map ? (Map<String, Object>) value : root;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> objectSection(Map<String, Object> root, String name) {
    Object value = root.get(name);
    return value instanceof Map ? (Map<String, Object>) value : Collections.emptyMap();
  }

  private static Boolean booleanValue(Map<String, Object> source, String key) {
    Object value = source.get(key);
    if (value instanceof Boolean) {
      return (Boolean) value;
    }
    if (value instanceof String) {
      String text = (String) value;
      if ("true".equalsIgnoreCase(text)) {
        return Boolean.TRUE;
      }
      if ("false".equalsIgnoreCase(text)) {
        return Boolean.FALSE;
      }
    }
    return null;
  }

  private static Long integerValue(Map<String, Object> source, String key) {
    Object value = source.get(key);
    if (!(value instanceof Number)) {
      return null;
    }
    Number number = (Number) value;
    if (number instanceof Byte
        || number instanceof Short
        || number instanceof Integer
        || number instanceof Long) {
      return Long.valueOf(number.longValue());
    }
    double doubleValue = number.doubleValue();
    return Double.isFinite(doubleValue) ? Long.valueOf((long) doubleValue) : null;
  }

  private static Double doubleValue(Map<String, Object> source, String key) {
    Object value = source.get(key);
    if (!(value instanceof Number)) {
      return null;
    }
    double result = ((Number) value).doubleValue();
    return Double.isFinite(result) ? Double.valueOf(result) : null;
  }

  private static String textValue(Map<String, Object> source, String key) {
    Object value = source.get(key);
    if (value instanceof String || value instanceof Number || value instanceof Boolean) {
      return String.valueOf(value);
    }
    return null;
  }

  private static void setBoolean(
      Boolean value,
      java.util.function.Consumer<Boolean> setHas,
      java.util.function.Consumer<Boolean> setValue) {
    setHas.accept(Boolean.valueOf(value != null));
    if (value != null) {
      setValue.accept(value);
    }
  }

  private static void setLong(
      Long value,
      java.util.function.Consumer<Boolean> setHas,
      java.util.function.LongConsumer setValue) {
    setHas.accept(Boolean.valueOf(value != null));
    if (value != null) {
      setValue.accept(value.longValue());
    }
  }

  private static void setDouble(
      Double value,
      java.util.function.Consumer<Boolean> setHas,
      java.util.function.DoubleConsumer setValue) {
    setHas.accept(Boolean.valueOf(value != null));
    if (value != null) {
      setValue.accept(value.doubleValue());
    }
  }

  private static void setText(
      String value,
      java.util.function.Consumer<Boolean> setHas,
      java.util.function.Consumer<String> setValue) {
    setHas.accept(Boolean.valueOf(value != null));
    if (value != null) {
      setValue.accept(value);
    }
  }

  private static long checkedLong(long parsed, String label, long minimum, long maximum) {
    if (parsed < minimum || parsed > maximum) {
      throw new IllegalStateException(label + " is out of range");
    }
    return parsed;
  }

  private static int checkedInt(long value, String label, int minimum, int maximum) {
    return Math.toIntExact(checkedLong(value, label, minimum, maximum));
  }

  private static String requireText(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalStateException(label + " must be a non-empty string");
    }
    return value;
  }

  private static String requireSha256(String value, String label) {
    String text = requireText(value, label);
    if (!text.matches("[0-9a-f]{64}")) {
      throw new IllegalStateException(label + " must be a lower-case SHA-256 hash");
    }
    return text;
  }

  private static List<String> requireStringList(String[] values, String label) {
    if (values == null) {
      throw new IllegalStateException(label + " must be an array");
    }
    List<String> result = new ArrayList<String>(values.length);
    for (String item : values) {
      result.add(requireText(item, label + " item"));
    }
    return Collections.unmodifiableList(result);
  }

  private static Map<String, String> requireStringMap(
      SxbStringMapEntryV1T[] entries, String label) {
    if (entries == null) {
      throw new IllegalStateException(label + " must be an array");
    }
    Map<String, String> result = new LinkedHashMap<String, String>();
    for (SxbStringMapEntryV1T entry : entries) {
      if (entry == null) {
        throw new IllegalStateException(label + " contains a null entry");
      }
      String key = requireText(entry.getKey(), label + " key");
      String text = requireText(entry.getValue(), label + " value");
      if (result.put(key, text) != null) {
        throw new IllegalStateException(label + " contains a duplicate key");
      }
    }
    return Collections.unmodifiableMap(result);
  }

  private static <E extends Enum<E>> EnumSet<E> requireEnumSet(
      String[] values, Class<E> type, String label) {
    List<String> items = requireStringList(values, label);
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
    private final SxbPlayerSettingsResultUnionUnion result;
    private final List<String> warnings;

    private ResolvedResponseV1(SxbPlayerSettingsResultUnionUnion result, List<String> warnings) {
      this.result = result;
      this.warnings = warnings;
    }

    private SxbMarketRuntimePolicyResultV1T requireMarketRuntime() {
      return require(SxbPlayerSettingsResultUnion.SxbMarketRuntimePolicyResultV1)
          .asSxbMarketRuntimePolicyResultV1();
    }

    private SxbCompanyPolicyResultV1T requireCompany() {
      return require(SxbPlayerSettingsResultUnion.SxbCompanyPolicyResultV1)
          .asSxbCompanyPolicyResultV1();
    }

    private SxbOrderPolicyResultV1T requireOrder() {
      return require(SxbPlayerSettingsResultUnion.SxbOrderPolicyResultV1)
          .asSxbOrderPolicyResultV1();
    }

    private SxbProductIndexPolicyResultV1T requireProductIndex() {
      return require(SxbPlayerSettingsResultUnion.SxbProductIndexPolicyResultV1)
          .asSxbProductIndexPolicyResultV1();
    }

    private SxbTerminalTradingPolicyResultV1T requireTerminalTrading() {
      return require(SxbPlayerSettingsResultUnion.SxbTerminalTradingPolicyResultV1)
          .asSxbTerminalTradingPolicyResultV1();
    }

    private SxbCommodityContractPolicyResultV1T requireCommodityContract() {
      return require(SxbPlayerSettingsResultUnion.SxbCommodityContractPolicyResultV1)
          .asSxbCommodityContractPolicyResultV1();
    }

    private SxbCompanyDisplayNamesPolicyResultV1T requireCompanyDisplayNames() {
      return require(SxbPlayerSettingsResultUnion.SxbCompanyDisplayNamesPolicyResultV1)
          .asSxbCompanyDisplayNamesPolicyResultV1();
    }

    private SxbCompanyCatalogOverridesPolicyResultV1T requireCompanyCatalogOverrides() {
      return require(SxbPlayerSettingsResultUnion.SxbCompanyCatalogOverridesPolicyResultV1)
          .asSxbCompanyCatalogOverridesPolicyResultV1();
    }

    private SxbStockOnlyPolicyResultV1T requireStockOnly() {
      return require(SxbPlayerSettingsResultUnion.SxbStockOnlyPolicyResultV1)
          .asSxbStockOnlyPolicyResultV1();
    }

    private SxbPlayerSettingsResultUnionUnion require(byte expectedType) {
      if (result == null || result.getType() != expectedType || result.getValue() == null) {
        throw new IllegalStateException("player settings result union does not match operation");
      }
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
    private final SxbNpcEquityBootstrapPlanValuationPolicyViewV1T valuationPolicy;
    private final Price bootstrapFallbackPrice;
    private final List<String> warnings;

    private CompanyPolicyV1(
        EconomyCompanyProjectionPolicyV1 projectionPolicy,
        long bootstrapSharesOutstandingUnits,
        SxbNpcEquityBootstrapPlanValuationPolicyViewV1T valuationPolicy,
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

    public SxbNpcEquityBootstrapPlanValuationPolicyViewV1T valuationPolicy() {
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
    private final SxbProductIndexPolicyResultV1T policy;
    private final List<String> warnings;

    private ProductIndexPolicyV1(SxbProductIndexPolicyResultV1T policy, List<String> warnings) {
      this.policy = policy;
      this.warnings = warnings;
    }

    public SxbProductIndexPolicyResultV1T policy() {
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

  /** 商品合约开关与 Rust 生成的 typed 策略。 */
  public static final class CommodityContractPolicyV1 {
    private final boolean enabled;
    private final SxbHandleCommodityContractPolicyDtoV1T policy;
    private final List<String> warnings;

    private CommodityContractPolicyV1(
        boolean enabled, SxbHandleCommodityContractPolicyDtoV1T policy, List<String> warnings) {
      this.enabled = enabled;
      this.policy = Objects.requireNonNull(policy, "policy");
      this.warnings = warnings;
    }

    public boolean enabled() {
      return enabled;
    }

    public SxbHandleCommodityContractPolicyDtoV1T policy() {
      return policy;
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
