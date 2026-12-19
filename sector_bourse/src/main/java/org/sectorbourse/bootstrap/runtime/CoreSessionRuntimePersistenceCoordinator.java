/*
 * 文件职责：持有一个活动核心 runtime，并编排 canonical StateStore 的创建、保存和恢复。
 * 关键契约：在同一变更屏障内捕获跨 owner 状态，映射六域后只提交一个完整 root-last 代际。
 * 恢复语义：只接受同代且已校验的六域快照；不得混合 owner、半恢复或写入候选引用环。
 * 失败与线程：协调器方法串行执行，未确认保存或 journal 非法时 fail closed。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.bootstrap.runtime;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.sectorbourse.adapters.persistence.memory.CoreSessionRuntimeStateStoreMapper;
import org.sectorbourse.adapters.persistence.memory.CoreSessionRuntimeStateStoreMapper.DecodedSealedRuntimeParts;
import org.sectorbourse.adapters.persistence.memory.CoreSessionRuntimeStateStoreMapper.DecodedStoredRuntimeParts;
import org.sectorbourse.adapters.persistence.memory.RustLiveHistoryPartCodec;
import org.sectorbourse.adapters.persistence.memory.SectorBourseJournalCodec;
import org.sectorbourse.application.company.CompanyNewsArchiveDerivationV1;
import org.sectorbourse.contracts.company.CompanyCatalogBindingJournalSnapshotV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStatePort;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.journal.SectorBourseJournalSnapshotV1;
import org.sectorbourse.contracts.order.OrderCapacityPolicyV1;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.persistence.LoadOutcome;
import org.sectorbourse.contracts.persistence.LoadStatus;
import org.sectorbourse.contracts.persistence.RootMetadata;
import org.sectorbourse.contracts.persistence.SaveAttemptResult;
import org.sectorbourse.contracts.persistence.SaveAttemptSettlementResultV1;
import org.sectorbourse.contracts.persistence.SaveAttemptStateStore;
import org.sectorbourse.contracts.persistence.SaveRequest;
import org.sectorbourse.contracts.persistence.SaveWriteModeV1;
import org.sectorbourse.contracts.persistence.StateStore;
import org.sectorbourse.contracts.risk.StockRiskPolicyV1;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSealedSnapshotV1;
import org.sectorbourse.contracts.runtime.MarketDayOpenSourceV1;
import org.sectorbourse.contracts.wallet.WalletPersistenceScopeV1;
import org.sectorbourse.contracts.wallet.WalletSagaJournalSnapshotV1;
import org.sectorbourse.modules.accounting.LedgerSnapshot;

/**
 * 持有一个活动核心运行时及其 canonical StateStore 保存/恢复边界。
 *
 * <p>协调器不直接写游戏状态。它只从已验证的 active generation 恢复，并在运行时变更屏障内 捕获完整状态，再构造一个不可变保存请求。
 */
public final class CoreSessionRuntimePersistenceCoordinator implements AutoCloseable {
  /** 生产每 lane 保留的近期完整市场状态预算。 */
  public static final int PRODUCTION_RETAINED_STATES_PER_LANE = 16;

  private final CoreSessionRuntime runtime;
  private final StateStore stateStore;
  private final String openingJournalText;
  private final CampaignStartConfigurationV1 campaignStartConfiguration;
  private String rustLiveSnapshotText;
  private String rustProductCatalogText;
  private String rustProductQuoteText;
  private String rustFundBookText;
  private String rustFundRuntimeText;
  private String rustDividendRuntimeText;
  private Map<GenerationDomain, String> currentPartTexts;
  private CompanyCatalogV1 companyCatalog = CompanyCatalogV1.empty();
  private final CampaignStartConfigurationV1 legacyCampaignStartConfiguration;
  private Supplier<String> journalTextProvider;
  private boolean writeGateOpen;
  private boolean closed;

  private CoreSessionRuntimePersistenceCoordinator(
      CoreSessionRuntime runtime,
      StateStore stateStore,
      String openingJournalText,
      String rustLiveSnapshotText,
      String rustProductCatalogText,
      String rustProductQuoteText,
      String rustFundBookText,
      String rustFundRuntimeText,
      String rustDividendRuntimeText,
      Map<GenerationDomain, String> currentPartTexts,
      CampaignStartConfigurationV1 legacyCampaignStartConfiguration) {
    this.runtime = Objects.requireNonNull(runtime, "runtime");
    this.stateStore = Objects.requireNonNull(stateStore, "stateStore");
    this.openingJournalText = Objects.requireNonNull(openingJournalText, "openingJournalText");
    SectorBourseJournalSnapshotV1 openingJournal =
        SectorBourseJournalCodec.decode(openingJournalText);
    this.campaignStartConfiguration =
        openingJournal.campaignStartConfiguration().isPresent()
            ? openingJournal.campaignStartConfiguration().get()
            : legacyCampaignStartConfiguration;
    this.rustLiveSnapshotText = rustLiveSnapshotText;
    this.rustProductCatalogText = rustProductCatalogText;
    this.rustProductQuoteText = rustProductQuoteText;
    this.rustFundBookText = rustFundBookText;
    this.rustFundRuntimeText = rustFundRuntimeText;
    this.rustDividendRuntimeText = rustDividendRuntimeText;
    this.currentPartTexts = copyPartTexts(currentPartTexts);
    this.legacyCampaignStartConfiguration = legacyCampaignStartConfiguration;
  }

  /**
   * 为后续保存绑定动态 journal 来源。
   *
   * <p>provider 在保存时求值，使 fresh bootstrap 之后提交的钱包意图进入同一代际； 写入任何代际前都会先解码并校验提供的文本。
   *
   * @param provider journal 文本来源
   * @throws NullPointerException provider 为 {@code null} 时抛出
   * @throws IllegalStateException 协调器已关闭时抛出
   */
  public synchronized void bindJournalTextProvider(Supplier<String> provider) {
    requireOpen();
    journalTextProvider = Objects.requireNonNull(provider, "provider");
  }

  /**
   * 返回本会话开局冻结配置的只读快照。
   *
   * @return 开局配置；测试或无法证明的旧快照可能为空
   */
  public synchronized Optional<CampaignStartConfigurationV1> campaignStartConfiguration() {
    requireOpen();
    return Optional.ofNullable(campaignStartConfiguration);
  }

  /** 绑定当前运行时公司目录，使后续保存持久化旧身份到 portable ID 的兼容别名。 */
  public synchronized void bindCompanyCatalog(CompanyCatalogV1 catalog) {
    requireOpen();
    companyCatalog = Objects.requireNonNull(catalog, "catalog");
  }

  /**
   * 绑定当前 Rust live 规范快照，使后续保存请求在同一 root-last 代际中提交。
   *
   * @param snapshotText Rust 规范 live 快照
   * @throws NullPointerException snapshotText 为 {@code null} 时抛出
   * @throws IllegalArgumentException snapshot 为空或超出载体范围时抛出
   */
  public synchronized void bindRustLiveSnapshot(String snapshotText) {
    bindRustLiveState(snapshotText, null, null, null, null);
  }

  /**
   * 在同一保存绑定中设置 Rust live snapshot 与可选产品目录。
   *
   * @param snapshotText Rust 规范 live 快照；为 {@code null} 时要求目录也为 {@code null}
   * @param productCatalogText 可选 canonical 产品目录
   */
  public synchronized void bindRustLiveState(String snapshotText, String productCatalogText) {
    bindRustLiveState(snapshotText, productCatalogText, null, null, null);
  }

  /**
   * 在同一保存绑定中设置 Rust live snapshot、可选产品目录与可选商品报价快照。
   *
   * @param snapshotText Rust 规范 live 快照；为 {@code null} 时要求目录和报价也为 {@code null}
   * @param productCatalogText 可选 canonical 产品目录
   * @param productQuoteText 可选 canonical 商品报价快照
   */
  public synchronized void bindRustLiveState(
      String snapshotText, String productCatalogText, String productQuoteText) {
    bindRustLiveState(snapshotText, productCatalogText, productQuoteText, null, null);
  }

