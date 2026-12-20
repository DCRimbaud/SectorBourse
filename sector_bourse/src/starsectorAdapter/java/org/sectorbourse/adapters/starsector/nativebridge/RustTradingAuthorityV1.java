/*
 * 职责：持有唯一 Rust 市场、账户、订单与风险 live handle，并把终端的交易命令送入同一权威。
 * 边界：Java 只提供原始日开观察与公司观察输入，不再持有可写的第二套报价、tick 或日游标。
 * 失败语义：任一 fence、推进、快照或 native 闭包失败都设置写锁并停止后续交易。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.LongFunction;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.market.StarsectorMarketDayOpenSource;
import org.sectorbourse.bootstrap.runtime.SessionRuntimeIdentityV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.risk.StockShortPreviewV1;
import org.sectorbourse.contracts.runtime.CashTradingObservationV1;
import org.sectorbourse.contracts.runtime.MarketDayOpenSourceV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementStatusV1;

/**
 * Rust 单一市场与执行权威的 owner-thread 组合根。
 *
 * <p>市场推进、成交冲击、日切、公司日观察和基金/分红服务时钟都在 ABI117 的同一候选事务中提交； Java 仅采集原始日开观察，所有最终报价、预算、哈希、消耗与回执都由 Rust
 * 构造和校验。
 */
public final class RustTradingAuthorityV1 implements AutoCloseable {
  private static final Logger LOG = Logger.getLogger(RustTradingAuthorityV1.class);

  /** 基金领域固定为每日两个日历 tick；市场 tick 数不同时在适配层做单调映射。 */
  private static final long FUND_TICKS_PER_DAY = 2L;

  /** Stage 5 每七天形成一个基金窗口。 */
  private static final long FUND_WINDOW_INTERVAL_TICKS = 14L;

  /** 每个七天窗口在第十个基金 tick 截止 NAV。 */
  private static final long FUND_NAV_CUTOFF_OFFSET_TICKS = 10L;

  /** Stage 5 综合指数稳定身份。 */
  private static final String COMPOSITE_INDEX_ID = "sxb-composite";

  /** Stage 5 货币基金收益策略稳定身份。 */
  private static final String MONEY_MARKET_POLICY_ID = "money-market-v1";

  /** 综合指数基金 NAV 来源版本。 */
  private static final String COMPOSITE_NAV_SOURCE_VERSION = "sxb-composite-close-v1";

  /** 货币基金 NAV 算法版本；任何参数或舍入变化都必须提升版本。 */
  private static final String MONEY_MARKET_NAV_SOURCE_VERSION = "sxb-money-market-nav-v1";

  /** 货币基金名义单位净值 1.0000，价格原始精度为万分之一。 */
  private static final long MONEY_MARKET_BASE_NAV_RAW = Price.SCALE;

  /** v1 采用 2% 年化单利，避免在缺少可认证资产质量输入时伪造风险调整。 */
  private static final long MONEY_MARKET_ANNUAL_YIELD_PPM = 20_000L;

  /** 年化收益计息天数。 */
  private static final long MONEY_MARKET_DAY_COUNT = 365L;

  /** Rust 配置与宿主输入使用的稳定账户身份。 */
  private final String accountId;

  /** 显式提取的不可变运行时代际与组合身份。 */
  private final SessionRuntimeIdentityV1 identity;

  /** Rust 权威现金会话。 */
  private final RustAuthoritativeCashSessionV1 cashSession;

  /** 复用同一 live handle 的唯一 NPC 终止宿主适配器。 */
  private final RustNpcTerminationHostV1 npcTerminationHost;

  /** 供 UI 只读的 Rust committed 市场与执行组合会话。 */
  private final RustTradingRuntimeSessionV1 tradingSession;

  /** 从 Rust committed market owner 解码的只读市场投影。 */
  private final RustCommittedMarketProjectionV1 marketProjection;

  /** 只产生原始日开事实的外部规划器；不修改任何已提交市场状态。 */
  private final MarketDayOpenSourceV1 dayOpenSource;

  /** 绑定的风险策略身份。 */
  private final String riskPolicyId;

  /** 创建线程，所有 live handle 调用都必须回到该线程。 */
  private final Thread ownerThread;

  /** 首次硬失败诊断；非空后禁止继续交易。 */
  private volatile String failureDiagnostic;

  /** 终止返回 RECOVERY_REQUIRED 后尚待按同一幂等键恢复；此状态下只允许重试终止入口。 */
  private volatile boolean terminationAuditPending;

  /** 是否已经完成关闭。 */
  private volatile boolean closed;

  /** 进程内 NAV 调度游标；持久权威仍是 Rust runtime 中的 NAV cursor。 */
  private final FundNavSchedulerV1 fundNavScheduler = new FundNavSchedulerV1();

  private RustTradingAuthorityV1(
      SessionRuntimeIdentityV1 identity,
      String accountId,
      String riskPolicyId,
      RustAuthoritativeCashSessionV1 cashSession,
      MarketDayOpenSourceV1 dayOpenSource) {
    this.identity = Objects.requireNonNull(identity, "identity");
    this.accountId = requireText(accountId, "accountId");
    this.riskPolicyId = requireText(riskPolicyId, "riskPolicyId");
    this.cashSession = Objects.requireNonNull(cashSession, "cashSession");
    this.npcTerminationHost =
        new RustNpcTerminationHostV1(cashSession.liveRuntimeClient(), this.accountId);
    this.dayOpenSource = dayOpenSource;
    this.marketProjection =
        new RustCommittedMarketProjectionV1(cashSession, this.accountId, identity);
    this.tradingSession =
        new RustTradingRuntimeSessionV1(cashSession, marketProjection, riskPolicyId);
    this.ownerThread = Thread.currentThread();
  }

  /** 使用 ABI114 host bootstrap 创建唯一 Rust 交易权威。 */
  public static RustTradingAuthorityV1 bootstrapHostRuntimeClient(
      String requestJson,
      String accountId,
      SessionRuntimeIdentityV1 identity,
      String riskPolicyId,
      MarketDayOpenSourceV1 dayOpenSource) {
    RustAuthoritativeCashSessionV1 cashSession =
        RustAuthoritativeCashSessionV1.bootstrapHostRuntimeClient(requestJson);
    return createValidated(cashSession, accountId, identity, riskPolicyId, dayOpenSource);
  }

  /** 使用 ABI114 host bootstrap 创建不预绑日开源的 Rust 交易权威。 */
  public static RustTradingAuthorityV1 bootstrapHostRuntimeClient(
      String requestJson,
      String accountId,
      SessionRuntimeIdentityV1 identity,
      String riskPolicyId) {
    return bootstrapHostRuntimeClient(requestJson, accountId, identity, riskPolicyId, null);
  }

  static RustTradingAuthorityV1 bootstrapHostRuntimeClient(
      String requestJson,
      String accountId,
      SessionRuntimeIdentityV1 identity,
      String riskPolicyId,
      MarketDayOpenSourceV1 dayOpenSource,
      LiveRuntimeClientV1.Transport transport) {
    RustAuthoritativeCashSessionV1 cashSession =
        RustAuthoritativeCashSessionV1.bootstrapHostRuntimeClient(requestJson, transport);
    return createValidated(cashSession, accountId, identity, riskPolicyId, dayOpenSource);
  }

