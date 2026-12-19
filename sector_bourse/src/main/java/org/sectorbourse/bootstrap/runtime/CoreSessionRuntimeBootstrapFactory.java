/*
 * 文件职责：从已验证 CoreSessionBootstrapSpecV1 确定性组装 fresh runtime 或单个市场状态。
 * 关键输入输出：bootstrap 规格输入；完整 runtime 或不可变市场组合输出。
 * 关键契约：不执行外部 I/O；多 lane 共享 opening ledger、runtime 身份和策略版本。
 * 已知限制：Stage 3 线性 tick-share 系数固定，修改必须变更 policy/version 并审查存档兼容。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.sectorbourse.contracts.company.CompanyLifecycleRuntimePortFactoryV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStatePort;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.market.allocation.TickAllocationCurveV1;
import org.sectorbourse.contracts.market.allocation.TickAllocationPolicyV1;
import org.sectorbourse.modules.accounting.LedgerSnapshot;

/** 从一份已验证 bootstrap 规格创建确定性全新 runtime。 */
public final class CoreSessionRuntimeBootstrapFactory {
  private static final long LIQUIDITY_POLICY_VERSION = 1L;
  private static final long TICK_ALLOCATION_POLICY_VERSION = 1L;

  /** Stage 3 固定的线性 tick 份额系数。 单位：RatePpm，当前为 1,000,000 ppm。 修改必须升级 policy/version 并审查存档兼容性。 */
  private static final RatePpm DEFAULT_TICK_SHARE_FACTOR = RatePpm.ofUnitInterval(1_000_000L);

  private CoreSessionRuntimeBootstrapFactory() {}

  /**
   * 在不执行外部 I/O 的情况下构建全新 runtime。
   *
   * @param spec 已验证 bootstrap 输入
   * @return 完整组装的 runtime
   */
  public static CoreSessionRuntime create(CoreSessionBootstrapSpecV1 spec) {
    return create(spec, SessionRuntimeRiskProjectionV1.unboundEvaluationPort());
  }

  /** 构建全新 runtime，并显式注入 runtime 组合身份端口。 */
  public static CoreSessionRuntime create(
      CoreSessionBootstrapSpecV1 spec,
      CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity) {
    return create(
        spec,
        SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
        null,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound(),
        runtimeCompositionIdentity);
  }

  /**
   * 构建全新 runtime 并显式注入市场价格转移端口。
   *
   * @param spec 已验证 bootstrap 输入
   * @param priceTransition Rust 单源市场价格转移端口
   * @return 完整组装的 runtime
   */
  public static CoreSessionRuntime create(
      CoreSessionBootstrapSpecV1 spec,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition) {
    return create(
        spec, SessionRuntimeRiskProjectionV1.unboundEvaluationPort(), null, priceTransition);
  }

  /** 构建全新 runtime，并显式注入市场价格转移与 runtime 组合身份端口。 */
  public static CoreSessionRuntime create(
      CoreSessionBootstrapSpecV1 spec,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition,
      CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity) {
    return create(
        spec,
        SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
        null,
        priceTransition,
        runtimeCompositionIdentity);
  }

  /**
   * 构建全新 runtime 并显式注入已提交股票风险投影端口。
   *
   * @param spec 已验证 bootstrap 输入
   * @param stockRiskEvaluation Rust 已提交风险投影端口
   * @return 完整组装的 runtime
   */
  public static CoreSessionRuntime create(
      CoreSessionBootstrapSpecV1 spec,
      SessionRuntimeRiskProjectionV1.RuntimeRiskEvaluationPortV1 stockRiskEvaluation) {
    return create(spec, stockRiskEvaluation, (CompanyLifecycleRuntimePortFactoryV1) null);
  }

  /** 构建全新 runtime，并显式注入风险投影与组合身份端口。 */
  public static CoreSessionRuntime create(
      CoreSessionBootstrapSpecV1 spec,
      SessionRuntimeRiskProjectionV1.RuntimeRiskEvaluationPortV1 stockRiskEvaluation,
      CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity) {
    return create(
        spec,
        stockRiskEvaluation,
        null,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound(),
        runtimeCompositionIdentity);
  }

  /**
   * 构建全新 runtime，并显式注入可选公司生命周期运行时端口。
   *
   * @param spec 已验证 bootstrap 输入
   * @param stockRiskEvaluation Rust 已提交风险投影端口
   * @param companyLifecycleFactory 可选公司生命周期运行时端口工厂
   * @return 完整组装的 runtime
   */
  public static CoreSessionRuntime create(
      CoreSessionBootstrapSpecV1 spec,
      SessionRuntimeRiskProjectionV1.RuntimeRiskEvaluationPortV1 stockRiskEvaluation,
      CompanyLifecycleRuntimePortFactoryV1 companyLifecycleFactory) {
    return create(
        spec,
        stockRiskEvaluation,
        companyLifecycleFactory,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound());
  }