  /**
   * 在同一保存绑定中设置 Rust live、产品目录、商品报价和可选基金状态书。
   *
   * @param snapshotText Rust 规范 live 快照
   * @param productCatalogText 可选 canonical 产品目录
   * @param productQuoteText 可选 canonical 商品报价快照
   * @param fundBookText 可选 canonical 基金状态书
   */
  public synchronized void bindRustLiveState(
      String snapshotText,
      String productCatalogText,
      String productQuoteText,
      String fundBookText) {
    bindRustLiveState(snapshotText, productCatalogText, productQuoteText, fundBookText, null);
  }

  /**
   * 在同一保存绑定中设置 Rust live、产品状态、legacy 基金书或基金 runtime。
   *
   * @param snapshotText Rust 规范 live 快照
   * @param productCatalogText 可选 canonical 产品目录
   * @param productQuoteText 可选 canonical 商品报价快照
   * @param fundBookText 可选 legacy canonical 基金状态书
   * @param fundRuntimeText 可选 canonical 基金 runtime
   */
  public synchronized void bindRustLiveState(
      String snapshotText,
      String productCatalogText,
      String productQuoteText,
      String fundBookText,
      String fundRuntimeText) {
    bindRustLiveState(
        snapshotText, productCatalogText, productQuoteText, fundBookText, fundRuntimeText, null);
  }

  /**
   * 在同一保存绑定中设置 Rust live、产品状态、基金状态和 NPC 分红 runtime。
   *
   * @param snapshotText Rust 规范 live 快照
   * @param productCatalogText 可选 canonical 产品目录
   * @param productQuoteText 可选 canonical 商品报价快照
   * @param fundBookText 可选 legacy canonical 基金状态书
   * @param fundRuntimeText 可选 canonical 基金 runtime
   * @param dividendRuntimeText 可选 canonical NPC 分红 runtime
   */
  public synchronized void bindRustLiveState(
      String snapshotText,
      String productCatalogText,
      String productQuoteText,
      String fundBookText,
      String fundRuntimeText,
      String dividendRuntimeText) {
    requireOpen();
    if (fundBookText != null && fundRuntimeText != null) {
      throw new IllegalArgumentException(
          "legacy fund book and fund runtime cannot be bound together");
    }
    if (snapshotText == null) {
      if (productCatalogText != null
          || productQuoteText != null
          || fundBookText != null
          || fundRuntimeText != null
          || dividendRuntimeText != null) {
        throw new IllegalArgumentException(
            "product catalog, quotes, fund and dividend state require a Rust live snapshot");
      }
      rustLiveSnapshotText = null;
      rustProductCatalogText = null;
      rustProductQuoteText = null;
      rustFundBookText = null;
      rustFundRuntimeText = null;
      rustDividendRuntimeText = null;
      return;
    }
    String snapshot = Objects.requireNonNull(snapshotText, "snapshotText");
    RustLiveHistoryPartCodec.encode(
        snapshot,
        productCatalogText,
        productQuoteText,
        fundBookText,
        fundRuntimeText,
        dividendRuntimeText);
    rustLiveSnapshotText = snapshot;
    rustProductCatalogText = productCatalogText;
    rustProductQuoteText = productQuoteText;
    rustFundBookText = fundBookText;
    rustFundRuntimeText = fundRuntimeText;
    rustDividendRuntimeText = dividendRuntimeText;
  }

  /**
   * 返回从当前代际恢复的 Rust live canonical snapshot。
   *
   * @return 可选 Rust canonical live snapshot
   */
  public synchronized String rustLiveSnapshotText() {
    requireOpen();
    return rustLiveSnapshotText;
  }

  /**
   * 返回从当前代际恢复的 canonical 产品目录。
   *
   * @return 可选 canonical 产品目录
   */
  public synchronized String rustProductCatalogText() {
    requireOpen();
    return rustProductCatalogText;
  }

  /**
   * 返回从当前代际恢复的 canonical 商品报价快照。
   *
   * @return 可选 canonical 商品报价快照
   */
  public synchronized String rustProductQuoteText() {
    requireOpen();
    return rustProductQuoteText;
  }

  /**
   * 返回当前代际的 canonical 基金状态书。
   *
   * @return 可选 canonical 基金状态书
   */
  public synchronized String rustFundBookText() {
    requireOpen();
    return rustFundBookText;
  }

  /**
   * 返回当前代际的 canonical 基金 runtime。
   *
   * @return 可选 canonical 基金 runtime
   */
  public synchronized String rustFundRuntimeText() {
    requireOpen();
    return rustFundRuntimeText;
  }

  /**
   * 返回当前代际的 canonical NPC 分红 runtime。
   *
   * @return 可选 canonical NPC 分红 runtime
   */
  public synchronized String rustDividendRuntimeText() {
    requireOpen();
    return rustDividendRuntimeText;
  }

  /**
   * 从已选 active StateStore 代际恢复一个运行时。
   *
   * @param stateStore canonical 状态存储
   * @return 活动运行时协调器
   * @throws IllegalArgumentException 已选六域无法组成运行时快照时抛出
   * @throws IllegalStateException 未选出可写完整代际时抛出
   */
  public static CoreSessionRuntimePersistenceCoordinator restore(StateStore stateStore) {
    Objects.requireNonNull(stateStore, "stateStore");
    return restore(stateStore, stateStore.load(), StockRiskPolicyV1.currentRetailDefault(), null);
  }

