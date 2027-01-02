/*
 * 职责：持有唯一 Rust 市场、账户、订单与风险 live handle，并把终端的交易命令送入同一权威。
 * 边界：Java 只提供原始日开观察与公司观察输入，不再持有可写的第二套报价、tick 或日游标。
 * 失败语义：任一 fence、推进、快照或 native 闭包失败都设置写锁并停止后续交易。
 * 线程与异步：全部 owner 决策仍在战役主线程；市场日切允许单一 worker 在一次性 handle 租约内
 * 完成日开与公司日投影、ABI117 提交，主线程只在完成后归并、发布基金/商品并进入同一失败策略。
 * 已知坑：worker 会连续发起 ABI126/ABI137 与 ABI117 多次 JNI 调用；若任一 Native 调用不返回，
 * owner 对 pending lease 的等待绝不能无限持续。2 秒告警输出相关线程栈，5 秒后 fail-closed 隔离
 * handle 并恢复主线程响应；不得用回退同步整日来掩盖该问题，否则会重新引入 170–230ms 的过日卡顿。
 * 最近修改：2027-01-02。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.locks.LockSupport;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.adapters.starsector.market.StarsectorMarketDayOpenSource;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.adapters.starsector.observation.StarsectorCompanyLifecycleObserver;
import org.sectorbourse.adapters.starsector.observation.StarsectorEconomyCompanyProjectionAdapterV1;
import org.sectorbourse.adapters.starsector.observation.StarsectorEconomyObserver;
import org.sectorbourse.adapters.starsector.observation.StarsectorPublicMarketSignalAdapter;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.contracts.company.CompanyDailyObservationContextV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.MarketDayOpenCarryV1;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.persistence.GenerationId;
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
  /** 使用同一已提交公司日上下文生成默认 DTO 的单日观察回调。 */
  @FunctionalInterface
  public interface CompanyDayObservationSourceV1 {
    sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T prepare(
        long gameDay, CompanyDailyObservationContextV1 context);
  }

  private static final Logger LOG = Logger.getLogger(RustTradingAuthorityV1.class);

  /**
   * 后台市场日切的最长允许耗时；超过后主线程停止等待并把 authority 置为隔离失败态。
   *
   * <p>正常日切为 0.2–0.5 秒，留出极慢 Mod 的余量后仍必须在有界时间内恢复主线程， 不能再次出现 UI 永久等待一个永不返回的 worker。
   */
  static final long WORKER_STALL_TIMEOUT_NANOS = 5_000_000_000L;

  /** 单次日切的软预算；超过时市场仍可提交，但必须留下可检索的性能契约诊断。 */
  static final long DAY_ADVANCE_SOFT_BUDGET_MICROS = 50_000L;

  /** Rust 配置与宿主输入使用的稳定账户身份。 */
  private final String accountId;

  /** 创建时从 Rust committed observation 固定的 generation 围栏。 */
  private final GenerationId generationId;

  /** Rust 权威现金会话。 */
  private final RustAuthoritativeCashSessionV1 cashSession;

  /** 供 UI 只读的 Rust committed 市场与执行组合会话。 */
  private final RustTradingRuntimeSessionV1 tradingSession;

  /** 只产生原始日开事实的外部规划器；不修改任何已提交市场状态。 */
  private final MarketDayOpenSourceV1 dayOpenSource;

  /** 绑定的风险策略身份。 */

  /** 创建线程，所有 live handle 调用都必须回到该线程。 */
  private final Thread ownerThread;

  /** 首次硬失败诊断；非空后禁止继续交易。 */
  private volatile String failureDiagnostic;

  /** 终止返回 RECOVERY_REQUIRED 后尚待按同一幂等键恢复；此状态下只允许重试终止入口。 */
  private volatile boolean terminationAuditPending;

  /** 是否已经完成关闭。 */
  private volatile boolean closed;

  /** 唯一正在 worker 中提交的市场日切；worker 启动前为 null，避免阻塞纯主线程采集。 */
  private MarketAdvanceTaskV1 activeAsyncAdvance;

  /** 主线程递归进入 authority（基金/商品后置步骤）时防止重复等待自己。 */
  private boolean completingAsyncAdvance;

  private RustTradingAuthorityV1(
      GenerationId generationId,
      String accountId,
      String riskPolicyId,
      RustAuthoritativeCashSessionV1 cashSession,
      MarketDayOpenSourceV1 dayOpenSource) {
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.accountId = requireText(accountId, "accountId");
    requireText(riskPolicyId, "riskPolicyId");
    this.cashSession = Objects.requireNonNull(cashSession, "cashSession");
    this.dayOpenSource = dayOpenSource;
    this.tradingSession =
        new RustTradingRuntimeSessionV1(cashSession, this.accountId, generationId, riskPolicyId);
    this.ownerThread = Thread.currentThread();
  }

  /** 包装调用方已经通过 ABI114/121 创建的同一 live client，不再次创建 handle。 */
  public static RustTradingAuthorityV1 fromLiveRuntimeClient(
      LiveRuntimeDomainAdapterV1 client,
      String accountId,
      String riskPolicyId,
      MarketDayOpenSourceV1 dayOpenSource) {
    Objects.requireNonNull(client, "client");
    LiveRuntimeDomainAdapterV1.ObservationV1 observation = client.observation();
    RustAuthoritativeCashSessionV1 cashSession =
        RustAuthoritativeCashSessionV1.wrapLiveRuntimeClient(client);
    return createValidated(
        cashSession, accountId, observation.generation(), riskPolicyId, dayOpenSource);
  }

  /** 包装调用方已创建 live client 且暂不绑定日开源的权威。 */
  public static RustTradingAuthorityV1 fromLiveRuntimeClient(
      LiveRuntimeDomainAdapterV1 client, String accountId, String riskPolicyId) {
    return fromLiveRuntimeClient(client, accountId, riskPolicyId, null);
  }

  private static RustTradingAuthorityV1 createValidated(
      RustAuthoritativeCashSessionV1 cashSession,
      String accountId,
      GenerationId generationId,
      String riskPolicyId,
      MarketDayOpenSourceV1 dayOpenSource) {
    RustTradingAuthorityV1 authority = null;
    try {
      authority =
          new RustTradingAuthorityV1(
              generationId, accountId, riskPolicyId, cashSession, dayOpenSource);
      authority.requireCurrentFence();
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
  LiveRuntimeDomainAdapterV1 liveRuntimeClient() {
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
  public LiveRuntimeDomainAdapterV1.BorrowRecallResultV1 recallBorrow(
      String accountId, String borrowId, long recallTick, long buyInWindowTicks) {
    requireTradingOpen();
    return cashSession.recallBorrow(accountId, borrowId, recallTick, buyInWindowTicks);
  }

  /**
   * 执行一个已召回合同的强制买券。
   *
   * @return Rust typed 强制买券结果
   */
  public LiveRuntimeDomainAdapterV1.BuyInResultV1 executeBuyIn(
      String accountId, String borrowId, String evidenceHash, long executionTick) {
    requireTradingOpen();
    return cashSession.executeBuyIn(accountId, borrowId, evidenceHash, executionTick);
  }

  /**
   * 为一个活动借券合同计提当前游戏日费用。
   *
   * @return Rust typed 借券费计提结果
   */
  public LiveRuntimeDomainAdapterV1.BorrowFeeAccrualResultV1 accrueBorrowFee(
      String accountId, String borrowId, long gameDay) {
    requireTradingOpen();
    return cashSession.accrueBorrowFee(accountId, borrowId, gameDay);
  }

  /**
   * 使用自由现金偿还无担保债务。
   *
   * @return Rust typed 债务偿还结果
   */
  public LiveRuntimeDomainAdapterV1.DebtRepaymentResultV1 repayDebt(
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
          cashSession
              .liveRuntimeClient()
              .executeNpcTermination(
                  accountId,
                  Objects.requireNonNull(instrumentId, "instrumentId"),
                  Objects.requireNonNull(idempotencyKey, "idempotencyKey"));
      terminationAuditPending = result.status() == TerminationSettlementStatusV1.RECOVERY_REQUIRED;
      return result;
    } catch (RuntimeException | LinkageError failure) {
      markFailed("Rust NPC termination failed");
      throw failure;
    }
  }

  /** 使用轻量日观察回调推进单一 Rust 市场 owner。 */
  public boolean advanceMarketClockTo(
      long requestedDay,
      int requestedTick,
      int maximumSteps,
      CompanyDayObservationSourceV1 companyDaySource) {
    requireTradingOpen();
    requireOwnerThread();
    if (maximumSteps < 1 || maximumSteps > 32) {
      throw new IllegalArgumentException("maximumSteps must be between 1 and 32");
    }
    CashTradingObservationV1 observation = cashSession.observation();
    long currentDay = observation.dayId();
    int currentTick = Math.toIntExact(observation.tick());
    int ticksPerDay = tradingSession.ticksPerDay();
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

  /** 使用轻量日观察回调追赶 campaign day。 */
  public boolean advanceToCampaignDay(
      long campaignDay, int maximumSteps, CompanyDayObservationSourceV1 companyDaySource) {
    requireTradingOpen();
    requireOwnerThread();
    long currentDay = cashSession.observation().dayId();
    if (currentDay >= campaignDay) {
      return false;
    }
    return advanceMarketClockTo(Math.addExact(currentDay, 1L), 0, maximumSteps, companyDaySource);
  }

  /**
   * 创建一个由主线程分帧采集、worker 提交的市场推进任务。
   *
   * <p>本方法只解析本次有界推进目标并读取即时 observation，不采集经济、不写 handle。 若时钟已经对齐则返回 {@code
   * null}；跨日任务必须绑定捕获感知的公司日来源，否则 fail closed。
   */
  public MarketAdvanceTaskV1 beginAsyncMarketAdvanceToward(
      long campaignDay,
      int campaignTick,
      int maximumSteps,
      StarsectorCompanyLifecycleObserver capturedCompanyDaySource,
      Runnable afterAdvance) {
    requireTradingOpen();
    requireOwnerThread();
    if (maximumSteps < 1 || maximumSteps > 32) {
      throw new IllegalArgumentException("maximumSteps must be between 1 and 32");
    }
    CashTradingObservationV1 observation = cashSession.observation();
    long currentDay = observation.dayId();
    int currentTick = Math.toIntExact(observation.tick());
    int ticksPerDay = tradingSession.ticksPerDay();
    AdvanceTargetV1 resolved =
        resolveAsyncAdvanceTarget(
            currentDay, currentTick, campaignDay, campaignTick, maximumSteps, ticksPerDay);
    if (resolved == null) {
      return null;
    }
    long targetDay = resolved.dayId;
    int targetTick = resolved.tick;
    boolean dayBoundary = resolved.dayBoundary;
    if (dayBoundary) {
      if (capturedCompanyDaySource == null) {
        throw new IllegalStateException("captured company day observation source is not bound");
      }
      if (!(dayOpenSource instanceof StarsectorMarketDayOpenSource)) {
        throw new IllegalStateException(
            "market day-open source does not implement captured raw observations");
      }
    }
    MarketAdvanceTaskV1 task =
        new MarketAdvanceTaskV1(
            observation,
            targetDay,
            targetTick,
            dayBoundary,
            capturedCompanyDaySource,
            afterAdvance == null ? () -> {} : afterAdvance);
    return task;
  }

  /**
   * 计算一次有界异步追赶的目标位置，不读取 handle、不访问游戏对象。
   *
   * <p>跨日追赶先消耗当前日剩余 tick，再最多推进到下一日 tick 0；同一日只向目标 tick 前进， 不倒退也不越界。返回 null 表示已对齐，不需要创建任务。
   */
  static AdvanceTargetV1 resolveAsyncAdvanceTarget(
      long currentDay,
      int currentTick,
      long campaignDay,
      int campaignTick,
      int maximumSteps,
      int ticksPerDay) {
    if (maximumSteps < 1 || maximumSteps > 32) {
      throw new IllegalArgumentException("maximumSteps must be between 1 and 32");
    }
    if (ticksPerDay < 1 || currentTick < 0 || currentTick >= ticksPerDay) {
      throw new IllegalArgumentException("current tick is outside ticksPerDay");
    }
    if (campaignDay < currentDay) {
      throw new IllegalArgumentException("market day regression is not permitted");
    }
    long requestedDay = currentDay < campaignDay ? Math.addExact(currentDay, 1L) : campaignDay;
    int requestedTick =
        currentDay < campaignDay ? 0 : Math.max(0, Math.min(campaignTick, ticksPerDay - 1));
    long targetDay;
    int targetTick;
    if (requestedDay == currentDay) {
      if (requestedTick <= currentTick) {
        return null;
      }
      targetDay = currentDay;
      targetTick = currentTick + Math.min(maximumSteps, requestedTick - currentTick);
    } else {
      int remainingTicks = ticksPerDay - currentTick;
      if (maximumSteps < remainingTicks) {
        targetDay = currentDay;
        targetTick = currentTick + maximumSteps;
      } else {
        targetDay = Math.addExact(currentDay, 1L);
        targetTick = 0;
      }
    }
    return new AdvanceTargetV1(targetDay, targetTick, targetDay > currentDay);
  }

  /** 无副作用的异步推进目标投影。 */
  static final class AdvanceTargetV1 {
    final long dayId;
    final int tick;
    final boolean dayBoundary;

    AdvanceTargetV1(long dayId, int tick, boolean dayBoundary) {
      this.dayId = dayId;
      this.tick = tick;
      this.dayBoundary = dayBoundary;
    }
  }

  private LiveRuntimeDomainAdapterV1.AdvanceMarketSessionResultV1 executeMarketAdvance(
      CashTradingObservationV1 observation,
      long targetDay,
      int targetTick,
      int ticksPerDay,
      CompanyDayObservationSourceV1 companyDaySource) {
    // 日切是“先准备只读观察，再由 Rust 单事务提交”的流程：只有 advanceMarketSession 返回
    // APPLIED 后才允许发布基金净值或处理商品日终。明确 REJECTED 表示 Rust committed 状态
    // 完全未变，属于可重试的本次推进失败，不能把它当成结果不确定的致命故障去毒死整个
    // Java 运行时；否则一次目录/覆盖校验拒绝会让钱包、公司与行情 UI 全部失去数据，直到重开。
    long startedNanos = System.nanoTime();
    long dayOpenUs = 0L;
    long companyUs = 0L;
    long companyContextUs = 0L;
    long companyPrepareUs = 0L;
    long commitUs = 0L;
    long fundUs = 0L;
    long commodityUs = 0L;
    int companyCount = 0;
    boolean dayBoundary = targetDay > observation.dayId();
    if (dayBoundary) {
      StarsectorEconomyObserver.beginDayTransitionCaptureScope();
    }
    try {
      CompanyDailyObservationContextV1 companyDayContext = null;
      sxb.protocol.SxbMarketAdvanceRawDayOpenObservationDtoV1T[] dayOpenFacts =
          new sxb.protocol.SxbMarketAdvanceRawDayOpenObservationDtoV1T[0];
      if (dayBoundary) {
        if (companyDaySource == null) {
          throw new IllegalStateException("company day observation source is not bound");
        }
        long companyStartedNanos = System.nanoTime();
        companyDayContext = cashSession.companyLifecycleAuthority().readDailyObservationContext();
        companyContextUs = elapsedUs(companyStartedNanos);
        companyUs += companyContextUs;
        Map<String, Long> mobileIncomeAdjustments =
            StarsectorEconomyCompanyProjectionAdapterV1.committedMobileIncomeAdjustments(
                companyDayContext.states());
        long dayOpenStartedNanos = System.nanoTime();
        StarsectorMarketDayOpenSource.RawDayOpenPlanV1 raw =
            planRawDayOpenObservation(observation.dayId(), targetDay, mobileIncomeAdjustments);
        dayOpenUs = elapsedUs(dayOpenStartedNanos);
        dayOpenFacts =
            new sxb.protocol.SxbMarketAdvanceRawDayOpenObservationDtoV1T[] {
              raw.advanceObservation()
            };
      }
      List<sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T> companyObservations =
          new ArrayList<sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T>();
      if (dayBoundary) {
        for (long closedDay = observation.dayId();
            closedDay < targetDay;
            closedDay = Math.addExact(closedDay, 1L)) {
          long companyStartedNanos = System.nanoTime();
          companyObservations.add(
              Objects.requireNonNull(
                  companyDaySource.prepare(closedDay, companyDayContext),
                  "company day observation " + closedDay));
          long prepareUs = elapsedUs(companyStartedNanos);
          companyPrepareUs += prepareUs;
          companyUs += prepareUs;
          companyCount++;
        }
      }
      // 日开准备会观察公开事件并可能通过同一 live handle 写入事件档案，从而合法推进 sequence。
      // 提交栅栏必须在这里重新取当前 observation，不能沿用准备前捕获的旧序列；同时要求准备阶段
      // 没有改变 generation、day 或 tick，保证 targetDay/targetTick 仍建立在同一时钟位置上。
      CashTradingObservationV1 commitFence =
          requireMarketAdvanceCommitFence(observation, cashSession.observation());
      sxb.protocol.SxbMarketAdvanceMarketTargetDtoV1T target =
          new sxb.protocol.SxbMarketAdvanceMarketTargetDtoV1T();
      target.setDayId(targetDay);
      target.setLocalTick(targetTick);
      sxb.protocol.SxbOp117AdvanceMarketSessionRequestV1T request =
          new sxb.protocol.SxbOp117AdvanceMarketSessionRequestV1T();
      request.setSchemaVersion(1L);
      request.setExpectedGeneration(commitFence.generationId().value());
      request.setExpectedSequence(commitFence.sequence());
      request.setTarget(target);
      request.setDayOpenFacts(dayOpenFacts);
      request.setCompanyDayObservations(
          companyObservations.toArray(
              new sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T[0]));
      long commitStartedNanos = System.nanoTime();
      LiveRuntimeDomainAdapterV1.AdvanceMarketSessionResultV1 result =
          cashSession.advanceMarketSession(request);
      commitUs = elapsedUs(commitStartedNanos);
      if (result.rejected()) {
        throw new MarketAdvanceRejectedException(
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
        long fundStartedNanos = System.nanoTime();
        publishScheduledFundNavIfDue(
            result.fundServiceAfterTick().getAsLong(), result.fundServiceAfterDay().getAsLong());
        fundUs = elapsedUs(fundStartedNanos);
      }
      long previousDay = observation.dayId();
      if (cashSession.observation().dayId() > previousDay) {
        long commodityStartedNanos = System.nanoTime();
        processCommodityDayEnd(previousDay);
        commodityUs = elapsedUs(commodityStartedNanos);
      }
      long totalUs = elapsedUs(startedNanos);
      // 超过软预算仍保留已提交的日切结果，但把异常耗时转成可检索诊断，避免只存在于开发者百分位日志。
      if (totalUs >= DAY_ADVANCE_SOFT_BUDGET_MICROS) {
        SectorBourseDiagnosticLog.severeWarning(
            LOG,
            "SXB-PERF-BUDGET-EXCEEDED",
            "stage=day_advance_sync;softBudgetUs="
                + DAY_ADVANCE_SOFT_BUDGET_MICROS
                + ";mode="
                + (dayBoundary ? "day" : "tick"));
      }
      if (dayBoundary || totalUs >= DAY_ADVANCE_SOFT_BUDGET_MICROS) {
        SectorBourseDiagnosticLog.developer(
            LOG,
            "SXB-DEV-DAY-SLOW",
            "advance dayBoundary="
                + dayBoundary
                + " day="
                + targetDay
                + " tick="
                + targetTick
                + " totalUs="
                + totalUs
                + " openUs="
                + dayOpenUs
                + " compUs="
                + companyUs
                + " compCtxUs="
                + companyContextUs
                + " compPrepUs="
                + companyPrepareUs
                + " compN="
                + companyCount
                + " commitUs="
                + commitUs
                + " fundUs="
                + fundUs
                + " commUs="
                + commodityUs);
      }
      return result;
    } catch (RuntimeException | LinkageError failure) {
      // 失败语义：Rust 已返回事务拒绝且未提交时，committed observation、generation 与
      // sequence 都保持原值，时钟层可以保留当前只读运行时并在下一轮重试；只有无法确认
      // 提交边界的传输/协议异常才写入不可逆失败锁，防止在未知状态上继续推进或交易。
      if (!isRetryableMarketAdvanceFailure(failure)) {
        markFailed("Rust market advancement failed");
      }
      throw failure;
    } finally {
      if (dayBoundary) {
        StarsectorEconomyObserver.endDayTransitionCaptureScope();
      }
    }
  }

  /**
   * 一次市场日切/日内 tick 推进的异步任务。
   *
   * <p>生命周期严格分为：主线程分帧采集（仅跨日）、主线程冻结只读输入、worker 纯计算与 ABI117 提交、主线程归并及基金/商品后置发布。任何主线程 authority 入口撞上
   * worker 阶段， 都会先阻塞等待本任务完整闭合并完成后置步骤，再继续原操作，因此外部看不到半提交状态。
   */
  public final class MarketAdvanceTaskV1 {
    private final CashTradingObservationV1 initialObservation;
    private final long closedDay;
    private final long targetDay;
    private final int targetTick;
    private final boolean dayBoundary;
    private final StarsectorCompanyLifecycleObserver companyDaySource;
    private final Runnable afterAdvance;
    private final long beganNanos = System.nanoTime();

    private StarsectorEconomyObserver.MarketDayCaptureSessionV1 captureSession;
    private StarsectorEconomyObserver.RawMarketDayCaptureV1 rawCapture;
    private CompanyDailyObservationContextV1 companyContext;
    private StarsectorCompanyLifecycleObserver.CapturedInputV1 companyCapture;
    private Map<String, Long> mobileIncomeAdjustments;
    private Map<String, MarketDayOpenCarryV1> carry;
    private org.sectorbourse.contracts.company.CompanyCatalogV1 companyCatalog;
    private StarsectorPublicMarketSignalAdapter.CapturedEventsV1 publicEvents;
    private CashTradingObservationV1 commitFence;
    private LiveRuntimeDomainAdapterV1.AsyncMarketAdvanceLeaseV1<WorkerOutcome> workerLease;
    private WorkerOutcome completedOutcome;
    private Throwable deferredFailure;
    private boolean mainCaptureFinished;
    private boolean workerStarted;
    private boolean completed;
    private boolean cancelled;
    private boolean afterAdvanceInvoked;
    private boolean ownerWaitTimedOut;
    private long captureUs;
    private long captureMainUs;
    private long companyContextUs;
    private long eventsCaptureUs;
    private long workerStartedNanos;

    private MarketAdvanceTaskV1(
        CashTradingObservationV1 initialObservation,
        long targetDay,
        int targetTick,
        boolean dayBoundary,
        StarsectorCompanyLifecycleObserver companyDaySource,
        Runnable afterAdvance) {
      this.initialObservation = Objects.requireNonNull(initialObservation, "initialObservation");
      this.closedDay = initialObservation.dayId();
      this.targetDay = targetDay;
      this.targetTick = targetTick;
      this.dayBoundary = dayBoundary;
      this.companyDaySource = companyDaySource;
      this.afterAdvance = Objects.requireNonNull(afterAdvance, "afterAdvance");
    }

    /** 是否跨市场日；只有跨日任务需要主线程分帧采集。 */
    public boolean dayBoundary() {
      return dayBoundary;
    }

    /** 目标市场日。 */
    public long targetDay() {
      return targetDay;
    }

    /** 目标日 local tick。 */
    public int targetTick() {
      return targetTick;
    }

    /** 在战役主线程按预算推进跨日经济采集；不跨日时立即完成。 */
    public boolean stepMainCaptureOnMain(long budgetNanos) {
      requireTaskOwnerThread();
      if (!(budgetNanos > 0L)) {
        throw new IllegalArgumentException("budgetNanos must be positive");
      }
      if (!dayBoundary || rawCapture != null) {
        return true;
      }
      if (captureSession == null) {
        StarsectorMarketDayOpenSource source = requireCapturedDayOpenSource();
        captureSession = source.beginMarketDayCaptureOnMain();
      }
      long startedNanos = System.nanoTime();
      boolean done = captureSession.step(budgetNanos);
      captureUs += elapsedUs(startedNanos);
      if (done) {
        rawCapture = captureSession.rawCapture();
        captureSession = null;
      }
      return done;
    }

    /**
     * 原始经济采集完成后，在主线程冻结公司上下文、盘前 carry、目录与公开事件。
     *
     * <p>这里允许 ABI132 写公开事件并推进 handle sequence；之后才读取最终 commit fence 并签发 worker 租约，保证请求 fence
     * 与主线程最后一次写入一致。
     */
    public void finishMainCaptureOnMain() {
      requireTaskOwnerThread();
      if (!dayBoundary || mainCaptureFinished) {
        return;
      }
      if (rawCapture == null) {
        throw new IllegalStateException("raw market day capture is not complete");
      }
      StarsectorMarketDayOpenSource source = requireCapturedDayOpenSource();
      long startedNanos = System.nanoTime();
      long contextStarted = System.nanoTime();
      companyContext = cashSession.companyLifecycleAuthority().readDailyObservationContext();
      companyContextUs = elapsedUs(contextStarted);
      mobileIncomeAdjustments =
          StarsectorEconomyCompanyProjectionAdapterV1.committedMobileIncomeAdjustments(
              companyContext.states());
      carry = tradingSession.marketDayOpenCarry();
      companyCatalog = source.captureCompanyCatalogOnMain();
      companyCapture = companyDaySource.captureForWorkerOnMain(companyCatalog);
      long eventsStarted = System.nanoTime();
      publicEvents = source.capturePublicSignalsOnMain(targetDay);
      eventsCaptureUs = elapsedUs(eventsStarted);
      captureMainUs = elapsedUs(startedNanos);
      mainCaptureFinished = true;
    }

    /**
     * 校验主线程快照仍对应同一 generation/day/tick 后启动单 worker。
     *
     * @return false 表示等待期间 authority 已被其它合法入口推进，本任务应直接丢弃并重新对齐； true 表示 worker 已接管提交，调用方只能轮询或让其它
     *     authority 入口等待闭合。
     */
    public boolean startWorkerOnMain(Executor executor) {
      requireTaskOwnerThread();
      Objects.requireNonNull(executor, "executor");
      if (cancelled) {
        throw new IllegalStateException("market advance task was cancelled");
      }
      if (workerStarted || completed) {
        return true;
      }
      if (dayBoundary && (!mainCaptureFinished || rawCapture == null)) {
        throw new IllegalStateException("main-thread day capture is not finished");
      }
      CashTradingObservationV1 current = cashSession.observation();
      if (!samePreparationPosition(initialObservation, current)) {
        cancelBeforeWorkerStartOnOwnerThread();
        return false;
      }
      commitFence = current;
      LiveRuntimeDomainAdapterV1.AsyncMarketAdvanceLeaseV1<WorkerOutcome> lease =
          cashSession.beginAsyncMarketAdvanceSession(this::onWorkerOutcomeMergedOnOwnerThread);
      workerLease = lease;
      workerStarted = true;
      workerStartedNanos = System.nanoTime();
      activeAsyncAdvance = this;
      try {
        executor.execute(() -> lease.executeOnWorker(shadow -> prepareAndCommitOnWorker(shadow)));
      } catch (RuntimeException | Error failure) {
        workerLease = null;
        workerStarted = false;
        activeAsyncAdvance = null;
        try {
          lease.abortUnstartedOnOwnerThread();
        } catch (RuntimeException | Error abortFailure) {
          failure.addSuppressed(abortFailure);
        }
        throw failure;
      }
      return true;
    }

    /** 非阻塞轮询；仅在 worker 完成并已归并 observation 时返回结果。 */
    @SuppressFBWarnings(
        value = "RCN_REDUNDANT_NULLCHECK_OF_NULL_VALUE",
        justification =
            "cashSession.poll invokes the owner-thread merge callback, "
                + "which publishes deferredFailure as a side effect.")
    public Optional<WorkerOutcome> pollOnMain() {
      requireTaskOwnerThread();
      if (deferredFailure != null) {
        Throwable failure = deferredFailure;
        deferredFailure = null;
        rethrowUnchecked(failure);
      }
      if (completed) {
        notifyAfterAdvanceOnce();
        return Optional.of(completedOutcome);
      }
      if (!workerStarted || workerLease == null) {
        return Optional.empty();
      }
      if (!ownerWaitTimedOut
          && System.nanoTime() - workerStartedNanos >= WORKER_STALL_TIMEOUT_NANOS) {
        ownerWaitTimedOut = true;
        IllegalStateException timeout =
            new IllegalStateException(
                "market advance worker exceeded "
                    + (WORKER_STALL_TIMEOUT_NANOS / 1_000_000_000L)
                    + "s; authority quarantined fail-closed");
        recordAdvanceFailure(timeout);
        SectorBourseDiagnosticLog.warnWithReason(
            LOG,
            "SXB-MARKET-WORKER-TIMEOUT",
            "targetDay=" + targetDay + " targetTick=" + targetTick + " worker lease timed out",
            timeout);
        throw timeout;
      }
      Optional<WorkerOutcome> polled;
      try {
        polled = cashSession.pollAsyncMarketAdvanceOnOwnerThread(workerLease);
      } catch (RuntimeException | LinkageError failure) {
        activeAsyncAdvance = null;
        workerLease = null;
        workerStarted = false;
        if (!completed) {
          recordAdvanceFailure(failure);
        }
        throw failure;
      }
      if (!polled.isPresent()) {
        return Optional.empty();
      }
      if (deferredFailure != null) {
        Throwable failure = deferredFailure;
        deferredFailure = null;
        rethrowUnchecked(failure);
      }
      if (!completed || completedOutcome == null) {
        throw new IllegalStateException(
            "worker lease returned without running authority merge completion");
      }
      return Optional.of(completedOutcome);
    }

    /** 供撞上 pending worker 的 authority 入口阻塞收敛；返回最终 worker 结果。 */
    WorkerOutcome awaitCompletedOnOwnerThread() {
      requireTaskOwnerThread();
      if (!workerStarted && !completed) {
        return null;
      }
      while (!completed) {
        Optional<WorkerOutcome> polled = pollOnMain();
        if (polled.isPresent()) {
          return polled.get();
        }
        LockSupport.parkNanos(200_000L);
      }
      return completedOutcome;
    }

    /** 主线程在尚未启动 worker 前丢弃采集；已启动任务必须先等待闭合。 */
    public void cancelBeforeWorkerStartOnOwnerThread() {
      requireTaskOwnerThread();
      if (workerStarted) {
        throw new IllegalStateException("cannot cancel a running market advance worker");
      }
      cancelled = true;
      captureSession = null;
      rawCapture = null;
      companyContext = null;
      companyCapture = null;
      mobileIncomeAdjustments = null;
      carry = null;
      companyCatalog = null;
      publicEvents = null;
      commitFence = null;
    }

    /** 会话关闭时在主线程完成已启动任务；尚未启动则只释放采集引用。 */
    public void closeOnOwnerThread() {
      requireTaskOwnerThread();
      if (workerStarted && !completed) {
        awaitCompletedOnOwnerThread();
      } else if (!workerStarted) {
        cancelBeforeWorkerStartOnOwnerThread();
      }
    }

    /** 主线程等待已超时；此时不得再触碰仍被卡死 worker 持有的原生 handle。 */
    boolean ownerWaitTimedOut() {
      return ownerWaitTimedOut;
    }

    private void completeAuthorityOutcomeOnOwnerThread(WorkerOutcome outcome) {
      Objects.requireNonNull(outcome, "outcome");
      if (dayBoundary) {
        companyDaySource.acceptPreparedOnOwnerThread(closedDay, companyContext, companyCapture);
      }
      if (outcome.result.rejected()) {
        throw new MarketAdvanceRejectedException(
            "Rust market advance rejected: "
                + outcome.result.rejectionReasonCode().orElse("UNKNOWN")
                + " "
                + outcome.result.rejectionDiagnosticCode().orElse("UNKNOWN")
                + " "
                + outcome.result.rejectionDiagnostic().orElse(""));
      }
      long fundUs = 0L;
      long commodityUs = 0L;
      if (outcome.result.applied()
          && outcome.result.fundServiceAfterTick().isPresent()
          && outcome.result.fundServiceAfterDay().isPresent()) {
        long fundStarted = System.nanoTime();
        publishScheduledFundNavIfDue(
            outcome.result.fundServiceAfterTick().getAsLong(),
            outcome.result.fundServiceAfterDay().getAsLong());
        fundUs = elapsedUs(fundStarted);
      }
      if (cashSession.observation().dayId() > closedDay) {
        long commodityStarted = System.nanoTime();
        processCommodityDayEnd(closedDay);
        commodityUs = elapsedUs(commodityStarted);
      }
      long totalUs = elapsedUs(beganNanos);
      // 异步路径的失败语义仍是完成即提交；这里仅后置记录超预算事实，不回滚、不重试。
      if (totalUs >= DAY_ADVANCE_SOFT_BUDGET_MICROS) {
        SectorBourseDiagnosticLog.severeWarning(
            LOG,
            "SXB-PERF-BUDGET-EXCEEDED",
            "stage=day_advance_async;softBudgetUs="
                + DAY_ADVANCE_SOFT_BUDGET_MICROS
                + ";mode="
                + (dayBoundary ? "day" : "tick"));
      }
      SectorBourseDiagnosticLog.developer(
          LOG,
          "SXB-DEV-DAY-SLOW",
          "advanceAsync mode="
              + (dayBoundary ? "day" : "tick")
              + " dayBoundary="
              + dayBoundary
              + " day="
              + targetDay
              + " tick="
              + targetTick
              + " totalUs="
              + totalUs
              + " captureHostUs="
              + captureUs
              + " captureMainUs="
              + captureMainUs
              + " eventsCapUs="
              + eventsCaptureUs
              + " compCtxUs="
              + companyContextUs
              + " compPrepWorkerUs="
              + outcome.companyUs
              + " classifyUs="
              + outcome.classifyUs
              + " openWorkerUs="
              + outcome.openUs
              + " commitUs="
              + outcome.commitUs
              + " fundUs="
              + fundUs
              + " commUs="
              + commodityUs
              + " states="
              + (companyContext == null ? 0 : companyContext.states().size()));
    }

    /**
     * pending 栅栏释放后的唯一主线程闭合回调。
     *
     * <p>无论入口来自时钟脚本 poll，还是 UI/钱包/持久化直接触碰底层 cash session，都由适配器在 observation
     * 原子发布后同步调用本方法，保证基金、商品、失败锁与训练通知不会延后越界。
     */
    private void onWorkerOutcomeMergedOnOwnerThread(WorkerOutcome outcome) {
      requireTaskOwnerThread();
      if (completed) {
        return;
      }
      completingAsyncAdvance = true;
      try {
        completeAuthorityOutcomeOnOwnerThread(outcome);
        completedOutcome = outcome;
        completed = true;
      } catch (MarketAdvanceRejectedException rejection) {
        // ABI117 明确拒绝时 Rust 已回滚且 observation 未变；直接触碰底层会话的读请求可继续，
        // 但时钟脚本下一次 poll 必须收到同一可重试拒绝，不能把可恢复拒绝误锁成致命故障。
        deferredFailure = rejection;
      } catch (RuntimeException | LinkageError failure) {
        deferredFailure = failure;
        recordAdvanceFailure(failure);
        throw failure;
      } finally {
        completingAsyncAdvance = false;
        activeAsyncAdvance = null;
        workerLease = null;
        workerStarted = false;
      }
      if (completed) {
        notifyAfterAdvanceOnce();
      }
    }

    private WorkerOutcome prepareAndCommitOnWorker(LiveRuntimeDomainAdapterV1 shadow) {
      StarsectorMarketDayOpenSource.RawDayOpenPlanV1 plan = null;
      sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T companyObservation = null;
      GameEconomySnapshot economy = null;
      long classifyUs = 0L;
      long openUs = 0L;
      long companyUs = 0L;
      if (dayBoundary) {
        long classifyStarted = System.nanoTime();
        economy = rawCapture.classifyForMarketDayOnWorker();
        classifyUs = elapsedUs(classifyStarted);
        long openStarted = System.nanoTime();
        StarsectorMarketDayOpenSource source = requireCapturedDayOpenSource();
        plan =
            source.observeRawNextDayFromCapturedOnWorker(
                economy, companyCatalog, closedDay, carry, mobileIncomeAdjustments, publicEvents);
        openUs = elapsedUs(openStarted);
        if (plan.dayId() != targetDay) {
          throw new IllegalStateException(
              "raw day-open observation does not match the committed lane set");
        }
        long companyStarted = System.nanoTime();
        companyObservation =
            companyDaySource.prepareObservationFromCaptureOnWorker(
                closedDay, companyContext, companyCapture, rawCapture, economy);
        companyUs = elapsedUs(companyStarted);
      }
      sxb.protocol.SxbMarketAdvanceMarketTargetDtoV1T target =
          new sxb.protocol.SxbMarketAdvanceMarketTargetDtoV1T();
      target.setDayId(targetDay);
      target.setLocalTick(targetTick);
      sxb.protocol.SxbOp117AdvanceMarketSessionRequestV1T request =
          new sxb.protocol.SxbOp117AdvanceMarketSessionRequestV1T();
      request.setSchemaVersion(1L);
      request.setExpectedGeneration(commitFence.generationId().value());
      request.setExpectedSequence(commitFence.sequence());
      request.setTarget(target);
      request.setDayOpenFacts(
          plan == null
              ? new sxb.protocol.SxbMarketAdvanceRawDayOpenObservationDtoV1T[0]
              : new sxb.protocol.SxbMarketAdvanceRawDayOpenObservationDtoV1T[] {
                plan.advanceObservation()
              });
      request.setCompanyDayObservations(
          companyObservation == null
              ? new sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T[0]
              : new sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T[] {
                companyObservation
              });
      LiveRuntimeDomainAdapterV1.ObservationV1 shadowObservation = shadow.observation();
      if (!commitFence.generationId().equals(shadowObservation.generation())
          || commitFence.sequence() != shadowObservation.sequence()
          || commitFence.dayId() != shadowObservation.dayId()
          || commitFence.tick() != shadowObservation.tick()
          || commitFence.ledgerTick() != shadowObservation.ledgerTick()) {
        throw LiveRuntimeDomainTypedMappingV1.stateFenceFailure(
            "worker shadow observation drifted from the main commit fence");
      }
      long commitStarted = System.nanoTime();
      LiveRuntimeDomainAdapterV1.AdvanceMarketSessionResultV1 result =
          shadow.advanceMarketSession(request);
      long commitUs = elapsedUs(commitStarted);
      return new WorkerOutcome(result, classifyUs, openUs, companyUs, commitUs);
    }

    private StarsectorMarketDayOpenSource requireCapturedDayOpenSource() {
      if (!(dayOpenSource instanceof StarsectorMarketDayOpenSource)) {
        throw new IllegalStateException(
            "market day-open source does not implement captured raw observations");
      }
      return (StarsectorMarketDayOpenSource) dayOpenSource;
    }

    private void notifyAfterAdvanceOnce() {
      if (completedOutcome == null
          || completedOutcome.result == null
          || !completedOutcome.result.applied()
          || afterAdvanceInvoked
          || !isCurrentCampaignClockScriptActive()) {
        return;
      }
      afterAdvanceInvoked = true;
      afterAdvance.run();
    }

    /** 会话关闭或切换后时钟脚本已失去 active 资格，不得向新会话误投旧任务的训练通知。 */
    private boolean isCurrentCampaignClockScriptActive() {
      return !closed && !cashSession.isClosed();
    }

    private void requireTaskOwnerThread() {
      if (Thread.currentThread() != ownerThread) {
        throw new IllegalStateException(
            "market advance task must run on its authority owner thread");
      }
    }
  }

  /** worker 返回值；不持有任何游戏对象，只携带主线程后置与诊断所需字段。 */
  public static final class WorkerOutcome {
    private final LiveRuntimeDomainAdapterV1.AdvanceMarketSessionResultV1 result;
    private final long classifyUs;
    private final long openUs;
    private final long companyUs;
    private final long commitUs;

    private WorkerOutcome(
        LiveRuntimeDomainAdapterV1.AdvanceMarketSessionResultV1 result,
        long classifyUs,
        long openUs,
        long companyUs,
        long commitUs) {
      this.result = Objects.requireNonNull(result, "result");
      this.classifyUs = classifyUs;
      this.openUs = openUs;
      this.companyUs = companyUs;
      this.commitUs = commitUs;
    }

    /** 返回 ABI117 提交结果。 */
    public LiveRuntimeDomainAdapterV1.AdvanceMarketSessionResultV1 result() {
      return result;
    }
  }

  private static boolean samePreparationPosition(
      CashTradingObservationV1 prepared, CashTradingObservationV1 current) {
    return prepared.generationId().equals(current.generationId())
        && prepared.dayId() == current.dayId()
        && prepared.tick() == current.tick();
  }

  private static long elapsedUs(long startedNanos) {
    return Math.max(0L, (System.nanoTime() - startedNanos) / 1_000L);
  }

  /**
   * 校验日开准备前后仍位于同一运行时代际与时钟位置，并返回提交时使用的最新栅栏。
   *
   * <p>准备阶段允许向同一 handle 写入公开事件而推进 sequence；但只要 generation、day 或 tick 改变，先前计算的 target
   * 就已经过期，必须失败关闭而不是把推进请求投到错误时钟位置。
   */
  static CashTradingObservationV1 requireMarketAdvanceCommitFence(
      CashTradingObservationV1 prepared, CashTradingObservationV1 current) {
    Objects.requireNonNull(prepared, "prepared");
    Objects.requireNonNull(current, "current");
    if (!prepared.generationId().equals(current.generationId())
        || prepared.dayId() != current.dayId()
        || prepared.tick() != current.tick()
        || current.sequence() < prepared.sequence()) {
      throw new IllegalStateException(
          "market advance preparation changed runtime generation, clock, or sequence");
    }
    return current;
  }

  private StarsectorMarketDayOpenSource.RawDayOpenPlanV1 planRawDayOpenObservation(
      long currentDay, long targetDay, Map<String, Long> mobileIncomeAdjustments) {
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
    Map<String, MarketDayOpenCarryV1> carry = tradingSession.marketDayOpenCarry();
    StarsectorMarketDayOpenSource.RawDayOpenPlanV1 planned =
        ((StarsectorMarketDayOpenSource) dayOpenSource)
            .observeRawNextDay(currentDay, carry, mobileIncomeAdjustments);
    // 原始观察可以多携带尚未上市的公司候选上下文，由 Rust 生命周期权威决定是否纳入市场，
    // 这里只核对目标日；现有 lane 是否闭合仍由 Rust 日开验证 fail-closed 检查。
    if (planned.dayId() != targetDay) {
      throw new IllegalStateException(
          "raw day-open observation does not match the committed lane set");
    }
    return planned;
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
      if (!hasProductCatalog() || !hasProductQuotes()) {
        // 股票-only 会话未安装产品服务，无需读取不存在的商品簿。
        return;
      }
      LiveRuntimeDomainAdapterV1.CommodityBookViewV1 book = cashSession.commodityBook(null, null);
      List<LiveRuntimeDomainAdapterV1.CommodityBookPositionV1> positions = book.positions();
      sxb.protocol.SxbDayEndCommodityPositionV1T[] observedPositions =
          new sxb.protocol.SxbDayEndCommodityPositionV1T[positions.size()];
      for (int index = 0; index < positions.size(); index++) {
        LiveRuntimeDomainAdapterV1.CommodityBookPositionV1 position = positions.get(index);
        sxb.protocol.SxbDayEndCommodityPositionV1T target =
            new sxb.protocol.SxbDayEndCommodityPositionV1T();
        target.setContractInstrumentId(position.contract().contractInstrumentId());
        target.setQuantityUnits(position.quantity().units());
        target.setExpiryGameDay(position.contract().expiryGameDay());
        observedPositions[index] = target;
      }
      sxb.protocol.SxbOp151ProjectRuntimeDayEndRequestV1T request =
          newRuntimeDayEndRequest("COMMODITY_DAY_END", observation);
      request.setPreviousDay(previousDay);
      request.setCurrentDay(observation.dayId());
      request.setCommodityPositions(observedPositions);
      sxb.protocol.SxbOp151ProjectRuntimeDayEndResultV1T plan =
          invokeRuntimeDayEnd(
              request,
              "commodity-day-end:"
                  + observation.generationId().value()
                  + ":"
                  + observation.sequence()
                  + ":"
                  + previousDay
                  + ":"
                  + observation.dayId());
      String[] markContractIds = plan.getMarkContractIds();
      if (markContractIds == null) {
        throw new IllegalStateException("commodity day-end mark plan is missing");
      }
      if (markContractIds.length > 0) {
        cashSession.markCommodityContracts(java.util.Arrays.asList(markContractIds));
      }
      sxb.protocol.SxbDayEndExpiryRequestV1T[] expiryRequests = plan.getExpiryRequests();
      if (expiryRequests == null) {
        throw new IllegalStateException("commodity day-end expiry plan is missing");
      }
      for (sxb.protocol.SxbDayEndExpiryRequestV1T expiry : expiryRequests) {
        cashSession.settleCommodityExpiry(expiry.getRequestId(), expiry.getContractInstrumentId());
      }
    } catch (RuntimeException | LinkageError failure) {
      // 商品数据可能尚未初始化；失败只记录，不回滚已完成的股票/宏观 tick。
      LOG.warn("[SXB][COMMODITY] Day-end mark or expiry processing failed closed.", failure);
    }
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

  private void publishScheduledFundNavIfDue(long serviceTick, long serviceDay) {
    if (!cashSession.fundRuntimeSnapshot().isPresent()) {
      // 基金未初始化时服务时钟仍随市场推进；NAV 发布必须保持延后且不读取产品指数。
      return;
    }
    try {
      CashTradingObservationV1 observation = cashSession.observation();
      sxb.protocol.SxbOp151ProjectRuntimeDayEndRequestV1T request =
          newRuntimeDayEndRequest("STAGE5_FUND_NAV", observation);
      request.setServiceTick(serviceTick);
      request.setServiceDay(serviceDay);
      sxb.protocol.SxbOp151ProjectRuntimeDayEndResultV1T plan =
          invokeRuntimeDayEnd(
              request,
              "fund-nav-plan:"
                  + observation.generationId().value()
                  + ":"
                  + observation.sequence()
                  + ":"
                  + serviceTick);
      if (plan.getRequiresCompositeLevels()) {
        LiveRuntimeDomainAdapterV1.ProductIndexLevelsViewV1 levels =
            productIndexLevels()
                .orElseThrow(
                    () -> new IllegalStateException("composite index levels are unavailable"));
        request = newRuntimeDayEndRequest("STAGE5_FUND_NAV", observation);
        request.setServiceTick(serviceTick);
        request.setServiceDay(serviceDay);
        request.setHasCompositeLevels(true);
        request.setCompositeLevels(toDayEndCompositeLevels(levels));
        plan =
            invokeRuntimeDayEnd(
                request,
                "fund-nav-levels:"
                    + observation.generationId().value()
                    + ":"
                    + observation.sequence()
                    + ":"
                    + serviceTick);
      }
      if (plan.getHasCompositePublication()) {
        publishCompositeNav(plan.getCompositePublication());
      }
      if (plan.getHasMoneyMarketPublication()) {
        publishMoneyMarketNav(plan.getMoneyMarketPublication());
      }
    } catch (RuntimeException | LinkageError failure) {
      // 基金估值是产品服务；来源未就绪时必须延后，不能阻断已提交的股票 tick 或存档。
      LOG.warn("[SXB][FUND] Scheduled NAV publication deferred.", failure);
    }
  }

  /** 返回 Rust market owner 派生并提交的基金服务时钟，不在 Java 侧计算公式。 */
  private FundClockPointV1 committedFundServiceClock() {
    Optional<LiveRuntimeDomainAdapterV1.FundSnapshotViewV1> snapshot =
        cashSession.fundRuntimeSnapshot();
    if (snapshot.isPresent()) {
      return new FundClockPointV1(snapshot.get().serviceTick(), snapshot.get().serviceDay());
    }
    CashTradingObservationV1 observation = cashSession.observation();
    sxb.protocol.SxbMarketAdvanceMarketTargetDtoV1T target =
        new sxb.protocol.SxbMarketAdvanceMarketTargetDtoV1T();
    target.setDayId(observation.dayId());
    target.setLocalTick(observation.tick());
    sxb.protocol.SxbOp117AdvanceMarketSessionRequestV1T request =
        new sxb.protocol.SxbOp117AdvanceMarketSessionRequestV1T();
    request.setSchemaVersion(1L);
    request.setRequestId(
        "sxb-service-clock-" + observation.generationId().value() + "-" + observation.sequence());
    request.setExpectedGeneration(observation.generationId().value());
    request.setExpectedSequence(observation.sequence());
    request.setTarget(target);
    request.setDayOpenFacts(new sxb.protocol.SxbMarketAdvanceRawDayOpenObservationDtoV1T[0]);
    request.setCompanyDayObservations(
        new sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T[0]);
    LiveRuntimeDomainAdapterV1.AdvanceMarketSessionResultV1 result =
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
    return tradingSession.ticksPerDay();
  }

  /** 返回与当前 live handle 同一权威的公司生命周期端口。 */
  public org.sectorbourse.contracts.company.CompanyLifecycleAuthorityPortV1
      companyLifecycleAuthority() {
    requireOwnerThread();
    requireOpen();
    return cashSession.companyLifecycleAuthority();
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

  /** 把主线程 EconomyAPI 当前事实送入 Rust 增量产品目录。 */
  public LiveRuntimeDomainAdapterV1.ProductCatalogMutationResultV1 observeProductCatalog(
      sxb.protocol.SxbOp031ObserveProductCatalogRequestV1T request) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.observeProductCatalog(request);
  }

  /** 当前同代是否存在已提交产品目录。 */
  public boolean hasProductCatalog() {
    return productCatalog().isPresent();
  }

  /** 读取当前已提交产品目录；不存在时为空。 */
  public Optional<LiveRuntimeDomainAdapterV1.ProductCatalogViewV1> productCatalog() {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentGeneration();
    return cashSession.productCatalog();
  }

  /** 把 ABI90 生成的 typed 指数替换体送入 Rust 产品权威。 */
  public LiveRuntimeDomainAdapterV1.ProductCatalogMutationResultV1 replaceProductIndices(
      sxb.protocol.SxbProductIndexDefinitionPlannerReplacementBodyV1T replacementBody) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.replaceProductIndices(replacementBody);
  }

  /** 以 typed 商品合约策略读取当前合约。 */
  public Optional<LiveRuntimeDomainAdapterV1.CurrentCommodityContractsViewV1>
      currentCommodityContracts(sxb.protocol.SxbHandleCommodityContractPolicyDtoV1T policy) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.currentCommodityContracts(policy);
  }

  /** 把主线程 EconomyAPI 商品公开报价送入 Rust 聚合。 */
  public LiveRuntimeDomainAdapterV1.ProductQuoteMutationResultV1 observeProductQuotes(
      sxb.protocol.SxbOp034ObserveProductQuotesRequestV1T request) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.observeProductQuotes(request);
  }

  /** 当前同代是否存在已提交商品报价。 */
  public boolean hasProductQuotes() {
    return productQuoteSnapshot().isPresent();
  }

  /** 读取当前商品报价二进制快照；不存在时为空。 */
  public Optional<LiveRuntimeDomainAdapterV1.ProductQuoteSnapshotViewV1> productQuoteSnapshot() {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentGeneration();
    return cashSession.productQuoteSnapshot();
  }

  /**
   * 读取全部商品最新报价。
   *
   * @return 报价存在时的强类型视图
   */
  public Optional<LiveRuntimeDomainAdapterV1.ProductQuotesViewV1> productQuotes() {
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
  public Optional<LiveRuntimeDomainAdapterV1.ProductQuotesViewV1> productQuoteHistory(
      String sourceModId, String commodityId, int historyDays) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.productQuoteHistory(sourceModId, commodityId, historyDays);
  }

  /**
   * 使用当前已提交股票报价读取产品目录指数水平。
   *
   * @return 产品目录存在时的强类型指数水平视图
   */
  public Optional<LiveRuntimeDomainAdapterV1.ProductIndexLevelsViewV1> productIndexLevels() {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.productIndexLevels();
  }

  /** 读取指定标的的已认证官方日收盘历史。 */
  public LiveRuntimeDomainAdapterV1.OfficialCloseHistoryViewV1 officialCloseHistory(
      String instrumentId, long throughGameDay, int targetWindowDays) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.officialCloseHistory(instrumentId, throughGameDay, targetWindowDays);
  }

  /** 将生成 typed ABI132 公开事件事实原子写入同一 Rust committed 状态。 */
  public LiveRuntimeDomainAdapterV1.PublicEventRecordResultV1 recordPublicEvent(
      sxb.protocol.SxbOp132RecordPublicEventRequestV1T request) {
    requireOpen();
    return liveRuntimeClient().recordPublicEvent(request);
  }

  /** 只读查询当前与前一游戏日仍可参与市场信号的公开事件。 */
  public LiveRuntimeDomainAdapterV1.PublicEventsReadResultV1 readPendingPublicEvents(
      long currentDay) {
    requireOpen();
    return liveRuntimeClient().readPendingPublicEvents(currentDay);
  }

  /** 预览玩家账户的商品 LONG 开仓。 */
  public LiveRuntimeDomainAdapterV1.CommodityTradePreviewV1 previewCommodityOpen(
      String sourceModId, String commodityId, long quantityUnits) {
    requireTradingOpen();
    return cashSession.previewCommodityOpen(accountId, sourceModId, commodityId, quantityUnits);
  }

  /** 预览玩家账户的商品 LONG FIFO 平仓。 */
  public LiveRuntimeDomainAdapterV1.CommodityTradePreviewV1 previewCommodityClose(
      String contractInstrumentId, long quantityUnits) {
    requireTradingOpen();
    return cashSession.previewCommodityClose(accountId, contractInstrumentId, quantityUnits);
  }

  /** 开立玩家账户的商品 LONG 全额现金仓位。 */
  public LiveRuntimeDomainAdapterV1.CommodityTradeResultV1 openCommodityPosition(
      String requestId, String sourceModId, String commodityId, long quantityUnits) {
    requireTradingOpen();
    return cashSession.openCommodityPosition(
        requestId, accountId, sourceModId, commodityId, quantityUnits);
  }

  /** 按 FIFO 平掉玩家账户的商品 LONG 仓位。 */
  public LiveRuntimeDomainAdapterV1.CommodityTradeResultV1 closeCommodityPosition(
      String requestId, String contractInstrumentId, long quantityUnits) {
    requireTradingOpen();
    return cashSession.closeCommodityPosition(
        requestId, accountId, contractInstrumentId, quantityUnits);
  }

  /** 使用当前 handle 报价标记商品合约。 */
  public LiveRuntimeDomainAdapterV1.CommodityMarkResultV1 markCommodityContracts(
      java.util.List<String> contractInstrumentIds) {
    requireTradingOpen();
    return cashSession.markCommodityContracts(contractInstrumentIds);
  }

  /** 结算一个到期商品合约的全部账户。 */
  public LiveRuntimeDomainAdapterV1.CommodityExpiryResultV1 settleCommodityExpiry(
      String requestId, String contractInstrumentId) {
    requireTradingOpen();
    return cashSession.settleCommodityExpiry(requestId, contractInstrumentId);
  }

  /** 读取玩家账户商品 book，可按 contract 过滤。 */
  public LiveRuntimeDomainAdapterV1.CommodityBookViewV1 commodityBook(String contractInstrumentId) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.commodityBook(accountId, contractInstrumentId);
  }

  /**
   * 执行一条基金命令。
   *
   * @param request 生成 typed 基金命令请求
   * @return 强类型命令结果
   */
  public LiveRuntimeDomainAdapterV1.FundCommandResultV1 executeFundCommand(
      sxb.protocol.SxbOp039FundCommandRequestV1T request) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.executeFundCommand(request);
  }

  /** 提交基金申购命令。 */
  public LiveRuntimeDomainAdapterV1.FundCommandResultV1 submitFundSubscription(
      String fundId, String accountId, String clientRequestId, long amountMinorUnits) {
    sxb.protocol.SxbOp039FundCommandRequestV1T request =
        new sxb.protocol.SxbOp039FundCommandRequestV1T();
    request.setKind("SUBMIT_ORDER");
    request.setAccountId(Objects.requireNonNull(accountId, "accountId"));
    request.setFundId(Objects.requireNonNull(fundId, "fundId"));
    request.setClientRequestId(Objects.requireNonNull(clientRequestId, "clientRequestId"));
    request.setHasAmountMinorUnits(true);
    request.setAmountMinorUnits(amountMinorUnits);
    return executeFundCommand(request);
  }

  /** 提交基金赎回命令。 */
  public LiveRuntimeDomainAdapterV1.FundCommandResultV1 submitFundRedemption(
      String fundId, String accountId, String clientRequestId, long units) {
    sxb.protocol.SxbOp039FundCommandRequestV1T request =
        new sxb.protocol.SxbOp039FundCommandRequestV1T();
    request.setKind("SUBMIT_ORDER");
    request.setAccountId(Objects.requireNonNull(accountId, "accountId"));
    request.setFundId(Objects.requireNonNull(fundId, "fundId"));
    request.setClientRequestId(Objects.requireNonNull(clientRequestId, "clientRequestId"));
    request.setHasUnits(true);
    request.setUnits(units);
    return executeFundCommand(request);
  }

  /** 撤销基金订单。 */
  public LiveRuntimeDomainAdapterV1.FundCommandResultV1 cancelFundOrder(
      String orderId, String reasonCode) {
    sxb.protocol.SxbOp039FundCommandRequestV1T request =
        new sxb.protocol.SxbOp039FundCommandRequestV1T();
    request.setKind("CANCEL_ORDER");
    request.setOrderId(Objects.requireNonNull(orderId, "orderId"));
    request.setReasonCode(Objects.requireNonNull(reasonCode, "reasonCode"));
    return executeFundCommand(request);
  }

  /** 准备基金结算 intent，不提交账本或钱包。 */
  public LiveRuntimeDomainAdapterV1.FundCommandResultV1 prepareFundSettlement(String orderId) {
    sxb.protocol.SxbOp039FundCommandRequestV1T request =
        new sxb.protocol.SxbOp039FundCommandRequestV1T();
    request.setKind("PREPARE_SETTLEMENT");
    request.setOrderId(Objects.requireNonNull(orderId, "orderId"));
    return executeFundCommand(request);
  }

  /**
   * 读取基金只读视图。
   *
   * @param orderId 可选订单过滤
   * @return 尚未注册基金时为空
   */
  public Optional<LiveRuntimeDomainAdapterV1.FundViewV1> fundView(String orderId) {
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
  public Optional<LiveRuntimeDomainAdapterV1.FundSnapshotViewV1> fundSnapshot() {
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
  public Optional<LiveRuntimeDomainAdapterV1.DividendSnapshotViewV1> dividendSnapshot() {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.dividendRuntimeSnapshot();
  }

  /**
   * 安装 HISTORY v6 中的 canonical 分红 runtime。
   *
   * @param runtimeSnapshot 版本化二进制分红 runtime 快照
   * @return 安装或未变化结果
   */
  public LiveRuntimeDomainAdapterV1.DividendRuntimeMutationV1 installDividendRuntime(
      byte[] runtimeSnapshot) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    LiveRuntimeDomainAdapterV1.DividendRuntimeMutationV1 result =
        cashSession.installDividendRuntimeSnapshot(runtimeSnapshot);
    return result;
  }

  /**
   * 初始化一个空分红 runtime。
   *
   * @param runtimeId 稳定 runtime 身份
   * @param serviceDay 初始服务日
   * @return 初始化结果
   */
  public LiveRuntimeDomainAdapterV1.DividendRuntimeMutationV1 initializeDividendRuntime(
      String runtimeId, long serviceDay) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.initializeDividendRuntime(runtimeId, Long.valueOf(serviceDay));
  }

  /**
   * 安装 HISTORY v5 中的 canonical 基金 runtime。
   *
   * @param runtimeSnapshot 版本化二进制基金 runtime 快照
   * @return 安装或未变化结果
   */
  public LiveRuntimeDomainAdapterV1.FundCommandResultV1 installFundRuntime(byte[] runtimeSnapshot) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.installFundRuntimeSnapshot(runtimeSnapshot);
  }

  /**
   * 用固定双产品定义和服务时钟初始化基金 runtime。
   *
   * @param runtimeId 稳定基金 runtime 身份
   * @return 初始化或未变化结果
   */
  public LiveRuntimeDomainAdapterV1.FundCommandResultV1 initializeStage5FundRuntime(
      String runtimeId) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    FundClockPointV1 fundClock = committedFundServiceClock();
    CashTradingObservationV1 observation = cashSession.observation();
    sxb.protocol.SxbOp151ProjectRuntimeDayEndRequestV1T identityRequest =
        newRuntimeDayEndRequest("STAGE5_FUND_IDENTITIES", observation);
    sxb.protocol.SxbOp151ProjectRuntimeDayEndResultV1T identities =
        invokeRuntimeDayEnd(
            identityRequest,
            "fund-identities:" + observation.generationId().value() + ":" + observation.sequence());
    sxb.protocol.SxbOp039FundCommandRequestV1T request =
        new sxb.protocol.SxbOp039FundCommandRequestV1T();
    request.setKind("INITIALIZE_STAGE5_RUNTIME");
    request.setRuntimeId(Objects.requireNonNull(runtimeId, "runtimeId"));
    request.setHasServiceTick(true);
    request.setServiceTick(fundClock.serviceTick());
    request.setHasServiceDay(true);
    request.setServiceDay(fundClock.serviceDay());
    request.setIndexId(requireText(identities.getCompositeIndexId(), "compositeIndexId"));
    request.setMoneyMarketPolicyId(
        requireText(identities.getMoneyMarketPolicyId(), "moneyMarketPolicyId"));
    return executeFundCommand(request);
  }

  private static sxb.protocol.SxbOp151ProjectRuntimeDayEndRequestV1T newRuntimeDayEndRequest(
      String kind, CashTradingObservationV1 observation) {
    sxb.protocol.SxbDayEndCompositeLevelsV1T emptyLevels =
        new sxb.protocol.SxbDayEndCompositeLevelsV1T();
    emptyLevels.setCatalogStateHash("");
    emptyLevels.setObservationGeneration("");
    emptyLevels.setIndices(new sxb.protocol.SxbDayEndCompositeIndexV1T[0]);
    sxb.protocol.SxbOp151ProjectRuntimeDayEndRequestV1T request =
        new sxb.protocol.SxbOp151ProjectRuntimeDayEndRequestV1T();
    request.setSchemaVersion(1L);
    request.setKind(Objects.requireNonNull(kind, "kind"));
    request.setExpectedGeneration(observation.generationId().value());
    request.setExpectedDay(observation.dayId());
    request.setExpectedTick(observation.tick());
    request.setHasCompositeLevels(false);
    request.setCompositeLevels(emptyLevels);
    request.setCommodityPositions(new sxb.protocol.SxbDayEndCommodityPositionV1T[0]);
    return request;
  }

  private static sxb.protocol.SxbDayEndCompositeLevelsV1T toDayEndCompositeLevels(
      LiveRuntimeDomainAdapterV1.ProductIndexLevelsViewV1 levels) {
    LiveRuntimeDomainAdapterV1.ObservationV1 observation = levels.observation();
    sxb.protocol.SxbDayEndCompositeLevelsV1T result =
        new sxb.protocol.SxbDayEndCompositeLevelsV1T();
    result.setCatalogStateHash(levels.catalogStateHash());
    result.setObservationGeneration(observation.generation().value());
    result.setObservationDay(observation.dayId());
    result.setObservationTick(observation.tick());
    result.setGameDay(levels.gameDay());
    List<LiveRuntimeDomainAdapterV1.ProductIndexLevelViewV1> indices = levels.indices();
    sxb.protocol.SxbDayEndCompositeIndexV1T[] encoded =
        new sxb.protocol.SxbDayEndCompositeIndexV1T[indices.size()];
    for (int index = 0; index < indices.size(); index++) {
      LiveRuntimeDomainAdapterV1.ProductIndexLevelViewV1 source = indices.get(index);
      sxb.protocol.SxbDayEndCompositeIndexV1T target =
          new sxb.protocol.SxbDayEndCompositeIndexV1T();
      target.setIndexId(source.indexId());
      target.setKind(source.kind());
      target.setStatus(source.status());
      target.setHasLevelRaw(source.levelRaw() != null);
      target.setLevelRaw(source.levelRaw() == null ? 0L : source.levelRaw().longValue());
      target.setMissingComponentIds(source.missingComponentIds().toArray(new String[0]));
      encoded[index] = target;
    }
    result.setIndices(encoded);
    return result;
  }

  private static sxb.protocol.SxbOp151ProjectRuntimeDayEndResultV1T invokeRuntimeDayEnd(
      sxb.protocol.SxbOp151ProjectRuntimeDayEndRequestV1T request, String logicalKey) {
    sxb.protocol.ResponseEnvelopeV1T response =
        LiveRuntimeTypedInvocationV1.invoke(
            sxb.protocol.LiveOperation.PROJECT_RUNTIME_DAY_END,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            logicalKey);
    if (response.getStatus() != sxb.protocol.LiveStatus.PROJECTED) {
      throw new IllegalStateException(
          "runtime day-end projection failed: "
              + Objects.toString(response.getDiagnosticCode(), "UNKNOWN"));
    }
    return sxb.protocol.GeneratedLiveOperationBindingsV1.requireResultOp151(response);
  }

  private void publishCompositeNav(sxb.protocol.SxbDayEndCompositePublicationV1T publication) {
    if (publication == null) {
      throw new IllegalStateException("composite NAV publication is missing");
    }
    sxb.protocol.SxbOp039FundCommandRequestV1T request =
        new sxb.protocol.SxbOp039FundCommandRequestV1T();
    request.setKind("PUBLISH_NAV");
    request.setFundId(publication.getFundId());
    request.setHasCutoffTick(true);
    request.setCutoffTick(publication.getCutoffTick());
    request.setHasPublishedTick(true);
    request.setPublishedTick(publication.getPublishedTick());
    request.setHasNavRaw(true);
    request.setNavRaw(publication.getNavRaw());
    request.setSourceKind(publication.getSourceKind());
    request.setSourceIndexId(publication.getSourceIndexId());
    request.setCertifiedSnapshotId(publication.getCertifiedSnapshotId());
    request.setSourceVersion(publication.getSourceVersion());
    executeFundCommand(request);
  }

  private void publishMoneyMarketNav(sxb.protocol.SxbDayEndMoneyMarketPublicationV1T publication) {
    if (publication == null) {
      throw new IllegalStateException("money-market NAV publication is missing");
    }
    sxb.protocol.SxbOp039FundCommandRequestV1T request =
        new sxb.protocol.SxbOp039FundCommandRequestV1T();
    request.setKind("PUBLISH_NAV");
    request.setFundId(publication.getFundId());
    request.setHasCutoffTick(true);
    request.setCutoffTick(publication.getCutoffTick());
    request.setHasPublishedTick(true);
    request.setPublishedTick(publication.getPublishedTick());
    request.setHasNavRaw(true);
    request.setNavRaw(publication.getNavRaw());
    request.setSourceKind(publication.getSourceKind());
    request.setSourcePolicyId(publication.getPolicyId());
    request.setValuationId(publication.getValuationId());
    request.setSourceVersion(publication.getSourceVersion());
    executeFundCommand(request);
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
    Throwable pendingFailure = null;
    MarketAdvanceTaskV1 active = activeAsyncAdvance;
    if (active != null) {
      if (active.ownerWaitTimedOut()) {
        closed = true;
        LOG.warn(
            "[SXB][HANG] Closing authority without native close because a market advance worker"
                + " lease is quarantined.");
        return;
      }
      try {
        active.awaitCompletedOnOwnerThread();
      } catch (Throwable failure) {
        pendingFailure = failure;
      }
      if (active.ownerWaitTimedOut()) {
        closed = true;
        LOG.warn(
            "[SXB][HANG] Authority quarantined after market advance worker timeout; native close"
                + " skipped to keep the main thread responsive.");
        return;
      }
    }
    Throwable closeFailure = null;
    try {
      closed = true;
      cashSession.close();
    } catch (Throwable failure) {
      closeFailure = failure;
    }
    if (pendingFailure != null && closeFailure != null) {
      pendingFailure.addSuppressed(closeFailure);
    }
    Throwable primary = pendingFailure != null ? pendingFailure : closeFailure;
    if (primary != null) {
      rethrowUnchecked(primary);
    }
  }

  /** 校验 live handle 与创建时 Rust committed generation 仍一致。 */
  private void requireCurrentFence() {
    requireOpen();
    requireOwnerThread();
    tradingSession.readSnapshot(accountId);
    if (!generationId.equals(cashSession.observation().generationId())) {
      throw new IllegalStateException(
          "live market owner generation differs from committed host generation");
    }
  }

  private void requireCurrentGeneration() {
    requireOpen();
    requireOwnerThread();
    if (!generationId.equals(cashSession.observation().generationId())) {
      throw new IllegalStateException(
          "live market owner generation differs from committed host generation");
    }
  }

  /** 安装不可逆失败锁。 */
  private void markFailed(String message) {
    if (failureDiagnostic == null) {
      failureDiagnostic = message;
    }
  }

  /** 把异步 worker 的失败并入与同步日切完全相同的失败锁策略。 */
  private void recordAdvanceFailure(Throwable failure) {
    if (!isRetryableMarketAdvanceFailure(failure)) {
      markFailed("Rust market advancement failed");
    }
  }

  /**
   * 判断日切失败是否属于 Rust 明确返回且 committed 状态未变化的可重试拒绝。
   *
   * <p>数据流与失败语义：ABI117 返回 {@code REJECTED} 时，适配器已经验证响应前后的 generation、sequence 与 observation
   * 完全一致；该失败只影响当前推进请求，不得触发 {@link #markFailed(String)} 或关闭宿主 authority。这里沿 cause 链判断，保证调用方即使
   * 收到上层包装异常，也不会把明确的未提交拒绝误判成结果不确定的传输故障。
   *
   * @param failure 日切调用抛出的异常
   * @return 属于明确事务拒绝且可安全重试时为 {@code true}
   */
  public static boolean isRetryableMarketAdvanceFailure(Throwable failure) {
    Throwable current = failure;
    while (current != null) {
      if (current instanceof MarketAdvanceRejectedException) {
        return true;
      }
      current = current.getCause();
    }
    return false;
  }

  /** 仅用于测试：不可重试或结果不确定的日切异常必须锁住整个运行时。 */
  static boolean shouldLockRuntimeAfterAdvanceFailure(Throwable failure) {
    return !isRetryableMarketAdvanceFailure(failure);
  }

  /**
   * Rust 在 committed 边界之前明确拒绝日切时抛出的异常。
   *
   * <p>该异常只描述“本次推进未提交”，不表示已写状态损坏或消息丢失；调用方可以保留 只读运行时并在修复输入/条件后重试。与未知传输失败严格区分，避免把可恢复拒绝升级 成全局故障。
   */
  static final class MarketAdvanceRejectedException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    MarketAdvanceRejectedException(String message) {
      super(message);
    }
  }

  /** 要求 owner 线程。 */
  private void requireOwnerThread() {
    if (Thread.currentThread() != ownerThread) {
      throw new LiveRuntimeClientException(
          LiveRuntimeDomainAdapterV1.THREAD_DIAGNOSTIC,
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
    if (!completingAsyncAdvance && activeAsyncAdvance != null) {
      if (failureDiagnostic != null) {
        throw new IllegalStateException(failureDiagnostic);
      }
      activeAsyncAdvance.awaitCompletedOnOwnerThread();
    }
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

  private static void rethrowUnchecked(Throwable failure) {
    if (failure instanceof RuntimeException) {
      throw (RuntimeException) failure;
    }
    if (failure instanceof Error) {
      throw (Error) failure;
    }
    throw new IllegalStateException("market authority failure", failure);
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