  /** 使用 ABI121 单 key committed snapshot 恢复唯一 Rust 交易权威。 */
  public static RustTradingAuthorityV1 restoreCommittedSnapshot(
      String singleKeySnapshot,
      String accountId,
      SessionRuntimeIdentityV1 identity,
      String riskPolicyId,
      MarketDayOpenSourceV1 dayOpenSource) {
    RustAuthoritativeCashSessionV1 cashSession =
        RustAuthoritativeCashSessionV1.restoreCommittedSnapshot(singleKeySnapshot);
    return createValidated(cashSession, accountId, identity, riskPolicyId, dayOpenSource);
  }

  /** 使用 ABI121 单 key committed snapshot 恢复不预绑日开源的 Rust 交易权威。 */
  public static RustTradingAuthorityV1 restoreCommittedSnapshot(
      String singleKeySnapshot,
      String accountId,
      SessionRuntimeIdentityV1 identity,
      String riskPolicyId) {
    return restoreCommittedSnapshot(singleKeySnapshot, accountId, identity, riskPolicyId, null);
  }

  static RustTradingAuthorityV1 restoreCommittedSnapshot(
      String singleKeySnapshot,
      String accountId,
      SessionRuntimeIdentityV1 identity,
      String riskPolicyId,
      MarketDayOpenSourceV1 dayOpenSource,
      LiveRuntimeClientV1.Transport transport) {
    RustAuthoritativeCashSessionV1 cashSession =
        RustAuthoritativeCashSessionV1.restoreCommittedSnapshot(singleKeySnapshot, transport);
    return createValidated(cashSession, accountId, identity, riskPolicyId, dayOpenSource);
  }

  /** 包装调用方已经通过 ABI114/121 创建的同一 live client，不再次创建 handle。 */
  public static RustTradingAuthorityV1 fromLiveRuntimeClient(
      LiveRuntimeClientV1 client,
      String accountId,
      String riskPolicyId,
      MarketDayOpenSourceV1 dayOpenSource) {
    Objects.requireNonNull(client, "client");
    LiveRuntimeClientV1.ObservationV1 observation = client.observation();
    SessionRuntimeIdentityV1 identity =
        SessionRuntimeIdentityV1.committedHost(observation.generation(), observation.stateHash());
    RustAuthoritativeCashSessionV1 cashSession =
        RustAuthoritativeCashSessionV1.wrapLiveRuntimeClient(client);
    return createValidated(cashSession, accountId, identity, riskPolicyId, dayOpenSource);
  }

  /** 包装调用方已创建 live client 且暂不绑定日开源的权威。 */
  public static RustTradingAuthorityV1 fromLiveRuntimeClient(
      LiveRuntimeClientV1 client, String accountId, String riskPolicyId) {
    return fromLiveRuntimeClient(client, accountId, riskPolicyId, null);
  }

  private static RustTradingAuthorityV1 createValidated(
      RustAuthoritativeCashSessionV1 cashSession,
      String accountId,
      SessionRuntimeIdentityV1 identity,
      String riskPolicyId,
      MarketDayOpenSourceV1 dayOpenSource) {
    RustTradingAuthorityV1 authority = null;
    try {
      authority =
          new RustTradingAuthorityV1(identity, accountId, riskPolicyId, cashSession, dayOpenSource);
      authority.requireCurrentFence();
      authority.marketProjection.readHostSnapshot();
      return authority;
    } catch (RuntimeException | LinkageError failure) {
      if (authority == null) {
        cashSession.close();
      } else {
        try {
          authority.close();
        } catch (RuntimeException | LinkageError closeFailure) {
          failure.addSuppressed(closeFailure);
        }
      }
      throw failure;
    }
  }

  /**
   * 返回 UI 只读会话。
   *
   * @return Rust 权威市场、账户与订单组合
   */
  public TradingRuntimeSessionV1 tradingSession() {
    requireTradingOpen();
    return tradingSession;
  }

  /**
   * 返回底层 Rust 现金会话，供组合根在同一 owner 线程执行 typed 命令。
   *
   * @return Rust 权威现金会话
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The composition root receives this owner-thread session for typed wallet and termination commands.")
  public RustAuthoritativeCashSessionV1 cashSession() {
    requireTradingOpen();
    return cashSession;
  }

  /** 供同包宿主持久化适配器读取同一 live client，不暴露给 UI。 */
  LiveRuntimeClientV1 liveRuntimeClient() {
    requireOpen();
    return cashSession.liveRuntimeClient();
  }

  /**
   * 在唯一 committed 市场 observation 上预检一条订单。
   *
   * @param command 订单意图
   * @return Rust 强类型预览
   */
  public OrderPreviewV1 preview(OrderSubmissionCommandV1 command) {
    requireTradingOpen();
    return cashSession.preview(Objects.requireNonNull(command, "command"));
  }

  /**
   * 提交一条订单。订单的实际成交由后续已提交市场 tick 的 Rust 推进完成。
   *
   * @param command 订单意图
   * @return Rust 强类型提交结果
   */
  public OrderResultV1 submit(OrderSubmissionCommandV1 command) {
    requireTradingOpen();
    return cashSession.submit(Objects.requireNonNull(command, "command"));
  }

  /**
   * 在唯一 committed 市场 observation 上预检一条保证金多头订单。
   *
   * @param command 买入订单意图
   * @return Rust 强类型预览
   */
  public OrderPreviewV1 previewMarginLong(OrderSubmissionCommandV1 command) {
    requireTradingOpen();
    return cashSession.previewMarginLong(Objects.requireNonNull(command, "command"));
  }

  /**
   * 在唯一 committed 市场 observation 上预检一条股票空头开仓订单。
   *
   * @param command 卖出订单意图
   * @return Rust 强类型空头预览
   */
  public StockShortPreviewV1 previewOpenShort(OrderSubmissionCommandV1 command) {
    requireTradingOpen();
    return cashSession.previewOpenShort(Objects.requireNonNull(command, "command"));
  }

  /**
   * 在唯一 committed 市场 observation 上预检一条股票空头买入回补订单。
   *
   * @param command 买入订单意图
   * @return Rust 强类型预览
   */
  public OrderPreviewV1 previewCloseShort(OrderSubmissionCommandV1 command) {
    requireTradingOpen();
    return cashSession.previewCloseShort(Objects.requireNonNull(command, "command"));
  }

  /**
   * 提交一条保证金多头订单；实际成交由后续已提交市场 tick 的 Rust 推进完成。
   *
   * @param command 买入订单意图
   * @return Rust 强类型提交结果
   */
  public OrderResultV1 submitMarginLong(OrderSubmissionCommandV1 command) {
    requireTradingOpen();
    return cashSession.submitMarginLong(Objects.requireNonNull(command, "command"));
  }

  /**
   * 提交一条股票空头开仓订单；实际成交由后续已提交市场 tick 的 Rust 推进完成。
   *
   * @param command 卖出订单意图
   * @return Rust 强类型提交结果
   */
  public OrderResultV1 submitOpenShort(OrderSubmissionCommandV1 command) {
    requireTradingOpen();
    return cashSession.submitOpenShort(Objects.requireNonNull(command, "command"));
  }

  /**
   * 提交一条股票空头买入回补订单；实际成交由后续已提交市场 tick 的 Rust 推进完成。
   *
   * @param command 买入订单意图
   * @return Rust 强类型提交结果
   */
  public OrderResultV1 submitCloseShort(OrderSubmissionCommandV1 command) {
    requireTradingOpen();
    return cashSession.submitCloseShort(Objects.requireNonNull(command, "command"));
  }

  /**
   * 召回一个借券合同。
   *
   * @return Rust typed 召回结果
   */
  public LiveRuntimeClientV1.BorrowRecallResultV1 recallBorrow(
      String accountId, String borrowId, long recallTick, long buyInWindowTicks) {
    requireTradingOpen();
    return cashSession.recallBorrow(accountId, borrowId, recallTick, buyInWindowTicks);
  }