  /** 从默认参数恢复运行时，并显式注入 runtime 组合身份端口。 */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore,
      CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity) {
    Objects.requireNonNull(stateStore, "stateStore");
    return restore(
        stateStore,
        stateStore.load(),
        StockRiskPolicyV1.currentRetailDefault(),
        SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
        null,
        OrderCapacityPolicyV1.defaults(),
        CompanyCatalogV1.empty(),
        null,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound(),
        CoreSessionRuntime.IndustryDisruptionValuationPortV1.unbound(),
        LedgerSnapshot.PortV1.unbound(),
        runtimeCompositionIdentity);
  }

  /**
   * 从待恢复快照解析运行时业务代次，供下一日市场来源与快照内市场身份保持一致。
   *
   * <p>StateStore 的 {@code selectedGeneration} 是存储提交代次，每次保存都会递增；运行时代次
   * 是市场、账本和参与者上下文的不可变业务身份。两者不能互换，否则重读档后的下一交易日会 用新的存储代次去拼接旧代次的参与者上下文并被 fail closed 拒绝。
   *
   * @param stateStore 待恢复的 canonical 状态存储
   * @param loaded 刚捕获或已升级的加载结果
   * @return 已选完整快照内部的运行时业务代次
   * @throws IllegalArgumentException 没有可写的完整已选快照时抛出
   */
  public static GenerationId runtimeGeneration(StateStore stateStore, LoadOutcome loaded) {
    Objects.requireNonNull(stateStore, "stateStore");
    Objects.requireNonNull(loaded, "loaded");
    LoadOutcome effective = loaded;
    if (stateStore instanceof SaveAttemptStateStore) {
      effective =
          CoreSessionRuntimeSaveBridge.resolvePendingAttempt(
              (SaveAttemptStateStore) stateStore, loaded);
    }
    if (!effective.writeAllowed() || effective.selectedPartTexts().isEmpty()) {
      throw new IllegalStateException(
          "StateStore did not select a writable complete generation: "
              + effective.diagnosticCode().orElse(effective.status().name()));
    }
    return CoreSessionRuntimeStateStoreMapper.decodeStoredWithHistory(effective.selectedPartTexts())
        .snapshot()
        .generationId();
  }

  /**
   * 从已捕获的 StateStore 加载结果恢复一个运行时。
   *
   * @param stateStore canonical 状态存储
   * @param loaded 恢复前刚捕获的不可变加载结果
   * @return 活动运行时协调器
   * @throws IllegalArgumentException 已选六域无法组成运行时快照时抛出
   * @throws IllegalStateException 未选出可写完整代际时抛出
   */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore, LoadOutcome loaded) {
    return restore(stateStore, loaded, StockRiskPolicyV1.currentRetailDefault(), null);
  }

  /** 从已捕获加载结果恢复运行时，并显式注入 runtime 组合身份端口。 */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore,
      LoadOutcome loaded,
      CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity) {
    return restore(
        stateStore,
        loaded,
        StockRiskPolicyV1.currentRetailDefault(),
        SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
        null,
        OrderCapacityPolicyV1.defaults(),
        CompanyCatalogV1.empty(),
        null,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound(),
        CoreSessionRuntime.IndustryDisruptionValuationPortV1.unbound(),
        LedgerSnapshot.PortV1.unbound(),
        runtimeCompositionIdentity);
  }

  /** 从已捕获加载结果恢复运行时，并同时注入账本摘要与 runtime 组合身份端口。 */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore,
      LoadOutcome loaded,
      LedgerSnapshot.PortV1 ledgerDigestPort,
      CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity) {
    return restore(
        stateStore,
        loaded,
        StockRiskPolicyV1.currentRetailDefault(),
        SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
        null,
        OrderCapacityPolicyV1.defaults(),
        CompanyCatalogV1.empty(),
        null,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound(),
        CoreSessionRuntime.IndustryDisruptionValuationPortV1.unbound(),
        ledgerDigestPort,
        runtimeCompositionIdentity);
  }

  /**
   * 使用从 Mod 设置重新加载的玩家风险阈值恢复运行时。
   *
   * @param stateStore canonical 状态存储
   * @param loaded 恢复前刚捕获的不可变加载结果
   * @param riskPolicy 供只读风险投影使用的已验证风险阈值
   * @return 活动运行时协调器
   * @throws IllegalArgumentException 已选六域无法组成运行时快照时抛出
   * @throws IllegalStateException 未选出可写完整代际时抛出
   */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore, LoadOutcome loaded, StockRiskPolicyV1 riskPolicy) {
    return restore(stateStore, loaded, riskPolicy, null);
  }

  /**
   * 使用玩家风险设置和活动已验证开盘源恢复运行时。
   *
   * @param stateStore canonical 状态存储
   * @param loaded 恢复前刚捕获的不可变加载结果
   * @param riskPolicy 供只读风险投影使用的已验证风险阈值
   * @param marketDayOpenSource 后续已验证开盘 bundle 来源，或 {@code null}
   * @return 活动运行时协调器
   * @throws IllegalArgumentException 已选六域无法组成运行时快照时抛出
   * @throws IllegalStateException 未选出可写完整代际时抛出
   */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore,
      LoadOutcome loaded,
      StockRiskPolicyV1 riskPolicy,
      MarketDayOpenSourceV1 marketDayOpenSource) {
    return restore(
        stateStore, loaded, riskPolicy, marketDayOpenSource, OrderCapacityPolicyV1.defaults());
  }

  /**
   * 使用玩家风险、开盘和订单容量设置恢复运行时。
   *
   * @param stateStore canonical 状态存储
   * @param loaded 恢复前刚捕获的不可变加载结果
   * @param riskPolicy 供只读风险投影使用的已验证风险阈值
   * @param marketDayOpenSource 后续已验证开盘 bundle 来源，或 {@code null}
   * @param orderCapacityPolicy 已验证的账户活动订单容量
   * @return 活动运行时协调器
   * @throws IllegalArgumentException 已选六域无法组成运行时快照时抛出
   * @throws IllegalStateException 未选出可写完整代际时抛出
   */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore,
      LoadOutcome loaded,
      StockRiskPolicyV1 riskPolicy,
      MarketDayOpenSourceV1 marketDayOpenSource,
      OrderCapacityPolicyV1 orderCapacityPolicy) {
    return restore(
        stateStore,
        loaded,
        riskPolicy,
        marketDayOpenSource,
        orderCapacityPolicy,
        CompanyCatalogV1.empty());
  }

  /**
   * 使用玩家风险、开盘、订单容量和当前公司目录恢复运行时。
   *
   * @param stateStore canonical 状态存储
   * @param loaded 恢复前刚捕获的不可变加载结果
   * @param riskPolicy 供只读风险投影使用的已验证风险阈值
   * @param marketDayOpenSource 后续已验证开盘 bundle 来源，或 {@code null}
   * @param orderCapacityPolicy 已验证的账户活动订单容量
   * @param companyCatalog 后续新公司身份与保存绑定使用的当前公司目录
   * @return 活动运行时协调器
   */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore,
      LoadOutcome loaded,
      StockRiskPolicyV1 riskPolicy,
      MarketDayOpenSourceV1 marketDayOpenSource,
      OrderCapacityPolicyV1 orderCapacityPolicy,
      CompanyCatalogV1 companyCatalog) {
    return restore(
        stateStore,
        loaded,
        riskPolicy,
        marketDayOpenSource,
        orderCapacityPolicy,
        companyCatalog,
        null);
  }

  /** 使用默认风险与容量策略恢复，并显式绑定 Rust 停产估值端口。 */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore,
      CoreSessionRuntime.IndustryDisruptionValuationPortV1 industryDisruptionValuation) {
    Objects.requireNonNull(stateStore, "stateStore");
    return restore(
        stateStore,
        stateStore.load(),
        StockRiskPolicyV1.currentRetailDefault(),
        SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
        null,
        OrderCapacityPolicyV1.defaults(),
        CompanyCatalogV1.empty(),
        null,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound(),
        industryDisruptionValuation,
        LedgerSnapshot.PortV1.unbound(),
        CoreSessionRuntimeCompositionIdentityV1.PortV1.unbound());
  }

  /** 使用默认策略恢复，并显式绑定停产估值与账本摘要端口。 */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore,
      CoreSessionRuntime.IndustryDisruptionValuationPortV1 industryDisruptionValuation,
      LedgerSnapshot.PortV1 ledgerDigestPort) {
    return restore(
        stateStore,
        industryDisruptionValuation,
        ledgerDigestPort,
        CoreSessionRuntimeCompositionIdentityV1.PortV1.unbound());
  }

  /** 使用默认风险与容量策略恢复，并显式注入停产与组合身份端口。 */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore,
      CoreSessionRuntime.IndustryDisruptionValuationPortV1 industryDisruptionValuation,
      CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity) {
    return restore(
        stateStore,
        industryDisruptionValuation,
        LedgerSnapshot.PortV1.unbound(),
        runtimeCompositionIdentity);
  }

  /** 使用默认策略恢复，并同时绑定停产估值、账本摘要与组合身份端口。 */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore,
      CoreSessionRuntime.IndustryDisruptionValuationPortV1 industryDisruptionValuation,
      LedgerSnapshot.PortV1 ledgerDigestPort,
      CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity) {
    Objects.requireNonNull(stateStore, "stateStore");
    return restore(
        stateStore,
        stateStore.load(),
        StockRiskPolicyV1.currentRetailDefault(),
        SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
        null,
        OrderCapacityPolicyV1.defaults(),
        CompanyCatalogV1.empty(),
        null,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound(),
        industryDisruptionValuation,
        ledgerDigestPort,
        runtimeCompositionIdentity);
  }

  /** 恢复运行时并显式注入公司目录、旧配置与组合身份端口。 */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore,
      LoadOutcome loaded,
      StockRiskPolicyV1 riskPolicy,
      MarketDayOpenSourceV1 marketDayOpenSource,
      OrderCapacityPolicyV1 orderCapacityPolicy,
      CompanyCatalogV1 companyCatalog,
      CampaignStartConfigurationV1 legacyCampaignStartConfiguration,
      CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity) {
    return restore(
        stateStore,
        loaded,
        riskPolicy,
        SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
        marketDayOpenSource,
        orderCapacityPolicy,
        companyCatalog,
        legacyCampaignStartConfiguration,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound(),
        CoreSessionRuntime.IndustryDisruptionValuationPortV1.unbound(),
        LedgerSnapshot.PortV1.unbound(),
        runtimeCompositionIdentity);
  }

  /**
   * 恢复运行时，并把旧 journal 缺失时解析出的开局配置在下次成功保存升级为 v5。
   *
   * @param stateStore canonical 状态存储
   * @param loaded 恢复前刚捕获的不可变加载结果
   * @param riskPolicy 固定零售风险策略
   * @param marketDayOpenSource 使用存档冻结配置构造的开盘源
   * @param orderCapacityPolicy 只限制新订单的中途可改容量策略
   * @param companyCatalog 后续新公司身份与保存绑定使用的当前公司目录
   * @param legacyCampaignStartConfiguration 旧 v1-v4 journal 的过渡开局配置；新 v5 存档传 {@code null}
   * @return 活动运行时协调器
   */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore,
      LoadOutcome loaded,
      StockRiskPolicyV1 riskPolicy,
      MarketDayOpenSourceV1 marketDayOpenSource,
      OrderCapacityPolicyV1 orderCapacityPolicy,
      CompanyCatalogV1 companyCatalog,
      CampaignStartConfigurationV1 legacyCampaignStartConfiguration) {
    return restore(
        stateStore,
        loaded,
        riskPolicy,
        SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
        marketDayOpenSource,
        orderCapacityPolicy,
        companyCatalog,
        legacyCampaignStartConfiguration);
  }

  /** 恢复运行时并显式注入账本摘要端口。 */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore,
      LoadOutcome loaded,
      StockRiskPolicyV1 riskPolicy,
      MarketDayOpenSourceV1 marketDayOpenSource,
      OrderCapacityPolicyV1 orderCapacityPolicy,
      CompanyCatalogV1 companyCatalog,
      CampaignStartConfigurationV1 legacyCampaignStartConfiguration,
      LedgerSnapshot.PortV1 ledgerDigestPort) {
    return restore(
        stateStore,
        loaded,
        riskPolicy,
        SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
        marketDayOpenSource,
        orderCapacityPolicy,
        companyCatalog,
        legacyCampaignStartConfiguration,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound(),
        CoreSessionRuntime.IndustryDisruptionValuationPortV1.unbound(),
        ledgerDigestPort,
        CoreSessionRuntimeCompositionIdentityV1.PortV1.unbound());
  }

  /** 恢复运行时并显式注入公司目录、旧配置、账本摘要与组合身份端口。 */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore,
      LoadOutcome loaded,
      StockRiskPolicyV1 riskPolicy,
      MarketDayOpenSourceV1 marketDayOpenSource,
      OrderCapacityPolicyV1 orderCapacityPolicy,
      CompanyCatalogV1 companyCatalog,
      CampaignStartConfigurationV1 legacyCampaignStartConfiguration,
      LedgerSnapshot.PortV1 ledgerDigestPort,
      CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity) {
    return restore(
        stateStore,
        loaded,
        riskPolicy,
        SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
        marketDayOpenSource,
        orderCapacityPolicy,
        companyCatalog,
        legacyCampaignStartConfiguration,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound(),
        CoreSessionRuntime.IndustryDisruptionValuationPortV1.unbound(),
        ledgerDigestPort,
        runtimeCompositionIdentity);
  }

  /**
   * 恢复运行时并注入已提交股票风险投影端口。
   *
   * @param stateStore canonical 状态存储
   * @param loaded 恢复前刚捕获的不可变加载结果
   * @param riskPolicy 固定零售风险策略
   * @param stockRiskEvaluation Rust 已提交风险投影端口
   * @param marketDayOpenSource 使用存档冻结配置构造的开盘源
   * @param orderCapacityPolicy 只限制新订单的中途可改容量策略
   * @param companyCatalog 后续新公司身份与保存绑定使用的当前公司目录
   * @param legacyCampaignStartConfiguration 旧 v1-v4 journal 的过渡开局配置；新 v5 存档传 {@code null}
   * @return 活动运行时协调器
   */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore,
      LoadOutcome loaded,
      StockRiskPolicyV1 riskPolicy,
      SessionRuntimeRiskProjectionV1.RuntimeRiskEvaluationPortV1 stockRiskEvaluation,
      MarketDayOpenSourceV1 marketDayOpenSource,
      OrderCapacityPolicyV1 orderCapacityPolicy,
      CompanyCatalogV1 companyCatalog,
      CampaignStartConfigurationV1 legacyCampaignStartConfiguration) {
    return restore(
        stateStore,
        loaded,
        riskPolicy,
        stockRiskEvaluation,
        marketDayOpenSource,
        orderCapacityPolicy,
        companyCatalog,
        legacyCampaignStartConfiguration,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound());
  }

  /**
   * 恢复运行时并注入已提交股票风险与市场价格转移端口。
   *
   * @param stateStore canonical 状态存储
   * @param loaded 恢复前刚捕获的不可变加载结果
   * @param riskPolicy 固定零售风险策略
   * @param stockRiskEvaluation Rust 已提交风险投影端口
   * @param marketDayOpenSource 使用存档冻结配置构造的开盘源
   * @param orderCapacityPolicy 只限制新订单的中途可改容量策略
   * @param companyCatalog 后续新公司身份与保存绑定使用的当前公司目录
   * @param legacyCampaignStartConfiguration 旧 v1-v4 journal 的过渡开局配置；新 v5 存档传 {@code null}
   * @param priceTransition Rust 单源市场价格转移端口
   * @return 活动运行时协调器
   */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore,
      LoadOutcome loaded,
      StockRiskPolicyV1 riskPolicy,
      SessionRuntimeRiskProjectionV1.RuntimeRiskEvaluationPortV1 stockRiskEvaluation,
      MarketDayOpenSourceV1 marketDayOpenSource,
      OrderCapacityPolicyV1 orderCapacityPolicy,
      CompanyCatalogV1 companyCatalog,
      CampaignStartConfigurationV1 legacyCampaignStartConfiguration,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition) {
    return restore(
        stateStore,
        loaded,
        riskPolicy,
        stockRiskEvaluation,
        marketDayOpenSource,
        orderCapacityPolicy,
        companyCatalog,
        legacyCampaignStartConfiguration,
        priceTransition,
        CoreSessionRuntime.IndustryDisruptionValuationPortV1.unbound());
  }

  /** 恢复运行时并显式注入市场价格与账本摘要端口。 */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore,
      LoadOutcome loaded,
      StockRiskPolicyV1 riskPolicy,
      SessionRuntimeRiskProjectionV1.RuntimeRiskEvaluationPortV1 stockRiskEvaluation,
      MarketDayOpenSourceV1 marketDayOpenSource,
      OrderCapacityPolicyV1 orderCapacityPolicy,
      CompanyCatalogV1 companyCatalog,
      CampaignStartConfigurationV1 legacyCampaignStartConfiguration,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition,
      LedgerSnapshot.PortV1 ledgerDigestPort) {
    return restore(
        stateStore,
        loaded,
        riskPolicy,
        stockRiskEvaluation,
        marketDayOpenSource,
        orderCapacityPolicy,
        companyCatalog,
        legacyCampaignStartConfiguration,
        priceTransition,
        CoreSessionRuntime.IndustryDisruptionValuationPortV1.unbound(),
        ledgerDigestPort,
        CoreSessionRuntimeCompositionIdentityV1.PortV1.unbound());
  }

  /** 恢复运行时并同时注入市场价格、账本摘要与 runtime 组合身份端口。 */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore,
      LoadOutcome loaded,
      StockRiskPolicyV1 riskPolicy,
      SessionRuntimeRiskProjectionV1.RuntimeRiskEvaluationPortV1 stockRiskEvaluation,
      MarketDayOpenSourceV1 marketDayOpenSource,
      OrderCapacityPolicyV1 orderCapacityPolicy,
      CompanyCatalogV1 companyCatalog,
      CampaignStartConfigurationV1 legacyCampaignStartConfiguration,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition,
      LedgerSnapshot.PortV1 ledgerDigestPort,
      CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity) {
    return restore(
        stateStore,
        loaded,
        riskPolicy,
        stockRiskEvaluation,
        marketDayOpenSource,
        orderCapacityPolicy,
        companyCatalog,
        legacyCampaignStartConfiguration,
        priceTransition,
        CoreSessionRuntime.IndustryDisruptionValuationPortV1.unbound(),
        ledgerDigestPort,
        runtimeCompositionIdentity);
  }

  /** 恢复运行时并额外注入 Rust 停产现金流暴露与差分重估端口。 */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore,
      LoadOutcome loaded,
      StockRiskPolicyV1 riskPolicy,
      SessionRuntimeRiskProjectionV1.RuntimeRiskEvaluationPortV1 stockRiskEvaluation,
      MarketDayOpenSourceV1 marketDayOpenSource,
      OrderCapacityPolicyV1 orderCapacityPolicy,
      CompanyCatalogV1 companyCatalog,
      CampaignStartConfigurationV1 legacyCampaignStartConfiguration,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition,
      CoreSessionRuntime.IndustryDisruptionValuationPortV1 industryDisruptionValuation) {
    return restore(
        stateStore,
        loaded,
        riskPolicy,
        stockRiskEvaluation,
        marketDayOpenSource,
        orderCapacityPolicy,
        companyCatalog,
        legacyCampaignStartConfiguration,
        priceTransition,
        industryDisruptionValuation,
        LedgerSnapshot.PortV1.unbound(),
        CoreSessionRuntimeCompositionIdentityV1.PortV1.unbound());
  }

  /** 恢复运行时并注入完整 Rust 价格、停产与账本摘要端口。 */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore,
      LoadOutcome loaded,
      StockRiskPolicyV1 riskPolicy,
      SessionRuntimeRiskProjectionV1.RuntimeRiskEvaluationPortV1 stockRiskEvaluation,
      MarketDayOpenSourceV1 marketDayOpenSource,
      OrderCapacityPolicyV1 orderCapacityPolicy,
      CompanyCatalogV1 companyCatalog,
      CampaignStartConfigurationV1 legacyCampaignStartConfiguration,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition,
      CoreSessionRuntime.IndustryDisruptionValuationPortV1 industryDisruptionValuation,
      LedgerSnapshot.PortV1 ledgerDigestPort) {
    return restore(
        stateStore,
        loaded,
        riskPolicy,
        stockRiskEvaluation,
        marketDayOpenSource,
        orderCapacityPolicy,
        companyCatalog,
        legacyCampaignStartConfiguration,
        priceTransition,
        industryDisruptionValuation,
        ledgerDigestPort,
        CoreSessionRuntimeCompositionIdentityV1.PortV1.unbound());
  }

  /** 恢复运行时并显式注入价格转移与 runtime 组合身份端口。 */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore,
      LoadOutcome loaded,
      StockRiskPolicyV1 riskPolicy,
      SessionRuntimeRiskProjectionV1.RuntimeRiskEvaluationPortV1 stockRiskEvaluation,
      MarketDayOpenSourceV1 marketDayOpenSource,
      OrderCapacityPolicyV1 orderCapacityPolicy,
      CompanyCatalogV1 companyCatalog,
      CampaignStartConfigurationV1 legacyCampaignStartConfiguration,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition,
      CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity) {
    return restore(
        stateStore,
        loaded,
        riskPolicy,
        stockRiskEvaluation,
        marketDayOpenSource,
        orderCapacityPolicy,
        companyCatalog,
        legacyCampaignStartConfiguration,
        priceTransition,
        CoreSessionRuntime.IndustryDisruptionValuationPortV1.unbound(),
        LedgerSnapshot.PortV1.unbound(),
        runtimeCompositionIdentity);
  }

  /** 恢复运行时并注入完整 Rust 价格、停产、账本摘要与组合身份端口。 */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore,
      LoadOutcome loaded,
      StockRiskPolicyV1 riskPolicy,
      SessionRuntimeRiskProjectionV1.RuntimeRiskEvaluationPortV1 stockRiskEvaluation,
      MarketDayOpenSourceV1 marketDayOpenSource,
      OrderCapacityPolicyV1 orderCapacityPolicy,
      CompanyCatalogV1 companyCatalog,
      CampaignStartConfigurationV1 legacyCampaignStartConfiguration,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition,
      CoreSessionRuntime.IndustryDisruptionValuationPortV1 industryDisruptionValuation,
      LedgerSnapshot.PortV1 ledgerDigestPort,
      CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity) {
    Objects.requireNonNull(stateStore, "stateStore");
    Objects.requireNonNull(loaded, "loaded");
    Objects.requireNonNull(riskPolicy, "riskPolicy");
    Objects.requireNonNull(stockRiskEvaluation, "stockRiskEvaluation");
    Objects.requireNonNull(orderCapacityPolicy, "orderCapacityPolicy");
    Objects.requireNonNull(companyCatalog, "companyCatalog");
    Objects.requireNonNull(priceTransition, "priceTransition");
    Objects.requireNonNull(industryDisruptionValuation, "industryDisruptionValuation");
    Objects.requireNonNull(ledgerDigestPort, "ledgerDigestPort");
    Objects.requireNonNull(runtimeCompositionIdentity, "runtimeCompositionIdentity");
    LoadOutcome effective = loaded;
    if (stateStore instanceof SaveAttemptStateStore) {
      effective =
          CoreSessionRuntimeSaveBridge.resolvePendingAttempt(
              (SaveAttemptStateStore) stateStore, loaded);
    }
    if (!effective.writeAllowed() || effective.selectedPartTexts().isEmpty()) {
      throw new IllegalStateException(
          "StateStore did not select a writable complete generation: "
              + effective.diagnosticCode().orElse(effective.status().name()));
    }
    Map<GenerationDomain, String> parts = effective.selectedPartTexts();
    DecodedStoredRuntimeParts decoded =
        CoreSessionRuntimeStateStoreMapper.decodeStoredWithHistory(parts);
    SectorBourseJournalSnapshotV1 journal =
        SectorBourseJournalCodec.decode(parts.get(GenerationDomain.JOURNAL));
    CoreSessionRuntime.Builder builder =
        CoreSessionRuntime.builder()
            .withSealedStateSnapshot(decoded.snapshot())
            .withRiskPolicy(riskPolicy)
            .withStockRiskEvaluationPort(stockRiskEvaluation)
            .withOrderCapacityPolicy(orderCapacityPolicy)
            .withCompanyCatalog(companyCatalog)
            .withPriceTransitionPort(priceTransition)
            .withRuntimeCompositionIdentityPort(runtimeCompositionIdentity)
            .withIndustryDisruptionValuationPort(industryDisruptionValuation)
            .withLedgerDigestPort(ledgerDigestPort)
            .withIndustryDisruptionLedger(journal.industryDisruptionLedger());
    if (marketDayOpenSource != null) {
      builder.withMarketDayOpenSource(marketDayOpenSource);
    }
    CoreSessionRuntime runtime = builder.build();
    CoreSessionRuntimePersistenceCoordinator coordinator =
        new CoreSessionRuntimePersistenceCoordinator(
            runtime,
            stateStore,
            parts.get(GenerationDomain.JOURNAL),
            decoded.rustLiveSnapshotText(),
            decoded.rustProductCatalogText(),
            decoded.rustProductQuoteText(),
            decoded.rustFundBookText(),
            decoded.rustFundRuntimeText(),
            decoded.rustDividendRuntimeText(),
            parts,
            legacyCampaignStartConfiguration);
    coordinator.bindCompanyCatalog(companyCatalog);
    coordinator.initializeRestoredWriteGate(effective.writeAllowed());
    return coordinator;
  }

  /** 使用默认策略恢复，并显式注入账本规范排序与快照摘要端口。 */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore, LedgerSnapshot.PortV1 ledgerDigestPort) {
    Objects.requireNonNull(stateStore, "stateStore");
    return restore(
        stateStore,
        stateStore.load(),
        StockRiskPolicyV1.currentRetailDefault(),
        SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
        null,
        OrderCapacityPolicyV1.defaults(),
        CompanyCatalogV1.empty(),
        null,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound(),
        CoreSessionRuntime.IndustryDisruptionValuationPortV1.unbound(),
        ledgerDigestPort,
        CoreSessionRuntimeCompositionIdentityV1.PortV1.unbound());
  }

  /** 使用默认策略恢复，并同时注入账本摘要与 runtime 组合身份端口。 */
  public static CoreSessionRuntimePersistenceCoordinator restore(
      StateStore stateStore,
      LedgerSnapshot.PortV1 ledgerDigestPort,
      CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity) {
    Objects.requireNonNull(stateStore, "stateStore");
    return restore(
        stateStore,
        stateStore.load(),
        StockRiskPolicyV1.currentRetailDefault(),
        SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
        null,
        OrderCapacityPolicyV1.defaults(),
        CompanyCatalogV1.empty(),
        null,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound(),
        CoreSessionRuntime.IndustryDisruptionValuationPortV1.unbound(),
        ledgerDigestPort,
        runtimeCompositionIdentity);
  }

  /**
   * 从显式 MARKET v5 代次恢复 sealed 运行时。
   *
   * <p>普通生产保存已写 v5；本入口保留为迁移和测试的严格 v5 断言，v1-v4 会被拒绝而不是静默转换。
   *
   * @param stateStore canonical 状态存储
   * @return sealed 运行时协调器
   */
  public static CoreSessionRuntimePersistenceCoordinator restoreSealed(StateStore stateStore) {
    Objects.requireNonNull(stateStore, "stateStore");
    return restoreSealed(
        stateStore,
        stateStore.load(),
        StockRiskPolicyV1.currentRetailDefault(),
        null,
        OrderCapacityPolicyV1.defaults(),
        CompanyCatalogV1.empty(),
        null);
  }

  /**
   * 使用显式运行参数从 MARKET v5 代次恢复 sealed 运行时。
   *
   * @param stateStore canonical 状态存储
   * @param loaded 恢复前刚捕获的不可变加载结果
   * @param riskPolicy 玩家风险阈值
   * @param marketDayOpenSource 后续开盘来源或 {@code null}
   * @param orderCapacityPolicy 只限制新订单的当前容量策略
   * @param companyCatalog 后续新公司身份使用的当前目录
   * @param legacyCampaignStartConfiguration 旧 journal 过渡配置或 {@code null}
   * @return sealed 运行时协调器
   */
  public static CoreSessionRuntimePersistenceCoordinator restoreSealed(
      StateStore stateStore,
      LoadOutcome loaded,
      StockRiskPolicyV1 riskPolicy,
      MarketDayOpenSourceV1 marketDayOpenSource,
      OrderCapacityPolicyV1 orderCapacityPolicy,
      CompanyCatalogV1 companyCatalog,
      CampaignStartConfigurationV1 legacyCampaignStartConfiguration) {
    return restoreSealed(
        stateStore,
        loaded,
        riskPolicy,
        marketDayOpenSource,
        orderCapacityPolicy,
        companyCatalog,
        legacyCampaignStartConfiguration,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound());
  }

  /**
   * 使用显式 Rust 价格与冲击转移端口恢复 MARKET v5 sealed 运行时。
   *
   * @param stateStore canonical 状态存储
   * @param loaded 恢复前刚捕获的不可变加载结果
   * @param riskPolicy 玩家风险阈值
   * @param marketDayOpenSource 后续开盘来源或 {@code null}
   * @param orderCapacityPolicy 只限制新订单的当前容量策略
   * @param companyCatalog 后续新公司身份使用的当前目录
   * @param legacyCampaignStartConfiguration 旧 journal 过渡配置或 {@code null}
   * @param priceTransition Rust 单源市场价格与冲击转移端口
   * @return sealed 运行时协调器
   */
  public static CoreSessionRuntimePersistenceCoordinator restoreSealed(
      StateStore stateStore,
      LoadOutcome loaded,
      StockRiskPolicyV1 riskPolicy,
      MarketDayOpenSourceV1 marketDayOpenSource,
      OrderCapacityPolicyV1 orderCapacityPolicy,
      CompanyCatalogV1 companyCatalog,
      CampaignStartConfigurationV1 legacyCampaignStartConfiguration,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition) {
    return restoreSealed(
        stateStore,
        loaded,
        riskPolicy,
        marketDayOpenSource,
        orderCapacityPolicy,
        companyCatalog,
        legacyCampaignStartConfiguration,
        priceTransition,
        LedgerSnapshot.PortV1.unbound(),
        CoreSessionRuntimeCompositionIdentityV1.PortV1.unbound());
  }

  /** 使用显式 Rust 价格与账本摘要端口恢复 MARKET v5 sealed 运行时。 */
  public static CoreSessionRuntimePersistenceCoordinator restoreSealed(
      StateStore stateStore,
      LoadOutcome loaded,
      StockRiskPolicyV1 riskPolicy,
      MarketDayOpenSourceV1 marketDayOpenSource,
      OrderCapacityPolicyV1 orderCapacityPolicy,
      CompanyCatalogV1 companyCatalog,
      CampaignStartConfigurationV1 legacyCampaignStartConfiguration,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition,
      LedgerSnapshot.PortV1 ledgerDigestPort) {
    return restoreSealed(
        stateStore,
        loaded,
        riskPolicy,
        marketDayOpenSource,
        orderCapacityPolicy,
        companyCatalog,
        legacyCampaignStartConfiguration,
        priceTransition,
        ledgerDigestPort,
        CoreSessionRuntimeCompositionIdentityV1.PortV1.unbound());
  }

  /** 使用显式 Rust 价格与组合身份端口恢复 MARKET v5 sealed 运行时。 */
  public static CoreSessionRuntimePersistenceCoordinator restoreSealed(
      StateStore stateStore,
      LoadOutcome loaded,
      StockRiskPolicyV1 riskPolicy,
      MarketDayOpenSourceV1 marketDayOpenSource,
      OrderCapacityPolicyV1 orderCapacityPolicy,
      CompanyCatalogV1 companyCatalog,
      CampaignStartConfigurationV1 legacyCampaignStartConfiguration,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition,
      CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity) {
    return restoreSealed(
        stateStore,
        loaded,
        riskPolicy,
        marketDayOpenSource,
        orderCapacityPolicy,
        companyCatalog,
        legacyCampaignStartConfiguration,
        priceTransition,
        LedgerSnapshot.PortV1.unbound(),
        runtimeCompositionIdentity);
  }

  /** 使用显式 Rust 价格、账本摘要与组合身份端口恢复 MARKET v5 sealed 运行时。 */
  public static CoreSessionRuntimePersistenceCoordinator restoreSealed(
      StateStore stateStore,
      LoadOutcome loaded,
      StockRiskPolicyV1 riskPolicy,
      MarketDayOpenSourceV1 marketDayOpenSource,
      OrderCapacityPolicyV1 orderCapacityPolicy,
      CompanyCatalogV1 companyCatalog,
      CampaignStartConfigurationV1 legacyCampaignStartConfiguration,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition,
      LedgerSnapshot.PortV1 ledgerDigestPort,
      CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity) {
    Objects.requireNonNull(stateStore, "stateStore");
    Objects.requireNonNull(loaded, "loaded");
    Objects.requireNonNull(riskPolicy, "riskPolicy");
    Objects.requireNonNull(orderCapacityPolicy, "orderCapacityPolicy");
    Objects.requireNonNull(companyCatalog, "companyCatalog");
    Objects.requireNonNull(priceTransition, "priceTransition");
    Objects.requireNonNull(ledgerDigestPort, "ledgerDigestPort");
    Objects.requireNonNull(runtimeCompositionIdentity, "runtimeCompositionIdentity");
    LoadOutcome effective = loaded;
    if (stateStore instanceof SaveAttemptStateStore) {
      effective =
          CoreSessionRuntimeSaveBridge.resolvePendingAttempt(
              (SaveAttemptStateStore) stateStore, loaded);
    }
    if (!effective.writeAllowed() || effective.selectedPartTexts().isEmpty()) {
      throw new IllegalStateException(
          "StateStore did not select a writable complete sealed generation: "
              + effective.diagnosticCode().orElse(effective.status().name()));
    }
    Map<GenerationDomain, String> parts = effective.selectedPartTexts();
    DecodedSealedRuntimeParts decoded =
        CoreSessionRuntimeStateStoreMapper.decodeSealedWithHistory(parts);
    SectorBourseJournalSnapshotV1 journal =
        SectorBourseJournalCodec.decode(parts.get(GenerationDomain.JOURNAL));
    CoreSessionRuntime.Builder builder =
        CoreSessionRuntime.builder()
            .withSealedStateSnapshot(decoded.snapshot())
            .withRiskPolicy(riskPolicy)
            .withOrderCapacityPolicy(orderCapacityPolicy)
            .withCompanyCatalog(companyCatalog)
            .withPriceTransitionPort(priceTransition)
            .withLedgerDigestPort(ledgerDigestPort)
            .withRuntimeCompositionIdentityPort(runtimeCompositionIdentity)
            .withIndustryDisruptionLedger(journal.industryDisruptionLedger());
    if (marketDayOpenSource != null) {
      builder.withMarketDayOpenSource(marketDayOpenSource);
    }
    CoreSessionRuntime runtime = builder.build();
    CoreSessionRuntimePersistenceCoordinator coordinator =
        new CoreSessionRuntimePersistenceCoordinator(
            runtime,
            stateStore,
            parts.get(GenerationDomain.JOURNAL),
            decoded.rustLiveSnapshotText(),
            decoded.rustProductCatalogText(),
            decoded.rustProductQuoteText(),
            decoded.rustFundBookText(),
            decoded.rustFundRuntimeText(),
            decoded.rustDividendRuntimeText(),
            parts,
            legacyCampaignStartConfiguration);
    coordinator.bindCompanyCatalog(companyCatalog);
    coordinator.initializeRestoredWriteGate(effective.writeAllowed());
    return coordinator;
  }

  /**
   * 为新存档创建并提交第一代。
   *
   * <p>创建过程 fail closed：store 必须报告 {@link LoadStatus#NEW}，且初始保存确认后才能返回 协调器。首次保存未确认时关闭给定运行时并抛出异常。
   *
   * @param stateStore 空的 canonical state store
   * @param runtime 完整组装的新鲜运行时
   * @param openingJournalText canonical 期初余额 journal
   * @param attemptId 唯一 visible-ASCII save-attempt id
   * @param metadata canonical 首根 metadata
   * @return 持有已提交运行时的协调器
   * @throws IllegalArgumentException journal 或 metadata 非法时抛出
   * @throws IllegalStateException store 非空或首次保存未确认时抛出
   */
  public static CoreSessionRuntimePersistenceCoordinator createFresh(
      StateStore stateStore,
      CoreSessionRuntime runtime,
      String openingJournalText,
      String attemptId,
      RootMetadata metadata) {
    return createFresh(
        stateStore, runtime, openingJournalText, attemptId, metadata, CompanyCatalogV1.empty());
  }

  /**
   * 为新存档创建第一代，并在首保前绑定公司目录兼容身份。
   *
   * @param stateStore 空的 canonical state store
   * @param runtime 完整组装的新鲜运行时
   * @param openingJournalText canonical 期初余额 journal
   * @param attemptId 唯一 visible-ASCII save-attempt id
   * @param metadata canonical 首根 metadata
   * @param catalog 当前公司目录
   * @return 持有已提交运行时的协调器
   */
  public static CoreSessionRuntimePersistenceCoordinator createFresh(
      StateStore stateStore,
      CoreSessionRuntime runtime,
      String openingJournalText,
      String attemptId,
      RootMetadata metadata,
      CompanyCatalogV1 catalog) {
    Objects.requireNonNull(stateStore, "stateStore");
    Objects.requireNonNull(runtime, "runtime");
    Objects.requireNonNull(openingJournalText, "openingJournalText");
    Objects.requireNonNull(attemptId, "attemptId");
    Objects.requireNonNull(metadata, "metadata");
    Objects.requireNonNull(catalog, "catalog");
    LoadOutcome loaded = stateStore.load();
    if (loaded.status() != LoadStatus.NEW || !loaded.selectedPartTexts().isEmpty()) {
      runtime.close();
      throw new IllegalStateException("fresh runtime requires an empty StateStore");
    }
    CoreSessionRuntimePersistenceCoordinator coordinator =
        new CoreSessionRuntimePersistenceCoordinator(
            runtime,
            stateStore,
            openingJournalText,
            null,
            null,
            null,
            null,
            null,
            null,
            Collections.<GenerationDomain, String>emptyMap(),
            null);
    coordinator.bindCompanyCatalog(catalog);
    SaveAttemptResult result =
        coordinator.save(attemptId, metadata, SaveWriteModeV1.ORDINARY, null, null);
    if (!result.confirmed()) {
      coordinator.close();
      throw new IllegalStateException(
          "fresh runtime first save was not confirmed: "
              + result.phase().name()
              + " "
              + result.diagnosticCode().orElse("no diagnostic"));
    }
    return coordinator;
  }

  /**
   * 捕获当前运行时并写入一个完整 root-last 代际。
   *
   * @param attemptId 唯一 visible-ASCII save-attempt id
   * @param metadata 本次 attempt 的 canonical root metadata
   * @param writeMode 普通保存或 Save As
   * @param recoveryText 可选精确恢复证据
   * @param saveAttemptRecoveryText 可选独立 save-attempt sidecar
   * @return 不可变 StateStore 保存结果
   */
  public synchronized SaveAttemptResult save(
      String attemptId,
      RootMetadata metadata,
      SaveWriteModeV1 writeMode,
      String recoveryText,
      String saveAttemptRecoveryText) {
    requireOpen();
    CoreSessionRuntimeSealedSnapshotV1 liveSnapshot = runtime.captureSealedStateSnapshot();
    String journalText = currentSealedJournalText(liveSnapshot);
    CoreSessionRuntimeSealedSnapshotV1 snapshot =
        liveSnapshot.recompact(PRODUCTION_RETAINED_STATES_PER_LANE);
    SaveRequest request =
        prepareSaveRequest(
            attemptId,
            metadata,
            journalText,
            snapshot,
            writeMode,
            recoveryText,
            saveAttemptRecoveryText);
    SaveAttemptResult result = stateStore.save(request);
    writeGateOpen = storageAttemptCanContinue(result);
    if (result.confirmed()) {
      currentPartTexts = request.partTexts();
    }
    return result;
  }

  /**
   * 准备一个不可变运行时保存请求，但不提交。
   *
   * <p>运行时在变更屏障内捕获并映射到六个 canonical 域。持久化适配器借此绑定候选专属 save-attempt sidecar，同时继续使用现有 StateStore
   * root-last 状态机。
   *
   * @param attemptId 请求使用的 save-attempt id
   * @param metadata 本次 attempt 的 root metadata
   * @param writeMode 普通保存或 Save As
   * @param recoveryText 可选恢复证据
   * @return 不含 save-attempt sidecar 的不可变保存请求
   */
  synchronized SaveRequest prepareSaveRequest(
      String attemptId, RootMetadata metadata, SaveWriteModeV1 writeMode, String recoveryText) {
    requireOpen();
    CoreSessionRuntimeSealedSnapshotV1 liveSnapshot = runtime.captureSealedStateSnapshot();
    String journalText = currentSealedJournalText(liveSnapshot);
    CoreSessionRuntimeSealedSnapshotV1 snapshot =
        liveSnapshot.recompact(PRODUCTION_RETAINED_STATES_PER_LANE);
    return prepareSaveRequest(
        attemptId, metadata, journalText, snapshot, writeMode, recoveryText, null);
  }

  /**
   * 准备一个钱包 journal checkpoint 请求，但不提交。
   *
   * @param walletJournal 完整钱包 journal 快照
   * @param attemptId checkpoint attempt 标识
   * @param metadata checkpoint root 元数据
   * @return 不含 save-attempt sidecar 的不可变保存请求
   */
  synchronized SaveRequest prepareWalletJournalRequest(
      WalletSagaJournalSnapshotV1 walletJournal,
      String attemptId,
      RootMetadata metadata,
      WalletPersistenceScopeV1 scope) {
    requireOpen();
    Objects.requireNonNull(walletJournal, "walletJournal");
    Objects.requireNonNull(attemptId, "attemptId");
    Objects.requireNonNull(metadata, "metadata");
    Objects.requireNonNull(scope, "scope");
    if (!writeGateOpen || currentPartTexts.isEmpty()) {
      writeGateOpen = false;
      throw new IllegalStateException(
          "wallet checkpoint requires a cached writable active generation");
    }
    Map<GenerationDomain, String> currentParts = currentPartTexts;
    SectorBourseJournalSnapshotV1 current =
        SectorBourseJournalCodec.decode(currentParts.get(GenerationDomain.JOURNAL));
    List<CompanyLifecycleStateV1> companyStates = runtime.companyLifecycle().all();
    IndustryDisruptionLedgerSnapshotV1 activeLedger =
        runtime.industryDisruptionLedger().orElse(current.industryDisruptionLedger());
    SectorBourseJournalSnapshotV1 composed =
        new SectorBourseJournalSnapshotV1(
            current.openingBalance(),
            walletJournal,
            currentCompanyCatalogBindings(current, companyStates),
            current.companyNewsArchive(),
            activeLedger,
            current.campaignStartConfiguration().orElse(legacyCampaignStartConfiguration));
    Map<GenerationDomain, String> parts =
        scope == WalletPersistenceScopeV1.JOURNAL_ONLY
            ? CoreSessionRuntimeStateStoreMapper.encodeWalletJournalOnlyCheckpoint(
                currentParts, SectorBourseJournalCodec.encode(composed))
            : CoreSessionRuntimeStateStoreMapper.encodeWalletJournalCheckpoint(
                runtime.captureAccountsPersistenceSnapshot(),
                currentParts,
                SectorBourseJournalCodec.encode(composed));
    return new SaveRequest(attemptId, parts, null, metadata, SaveWriteModeV1.ORDINARY, null);
  }

  /**
   * 捕获协调器当前可见的 journal。
   *
   * @return 已验证 journal 快照
   * @throws IllegalStateException 协调器已关闭或 journal 非 canonical 时抛出
   */
  public synchronized SectorBourseJournalSnapshotV1 journalSnapshot() {
    requireOpen();
    return SectorBourseJournalCodec.decode(
        currentSealedJournalText(runtime.captureSealedStateSnapshot()));
  }

  /**
   * 钱包副作用继续前，提交一个钱包 journal checkpoint 代际。
   *
   * <p>期初余额部分必须与运行时已绑定内容完全一致，只替换钱包 journal 部分。返回结果具有权威性： {@link SaveAttemptResult#confirmed()} 不为
   * {@code true} 时调用方不得继续。
   *
   * @param walletJournal 待持久化完整钱包 journal 快照
   * @param attemptId 唯一 visible-ASCII checkpoint attempt id
   * @param metadata checkpoint root 元数据
   * @return 不可变 StateStore 结果
   * @throws NullPointerException 参数为 {@code null} 时抛出
   * @throws IllegalStateException 协调器已关闭或当前 journal 非法时抛出
   */
  public synchronized SaveAttemptResult checkpointWalletJournal(
      WalletSagaJournalSnapshotV1 walletJournal,
      String attemptId,
      RootMetadata metadata,
      WalletPersistenceScopeV1 scope) {
    SaveRequest request = prepareWalletJournalRequest(walletJournal, attemptId, metadata, scope);
    SaveAttemptResult result = stateStore.save(request);
    writeGateOpen = storageAttemptCanContinue(result);
    if (result.confirmed()) {
      currentPartTexts = request.partTexts();
    }
    return result;
  }

  /**
   * 返回供应用命令和读端口使用的活动运行时。
   *
   * @return 活动运行时
   * @throws IllegalStateException 协调器已关闭时抛出
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The coordinator is the explicit live-runtime owner; "
              + "every returned mutation remains guarded by the runtime barrier.")
  public synchronized CoreSessionRuntime runtime() {
    requireOpen();
    return runtime;
  }

  /**
   * 判断业务修改是否可通过当前活动运行时继续。
   *
   * @return 仅当运行时开启且 StateStore 写门禁开启时为 {@code true}
   */
  public synchronized boolean writesAllowed() {
    requireOpen();
    return !runtime.isClosed() && writeGateOpen;
  }

  /** 恢复完成后在同一监视器内安装已验证的初始写门。 */
  private synchronized void initializeRestoredWriteGate(boolean writesAllowed) {
    writeGateOpen = writesAllowed;
  }

  /** 保存桥在创建或结算 sidecar 后同步轻量写门。 */
  synchronized void observeSaveAttemptStorage(
      SaveAttemptResult result, SaveRequest prepared, boolean sidecarPending) {
    Objects.requireNonNull(result, "result");
    Objects.requireNonNull(prepared, "prepared");
    writeGateOpen =
        sidecarPending
            ? !result.confirmed() && storageAttemptCanContinue(result)
            : storageAttemptCanContinue(result);
    if (result.confirmed()) {
      currentPartTexts = prepared.partTexts();
    }
  }

  /** 保存桥在回调或 CAS 结算后同步权威写门。 */
  synchronized void observeSaveAttemptSettlement(SaveAttemptSettlementResultV1 result) {
    writeGateOpen = Objects.requireNonNull(result, "result").writesAllowed();
  }

  /** 关闭持有的运行时。 */
  @Override
  public synchronized void close() {
    if (!closed) {
      writeGateOpen = false;
      runtime.close();
      closed = true;
    }
  }

  private void requireOpen() {
    if (closed) {
      throw new IllegalStateException("runtime persistence coordinator is closed");
    }
  }

  private String currentSealedJournalText(CoreSessionRuntimeSealedSnapshotV1 runtimeSnapshot) {
    return withDerivedJournal(
        runtimeSnapshot.companyLifecycle().states(),
        CompanyNewsArchiveDerivationV1.derive(runtimeSnapshot),
        runtime.industryDisruptionLedger().orElse(IndustryDisruptionLedgerSnapshotV1.empty()));
  }

  private String withDerivedJournal(
      List<CompanyLifecycleStateV1> companyStates,
      CompanyNewsArchiveSnapshotV1 archive,
      IndustryDisruptionLedgerSnapshotV1 ledger) {
    SectorBourseJournalSnapshotV1 current = SectorBourseJournalCodec.decode(sourceJournalText());
    return encodeJournal(
        current,
        companyStates,
        CompanyNewsArchiveDerivationV1.merge(currentNewsArchive(), archive),
        ledger);
  }

  private String encodeJournal(
      SectorBourseJournalSnapshotV1 current,
      List<CompanyLifecycleStateV1> companyStates,
      CompanyNewsArchiveSnapshotV1 archive,
      IndustryDisruptionLedgerSnapshotV1 ledger) {
    CampaignStartConfigurationV1 frozenConfiguration =
        current.campaignStartConfiguration().isPresent()
            ? current.campaignStartConfiguration().get()
            : campaignStartConfiguration;
    return SectorBourseJournalCodec.encode(
        new SectorBourseJournalSnapshotV1(
            current.openingBalance(),
            current.walletJournal(),
            currentCompanyCatalogBindings(current, companyStates),
            archive,
            ledger,
            frozenConfiguration));
  }

  private String sourceJournalText() {
    String text = journalTextProvider == null ? openingJournalText : journalTextProvider.get();
    if (text == null) {
      throw new IllegalStateException("journal text provider returned null");
    }
    return text;
  }

  private CompanyNewsArchiveSnapshotV1 currentNewsArchive() {
    if (currentPartTexts != null && currentPartTexts.containsKey(GenerationDomain.JOURNAL)) {
      return SectorBourseJournalCodec.decode(currentPartTexts.get(GenerationDomain.JOURNAL))
          .companyNewsArchive();
    }
    return SectorBourseJournalCodec.decode(sourceJournalText()).companyNewsArchive();
  }

  private CompanyCatalogBindingJournalSnapshotV1 currentCompanyCatalogBindings(
      SectorBourseJournalSnapshotV1 current, List<CompanyLifecycleStateV1> companyStates) {
    if (companyCatalog.entries().isEmpty()) {
      return current.companyCatalogBindings();
    }
    List<CompanyIdentityV1> identities = new ArrayList<CompanyIdentityV1>();
    for (CompanyLifecycleStateV1 state : companyStates) {
      identities.add(state.identity());
    }
    return CompanyCatalogBindingJournalSnapshotV1.derive(companyCatalog, identities);
  }

  private SaveRequest prepareSaveRequest(
      String attemptId,
      RootMetadata metadata,
      String journalText,
      CoreSessionRuntimeSealedSnapshotV1 snapshot,
      SaveWriteModeV1 writeMode,
      String recoveryText,
      String saveAttemptRecoveryText) {
    requireOpen();
    Objects.requireNonNull(attemptId, "attemptId");
    Objects.requireNonNull(metadata, "metadata");
    Objects.requireNonNull(writeMode, "writeMode");
    Objects.requireNonNull(journalText, "journalText");
    Objects.requireNonNull(snapshot, "snapshot");
    Map<GenerationDomain, String> parts =
        CoreSessionRuntimeStateStoreMapper.encodeSealed(
            snapshot,
            journalText,
            rustLiveSnapshotText,
            rustProductCatalogText,
            rustProductQuoteText,
            rustFundBookText,
            rustFundRuntimeText,
            rustDividendRuntimeText);
    return new SaveRequest(
        attemptId, parts, recoveryText, metadata, writeMode, saveAttemptRecoveryText);
  }

  private static boolean storageAttemptCanContinue(SaveAttemptResult result) {
    return result.confirmed() || (result.retryAllowed() && !result.writeBarrierHeld());
  }

  private static Map<GenerationDomain, String> copyPartTexts(Map<GenerationDomain, String> values) {
    Objects.requireNonNull(values, "values");
    EnumMap<GenerationDomain, String> copied =
        new EnumMap<GenerationDomain, String>(GenerationDomain.class);
    copied.putAll(values);
    return Collections.unmodifiableMap(copied);
  }
}