  /** 构建全新 runtime，并显式注入公司生命周期工厂与组合身份端口。 */
  public static CoreSessionRuntime create(
      CoreSessionBootstrapSpecV1 spec,
      SessionRuntimeRiskProjectionV1.RuntimeRiskEvaluationPortV1 stockRiskEvaluation,
      CompanyLifecycleRuntimePortFactoryV1 companyLifecycleFactory,
      CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity) {
    return create(
        spec,
        stockRiskEvaluation,
        companyLifecycleFactory,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound(),
        runtimeCompositionIdentity);
  }

  /**
   * 构建全新 runtime，并显式注入公司生命周期工厂与市场价格转移端口。
   *
   * @param spec 已验证 bootstrap 输入
   * @param stockRiskEvaluation Rust 已提交风险投影端口
   * @param companyLifecycleFactory 可选公司生命周期运行时端口工厂
   * @param priceTransition Rust 单源市场价格转移端口
   * @return 完整组装的 runtime
   */
  public static CoreSessionRuntime create(
      CoreSessionBootstrapSpecV1 spec,
      SessionRuntimeRiskProjectionV1.RuntimeRiskEvaluationPortV1 stockRiskEvaluation,
      CompanyLifecycleRuntimePortFactoryV1 companyLifecycleFactory,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition) {
    return create(
        spec,
        stockRiskEvaluation,
        companyLifecycleFactory,
        priceTransition,
        LedgerSnapshot.PortV1.unbound(),
        CoreSessionRuntimeCompositionIdentityV1.PortV1.unbound());
  }

  /**
   * 构建全新 runtime 并显式注入账本规范排序与摘要端口。
   *
   * @param spec 已验证 bootstrap 输入
   * @param ledgerDigestPort Rust 账本排序与摘要端口
   * @return 完整组装的 runtime
   */
  public static CoreSessionRuntime create(
      CoreSessionBootstrapSpecV1 spec, LedgerSnapshot.PortV1 ledgerDigestPort) {
    return create(
        spec,
        SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
        null,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound(),
        ledgerDigestPort,
        CoreSessionRuntimeCompositionIdentityV1.PortV1.unbound());
  }

  /**
   * 构建全新 runtime 并显式注入价格转移与账本摘要端口。
   *
   * @param spec 已验证 bootstrap 输入
   * @param priceTransition Rust 单源市场价格转移端口
   * @param ledgerDigestPort Rust 账本排序与摘要端口
   * @return 完整组装的 runtime
   */
  public static CoreSessionRuntime create(
      CoreSessionBootstrapSpecV1 spec,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition,
      LedgerSnapshot.PortV1 ledgerDigestPort) {
    return create(
        spec,
        SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
        null,
        priceTransition,
        ledgerDigestPort,
        CoreSessionRuntimeCompositionIdentityV1.PortV1.unbound());
  }

  /** 构建全新 runtime，并同时注入账本摘要与 runtime 组合身份端口。 */
  public static CoreSessionRuntime create(
      CoreSessionBootstrapSpecV1 spec,
      LedgerSnapshot.PortV1 ledgerDigestPort,
      CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity) {
    return create(
        spec,
        SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
        null,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound(),
        ledgerDigestPort,
        runtimeCompositionIdentity);
  }

  /** 构建全新 runtime，并同时注入价格转移、账本摘要与 runtime 组合身份端口。 */
  public static CoreSessionRuntime create(
      CoreSessionBootstrapSpecV1 spec,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition,
      LedgerSnapshot.PortV1 ledgerDigestPort,
      CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity) {
    return create(
        spec,
        SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
        null,
        priceTransition,
        ledgerDigestPort,
        runtimeCompositionIdentity);
  }

  /** 构建全新 runtime，并显式注入市场价格转移与 runtime 组合身份端口。 */
  public static CoreSessionRuntime create(
      CoreSessionBootstrapSpecV1 spec,
      SessionRuntimeRiskProjectionV1.RuntimeRiskEvaluationPortV1 stockRiskEvaluation,
      CompanyLifecycleRuntimePortFactoryV1 companyLifecycleFactory,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition,
      CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity) {
    return create(
        spec,
        stockRiskEvaluation,
        companyLifecycleFactory,
        priceTransition,
        LedgerSnapshot.PortV1.unbound(),
        runtimeCompositionIdentity);
  }