  /**
   * 执行一个已召回合同的强制买券。
   *
   * @return Rust typed 强制买券结果
   */
  public LiveRuntimeClientV1.BuyInResultV1 executeBuyIn(
      String accountId, String borrowId, String evidenceHash, long executionTick) {
    requireTradingOpen();
    return cashSession.executeBuyIn(accountId, borrowId, evidenceHash, executionTick);
  }

  /**
   * 为一个活动借券合同计提当前游戏日费用。
   *
   * @return Rust typed 借券费计提结果
   */
  public LiveRuntimeClientV1.BorrowFeeAccrualResultV1 accrueBorrowFee(
      String accountId, String borrowId, long gameDay) {
    requireTradingOpen();
    return cashSession.accrueBorrowFee(accountId, borrowId, gameDay);
  }

  /**
   * 使用自由现金偿还无担保债务。
   *
   * @return Rust typed 债务偿还结果
   */
  public LiveRuntimeClientV1.DebtRepaymentResultV1 repayDebt(
      String accountId, Money amount, String idempotencyKey) {
    requireOpen();
    return cashSession.repayDebt(accountId, amount, idempotencyKey);
  }

  /**
   * 撤销一条 Rust 订单。
   *
   * @param command 乐观撤单命令
   * @return Rust typed 撤单结果
   */
  public OrderResultV1 cancel(OrderCancelCommandV1 command) {
    requireTradingOpen();
    return cashSession.cancel(Objects.requireNonNull(command, "command"));
  }

  /**
   * 通过 ABI118/119 在同一 Rust live handle 上执行 NPC 终止结算。
   *
   * @param accountId 玩家账户身份
   * @param instrumentId 已退市待结算股票身份
   * @param idempotencyKey 稳定 UI 尝试身份
   * @return 已应用、重放、延迟、拒绝、冲突或需要恢复的结果
   */
  public TerminationSettlementResultV1 settleNpcTermination(
      String accountId, String instrumentId, String idempotencyKey) {
    requireOpen();
    if (!this.accountId.equals(accountId)) {
      throw new IllegalArgumentException("termination account differs from Rust authority");
    }
    try {
      TerminationSettlementResultV1 result =
          npcTerminationHost.settle(
              Objects.requireNonNull(instrumentId, "instrumentId"),
              Objects.requireNonNull(idempotencyKey, "idempotencyKey"));
      terminationAuditPending = result.status() == TerminationSettlementStatusV1.RECOVERY_REQUIRED;
      return result;
    } catch (RuntimeException | LinkageError failure) {
      markFailed("Rust NPC termination failed");
      throw failure;
    }
  }

  /**
   * 在当前有界步骤内把单一市场 owner 推进到目标游戏日和 tick。
   *
   * <p>跨日时原始日开事实与公司日观察和成交、日切在同一 ABI117 候选中提交；失败不会发布任何部分状态。
   *
   * @return 本次是否提交了新的市场位置
   */
  public boolean advanceMarketClockTo(
      long requestedDay,
      int requestedTick,
      int maximumSteps,
      RustCompanyDayObservationSourceV1 companyDaySource) {
    Objects.requireNonNull(companyDaySource, "companyDaySource");
    return advanceMarketClockTo(
        requestedDay,
        requestedTick,
        maximumSteps,
        closedDay -> companyDaySource.observationJson(this, closedDay));
  }

  /** 使用轻量日观察回调推进单一 Rust 市场 owner。 */
  public boolean advanceMarketClockTo(
      long requestedDay,
      int requestedTick,
      int maximumSteps,
      LongFunction<String> companyDaySource) {
    requireTradingOpen();
    requireOwnerThread();
    if (maximumSteps < 1 || maximumSteps > 32) {
      throw new IllegalArgumentException("maximumSteps must be between 1 and 32");
    }
    CashTradingObservationV1 observation = cashSession.observation();
    long currentDay = observation.dayId();
    int currentTick = Math.toIntExact(observation.tick());
    int ticksPerDay = marketProjection.readMarketView().primary().dayState().ticksPerDay();
    if (requestedDay < currentDay) {
      throw new IllegalArgumentException("market day regression is not permitted");
    }
    if (requestedDay == currentDay) {
      int desiredTick = Math.max(0, Math.min(requestedTick, ticksPerDay - 1));
      if (desiredTick <= currentTick) {
        return false;
      }
      int targetTick = currentTick + Math.min(maximumSteps, desiredTick - currentTick);
      return executeMarketAdvance(
              observation, currentDay, targetTick, ticksPerDay, companyDaySource)
          .applied();
    }
    int remainingTicks = ticksPerDay - currentTick;
    if (maximumSteps < remainingTicks) {
      return executeMarketAdvance(
              observation, currentDay, currentTick + maximumSteps, ticksPerDay, companyDaySource)
          .applied();
    }
    if (dayOpenSource == null) {
      throw new IllegalStateException("market day-open source is not bound");
    }
    return executeMarketAdvance(
            observation, Math.addExact(currentDay, 1L), 0, ticksPerDay, companyDaySource)
        .applied();
  }

  /** 在当前有界步骤内向目标 campaign day 追赶；跨日时每次最多打开下一市场日。 */
  public boolean advanceToCampaignDay(
      long campaignDay, int maximumSteps, RustCompanyDayObservationSourceV1 companyDaySource) {
    Objects.requireNonNull(companyDaySource, "companyDaySource");
    return advanceToCampaignDay(
        campaignDay, maximumSteps, closedDay -> companyDaySource.observationJson(this, closedDay));
  }

  /** 使用轻量日观察回调追赶 campaign day。 */
  public boolean advanceToCampaignDay(
      long campaignDay, int maximumSteps, LongFunction<String> companyDaySource) {
    requireTradingOpen();
    requireOwnerThread();
    long currentDay = cashSession.observation().dayId();
    if (currentDay >= campaignDay) {
      return false;
    }
    return advanceMarketClockTo(Math.addExact(currentDay, 1L), 0, maximumSteps, companyDaySource);
  }

  private LiveRuntimeClientV1.AdvanceMarketSessionResultV1 executeMarketAdvance(
      CashTradingObservationV1 observation,
      long targetDay,
      int targetTick,
      int ticksPerDay,
      LongFunction<String> companyDaySource) {
    try {
      String factsJson = "[]";
      if (targetDay > observation.dayId()) {
        StarsectorMarketDayOpenSource.RawDayOpenPlanV1 raw =
            planRawDayOpenObservation(observation.dayId(), targetDay);
        factsJson = "[" + raw.dayJson() + "]";
      }
      List<String> companyObservations = new ArrayList<String>();
      if (targetDay > observation.dayId()) {
        if (companyDaySource == null) {
          throw new IllegalStateException("company day observation source is not bound");
        }
        for (long closedDay = observation.dayId();
            closedDay < targetDay;
            closedDay = Math.addExact(closedDay, 1L)) {
          companyObservations.add(
              requireRawJsonObject(
                  companyDaySource.apply(closedDay), "company day observation " + closedDay));
        }
      }
      String companyJson = "[" + String.join(",", companyObservations) + "]";
      String payload =
          observation.generationId().value()
              + "|"
              + observation.dayId()
              + ":"
              + observation.tick()
              + "|"
              + targetDay
              + ":"
              + targetTick
              + "|"
              + factsJson
              + "|"
              + companyJson;
      String requestId =
          "sxb-market-"
              + observation.generationId().value()
              + "-"
              + observation.dayId()
              + "-"
              + observation.tick()
              + "-"
              + targetDay
              + "-"
              + targetTick
              + "-"
              + sha256Hex(payload).substring(0, 16);
      StringBuilder request =
          new StringBuilder(payload.length() + 384)
              .append("{\"schemaVersion\":1,\"requestId\":")
              .append(LiveRuntimeClientV1.JsonWrite.write(requestId))
              .append(",\"expectedGeneration\":")
              .append(LiveRuntimeClientV1.JsonWrite.write(observation.generationId().value()))
              .append(",\"expectedSequence\":")
              .append(observation.sequence())
              .append(",\"target\":{\"dayId\":")
              .append(targetDay)
              .append(",\"localTick\":")
              .append(targetTick)
              .append("},\"dayOpenFacts\":")
              .append(factsJson);
      if (!companyObservations.isEmpty()) {
        request.append(",\"companyDayObservations\":").append(companyJson);
      }
      request.append('}');
      LiveRuntimeClientV1.AdvanceMarketSessionResultV1 result =
          cashSession.advanceMarketSession(request.toString());
      if (result.rejected()) {
        throw new IllegalStateException(
            "Rust market advance rejected: "
                + result.rejectionReasonCode().orElse("UNKNOWN")
                + " "
                + result.rejectionDiagnosticCode().orElse("UNKNOWN")
                + " "
                + result.rejectionDiagnostic().orElse(""));
      }
      if (result.applied()
          && result.fundServiceAfterTick().isPresent()
          && result.fundServiceAfterDay().isPresent()) {
        publishScheduledFundNavIfDue(
            result.fundServiceAfterTick().getAsLong(), result.fundServiceAfterDay().getAsLong());
      }
      long previousDay = observation.dayId();
      if (cashSession.observation().dayId() > previousDay) {
        processCommodityDayEnd(previousDay);
      }
      return result;
    } catch (RuntimeException | LinkageError failure) {
      markFailed("Rust market advancement failed");
      throw failure;
    }
  }

  private StarsectorMarketDayOpenSource.RawDayOpenPlanV1 planRawDayOpenObservation(
      long currentDay, long targetDay) {
    if (dayOpenSource == null) {
      throw new IllegalStateException("market day-open source is not bound");
    }
    if (!(dayOpenSource instanceof StarsectorMarketDayOpenSource)) {
      throw new IllegalStateException(
          "market day-open source does not implement raw lane observations");
    }
    if (targetDay != Math.addExact(currentDay, 1L)) {
      throw new IllegalStateException("raw day-open planning supports exactly the next market day");
    }
    Map<String, FillStagedCommitMarketStateV1> carry = marketProjection.readMarketView().markets();
    StarsectorMarketDayOpenSource.RawDayOpenPlanV1 planned =
        ((StarsectorMarketDayOpenSource) dayOpenSource).observeRawNextDay(currentDay, carry);
    if (planned.dayId() != targetDay
        || !carry.keySet().containsAll(planned.participantContexts().keySet())) {
      throw new IllegalStateException(
          "raw day-open observation does not match the committed lane set");
    }
    return planned;
  }

  private static String requireRawJsonObject(String source, String label) {
    String checked = requireText(source, label);
    if (checked.charAt(0) != '{' || checked.charAt(checked.length() - 1) != '}') {
      throw new IllegalArgumentException(label + " must be one JSON object");
    }
    return checked;
  }