  /**
   * 构建全新 runtime，并显式注入全部无状态 Rust 端口。
   *
   * @param spec 已验证 bootstrap 输入
   * @param stockRiskEvaluation Rust 已提交风险投影端口
   * @param companyLifecycleFactory 可选公司生命周期运行时端口工厂
   * @param priceTransition Rust 单源市场价格转移端口
   * @param ledgerDigestPort Rust 账本排序与摘要端口
   * @param runtimeCompositionIdentity Rust runtime 组件身份与组合摘要端口
   * @return 完整组装的 runtime
   */
  public static CoreSessionRuntime create(
      CoreSessionBootstrapSpecV1 spec,
      SessionRuntimeRiskProjectionV1.RuntimeRiskEvaluationPortV1 stockRiskEvaluation,
      CompanyLifecycleRuntimePortFactoryV1 companyLifecycleFactory,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition,
      LedgerSnapshot.PortV1 ledgerDigestPort,
      CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity) {
    java.util.Objects.requireNonNull(runtimeCompositionIdentity, "runtimeCompositionIdentity");
    FillStagedCommitMarketStateV1 market = createMarketState(spec);
    CoreSessionRuntime.Builder builder =
        CoreSessionRuntime.builder()
            .withRuntimeId(spec.runtimeId())
            .withGenerationId(spec.generationId())
            .withInitialMarketState(market)
            .withStockRiskEvaluationPort(stockRiskEvaluation)
            .withPriceTransitionPort(priceTransition)
            .withLedgerDigestPort(ledgerDigestPort)
            .withRuntimeCompositionIdentityPort(runtimeCompositionIdentity)
            .withImpactTransitionPolicy(spec.impactPolicy())
            .withReservationPolicy(spec.reservationPolicy())
            .withOpeningTransactions(spec.openingTransactions());
    if (companyLifecycleFactory != null) {
      builder.withCompanyLifecycleFactory(companyLifecycleFactory);
    }
    return builder.build();
  }

  /**
   * 在不组合 runtime 的情况下创建确定性市场状态。
   *
   * <p>运行时构建器使用该方法组装多条同步通道，同时复用同一期初账本和运行时身份。返回状态不可变，且不携带账户或运行时 句柄。
   *
   * @param spec 单个市场的已验证 bootstrap 输入
   * @return 给定规格对应的不可变市场状态
   */
  public static FillStagedCommitMarketStateV1 createMarketState(CoreSessionBootstrapSpecV1 spec) {
    java.util.Objects.requireNonNull(spec, "spec");
    boolean productionParticipant =
        spec.participantOpenInput().isPresent() && spec.participantLiquidityInput().isPresent();
    String openInputId =
        productionParticipant
            ? spec.participantOpenInput().get().inputId()
            : "participant-open-" + spec.generationId().value() + "-" + spec.dayId();
    String liquidityInputId =
        productionParticipant
            ? spec.participantLiquidityInput().get().inputId()
            : "participant-liquidity-" + spec.generationId().value() + "-" + spec.dayId();
    String openInputHash =
        productionParticipant
            ? spec.participantOpenInput().get().inputHash()
            : SessionRuntimeDigest.sha256(
                "SXB_PARTICIPANT_OPEN_INPUT_V1",
                spec.instrumentId(),
                spec.generationId().value(),
                Long.toString(spec.dayId()),
                Long.toString(spec.baseVolumeAtOpenUnits()));
    TickAllocationPolicyV1 allocationPolicy = allocationPolicy(spec);
    TickAllocationCurveV1 allocationCurve =
        TickAllocationCurveV1.derive(
            allocationPolicy, Quantity.ofUnits(spec.dailyPlayerBudgetUnits()));
    String liquidityInputHash =
        productionParticipant
            ? spec.participantLiquidityInput().get().inputHash()
            : SessionRuntimeDigest.sha256(
                "SXB_PARTICIPANT_LIQUIDITY_INPUT_V1",
                spec.instrumentId(),
                spec.generationId().value(),
                Long.toString(spec.dayId()),
                Long.toString(allocationCurve.tickBudget().get(0).units()),
                Long.toString(allocationCurve.dailyPlayerBudget().units()));
    String liquidityPolicyHash =
        SessionRuntimeDigest.sha256(
            "SXB_LIQUIDITY_POLICY_V1",
            Long.toString(LIQUIDITY_POLICY_VERSION),
            Long.toString(spec.baseVolumeAtOpenUnits()),
            Long.toString(spec.dailyPlayerBudgetUnits()));
    String allocationCurveHash = allocationCurve.curveHash();
    String tickAllocationPolicyHash = allocationCurve.tickAllocationPolicyHash();
    String marketBaseHash =
        productionParticipant
            ? spec.participantLiquidityInput().get().marketBaseSnapshotHash()
            : SessionRuntimeDigest.sha256(
                "SXB_MARKET_BASE_V1",
                spec.instrumentId(),
                Long.toString(spec.referencePrice().raw()),
                Long.toString(spec.bidPrice().raw()),
                Long.toString(spec.askPrice().raw()),
                Long.toString(spec.baseVolumeAtOpenUnits()));
    long spreadRaw = spec.askPrice().raw() - spec.bidPrice().raw();
    long spreadBps = Math.max(0L, spreadRaw * 10_000L / spec.referencePrice().raw());
    long participationPpm =
        spec.dailyPlayerBudgetUnits() == 0L
            ? 0L
            : spec.dailyPlayerBudgetUnits() * 1_000_000L / spec.baseVolumeAtOpenUnits();
    RateBps impactCapBps = spec.impactPolicy().playerPressureCapBps();
    ImpactState impact =
        ImpactState.create(
            1,
            1,
            spec.instrumentId(),
            RateBps.ofMinorUnits(0L),
            impactCapBps,
            RateBps.ofMinorUnits(0L),
            impactCapBps,
            Optional.<String>empty(),
            Optional.<String>empty(),
            0L,
            0L,
            spec.impactPolicy().mathAlgorithmVersion(),
            1L);
    List<Quantity> cumulative = new ArrayList<Quantity>(allocationCurve.tickCumulativeBudget());
    List<Quantity> budgets = new ArrayList<Quantity>(allocationCurve.tickBudget());
    List<Quantity> consumed = new ArrayList<Quantity>(spec.ticksPerDay());
    for (int index = 0; index < spec.ticksPerDay(); index++) {
      consumed.add(Quantity.ofUnits(0L));
    }
    LiquidityDayState day =
        LiquidityDayState.create(
            1,
            1,
            spec.instrumentId(),
            spec.dayId(),
            spec.generationId().value(),
            LIQUIDITY_POLICY_VERSION,
            liquidityPolicyHash,
            openInputId,
            openInputHash,
            Quantity.ofUnits(spec.baseVolumeAtOpenUnits()),
            spec.ticksPerDay(),
            allocationCurve.tickAllocationPolicyVersion(),
            tickAllocationPolicyHash,
            cumulative,
            budgets,
            allocationCurveHash,
            RatePpm.ofUnitInterval(participationPpm),
            allocationCurve.dailyPlayerBudget(),
            Quantity.ofUnits(0L),
            consumed,
            0L,
            0L,
            1L);
    LiquiditySnapshot snapshot =
        LiquiditySnapshot.create(
            1,
            1,
            spec.instrumentId(),
            0L,
            spec.dayId(),
            spec.generationId().value(),
            spec.referencePrice(),
            spec.bidPrice(),
            spec.askPrice(),
            RateBps.ofBps(spreadBps),
            RateBps.ofBps(spreadBps),
            Quantity.ofUnits(spec.lotSizeUnits()),
            Quantity.ofUnits(spec.baseVolumeAtOpenUnits()),
            allocationCurve.tickBudget().get(0),
            allocationCurve.dailyPlayerBudget(),
            Quantity.ofUnits(0L),
            impact.permanentImpact(),
            impactCapBps,
            impact.permanentImpactCapBps(),
            impact.inventoryPressureBps(),
            impact.inventoryPressureCapBps(),
            impact.stateVersion(),
            impact.impactStateHash(),
            LIQUIDITY_POLICY_VERSION,
            liquidityPolicyHash,
            marketBaseHash,
            openInputId,
            openInputHash,
            liquidityInputId,
            liquidityInputHash,
            1L);
    return new FillStagedCommitMarketStateV1(
        snapshot,
        day,
        impact,
        InstrumentStatus.ACTIVE,
        InstrumentAvailability.TRADABLE,
        spec.askPrice(),
        spec.participantContext());
  }

  /** 由规格构造确定性的 tick allocation policy。 不变量：预算总量、tick 数和曲线哈希必须与初始市场一致。 不执行 I/O，也不允许调用方注入第二套排序规则。 */
  private static TickAllocationPolicyV1 allocationPolicy(CoreSessionBootstrapSpecV1 spec) {
    String seedText =
        SessionRuntimeDigest.sha256(
            "SXB_TICK_ALLOCATION_SEED_V1",
            spec.instrumentId(),
            spec.generationId().value(),
            Long.toString(spec.dayId()),
            Integer.toString(spec.ticksPerDay()));
    long seed = Long.parseUnsignedLong(seedText.substring(0, 16), 16);
    // SXB-LIMITATION: Stage 3 固定使用确定性的 100% 线性 tick-share 系数。该策略通过 curve hash
    // 持久化；面向玩家的调参延后。修改该系数必须引入新 policy/version 并审查存档兼容性。
    return TickAllocationPolicyV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        spec.instrumentId(),
        spec.dayId(),
        spec.generationId().value(),
        spec.ticksPerDay(),
        TICK_ALLOCATION_POLICY_VERSION,
        TickAllocationPolicyV1.SUPPORTED_CDF_ALGORITHM_VERSION,
        seed,
        DEFAULT_TICK_SHARE_FACTOR);
  }
}