  private static String sha256Hex(String source) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8));
      StringBuilder out = new StringBuilder(64);
      for (byte value : digest) {
        out.append(Character.forDigit((value >>> 4) & 0x0f, 16));
        out.append(Character.forDigit(value & 0x0f, 16));
      }
      return out.toString();
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException("SHA-256 is unavailable", failure);
    }
  }

  /** 在 ABI117 跨日提交后执行商品 mark 和到期结算。 */
  public void processCommodityDayEndAfterQuoteRefresh(long previousDay) {
    requireTradingOpen();
    requireOwnerThread();
    processCommodityDayEnd(previousDay);
  }

  /**
   * 在跨日时标记当前商品持仓，并对已到期合约执行现金结算。
   *
   * <p>该过程只在 ABI117 已提交新游戏日观察后触发。mark 使用当前已提交商品报价；expiry 只处理 book
   * 中仍有数量且到期的合约，不自动开下一期，也不使用历史或模型价格回填。
   */
  private void processCommodityDayEnd(long previousDay) {
    try {
      CashTradingObservationV1 observation = cashSession.observation();
      if (observation.dayId() <= previousDay) {
        return;
      }
      LiveRuntimeClientV1.CommodityBookViewV1 book = cashSession.commodityBook(null, null);
      List<String> contractIds = commodityMarkContractIds(book);
      List<String> expiringContractIds = commodityExpiringContractIds(book, observation.dayId());
      if (!contractIds.isEmpty()) {
        cashSession.markCommodityContracts(contractIds);
      }
      for (String contractId : expiringContractIds) {
        String requestId =
            "sxb-ce-"
                + observation.generationId().value()
                + "-"
                + observation.dayId()
                + "-"
                + contractId;
        cashSession.settleCommodityExpiry(requestId, contractId);
      }
    } catch (RuntimeException | LinkageError failure) {
      // 商品数据可能尚未初始化；失败只记录，不回滚已完成的股票/宏观 tick。
      LOG.warn("[SXB][COMMODITY] Day-end mark or expiry processing failed closed.", failure);
    }
  }

  /** 返回当前仍有多头持仓、需要日终 mark 的合约，按稳定 ID 排序。 */
  static List<String> commodityMarkContractIds(LiveRuntimeClientV1.CommodityBookViewV1 book) {
    TreeSet<String> contractIds = new TreeSet<String>();
    for (LiveRuntimeClientV1.CommodityBookPositionV1 position : book.positions()) {
      if (position.quantity().units() > 0L) {
        contractIds.add(position.contract().contractInstrumentId());
      }
    }
    return new ArrayList<String>(contractIds);
  }

  /** 返回当前游戏日已经到期且仍有多头持仓的合约。 */
  static List<String> commodityExpiringContractIds(
      LiveRuntimeClientV1.CommodityBookViewV1 book, long currentDay) {
    if (currentDay < 0L) {
      throw new IllegalArgumentException("currentDay must be non-negative");
    }
    TreeSet<String> contractIds = new TreeSet<String>();
    for (LiveRuntimeClientV1.CommodityBookPositionV1 position : book.positions()) {
      if (position.quantity().units() > 0L && position.contract().expiryGameDay() <= currentDay) {
        contractIds.add(position.contract().contractInstrumentId());
      }
    }
    return new ArrayList<String>(contractIds);
  }

  /**
   * 在基金 runtime 安装或恢复后立即对齐服务时钟，并尝试补发当前截止窗口的 NAV。
   *
   * <p>该方法只处理已经提交的 Rust 权威与宿主市场状态；若不是 NAV 截止 tick，则不读取指数也不写 NAV。
   */
  public void synchronizeFundStateAfterRuntimeReady() {
    requireTradingOpen();
    requireOwnerThread();
    try {
      FundClockPointV1 fundClock = committedFundServiceClock();
      publishScheduledFundNavIfDue(fundClock.serviceTick(), fundClock.serviceDay());
      requireCurrentFence();
    } catch (RuntimeException | LinkageError failure) {
      markFailed("Rust fund service initialization failed");
      throw failure;
    }
  }

  /** 仅在当前服务时钟命中冻结窗口截止点时发布两只基金的官方 NAV。 */
  private void publishScheduledFundNavIfDue() {
    try {
      FundClockPointV1 fundClock = committedFundServiceClock();
      publishScheduledFundNavIfDue(fundClock.serviceTick(), fundClock.serviceDay());
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][FUND] Scheduled NAV publication deferred.", failure);
    }
  }

  private void publishScheduledFundNavIfDue(long serviceTick, long serviceDay) {
    try {
      CashTradingObservationV1 observation = cashSession.observation();
      fundNavScheduler.publishIfDue(
          new ProductionFundNavPortV1(observation), serviceTick, serviceDay);
    } catch (RuntimeException | LinkageError failure) {
      // 基金估值是产品服务；来源未就绪时必须延后，不能阻断已提交的股票 tick 或存档。
      LOG.warn("[SXB][FUND] Scheduled NAV publication deferred.", failure);
    }
  }

  /** 判断绝对基金 tick 是否为一个窗口的 NAV 截止点。 */
  static boolean isFundNavCutoffTick(long serviceTick) {
    if (serviceTick < FUND_NAV_CUTOFF_OFFSET_TICKS) {
      return false;
    }
    return (serviceTick - FUND_NAV_CUTOFF_OFFSET_TICKS) % FUND_WINDOW_INTERVAL_TICKS == 0L;
  }

  /**
   * 计算货币基金 v1 官方估值。
   *
   * <p>策略为 1.0000 基准、2% 年化单利、365 日、按价格原始单位向下取整。 当前没有可认证的资产质量或压力调整输入，因此 v1 不应用未经验证的风险折价。
   */
  static long moneyMarketNavRaw(long serviceDay) {
    if (serviceDay < 0L) {
      throw new IllegalArgumentException("serviceDay must be non-negative");
    }
    BigInteger numerator =
        BigInteger.valueOf(MONEY_MARKET_BASE_NAV_RAW)
            .multiply(BigInteger.valueOf(MONEY_MARKET_ANNUAL_YIELD_PPM))
            .multiply(BigInteger.valueOf(serviceDay));
    BigInteger denominator =
        BigInteger.valueOf(1_000_000L).multiply(BigInteger.valueOf(MONEY_MARKET_DAY_COUNT));
    long accruedRaw = numerator.divide(denominator).longValueExact();
    long navRaw = Math.addExact(MONEY_MARKET_BASE_NAV_RAW, accruedRaw);
    if (navRaw <= 0L || navRaw > Price.MAX_RAW) {
      throw new IllegalArgumentException("money-market NAV is outside the price domain");
    }
    return navRaw;
  }

  /** 返回 Rust market owner 派生并提交的基金服务时钟，不在 Java 侧计算公式。 */
  private FundClockPointV1 committedFundServiceClock() {
    Optional<LiveRuntimeClientV1.FundSnapshotViewV1> snapshot = cashSession.fundRuntimeSnapshot();
    if (snapshot.isPresent()) {
      return new FundClockPointV1(snapshot.get().serviceTick(), snapshot.get().serviceDay());
    }
    CashTradingObservationV1 observation = cashSession.observation();
    String request =
        "{\"schemaVersion\":1,\"requestId\":"
            + LiveRuntimeClientV1.JsonWrite.write(
                "sxb-service-clock-"
                    + observation.generationId().value()
                    + "-"
                    + observation.sequence())
            + ",\"expectedGeneration\":"
            + LiveRuntimeClientV1.JsonWrite.write(observation.generationId().value())
            + ",\"expectedSequence\":"
            + observation.sequence()
            + ",\"target\":{\"dayId\":"
            + observation.dayId()
            + ",\"localTick\":"
            + observation.tick()
            + "},\"dayOpenFacts\":[]}";
    LiveRuntimeClientV1.AdvanceMarketSessionResultV1 result =
        cashSession.advanceMarketSession(request);
    if (result.rejected()
        || !result.fundServiceAfterTick().isPresent()
        || !result.fundServiceAfterDay().isPresent()) {
      throw new IllegalStateException(
          "Rust market owner did not return the derived fund service clock");
    }
    return new FundClockPointV1(
        result.fundServiceAfterTick().getAsLong(), result.fundServiceAfterDay().getAsLong());
  }

  /**
   * 返回当前 Rust observation。
   *
   * @return 权威 observation
   */
  public CashTradingObservationV1 observation() {
    requireOpen();
    requireOwnerThread();
    return cashSession.observation();
  }

  /** 返回已提交市场 owner 的每交易日 tick 数。 */
  public int ticksPerDay() {
    requireOpen();
    requireOwnerThread();
    return marketProjection.readMarketView().primary().dayState().ticksPerDay();
  }

  /** 返回与当前 live handle 同一权威的公司生命周期端口。 */
  public org.sectorbourse.contracts.company.CompanyLifecycleAuthorityPortV1
      companyLifecycleAuthority() {
    requireOwnerThread();
    requireOpen();
    return cashSession.companyLifecycleAuthority();
  }

  /**
   * 返回 Rust canonical snapshot，供持久化桥在 Save 回调中读取。
   *
   * @return 已验证 Rust 快照
   */
  public String canonicalSnapshotJson() {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.snapshot().snapshotJson();
  }

  /**
   * 返回同一 sequence 下的核心与全部可选侧域快照，供保存桥原子组装 HISTORY。
   *
   * @return 已验证的统一 committed snapshot
   */
  public LiveRuntimeClientV1.SnapshotResultV1 committedSnapshot() {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.committedSnapshot();
  }

  /**
   * 判断恢复失败是否会在同一 Rust 与宿主市场状态对上重复发生。
   *
   * <p>跨代和不可对齐的陈旧快照只有在重新读档或重建运行时代际后才可能改变。调用方可据此停止 UI 周期重绑，避免反复解压、解析和创建必然失败的 native 会话。
   *
   * @param failure 恢复链抛出的失败
   * @return 失败原因属于当前会话终态时为 {@code true}
   */
  public static boolean isTerminalRecoveryFailure(Throwable failure) {
    Throwable current = failure;
    while (current != null) {
      if (current instanceof RecoveryRejectedException) {
        return true;
      }
      if (current instanceof LiveRuntimeClientException) {
        String code = ((LiveRuntimeClientException) current).diagnosticCode();
        if ("SXB-LIVE-MIGRATION-REQUIRED".equals(code)
            || "SXB-LIVE-CANONICAL".equals(code)
            || "SXB-LIVE-SNAPSHOT".equals(code)) {
          return true;
        }
      }
      current = current.getCause();
    }
    return false;
  }

  /**
   * 返回 Rust canonical 产品目录，供同一 Save 代际持久化。
   *
   * @return canonical 产品目录；尚未安装时为 {@code null}
   */
  public String canonicalProductCatalogJson() {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.productCatalog().map(value -> value.catalogJson()).orElse(null);
  }

  /**
   * 安装或替换当前交易权威的 canonical 产品目录。
   *
   * @param productCatalogJson canonical 产品目录
   * @return 强类型安装结果
   */
  public LiveRuntimeClientV1.ProductCatalogMutationResultV1 installProductCatalog(
      String productCatalogJson) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.installProductCatalog(productCatalogJson);
  }

  /**
   * 把主线程 EconomyAPI 当前事实送入 Rust 增量产品目录。
   *
   * @param observationBodyJson 严格产品目录观测对象
   * @return 强类型观测更新结果
   */
  public LiveRuntimeClientV1.ProductCatalogMutationResultV1 observeProductCatalog(
      String observationBodyJson) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.observeProductCatalog(observationBodyJson);
  }

  /**
   * 把公司生命周期投影生成的指数定义送入 Rust 产品权威。
   *
   * @param replacementBodyJson 严格指数定义替换对象
   * @return 强类型替换结果
   */
  public LiveRuntimeClientV1.ProductCatalogMutationResultV1 replaceProductIndices(
      String replacementBodyJson) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.replaceProductIndices(replacementBodyJson);
  }

  /**
   * 读取当前商品主力合约派生视图。
   *
   * @param policyJson 严格 canonical 商品合约周期策略
   * @return 目录存在时的强类型合约视图
   */
  public Optional<LiveRuntimeClientV1.CurrentCommodityContractsViewV1> currentCommodityContracts(
      String policyJson) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.currentCommodityContracts(policyJson);
  }

  /**
   * 把主线程 EconomyAPI 商品公开报价送入 Rust 聚合。
   *
   * @param observationBodyJson 严格商品报价观测对象
   * @return 强类型报价更新结果
   */
  public LiveRuntimeClientV1.ProductQuoteMutationResultV1 observeProductQuotes(
      String observationBodyJson) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.observeProductQuotes(observationBodyJson);
  }

  /**
   * 读取全部商品最新报价。
   *
   * @return 报价存在时的强类型视图
   */
  public Optional<LiveRuntimeClientV1.ProductQuotesViewV1> productQuotes() {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.productQuotes();
  }

  /**
   * 读取单个商品最新报价和日线尾部。
   *
   * @param sourceModId 商品来源 Mod
   * @param commodityId 来源内商品 ID
   * @param historyDays 日线数量
   * @return 报价存在时的强类型视图
   */
  public Optional<LiveRuntimeClientV1.ProductQuotesViewV1> productQuoteHistory(
      String sourceModId, String commodityId, int historyDays) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.productQuoteHistory(sourceModId, commodityId, historyDays);
  }

  /**
   * 返回 canonical 商品报价快照供同一 Save 代际持久化。
   *
   * @return canonical 商品报价快照；尚未产生报价时为 {@code null}
   */
  public String canonicalProductQuoteJson() {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.productQuoteSnapshot().map(value -> value.quoteJson()).orElse(null);
  }

  /**
   * 使用当前已提交股票报价读取产品目录指数水平。
   *
   * @return 产品目录存在时的强类型指数水平视图
   */
  public Optional<LiveRuntimeClientV1.ProductIndexLevelsViewV1> productIndexLevels() {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.productIndexLevels();
  }

  /** 读取指定标的的已认证官方日收盘历史。 */
  public LiveRuntimeClientV1.OfficialCloseHistoryViewV1 officialCloseHistory(
      String instrumentId, long throughGameDay, int targetWindowDays) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.officialCloseHistory(instrumentId, throughGameDay, targetWindowDays);
  }

  /** 预览玩家账户的商品 LONG 开仓。 */
  public LiveRuntimeClientV1.CommodityTradePreviewV1 previewCommodityOpen(
      String sourceModId, String commodityId, long quantityUnits) {
    requireTradingOpen();
    return cashSession.previewCommodityOpen(accountId, sourceModId, commodityId, quantityUnits);
  }

  /** 预览玩家账户的商品 LONG FIFO 平仓。 */
  public LiveRuntimeClientV1.CommodityTradePreviewV1 previewCommodityClose(
      String contractInstrumentId, long quantityUnits) {
    requireTradingOpen();
    return cashSession.previewCommodityClose(accountId, contractInstrumentId, quantityUnits);
  }

  /** 开立玩家账户的商品 LONG 全额现金仓位。 */
  public LiveRuntimeClientV1.CommodityTradeResultV1 openCommodityPosition(
      String requestId, String sourceModId, String commodityId, long quantityUnits) {
    requireTradingOpen();
    return cashSession.openCommodityPosition(
        requestId, accountId, sourceModId, commodityId, quantityUnits);
  }

  /** 按 FIFO 平掉玩家账户的商品 LONG 仓位。 */
  public LiveRuntimeClientV1.CommodityTradeResultV1 closeCommodityPosition(
      String requestId, String contractInstrumentId, long quantityUnits) {
    requireTradingOpen();
    return cashSession.closeCommodityPosition(
        requestId, accountId, contractInstrumentId, quantityUnits);
  }

  /** 使用当前 handle 报价标记商品合约。 */
  public LiveRuntimeClientV1.CommodityMarkResultV1 markCommodityContracts(
      java.util.List<String> contractInstrumentIds) {
    requireTradingOpen();
    return cashSession.markCommodityContracts(contractInstrumentIds);
  }

  /** 结算一个到期商品合约的全部账户。 */
  public LiveRuntimeClientV1.CommodityExpiryResultV1 settleCommodityExpiry(
      String requestId, String contractInstrumentId) {
    requireTradingOpen();
    return cashSession.settleCommodityExpiry(requestId, contractInstrumentId);
  }

  /** 读取玩家账户商品 book，可按 contract 过滤。 */
  public LiveRuntimeClientV1.CommodityBookViewV1 commodityBook(String contractInstrumentId) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.commodityBook(accountId, contractInstrumentId);
  }

  /**
   * 执行一条基金命令。
   *
   * @param commandBodyJson canonical 基金命令体
   * @return 强类型命令结果
   */
  public LiveRuntimeClientV1.FundCommandResultV1 executeFundCommand(String commandBodyJson) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.executeFundCommand(commandBodyJson);
  }

  /** 提交基金申购命令。 */
  public LiveRuntimeClientV1.FundCommandResultV1 submitFundSubscription(
      String fundId, String accountId, String clientRequestId, long amountMinorUnits) {
    Map<String, Object> body = new java.util.LinkedHashMap<String, Object>();
    body.put("kind", "SUBMIT_ORDER");
    body.put("accountId", Objects.requireNonNull(accountId, "accountId"));
    body.put("fundId", Objects.requireNonNull(fundId, "fundId"));
    body.put("clientRequestId", Objects.requireNonNull(clientRequestId, "clientRequestId"));
    body.put("amountMinorUnits", Long.valueOf(amountMinorUnits));
    return executeFundCommand(LiveRuntimeClientV1.JsonWrite.write(body));
  }

  /** 提交基金赎回命令。 */
  public LiveRuntimeClientV1.FundCommandResultV1 submitFundRedemption(
      String fundId, String accountId, String clientRequestId, long units) {
    Map<String, Object> body = new java.util.LinkedHashMap<String, Object>();
    body.put("kind", "SUBMIT_ORDER");
    body.put("accountId", Objects.requireNonNull(accountId, "accountId"));
    body.put("fundId", Objects.requireNonNull(fundId, "fundId"));
    body.put("clientRequestId", Objects.requireNonNull(clientRequestId, "clientRequestId"));
    body.put("units", Long.valueOf(units));
    return executeFundCommand(LiveRuntimeClientV1.JsonWrite.write(body));
  }

  /** 撤销基金订单。 */
  public LiveRuntimeClientV1.FundCommandResultV1 cancelFundOrder(
      String orderId, String reasonCode) {
    Map<String, Object> body = new java.util.LinkedHashMap<String, Object>();
    body.put("kind", "CANCEL_ORDER");
    body.put("orderId", Objects.requireNonNull(orderId, "orderId"));
    body.put("reasonCode", Objects.requireNonNull(reasonCode, "reasonCode"));
    return executeFundCommand(LiveRuntimeClientV1.JsonWrite.write(body));
  }

  /** 准备基金结算 intent，不提交账本或钱包。 */
  public LiveRuntimeClientV1.FundCommandResultV1 prepareFundSettlement(String orderId) {
    Map<String, Object> body = new java.util.LinkedHashMap<String, Object>();
    body.put("kind", "PREPARE_SETTLEMENT");
    body.put("orderId", Objects.requireNonNull(orderId, "orderId"));
    return executeFundCommand(LiveRuntimeClientV1.JsonWrite.write(body));
  }

  /**
   * 读取基金只读视图。
   *
   * @param orderId 可选订单过滤
   * @return 尚未注册基金时为空
   */
  public Optional<LiveRuntimeClientV1.FundViewV1> fundView(String orderId) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.fundView(orderId);
  }

  /**
   * 返回 canonical 基金 runtime 快照。
   *
   * @return 尚未安装基金状态时为空
   */
  public Optional<LiveRuntimeClientV1.FundSnapshotViewV1> fundSnapshot() {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.fundRuntimeSnapshot();
  }

  /**
   * 返回 canonical 分红 runtime 快照。
   *
   * @return 尚未安装分红状态时为空
   */
  public Optional<LiveRuntimeClientV1.DividendSnapshotViewV1> dividendSnapshot() {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.dividendRuntimeSnapshot();
  }

  /**
   * 安装 HISTORY v6 中的 canonical 分红 runtime。
   *
   * @param runtimeJson canonical 分红 runtime 快照
   * @return 安装或未变化结果
   */
  public LiveRuntimeClientV1.DividendRuntimeMutationV1 installDividendRuntime(String runtimeJson) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    LiveRuntimeClientV1.DividendRuntimeMutationV1 result =
        cashSession.installDividendRuntimeSnapshot(runtimeJson);
    return result;
  }

  /**
   * 初始化一个空分红 runtime。
   *
   * @param runtimeId 稳定 runtime 身份
   * @param serviceDay 初始服务日
   * @return 初始化结果
   */
  public LiveRuntimeClientV1.DividendRuntimeMutationV1 initializeDividendRuntime(
      String runtimeId, long serviceDay) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.initializeDividendRuntime(runtimeId, Long.valueOf(serviceDay));
  }

  /**
   * 安装 HISTORY v5 中的 canonical 基金 runtime。
   *
   * @param runtimeJson canonical 基金 runtime 快照
   * @return 安装或未变化结果
   */
  public LiveRuntimeClientV1.FundCommandResultV1 installFundRuntime(String runtimeJson) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    Map<String, Object> body = new java.util.LinkedHashMap<String, Object>();
    body.put("kind", "INSTALL_RUNTIME_SNAPSHOT");
    body.put("runtimeJson", Objects.requireNonNull(runtimeJson, "runtimeJson"));
    LiveRuntimeClientV1.FundCommandResultV1 result =
        executeFundCommand(LiveRuntimeClientV1.JsonWrite.write(body));
    return result;
  }

  /**
   * 用固定双产品定义和服务时钟初始化基金 runtime。
   *
   * @param runtimeId 稳定基金 runtime 身份
   * @return 初始化或未变化结果
   */
  public LiveRuntimeClientV1.FundCommandResultV1 initializeStage5FundRuntime(String runtimeId) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    Map<String, Object> body = new java.util.LinkedHashMap<String, Object>();
    body.put("kind", "INITIALIZE_STAGE5_RUNTIME");
    body.put("runtimeId", Objects.requireNonNull(runtimeId, "runtimeId"));
    FundClockPointV1 fundClock = committedFundServiceClock();
    body.put("serviceTick", Long.valueOf(fundClock.serviceTick()));
    body.put("serviceDay", Long.valueOf(fundClock.serviceDay()));
    body.put("indexId", COMPOSITE_INDEX_ID);
    body.put("moneyMarketPolicyId", MONEY_MARKET_POLICY_ID);
    LiveRuntimeClientV1.FundCommandResultV1 result =
        executeFundCommand(LiveRuntimeClientV1.JsonWrite.write(body));
    return result;
  }

  /** 生产 NAV 端口只读取已提交状态，并通过既有基金命令 ABI 写入认证 NAV。 */
  private final class ProductionFundNavPortV1 implements FundNavPortV1 {
    private final CashTradingObservationV1 expectedObservation;

    private ProductionFundNavPortV1(CashTradingObservationV1 expectedObservation) {
      this.expectedObservation = expectedObservation;
    }

    @Override
    public CompositeNavSourceV1 loadCompositeNav(long cutoffTick, long serviceDay) {
      Optional<LiveRuntimeClientV1.ProductIndexLevelsViewV1> maybeLevels = productIndexLevels();
      if (!maybeLevels.isPresent()) {
        throw new IllegalStateException("composite index levels are unavailable");
      }
      return selectCompositeNavSource(
          maybeLevels.get(),
          expectedObservation.generationId().value(),
          serviceDay,
          expectedObservation.tick(),
          cutoffTick);
    }

    @Override
    public LiveRuntimeClientV1.MutationStatusV1 publishComposite(
        long cutoffTick, long publishedTick, CompositeNavSourceV1 source) {
      Map<String, Object> body = new java.util.LinkedHashMap<String, Object>();
      body.put("kind", "PUBLISH_NAV");
      body.put("fundId", "fund-composite-index-v1");
      body.put("cutoffTick", Long.valueOf(cutoffTick));
      body.put("publishedTick", Long.valueOf(publishedTick));
      body.put("navRaw", Long.valueOf(source.navRaw()));
      body.put("sourceKind", "COMPOSITE_INDEX_CLOSE");
      body.put("sourceIndexId", source.sourceIndexId());
      body.put("certifiedSnapshotId", source.certifiedSnapshotId());
      body.put("sourceVersion", source.sourceVersion());
      return executeFundCommand(LiveRuntimeClientV1.JsonWrite.write(body)).status();
    }

    @Override
    public LiveRuntimeClientV1.MutationStatusV1 publishMoneyMarket(
        long cutoffTick, long publishedTick, long serviceDay, long navRaw) {
      Map<String, Object> body = new java.util.LinkedHashMap<String, Object>();
      body.put("kind", "PUBLISH_NAV");
      body.put("fundId", "fund-money-market-v1");
      body.put("cutoffTick", Long.valueOf(cutoffTick));
      body.put("publishedTick", Long.valueOf(publishedTick));
      body.put("navRaw", Long.valueOf(navRaw));
      body.put("sourceKind", "MONEY_MARKET_VALUATION");
      body.put("sourcePolicyId", MONEY_MARKET_POLICY_ID);
      body.put(
          "valuationId",
          MONEY_MARKET_POLICY_ID + "-d" + serviceDay + "-t" + cutoffTick + "-n" + navRaw);
      body.put("sourceVersion", MONEY_MARKET_NAV_SOURCE_VERSION);
      return executeFundCommand(LiveRuntimeClientV1.JsonWrite.write(body)).status();
    }
  }

  /** 截止窗口的 NAV 来源端口；测试可替换为纯内存实现。 */
  interface FundNavPortV1 {
    CompositeNavSourceV1 loadCompositeNav(long cutoffTick, long serviceDay);

    LiveRuntimeClientV1.MutationStatusV1 publishComposite(
        long cutoffTick, long publishedTick, CompositeNavSourceV1 source);

    LiveRuntimeClientV1.MutationStatusV1 publishMoneyMarket(
        long cutoffTick, long publishedTick, long serviceDay, long navRaw);
  }

  /** 从强类型指数视图选择唯一综合指数，并拒绝陈旧、缺失或重复来源。 */
  static CompositeNavSourceV1 selectCompositeNavSource(
      LiveRuntimeClientV1.ProductIndexLevelsViewV1 levels,
      String expectedGeneration,
      long expectedDay,
      long expectedTick,
      long cutoffTick) {
    Objects.requireNonNull(levels, "levels");
    String generation = requireText(expectedGeneration, "expectedGeneration");
    if (expectedDay < 0L || expectedTick < 0L || cutoffTick < 0L) {
      throw new IllegalArgumentException("composite index fence must be non-negative");
    }
    LiveRuntimeClientV1.ObservationV1 readObservation = levels.observation();
    if (!generation.equals(readObservation.generation().value())
        || expectedDay != readObservation.dayId()
        || expectedTick != readObservation.tick()
        || levels.gameDay() != expectedDay) {
      throw new IllegalStateException("composite index read crossed the fund clock fence");
    }
    LiveRuntimeClientV1.ProductIndexLevelViewV1 selected = null;
    for (LiveRuntimeClientV1.ProductIndexLevelViewV1 candidate : levels.indices()) {
      if (COMPOSITE_INDEX_ID.equals(candidate.indexId())) {
        if (selected != null) {
          throw new IllegalStateException("composite index identity is duplicated");
        }
        selected = candidate;
      }
    }
    if (selected == null
        || !"COMPOSITE".equals(selected.kind())
        || !"AVAILABLE".equals(selected.status())
        || selected.levelRaw() == null
        || selected.levelRaw().longValue() <= 0L
        || selected.levelRaw().longValue() > Price.MAX_RAW
        || !selected.missingComponentIds().isEmpty()) {
      throw new IllegalStateException("composite index is not a complete certified level");
    }
    String certifiedSnapshotId =
        "composite-close-v1-d" + expectedDay + "-t" + cutoffTick + "-" + levels.catalogStateHash();
    return new CompositeNavSourceV1(
        selected.levelRaw().longValue(),
        COMPOSITE_INDEX_ID,
        certifiedSnapshotId,
        COMPOSITE_NAV_SOURCE_VERSION);
  }

  /** 可验证的综合指数 NAV 来源字段。 */
  static final class CompositeNavSourceV1 {
    private final long navRaw;
    private final String sourceIndexId;
    private final String certifiedSnapshotId;
    private final String sourceVersion;

    CompositeNavSourceV1(
        long navRaw, String sourceIndexId, String certifiedSnapshotId, String sourceVersion) {
      if (navRaw <= 0L || navRaw > Price.MAX_RAW) {
        throw new IllegalArgumentException("composite NAV is outside the price domain");
      }
      this.navRaw = navRaw;
      this.sourceIndexId = requireText(sourceIndexId, "sourceIndexId");
      this.certifiedSnapshotId = requireText(certifiedSnapshotId, "certifiedSnapshotId");
      this.sourceVersion = requireText(sourceVersion, "sourceVersion");
    }

    long navRaw() {
      return navRaw;
    }

    String sourceIndexId() {
      return sourceIndexId;
    }

    String certifiedSnapshotId() {
      return certifiedSnapshotId;
    }

    String sourceVersion() {
      return sourceVersion;
    }
  }

  /**
   * 仅在冻结窗口截止点调度 NAV。
   *
   * <p>本地截止游标只用于避免同一进程在同一窗口重复读取行情；真正的幂等和冲突拒绝仍由 Rust runtime 的官方 NAV cursor 完成。恢复后重复发送相同 NAV 会得到
   * UNCHANGED。
   */
  static final class FundNavSchedulerV1 {
    private long lastCompositeCutoffTick = Long.MIN_VALUE;
    private long lastMoneyMarketCutoffTick = Long.MIN_VALUE;

    boolean publishIfDue(FundNavPortV1 port, long serviceTick, long serviceDay) {
      Objects.requireNonNull(port, "port");
      if (serviceTick < 0L
          || serviceDay < 0L
          || serviceTick / FUND_TICKS_PER_DAY != serviceDay
          || !isFundNavCutoffTick(serviceTick)) {
        return false;
      }

      boolean compositeDue = lastCompositeCutoffTick < serviceTick;
      boolean moneyMarketDue = lastMoneyMarketCutoffTick < serviceTick;
      if (!compositeDue && !moneyMarketDue) {
        return false;
      }

      CompositeNavSourceV1 composite = null;
      long moneyMarketNavRaw = 0L;
      if (compositeDue) {
        composite =
            Objects.requireNonNull(port.loadCompositeNav(serviceTick, serviceDay), "composite");
      }
      if (moneyMarketDue) {
        moneyMarketNavRaw = moneyMarketNavRaw(serviceDay);
      }

      if (compositeDue) {
        requireSuccessfulStatus(
            port.publishComposite(serviceTick, serviceTick, composite), "composite NAV publish");
        lastCompositeCutoffTick = serviceTick;
      }
      if (moneyMarketDue) {
        requireSuccessfulStatus(
            port.publishMoneyMarket(serviceTick, serviceTick, serviceDay, moneyMarketNavRaw),
            "money-market NAV publish");
        lastMoneyMarketCutoffTick = serviceTick;
      }
      return true;
    }

    private static void requireSuccessfulStatus(
        LiveRuntimeClientV1.MutationStatusV1 status, String operation) {
      Objects.requireNonNull(status, operation);
    }
  }

  /** 已校验的绝对基金服务时钟。 */
  private static final class FundClockPointV1 {
    private final long serviceTick;
    private final long serviceDay;

    private FundClockPointV1(long serviceTick, long serviceDay) {
      this.serviceTick = serviceTick;
      this.serviceDay = serviceDay;
    }

    private long serviceTick() {
      return serviceTick;
    }

    private long serviceDay() {
      return serviceDay;
    }
  }

  @Override
  public void close() {
    requireOwnerThread();
    if (closed) {
      return;
    }
    closed = true;
    cashSession.close();
  }

  /** 校验 live handle 与宿主逻辑身份仍属于同一 generation。 */
  private void requireCurrentFence() {
    requireOpen();
    requireOwnerThread();
    CashTradingObservationV1 observation = cashSession.observation();
    if (!marketProjection
        .identity()
        .generationId()
        .value()
        .equals(observation.generationId().value())) {
      throw new IllegalStateException("live market owner generation differs from host identity");
    }
  }

  /** 安装不可逆失败锁。 */
  private void markFailed(String message) {
    if (failureDiagnostic == null) {
      failureDiagnostic = message;
    }
  }

  /** 要求 owner 线程。 */
  private void requireOwnerThread() {
    if (Thread.currentThread() != ownerThread) {
      throw new LiveRuntimeClientException(
          LiveRuntimeClientV1.THREAD_DIAGNOSTIC,
          "",
          "Rust trading authority is owner-thread only",
          null,
          null,
          LiveRuntimeErrorContractV1.hostLifecycleFailure());
    }
  }

  /** 要求会话未关闭且没有不可逆失败锁。 */
  private void requireOpen() {
    requireOwnerThread();
    if (closed || cashSession.isClosed()) {
      throw new IllegalStateException("Rust trading authority is closed");
    }
    if (failureDiagnostic != null) {
      throw new IllegalStateException(failureDiagnostic);
    }
  }

  /** 要求普通交易入口可用，且没有等待 Java audit 闭包的终止。 */
  private void requireTradingOpen() {
    requireOpen();
    if (terminationAuditPending) {
      throw new IllegalStateException("NPC termination audit publication is pending");
    }
  }

  /** 校验非空文本身份。 */
  private static String requireText(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be empty");
    }
    return value;
  }

  /** 同一状态对无法自行恢复的跨代或陈旧快照拒绝。 */
  static final class RecoveryRejectedException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    RecoveryRejectedException(String message) {
      super(message);
    }

    RecoveryRejectedException(String message, Throwable cause) {
      super(message, cause);
    }
  }
}
