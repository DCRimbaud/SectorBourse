/*
 * 职责：编排现金订单提交、取消、tick 成交、预占、事件链、持仓批次和账本原子发布。
 * 事务：订单、预占、事件、批次和账本由同一聚合候选发布；任一 owner 发布失败必须恢复此前 owner。
 * 风险：物理 Save/process-kill 原子性仍未证明；reader 只能观察 barrier 外 committed 快照。
 * 最近修改：2026-12-13。
 */

package org.sectorbourse.modules.order;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.sectorbourse.contracts.account.CashAccountReadModelPort;
import org.sectorbourse.contracts.account.CashAccountSnapshotV1;
import org.sectorbourse.contracts.account.PositionLotStorePort;
import org.sectorbourse.contracts.account.PositionLotStorePort.PositionLotCandidate;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.execution.ExecutionIntentV1;
import org.sectorbourse.contracts.execution.FillProposalV1;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitBudgetStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitContextV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitExecutionPortV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitParticipantV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitReasonCodeV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitResultV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3AuthorityV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3EvidenceV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3PermitV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStatusV1;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerAtomicCommitResultV1;
import org.sectorbourse.contracts.ledger.LedgerAtomicCommitStatusV1;
import org.sectorbourse.contracts.ledger.LedgerAtomicPublicationV1;
import org.sectorbourse.contracts.ledger.LedgerAtomicStagingPort;
import org.sectorbourse.contracts.ledger.LedgerAtomicTransactionRequestV1;
import org.sectorbourse.contracts.ledger.LedgerPartitionVersion;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.CashMath;
import org.sectorbourse.contracts.market.FixedPointMath;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.order.CashBuyReservationEstimatorV1;
import org.sectorbourse.contracts.order.CashFillExecutionCommandV1;
import org.sectorbourse.contracts.order.CashFillExecutionResultV1;
import org.sectorbourse.contracts.order.CashFillExecutionStatusV1;
import org.sectorbourse.contracts.order.CashMarketQuoteV1;
import org.sectorbourse.contracts.order.CashOrderLifecyclePort;
import org.sectorbourse.contracts.order.CashTradingTickCommandV1;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderCancellationResultV1;
import org.sectorbourse.contracts.order.OrderCapacityPolicyV1;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderEventV1;
import org.sectorbourse.contracts.order.OrderObservationCommandV1;
import org.sectorbourse.contracts.order.OrderObservationKeyV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.ReservationKind;
import org.sectorbourse.contracts.order.ReservationState;
import org.sectorbourse.contracts.order.ReservationV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.runtime.RuntimeCashOrderSnapshotV1;

/**
 * 共享屏障第 3A 阶段现金订单生命周期和狭窄的现金填充适配器。
 *
 * <p>每个订单、预订、事件、头寸批次和账本更改均由一个表示 预先构建的聚合候选者。总的障碍使读者无法尝试 出版；失败会在释放障碍之前恢复每个所有者。物理保存和 进程终止原子性仍为
 * NOT_MEASURED。
 */
public final class CashOrderLifecycleService implements CashOrderLifecyclePort {
  /** 每个账户的传统最大非终端订单数。 */
  public static final int MAX_ACTIVE_ORDERS = OrderCapacityPolicyV1.DEFAULT_MAXIMUM_ACTIVE_ORDERS;

  /** 确定性 FIFO 批次排序。 */
  private static final Comparator<PositionLotV1> LOT_ORDER = LotComparator.INSTANCE;

  /** 共享聚合屏障。 */
  private final MutationBarrierV1 mutationBarrier;

  /** 暂定账本出版物所有者。 */
  private final LedgerAtomicStagingPort ledger;

  /** 承诺现金账户读取模型。 */
  private final CashAccountReadModelPort accountReadModel;

  /** 承诺的位置地块所有者。 */
  private final PositionLotStorePort positionLots;

  /** 组合分段填充执行端口。 */
  private final FillStagedCommitExecutionPortV1 fillCommits;

  /** 保守可信的预订和费用政策。 */
  private final OrderReservationPolicyV1 reservationPolicy;

  /** 面向玩家的每账户活跃订单容量策略。 */
  private final OrderCapacityPolicyV1 capacityPolicy;

  /** 与第 3 阶段填充运行时共享引导程序权限。 */
  private final FillStagedCommitStage3AuthorityV1 stage3Authority;

  /** 当前的持久保存生成。 */
  private final GenerationId currentGenerationId;

  /** 不可变的订单所有者状态参考。 */
  private final InMemoryCashOrderStore store = new InMemoryCashOrderStore();

  /** 可选的集中测试故障注入器。 */
  private final CashOrderPublicationFaultInjectorV1 faultInjector;

  /**
   * 创建一项 Stage 3A 现金订单服务。
   *
   * @param mutationBarrier 每个所有者和读者共享的聚合屏障
   * @param ledger 暂定账本暂存端口
   * @param accountReadModel 承诺现金账户读取模型
   * @param positionLots 承诺持仓所有者
   * @param fillCommits 组合分段填充执行端口
   * @param currentGenerationId 当前持久保存生成
   * @param reservationPolicy 值得信赖的预订和费用政策
   * @throws NullPointerException 如果参数是 {@code null}
   * @throws IllegalArgumentException 如果任何端口使用另一个屏障
   */
  public CashOrderLifecycleService(
      MutationBarrierV1 mutationBarrier,
      LedgerAtomicStagingPort ledger,
      CashAccountReadModelPort accountReadModel,
      PositionLotStorePort positionLots,
      FillStagedCommitExecutionPortV1 fillCommits,
      GenerationId currentGenerationId,
      OrderReservationPolicyV1 reservationPolicy) {
    this(
        mutationBarrier,
        ledger,
        accountReadModel,
        positionLots,
        fillCommits,
        null,
        currentGenerationId,
        reservationPolicy,
        OrderCapacityPolicyV1.defaults(),
        null);
  }

  /**
   * 创建一项具有明确的活动订单容量的第 3A 阶段现金订单服务。
   *
   * @param mutationBarrier 每个所有者和读者共享的聚合屏障
   * @param ledger 暂定账本暂存端口
   * @param accountReadModel 承诺现金账户读取模型
   * @param positionLots 承诺持仓所有者
   * @param fillCommits 组合分段填充执行端口
   * @param currentGenerationId 当前持久保存生成
   * @param reservationPolicy 值得信赖的预订和费用政策
   * @param capacityPolicy 面向玩家的活跃订单容量策略
   */
  public CashOrderLifecycleService(
      MutationBarrierV1 mutationBarrier,
      LedgerAtomicStagingPort ledger,
      CashAccountReadModelPort accountReadModel,
      PositionLotStorePort positionLots,
      FillStagedCommitExecutionPortV1 fillCommits,
      GenerationId currentGenerationId,
      OrderReservationPolicyV1 reservationPolicy,
      OrderCapacityPolicyV1 capacityPolicy) {
    this(
        mutationBarrier,
        ledger,
        accountReadModel,
        positionLots,
        fillCommits,
        null,
        currentGenerationId,
        reservationPolicy,
        capacityPolicy,
        null);
  }

  /**
   * 创建一项具有引导填充权限的 Stage 3A 现金订单服务。
   *
   * @param mutationBarrier 每个所有者和读者共享的聚合屏障
   * @param ledger 暂定账本暂存端口
   * @param accountReadModel 承诺现金账户读取模型
   * @param positionLots 承诺持仓所有者
   * @param fillCommits 组合分段填充执行端口
   * @param stage3Authority 与填充运行时共享引导程序权限
   * @param currentGenerationId 当前持久保存生成
   * @param reservationPolicy 值得信赖的预订和费用政策
   * @throws NullPointerException 如果参数是 {@code null}
   * @throws IllegalArgumentException 如果任何端口使用另一个屏障
   */
  public CashOrderLifecycleService(
      MutationBarrierV1 mutationBarrier,
      LedgerAtomicStagingPort ledger,
      CashAccountReadModelPort accountReadModel,
      PositionLotStorePort positionLots,
      FillStagedCommitExecutionPortV1 fillCommits,
      FillStagedCommitStage3AuthorityV1 stage3Authority,
      GenerationId currentGenerationId,
      OrderReservationPolicyV1 reservationPolicy) {
    this(
        mutationBarrier,
        ledger,
        accountReadModel,
        positionLots,
        fillCommits,
        stage3Authority,
        currentGenerationId,
        reservationPolicy,
        OrderCapacityPolicyV1.defaults(),
        null);
  }

  /**
   * 创建一项具有明确填充权限和订单容量的 Stage 3A 服务。
   *
   * @param mutationBarrier 每个所有者和读者共享的聚合屏障
   * @param ledger 暂定账本暂存端口
   * @param accountReadModel 承诺现金账户读取模型
   * @param positionLots 承诺持仓所有者
   * @param fillCommits 组合分段填充执行端口
   * @param stage3Authority 与填充运行时共享引导程序权限
   * @param currentGenerationId 当前持久保存生成
   * @param reservationPolicy 值得信赖的预订和费用政策
   * @param capacityPolicy 面向玩家的活跃订单容量策略
   */
  public CashOrderLifecycleService(
      MutationBarrierV1 mutationBarrier,
      LedgerAtomicStagingPort ledger,
      CashAccountReadModelPort accountReadModel,
      PositionLotStorePort positionLots,
      FillStagedCommitExecutionPortV1 fillCommits,
      FillStagedCommitStage3AuthorityV1 stage3Authority,
      GenerationId currentGenerationId,
      OrderReservationPolicyV1 reservationPolicy,
      OrderCapacityPolicyV1 capacityPolicy) {
    this(
        mutationBarrier,
        ledger,
        accountReadModel,
        positionLots,
        fillCommits,
        stage3Authority,
        currentGenerationId,
        reservationPolicy,
        capacityPolicy,
        null);
  }

  /** 使用可选的包专用测试故障注入器创建服务。 */
  CashOrderLifecycleService(
      MutationBarrierV1 mutationBarrier,
      LedgerAtomicStagingPort ledger,
      CashAccountReadModelPort accountReadModel,
      PositionLotStorePort positionLots,
      FillStagedCommitExecutionPortV1 fillCommits,
      GenerationId currentGenerationId,
      OrderReservationPolicyV1 reservationPolicy,
      CashOrderPublicationFaultInjectorV1 faultInjector) {
    this(
        mutationBarrier,
        ledger,
        accountReadModel,
        positionLots,
        fillCommits,
        null,
        currentGenerationId,
        reservationPolicy,
        OrderCapacityPolicyV1.defaults(),
        faultInjector);
  }

  /** 创建具有权限和可选的包专用测试故障注入器的服务。 */
  CashOrderLifecycleService(
      MutationBarrierV1 mutationBarrier,
      LedgerAtomicStagingPort ledger,
      CashAccountReadModelPort accountReadModel,
      PositionLotStorePort positionLots,
      FillStagedCommitExecutionPortV1 fillCommits,
      FillStagedCommitStage3AuthorityV1 stage3Authority,
      GenerationId currentGenerationId,
      OrderReservationPolicyV1 reservationPolicy,
      CashOrderPublicationFaultInjectorV1 faultInjector) {
    this(
        mutationBarrier,
        ledger,
        accountReadModel,
        positionLots,
        fillCommits,
        stage3Authority,
        currentGenerationId,
        reservationPolicy,
        OrderCapacityPolicyV1.defaults(),
        faultInjector);
  }

  /** 创建具有显式容量和可选的测试故障注入器的服务。 */
  CashOrderLifecycleService(
      MutationBarrierV1 mutationBarrier,
      LedgerAtomicStagingPort ledger,
      CashAccountReadModelPort accountReadModel,
      PositionLotStorePort positionLots,
      FillStagedCommitExecutionPortV1 fillCommits,
      FillStagedCommitStage3AuthorityV1 stage3Authority,
      GenerationId currentGenerationId,
      OrderReservationPolicyV1 reservationPolicy,
      OrderCapacityPolicyV1 capacityPolicy,
      CashOrderPublicationFaultInjectorV1 faultInjector) {
    this.mutationBarrier = Objects.requireNonNull(mutationBarrier, "mutationBarrier");
    this.ledger = Objects.requireNonNull(ledger, "ledger");
    this.accountReadModel = Objects.requireNonNull(accountReadModel, "accountReadModel");
    this.positionLots = Objects.requireNonNull(positionLots, "positionLots");
    this.fillCommits = Objects.requireNonNull(fillCommits, "fillCommits");
    this.stage3Authority = stage3Authority;
    this.currentGenerationId = Objects.requireNonNull(currentGenerationId, "currentGenerationId");
    this.reservationPolicy = Objects.requireNonNull(reservationPolicy, "reservationPolicy");
    this.capacityPolicy = Objects.requireNonNull(capacityPolicy, "capacityPolicy");
    this.faultInjector = faultInjector;
    requireBarrier("ledger", ledger.mutationBarrier());
    requireBarrier("accountReadModel", accountReadModel.mutationBarrier());
    requireBarrier("positionLots", positionLots.mutationBarrier());
    requireBarrier("fillCommits", fillCommits.mutationBarrier());
  }

  /** {@inheritDoc} */
  @Override
  public OrderPreviewV1 preview(OrderSubmissionCommandV1 command, CashMarketQuoteV1 quote) {
    if (command == null || quote == null) {
      return new OrderPreviewV1(false, null, OrderReasonCode.INVALID_COMMAND);
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      InMemoryCashOrderStore.State state = store.snapshot();
      if (!generationMatches(command.generationId())) {
        return new OrderPreviewV1(false, null, OrderReasonCode.STALE_VERSION);
      }
      InMemoryCashOrderStore.StoredSubmission stored =
          state.submission(command.accountId(), command.idempotencyKey());
      if (stored != null) {
        if (!stored.matches(command)) {
          return new OrderPreviewV1(false, null, OrderReasonCode.IDEMPOTENCY_CONFLICT);
        }
        OrderV2 order = state.order(stored.accountId(), stored.orderId());
        ReservationV1 reservation = reservation(state, order);
        boolean available =
            order != null
                && !order.status().isTerminal()
                && generationMatches(order.generationId())
                && reservation != null
                && generationMatches(reservation.generationId())
                && reservation.state() == ReservationState.HELD;
        return available
            ? new OrderPreviewV1(true, reservation, null)
            : new OrderPreviewV1(false, null, OrderReasonCode.TERMINAL_ORDER);
      }
      OrderReasonCode rejection = validateSubmission(command, quote);
      if (rejection != null) {
        return new OrderPreviewV1(false, null, rejection);
      }
      OrderReasonCode capacity = validateActiveOrderCapacity(state, command.accountId());
      if (capacity != null) {
        return new OrderPreviewV1(false, null, capacity);
      }
      String previewOrderId =
          deterministicShortId("preview", command.accountId(), command.idempotencyKey());
      ReservationV1 preview =
          buildReservation(command, quote, previewOrderId, command.createdMoment());
      OrderReasonCode reservationCapacity = validateReservationCapacity(state, command, preview);
      return reservationCapacity == null
          ? new OrderPreviewV1(true, preview, null)
          : new OrderPreviewV1(false, null, reservationCapacity);
    } catch (ArithmeticException | IllegalArgumentException exception) {
      return new OrderPreviewV1(false, null, OrderReasonCode.INVALID_COMMAND);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public OrderResultV1 submit(OrderSubmissionCommandV1 command, CashMarketQuoteV1 quote) {
    if (command == null || quote == null) {
      return OrderResultV1.rejected(OrderReasonCode.INVALID_COMMAND);
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      InMemoryCashOrderStore.State state = store.snapshot();
      if (!generationMatches(command.generationId())) {
        return OrderResultV1.rejected(OrderReasonCode.STALE_VERSION);
      }
      InMemoryCashOrderStore.StoredSubmission stored =
          state.submission(command.accountId(), command.idempotencyKey());
      if (stored != null) {
        if (!stored.matches(command)) {
          return OrderResultV1.rejected(OrderReasonCode.IDEMPOTENCY_CONFLICT);
        }
        OrderReadViewV1 existing = readView(state, stored.accountId(), stored.orderId());
        return existing == null
            ? OrderResultV1.rejected(OrderReasonCode.ORDER_NOT_FOUND)
            : new OrderResultV1(OrderCommandStatusV1.REPLAYED, existing, null);
      }
      OrderReasonCode rejection = validateSubmission(command, quote);
      if (rejection != null) {
        return OrderResultV1.rejected(rejection);
      }
      OrderReasonCode activeCapacity = validateActiveOrderCapacity(state, command.accountId());
      if (activeCapacity != null) {
        return OrderResultV1.rejected(activeCapacity);
      }

      long orderNumber = state.peekOrderNumber(command.accountId());
      long sequenceNo = state.peekSequence(command.accountId());
      long globalSequenceNo = resolveGlobalSequence(state, command.globalSequenceNo());
      if (globalSequenceNo < 0L) {
        return OrderResultV1.rejected(OrderReasonCode.STALE_VERSION);
      }
      String orderId = "ord-" + command.accountId() + "-" + Long.toString(orderNumber);
      ReservationV1 reservation =
          buildReservation(command, quote, orderId, command.createdMoment());
      OrderReasonCode capacity = validateReservationCapacity(state, command, reservation);
      if (capacity != null) {
        return OrderResultV1.rejected(capacity);
      }
      OrderStatus initialStatus =
          command.orderType() == org.sectorbourse.contracts.execution.OrderType.BASIC_STOP
              ? OrderStatus.PENDING_TRIGGER
              : OrderStatus.ACTIVE;
      OrderReasonCode initialReason =
          initialStatus == OrderStatus.PENDING_TRIGGER
              ? OrderReasonCode.PENDING_TRIGGER
              : OrderReasonCode.ACCEPTED;
      OrderV2 order =
          new OrderV2(
              command.accountId(),
              command.generationId(),
              orderId,
              command.instrumentId(),
              command.orderType(),
              command.side(),
              command.requestedQuantity(),
              command.requestedQuantity(),
              command.limitPrice().orElse(null),
              command.triggerPrice().orElse(null),
              command.protectionBps().orElse(null),
              command.timeInForce(),
              initialStatus,
              reservation.reservationId(),
              OrderFillPolicy.PARTIAL_CANCEL,
              1L,
              command.idempotencyKey(),
              command.createdMoment(),
              sequenceNo,
              globalSequenceNo,
              initialReason);
      OrderEventV1 created =
          event(
              order,
              1L,
              null,
              initialStatus,
              command.createdMoment(),
              null,
              reservation.totalCashReservation(),
              null,
              initialReason,
              "create-" + orderId,
              null);
      InMemoryCashOrderStore.State nextState =
          state
              .withReservation(reservation)
              .withOrder(order)
              .withEvent(command.accountId(), created)
              .withSubmission(command, order)
              .withAllocatedSubmissionCounters(
                  command.accountId(), orderNumber + 1L, sequenceNo + 1L, globalSequenceNo + 1L);
      LedgerTransaction transaction =
          reservation.kind() == ReservationKind.OPEN_CASH_BUY
              ? reservationTransaction(
                  command, reservation, currentLedgerVersion(command.accountId()))
              : null;
      PublicationOutcome outcome =
          publishAtomic(
              state,
              nextState,
              null,
              transaction,
              command.generationId(),
              currentLedgerVersion(command.accountId()));
      if (outcome.status == PublicationStatus.COMMITTED) {
        return new OrderResultV1(
            OrderCommandStatusV1.ACCEPTED, readView(nextState, command.accountId(), orderId), null);
      }
      return submissionFailure(outcome, OrderReasonCode.RESERVATION_REJECTED);
    } catch (ArithmeticException exception) {
      return OrderResultV1.rejected(OrderReasonCode.INVALID_COMMAND);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public OrderResultV1 cancel(OrderCancelCommandV1 command) {
    if (command == null) {
      return OrderResultV1.rejected(OrderReasonCode.INVALID_COMMAND);
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      InMemoryCashOrderStore.State state = store.snapshot();
      OrderV2 order = state.order(command.accountId(), command.orderId());
      if (order == null) {
        return OrderResultV1.rejected(OrderReasonCode.ORDER_NOT_FOUND);
      }
      if (!generationMatches(order.generationId()) || !generationMatches(command.generationId())) {
        return OrderResultV1.rejected(OrderReasonCode.STALE_VERSION);
      }
      if (command.globalSequenceNo() != 0L
          && resolveGlobalSequence(state, command.globalSequenceNo()) < 0L) {
        return OrderResultV1.rejected(OrderReasonCode.STALE_VERSION);
      }
      if (order.status().isTerminal()) {
        return new OrderResultV1(
            terminalStatus(order.status()),
            readView(state, command.accountId(), command.orderId()),
            null);
      }
      if (order.version() != command.expectedVersion()) {
        return OrderResultV1.rejected(OrderReasonCode.STALE_VERSION);
      }
      long globalSequenceNo = resolveGlobalSequence(state, command.globalSequenceNo());
      if (globalSequenceNo < 0L) {
        return OrderResultV1.rejected(OrderReasonCode.STALE_VERSION);
      }

      ReservationV1 reservation = reservation(state, order);
      if (reservation != null && !generationMatches(reservation.generationId())) {
        return OrderResultV1.rejected(OrderReasonCode.STALE_VERSION);
      }
      ReservationV1 released =
          reservation != null && reservation.state() == ReservationState.HELD
              ? reservation.withState(ReservationState.RELEASED)
              : reservation;
      OrderV2 terminal =
          order.transition(
              order.remainingQuantity(),
              command.targetStatus(),
              order.reservationId().orElse(null),
              command.reasonCode());
      long expectedLedgerVersion = currentLedgerVersion(command.accountId());
      LedgerTransaction release =
          released != null
                  && released.kind() == ReservationKind.OPEN_CASH_BUY
                  && reservation.totalCashReservation().isPositive()
              ? releaseTransaction(command, reservation, expectedLedgerVersion)
              : null;
      InMemoryCashOrderStore.State nextState =
          state
              .withReservationIfPresent(released)
              .withOrder(terminal)
              .withEvent(
                  command.accountId(),
                  event(
                      terminal,
                      terminal.version(),
                      order.status(),
                      terminal.status(),
                      command.tick(),
                      "cancel-" + command.idempotencyKey(),
                      reservation == null
                          ? Money.zero()
                          : reservation.totalCashReservation().negated(),
                      null,
                      command.reasonCode(),
                      command.idempotencyKey(),
                      null))
              .withAdvancedGlobalSequence(globalSequenceNo + 1L);
      PublicationOutcome outcome =
          publishAtomic(
              state, nextState, null, release, command.generationId(), expectedLedgerVersion);
      if (outcome.status == PublicationStatus.COMMITTED) {
        OrderCommandStatusV1 status =
            command.targetStatus() == OrderStatus.EXPIRED
                ? OrderCommandStatusV1.EXPIRED
                : OrderCommandStatusV1.CANCELLED;
        return new OrderResultV1(
            status,
            readView(nextState, command.accountId(), command.orderId()),
            command.reasonCode());
      }
      return submissionFailure(outcome, OrderReasonCode.RESERVATION_REJECTED);
    } catch (ArithmeticException exception) {
      return OrderResultV1.rejected(OrderReasonCode.INVALID_COMMAND);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public OrderResultV1 observe(OrderObservationCommandV1 command) {
    if (command == null) {
      return OrderResultV1.rejected(OrderReasonCode.INVALID_COMMAND);
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      InMemoryCashOrderStore.State state = store.snapshot();
      OrderV2 order = state.order(command.accountId(), command.orderId());
      if (order == null) {
        return OrderResultV1.rejected(OrderReasonCode.ORDER_NOT_FOUND);
      }
      if (!generationMatches(order.generationId()) || !generationMatches(command.generationId())) {
        return OrderResultV1.rejected(OrderReasonCode.STALE_VERSION);
      }
      if (command.globalSequenceNo() != 0L
          && resolveGlobalSequence(state, command.globalSequenceNo()) < 0L) {
        return OrderResultV1.rejected(OrderReasonCode.STALE_VERSION);
      }
      if (order.status().isTerminal()) {
        return OrderResultV1.rejected(OrderReasonCode.TERMINAL_ORDER);
      }
      ReservationV1 observedReservation = reservation(state, order);
      if (observedReservation != null && !generationMatches(observedReservation.generationId())) {
        return OrderResultV1.rejected(OrderReasonCode.STALE_VERSION);
      }
      String observationKey =
          OrderObservationKeyV1.encode(command.accountId(), command.orderId(), command.attemptId());
      if (state.hasObservationKey(observationKey)) {
        return new OrderResultV1(
            OrderCommandStatusV1.REPLAYED,
            readView(state, command.accountId(), command.orderId()),
            command.reasonCode());
      }
      if (order.version() != command.expectedVersion()) {
        return OrderResultV1.rejected(OrderReasonCode.STALE_VERSION);
      }
      long globalSequenceNo = resolveGlobalSequence(state, command.globalSequenceNo());
      if (globalSequenceNo < 0L) {
        return OrderResultV1.rejected(OrderReasonCode.STALE_VERSION);
      }
      OrderStatus observationTarget = command.targetStatus();
      if (order.status() == OrderStatus.SUSPENDED && command.targetStatus() == OrderStatus.ACTIVE) {
        observationTarget = resumeStatus(state, order);
      }
      OrderReasonCode observationRejection = validateObservation(order, observationTarget);
      if (observationRejection != null) {
        return OrderResultV1.rejected(observationRejection);
      }
      if (order.status() == OrderStatus.SUSPENDED && observationTarget != OrderStatus.SUSPENDED) {
        OrderReasonCode resumeFailure = heldReservationCapacityFailure(state, order);
        if (resumeFailure != null) {
          return OrderResultV1.rejected(resumeFailure);
        }
      }
      OrderV2 updated =
          order.status() == observationTarget
              ? order.observe(command.reasonCode())
              : order.transition(
                  order.remainingQuantity(),
                  observationTarget,
                  order.reservationId().orElse(null),
                  command.reasonCode());
      InMemoryCashOrderStore.State nextState =
          state
              .withOrder(updated)
              .withEvent(
                  command.accountId(),
                  event(
                      updated,
                      updated.version(),
                      order.status(),
                      updated.status(),
                      command.tick(),
                      command.attemptId(),
                      Money.zero(),
                      null,
                      command.reasonCode(),
                      command.attemptId(),
                      command.snapshotHash().get()))
              .withObservationKey(observationKey)
              .withAdvancedGlobalSequence(globalSequenceNo + 1L);
      PublicationOutcome outcome =
          publishAtomic(
              state,
              nextState,
              null,
              null,
              command.generationId(),
              currentLedgerVersion(command.accountId()));
      if (outcome.status == PublicationStatus.COMMITTED) {
        return new OrderResultV1(
            OrderCommandStatusV1.UPDATED,
            readView(nextState, command.accountId(), command.orderId()),
            command.reasonCode());
      }
      return submissionFailure(outcome, OrderReasonCode.INVALID_COMMAND);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public Optional<OrderReadViewV1> read(String accountId, String orderId) {
    if (accountId == null || orderId == null) {
      return Optional.empty();
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return Optional.ofNullable(readView(store.snapshot(), accountId, orderId));
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public List<OrderReadViewV1> activeOrders(String accountId) {
    Objects.requireNonNull(accountId, "accountId");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      InMemoryCashOrderStore.State state = store.snapshot();
      List<OrderReadViewV1> result = new ArrayList<OrderReadViewV1>();
      for (OrderV2 order : state.activeOrders(accountId)) {
        result.add(readView(state, accountId, order.orderId()));
      }
      return Collections.unmodifiableList(result);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public List<OrderCancellationResultV1> cancelAllForInstrument(
      String instrumentId, GenerationId generationId, long tick, long globalSequenceNo) {
    Objects.requireNonNull(instrumentId, "instrumentId");
    Objects.requireNonNull(generationId, "generationId");
    if (globalSequenceNo < 0L) {
      throw new IllegalArgumentException("globalSequenceNo must be non-negative");
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      if (!generationMatches(generationId)) {
        return batchRejection(
            store.snapshot().activeOrdersForInstrument(instrumentId),
            OrderReasonCode.STALE_VERSION,
            null);
      }
      InMemoryCashOrderStore.State previousState = store.snapshot();
      List<OrderV2> active = previousState.activeOrdersForInstrument(instrumentId);
      if (active.isEmpty()) {
        return Collections.emptyList();
      }
      long firstGlobalSequence = resolveGlobalSequence(previousState, globalSequenceNo);
      if (firstGlobalSequence < 0L) {
        return batchRejection(active, OrderReasonCode.STALE_VERSION, null);
      }
      InMemoryCashOrderStore.State nextState = previousState;
      Map<String, Money> releasesByAccount = new TreeMap<String, Money>();
      for (OrderV2 order : active) {
        ReservationV1 reservation = reservation(previousState, order);
        if (!generationMatches(order.generationId())
            || (reservation != null && !generationMatches(reservation.generationId()))) {
          return batchRejection(active, OrderReasonCode.STALE_VERSION, null);
        }
        ReservationV1 released =
            reservation != null && reservation.state() == ReservationState.HELD
                ? reservation.withState(ReservationState.RELEASED)
                : reservation;
        OrderV2 terminal =
            order.transition(
                order.remainingQuantity(),
                OrderStatus.CANCELLED,
                order.reservationId().orElse(null),
                OrderReasonCode.INSTRUMENT_DELISTED);
        nextState =
            nextState
                .withReservationIfPresent(released)
                .withOrder(terminal)
                .withEvent(
                    order.accountId(),
                    event(
                        terminal,
                        terminal.version(),
                        order.status(),
                        terminal.status(),
                        tick,
                        "delist-" + order.orderId() + "-" + order.version(),
                        reservation == null
                            ? Money.zero()
                            : reservation.totalCashReservation().negated(),
                        null,
                        OrderReasonCode.INSTRUMENT_DELISTED,
                        "delist-" + order.orderId() + "-" + order.version(),
                        null));
        if (reservation != null
            && reservation.kind() == ReservationKind.OPEN_CASH_BUY
            && reservation.totalCashReservation().isPositive()) {
          Money prior = releasesByAccount.get(order.accountId());
          releasesByAccount.put(
              order.accountId(),
              prior == null
                  ? reservation.totalCashReservation()
                  : prior.plus(reservation.totalCashReservation()));
        }
      }
      nextState = nextState.withAdvancedGlobalSequence(firstGlobalSequence + active.size());
      List<LedgerAtomicTransactionRequestV1> requests =
          new ArrayList<LedgerAtomicTransactionRequestV1>();
      for (Map.Entry<String, Money> entry : releasesByAccount.entrySet()) {
        requests.add(
            new LedgerAtomicTransactionRequestV1(
                delistReleaseTransaction(
                    entry.getKey(), instrumentId, tick, entry.getValue(), generationId),
                generationId,
                LedgerPartitionVersion.of(currentLedgerVersion(entry.getKey()))));
      }
      PublicationOutcome outcome = publishAtomic(previousState, nextState, null, requests);
      if (outcome.status == PublicationStatus.COMMITTED) {
        List<OrderCancellationResultV1> results = new ArrayList<OrderCancellationResultV1>();
        for (OrderV2 order : active) {
          results.add(
              new OrderCancellationResultV1(
                  order.orderId(),
                  new OrderResultV1(
                      OrderCommandStatusV1.CANCELLED,
                      readView(nextState, order.accountId(), order.orderId()),
                      OrderReasonCode.INSTRUMENT_DELISTED)));
        }
        return Collections.unmodifiableList(results);
      }
      if (outcome.status == PublicationStatus.RECOVERY_REQUIRED) {
        return batchRecovery(active, outcome.recoveryEvidence);
      }
      return batchRejection(active, OrderReasonCode.RESERVATION_REJECTED, null);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public CashFillExecutionResultV1 executePlannedFill(
      CashFillExecutionCommandV1 command, CashMarketQuoteV1 quote) {
    return executePlannedFill(command, quote, null);
  }

  /** {@inheritDoc} */
  @Override
  public CashFillExecutionResultV1 executePlannedFill(
      CashFillExecutionCommandV1 command,
      CashMarketQuoteV1 quote,
      CashTradingTickCommandV1 tickCommand) {
    if (command == null || quote == null) {
      return CashFillExecutionResultV1.rejected(OrderReasonCode.INVALID_COMMAND);
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      InMemoryCashOrderStore.State state = store.snapshot();
      if (!generationMatches(command.generationId())) {
        return CashFillExecutionResultV1.rejected(OrderReasonCode.STALE_VERSION);
      }
      OrderV2 order = state.order(command.accountId(), command.orderId());
      if (order == null) {
        return CashFillExecutionResultV1.rejected(OrderReasonCode.ORDER_NOT_FOUND);
      }
      if (!generationMatches(order.generationId())) {
        return CashFillExecutionResultV1.rejected(OrderReasonCode.STALE_VERSION);
      }
      InMemoryCashOrderStore.StoredFill existing =
          state.fill(command.accountId(), command.transactionIdempotencyKey());
      if (existing != null) {
        if (!existing.matches(command)) {
          return CashFillExecutionResultV1.rejected(OrderReasonCode.IDEMPOTENCY_CONFLICT);
        }
        return replayCommittedFill(state, command, existing);
      }
      if (command.globalSequenceNo() != 0L
          && resolveGlobalSequence(state, command.globalSequenceNo()) < 0L) {
        return CashFillExecutionResultV1.rejected(OrderReasonCode.STALE_VERSION);
      }

      if (order.status().isTerminal()) {
        return CashFillExecutionResultV1.rejected(OrderReasonCode.TERMINAL_ORDER);
      }
      if (order.status() == OrderStatus.SUSPENDED) {
        OrderReasonCode resumeFailure = heldReservationCapacityFailure(state, order);
        if (resumeFailure != null) {
          return CashFillExecutionResultV1.rejected(resumeFailure);
        }
      }
      if (order.version() != command.expectedOrderVersion()) {
        return CashFillExecutionResultV1.rejected(OrderReasonCode.STALE_VERSION);
      }
      ReservationV1 reservation = reservation(state, order);
      if (reservation == null
          || reservation.state() != ReservationState.HELD
          || !generationMatches(reservation.generationId())
          || !reservation.riskPolicyId().equals(reservationPolicy.policyId())
          || !reservation.riskPolicyHash().equals(reservationPolicy.policyHash())
          || !command.riskPolicyId().equals(reservationPolicy.policyId())
          || !command.riskPolicyHash().equals(reservationPolicy.policyHash())) {
        return CashFillExecutionResultV1.rejected(OrderReasonCode.FILL_REJECTED);
      }
      OrderReasonCode local = validateFill(order, reservation, command, quote);
      if (local != null) {
        return CashFillExecutionResultV1.rejected(local);
      }
      long expectedLedgerVersion = currentLedgerVersion(command.accountId());
      if (expectedLedgerVersion != command.expectedLedgerVersion()) {
        return CashFillExecutionResultV1.rejected(OrderReasonCode.STALE_VERSION);
      }
      long globalSequenceNo = resolveGlobalSequence(state, command.globalSequenceNo());
      if (globalSequenceNo < 0L) {
        return CashFillExecutionResultV1.rejected(OrderReasonCode.STALE_VERSION);
      }

      FillProposalV1 proposal = command.proposal();
      Money notional =
          CashMath.priceTimesQuantity(proposal.fillPrice(), proposal.executableQuantity());
      Money fee = reservationPolicy.feeFor(notional);
      if (order.side() == OrderSide.BUY
          && notional.plus(fee).compareTo(reservation.totalCashReservation()) > 0) {
        return CashFillExecutionResultV1.rejected(OrderReasonCode.FILL_REJECTED);
      }
      SellLots sellLots = null;
      List<PositionLotV1> nextLots;
      if (order.side() == OrderSide.BUY) {
        nextLots = appendBuyLot(order, command, proposal);
      } else {
        sellLots = sellLots(order, command, proposal);
        nextLots = sellLots.nextLots;
      }
      Quantity nextRemaining =
          Quantity.ofUnits(
              order.remainingQuantity().units() - proposal.executableQuantity().units());
      boolean full = nextRemaining.units() == 0L;
      OrderStatus suspendedResume =
          order.status() == OrderStatus.SUSPENDED ? resumeStatus(state, order) : null;
      FillTransition transition =
          fillTransition(order, suspendedResume, reservation, command, nextRemaining, full);
      LedgerTransaction transaction =
          settlementTransaction(order, reservation, command, notional, fee, sellLots);
      FillStagedCommitContextV1 context =
          buildFillContext(command, transition, transaction, fee, quote);
      FillStagedCommitStage3EvidenceV1 evidence = stage3Evidence(order, sellLots);
      PositionLotCandidate lotCandidate;
      long resultingLotVersion = positionLots.committedVersion(command.accountId()) + 1L;
      try {
        lotCandidate = positionLots.prepareLots(command.accountId(), resultingLotVersion, nextLots);
      } catch (IllegalArgumentException exception) {
        return CashFillExecutionResultV1.rejected(OrderReasonCode.FILL_REJECTED);
      }
      InMemoryCashOrderStore.State nextState =
          state.withReservation(transition.reservation).withOrder(transition.order);
      nextState = appendFillEvent(nextState, order, transition, reservation, command);
      InMemoryCashOrderStore.StoredFill fillEvidence =
          new InMemoryCashOrderStore.StoredFill(
              command,
              tickCommand,
              transaction,
              transition.order.version(),
              transition.order.status(),
              resultingLotVersion,
              nextLots);
      nextState =
          nextState.withFill(fillEvidence).withAdvancedGlobalSequence(globalSequenceNo + 1L);
      CashOrderFillParticipant participant =
          new CashOrderFillParticipant(state, nextState, lotCandidate, command);
      if (stage3Authority == null) {
        return CashFillExecutionResultV1.rejected(OrderReasonCode.FILL_REJECTED);
      }
      FillStagedCommitStage3PermitV1 permit =
          stage3Authority.issuePermit(context, participant, evidence);
      FillStagedCommitResultV1 result = fillCommits.commitStage3(permit);
      if (result.status() == FillStagedCommitStatusV1.COMMITTED
          && result.record().isPresent()
          && participant.matchesCommittedEvidence(context)) {
        return new CashFillExecutionResultV1(
            CashFillExecutionStatusV1.COMMITTED,
            participant.committedView(),
            transition.fillReason);
      }
      if (result.status() == FillStagedCommitStatusV1.COMMITTED) {
        return recovery(OrderReasonCode.RECOVERY_REQUIRED, "fill=post-commit-evidence-mismatch");
      }
      return mapFillCommitFailure(result);
    } catch (ArithmeticException | IllegalArgumentException exception) {
      return CashFillExecutionResultV1.rejected(OrderReasonCode.INVALID_COMMAND);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public java.util.Optional<OrderResultV1> replayTick(CashTradingTickCommandV1 command) {
    if (command == null) {
      return java.util.Optional.of(OrderResultV1.rejected(OrderReasonCode.INVALID_COMMAND));
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      InMemoryCashOrderStore.State state = store.snapshot();
      InMemoryCashOrderStore.StoredFill existing =
          state.fill(command.accountId(), command.transactionIdempotencyKey());
      if (existing == null) {
        return java.util.Optional.empty();
      }
      if (!generationMatches(command.generationId())
          || !generationMatches(existing.command().generationId())) {
        return java.util.Optional.of(OrderResultV1.rejected(OrderReasonCode.STALE_VERSION));
      }
      if (existing.tickCommand() == null || !existing.tickCommand().equals(command)) {
        return java.util.Optional.of(OrderResultV1.rejected(OrderReasonCode.IDEMPOTENCY_CONFLICT));
      }
      CashFillExecutionResultV1 replay = replayCommittedFill(state, existing.command(), existing);
      return java.util.Optional.of(replayOrderResult(replay));
    } finally {
      lease.close();
    }
  }

  /** 重建确切的原始上下文并验证每个承诺的重播所有者。 */
  private CashFillExecutionResultV1 replayCommittedFill(
      InMemoryCashOrderStore.State state,
      CashFillExecutionCommandV1 command,
      InMemoryCashOrderStore.StoredFill existing) {
    if (!existing.transaction().transactionId().equals(command.transactionId())) {
      return recovery(OrderReasonCode.RECOVERY_REQUIRED, "fill=stored-transaction-mismatch");
    }
    String impactRecordId = deterministicShortId("impact", command.accountId(), command.fillId());
    String journalKey =
        FillStagedCommitContextV1.canonicalJournalIdempotencyKey(
            command.generationId(), command.fillId(), command.transactionId(), impactRecordId);
    Optional<FillStagedCommitRecordV1> storedRecord = fillCommits.findRecord(journalKey);
    if (!storedRecord.isPresent()) {
      return recovery(OrderReasonCode.RECOVERY_REQUIRED, "fill=journal-record-missing");
    }
    FillStagedCommitRecordV1 record = storedRecord.get();
    if (!record.stage3Evidence().isPresent()) {
      return recovery(OrderReasonCode.RECOVERY_REQUIRED, "fill=stage3-lot-evidence-missing");
    }
    FillStagedCommitContextV1 context = replayContext(record, command, impactRecordId);
    CashOrderFillParticipant participant =
        new CashOrderFillParticipant(state, state, null, command);
    if (stage3Authority == null) {
      return recovery(OrderReasonCode.RECOVERY_REQUIRED, "fill=stage3-permit-rejected");
    }
    FillStagedCommitStage3PermitV1 permit =
        stage3Authority.issuePermit(context, participant, record.stage3Evidence().get());
    FillStagedCommitResultV1 replay = fillCommits.commitStage3(permit);
    if (replay.status() == FillStagedCommitStatusV1.REPLAYED
        && participant.matchesCommittedEvidence(context)) {
      return new CashFillExecutionResultV1(
          CashFillExecutionStatusV1.REPLAYED,
          participant.committedView(),
          OrderReasonCode.FILL_REPLAYED);
    }
    if (replay.status() == FillStagedCommitStatusV1.COMMITTED) {
      return recovery(OrderReasonCode.RECOVERY_REQUIRED, "fill=replay-published-twice");
    }
    return mapFillCommitFailure(replay);
  }

  /** 将窄填充重播结果映射到公共生命周期结果。 */
  private static OrderResultV1 replayOrderResult(CashFillExecutionResultV1 result) {
    if (result.status() == CashFillExecutionStatusV1.COMMITTED
        || result.status() == CashFillExecutionStatusV1.REPLAYED) {
      return new OrderResultV1(
          result.status() == CashFillExecutionStatusV1.REPLAYED
              ? OrderCommandStatusV1.REPLAYED
              : OrderCommandStatusV1.UPDATED,
          result.orderView().get(),
          result.reasonCode().orElse(null));
    }
    if (result.status() == CashFillExecutionStatusV1.RECOVERY_REQUIRED) {
      return OrderResultV1.recoveryRequired(
          result.reasonCode().orElse(OrderReasonCode.RECOVERY_REQUIRED),
          result.recoveryEvidence().orElse("fill=rollback-unknown"));
    }
    return OrderResultV1.rejected(result.reasonCode().orElse(OrderReasonCode.FILL_REJECTED));
  }

  /** 从一份日志记录构建准确的已提交的第 3 阶段上下文。 */
  private static FillStagedCommitContextV1 replayContext(
      FillStagedCommitRecordV1 record, CashFillExecutionCommandV1 command, String impactRecordId) {
    FillStagedCommitBudgetStateV1 beforeBudget =
        new FillStagedCommitBudgetStateV1(
            record.attributionRecord().tick(),
            record.attributionRecord().dayId(),
            record.attributionRecord().tickConsumedBefore(),
            record.attributionRecord().dayConsumedBefore(),
            record.beforeMarketState().impactState().lastFillSeq());
    FillStagedCommitBudgetStateV1 afterBudget =
        new FillStagedCommitBudgetStateV1(
            record.attributionRecord().tick(),
            record.attributionRecord().dayId(),
            record.attributionRecord().tickConsumedAfter(),
            record.attributionRecord().dayConsumedAfter(),
            record.afterMarketState().impactState().lastFillSeq());
    return new FillStagedCommitContextV1(
        record.fillId(),
        record.accountId(),
        record.generationId(),
        record.journalEntry().participantLiquidityInputHash(),
        record.journalEntry().marketBaseSnapshotHash(),
        beforeBudget,
        afterBudget,
        record.beforeMarketState(),
        record.afterMarketState().impactState(),
        record.impactTransitionPolicy(),
        record.attributionRecord().fillQuantity(),
        record.attributionRecord().fillPrice(),
        record.fee(),
        record.intent(),
        record.proposal(),
        record.remainderInstruction().orElse(null),
        record.ledgerTransaction(),
        LedgerPartitionVersion.of(record.journalEntry().expectedLedgerVersion()),
        impactRecordId,
        FillStagedCommitContextV1.canonicalJournalIdempotencyKey(
            command.generationId(), command.fillId(), command.transactionId(), impactRecordId));
  }

  /** 在发布之前构建一个完整的第 3 阶段市场和分类账环境。 */
  private FillStagedCommitContextV1 buildFillContext(
      CashFillExecutionCommandV1 command,
      FillTransition transition,
      LedgerTransaction transaction,
      Money fee,
      CashMarketQuoteV1 quote) {
    FillStagedCommitMarketStateV1 before =
        fillCommits
            .currentMarketState(quote.instrumentId())
            .orElseThrow(
                () ->
                    new IllegalArgumentException(
                        "committed market execution state is unavailable"));
    FillImpactTransitionPolicyV1 policy =
        fillCommits
            .impactTransitionPolicy()
            .orElseThrow(
                () -> new IllegalArgumentException("impact transition policy is unavailable"));
    validateQuoteAgainstMarket(quote, before);
    if (!before.snapshot().generationId().equals(command.generationId().value())
        || !before.snapshot().instrumentId().equals(transition.order.instrumentId())
        || before.snapshot().tick() != command.transactionTick()
        || !before.snapshot().marketBaseSnapshotHash().equals(command.executionSnapshotHash())
        || !before
            .snapshot()
            .participantLiquidityInputHash()
            .equals(command.proposal().participantLiquidityInputHash())) {
      throw new IllegalArgumentException("committed market state does not match the fill");
    }
    int tickIndex = Math.toIntExact(command.transactionTick());
    if (tickIndex < 0
        || tickIndex >= before.dayState().ticksPerDay()
        || tickIndex >= before.dayState().tickConsumed().size()) {
      throw new IllegalArgumentException("tick is outside the committed liquidity day");
    }
    FillStagedCommitBudgetStateV1 beforeBudget =
        new FillStagedCommitBudgetStateV1(
            command.transactionTick(),
            before.snapshot().dayId(),
            before.dayState().tickConsumed().get(tickIndex),
            before.dayState().dailyPlayerConsumed(),
            before.dayState().lastCommittedFillSeq());
    FillStagedCommitBudgetStateV1 afterBudget =
        new FillStagedCommitBudgetStateV1(
            beforeBudget.tick(),
            beforeBudget.dayId(),
            Quantity.ofUnits(
                Math.addExact(
                    beforeBudget.tickConsumed().units(),
                    command.proposal().executableQuantity().units())),
            Quantity.ofUnits(
                Math.addExact(
                    beforeBudget.dayConsumed().units(),
                    command.proposal().executableQuantity().units())),
            Math.addExact(beforeBudget.fillSequence(), 1L));
    ImpactState afterImpact =
        fillCommits
            .priceTransitionPort()
            .transitionImpact(
                policy,
                before.impactState(),
                transition.order.side(),
                command.proposal().executableQuantity(),
                before.snapshot().baseVolumeAtOpen(),
                command.proposal().participantLiquidityInputHash(),
                command.fillId(),
                command.transactionTick(),
                afterBudget.fillSequence(),
                command.proposal().realizedPermanentImpactBps(),
                Math.addExact(before.impactState().stateVersion(), 1L));
    String impactRecordId = deterministicShortId("impact", command.accountId(), command.fillId());
    String journalKey =
        FillStagedCommitContextV1.canonicalJournalIdempotencyKey(
            command.generationId(), command.fillId(), command.transactionId(), impactRecordId);
    ExecutionIntentV1 intent = executionIntent(transition.order, command);
    return new FillStagedCommitContextV1(
        command.fillId(),
        command.accountId(),
        command.generationId(),
        command.proposal().participantLiquidityInputHash(),
        command.executionSnapshotHash(),
        beforeBudget,
        afterBudget,
        before,
        afterImpact,
        policy,
        command.proposal().executableQuantity(),
        command.proposal().fillPrice(),
        fee,
        intent,
        command.proposal(),
        command.remainderInstruction().orElse(null),
        transaction,
        LedgerPartitionVersion.of(command.expectedLedgerVersion()),
        impactRecordId,
        journalKey);
  }

  /** 在发布任何第 3 阶段候选产品之前捕获准确的已提交批次证据。 */
  private FillStagedCommitStage3EvidenceV1 stage3Evidence(OrderV2 order, SellLots sellLots) {
    List<PositionLotV1> committedLots = positionLots.lots(order.accountId());
    List<PositionLotV1> consumedLots =
        sellLots == null ? Collections.<PositionLotV1>emptyList() : sellLots.consumedLots;
    Money carryingAmount = sellLots == null ? Money.zero() : sellLots.carryingAmount;
    return new FillStagedCommitStage3EvidenceV1(
        order.accountId(),
        positionLots.committedVersion(order.accountId()),
        positionLots.committedPayloadHash(order.accountId()),
        committedLots,
        consumedLots,
        carryingAmount,
        order.instrumentId());
  }

  /** 验证应用程序引用是否是已提交状态的准确执行视图。 */
  private static void validateQuoteAgainstMarket(
      CashMarketQuoteV1 quote, FillStagedCommitMarketStateV1 market) {
    if (!quote.instrumentId().equals(market.snapshot().instrumentId())
        || quote.tick() != market.snapshot().tick()
        || quote.instrumentStatus() != market.instrumentStatus()
        || quote.availability() != market.availability()
        || !quote.referencePrice().equals(market.snapshot().cleanMark())
        || !quote.spreadBps().equals(market.snapshot().spreadBps())
        || !quote.effectiveSpreadBps().equals(market.snapshot().effectiveSpreadBps())
        || !quote.marketBaseSnapshotHash().equals(market.snapshot().marketBaseSnapshotHash())
        || !quote.snapshotStateVersion().isPresent()
        || quote.snapshotStateVersion().getAsLong() != market.snapshot().stateVersion()
        || !quote.snapshotHash().isPresent()
        || !quote.snapshotHash().get().equals(market.snapshot().snapshotHash())
        || !quote.executablePrice().equals(market.executablePrice())
        || market.executablePrice().compareTo(market.snapshot().bid()) < 0
        || market.executablePrice().compareTo(market.snapshot().ask()) > 0) {
      throw new IllegalArgumentException("quote is not bound to the committed market snapshot");
    }
  }

  /** 重建此填充上下文使用的执行意图。 */
  private static ExecutionIntentV1 executionIntent(
      OrderV2 order, CashFillExecutionCommandV1 command) {
    return new ExecutionIntentV1(
        order.orderId(),
        order.orderId(),
        order.generationId(),
        order.instrumentId(),
        order.side(),
        command.proposal().executableQuantity(),
        order.orderType(),
        OrderFillPolicy.PARTIAL_CANCEL,
        order.limitPrice().orElse(null),
        order.triggerPrice().orElse(null),
        order.protectionBps().orElse(null),
        new org.sectorbourse.contracts.execution.OrderSortKeyV1(
            org.sectorbourse.contracts.execution.OrderRiskPriority.NORMAL,
            command.proposal().referencePrice(),
            order.createdMoment(),
            order.sequenceNo(),
            order.orderId()));
  }

  /** 将一个组合的填充结果映射到面向订单的狭窄结果。 */
  private static CashFillExecutionResultV1 mapFillCommitFailure(FillStagedCommitResultV1 result) {
    FillStagedCommitReasonCodeV1 reason =
        result.reasonCode().orElse(FillStagedCommitReasonCodeV1.INTERNAL_INVARIANT_FAILURE);
    if (reason == FillStagedCommitReasonCodeV1.RECOVERY_REQUIRED) {
      return recovery(
          OrderReasonCode.RECOVERY_REQUIRED,
          result.recoveryEvidence().isPresent()
              ? result.recoveryEvidence().get().toString()
              : "fill=recovery-unknown");
    }
    if (reason == FillStagedCommitReasonCodeV1.JOURNAL_CONFLICT
        || reason == FillStagedCommitReasonCodeV1.ATTRIBUTION_CONFLICT) {
      return CashFillExecutionResultV1.rejected(OrderReasonCode.IDEMPOTENCY_CONFLICT);
    }
    if (reason == FillStagedCommitReasonCodeV1.GENERATION_MISMATCH
        || reason == FillStagedCommitReasonCodeV1.LEDGER_TOKEN_STALE) {
      return CashFillExecutionResultV1.rejected(OrderReasonCode.STALE_VERSION);
    }
    return CashFillExecutionResultV1.rejected(
        reason == FillStagedCommitReasonCodeV1.LEDGER_PREPARE_REJECTED
            ? OrderReasonCode.LEDGER_REJECTED
            : OrderReasonCode.FILL_REJECTED);
  }

  /** 为每个尝试的批量订单创建一个归因拒绝。 */
  private static List<OrderCancellationResultV1> batchRejection(
      List<OrderV2> orders, OrderReasonCode reason, String evidence) {
    List<OrderCancellationResultV1> results = new ArrayList<OrderCancellationResultV1>();
    for (OrderV2 order : orders) {
      OrderResultV1 result =
          evidence == null
              ? OrderResultV1.rejected(reason)
              : OrderResultV1.recoveryRequired(reason, evidence);
      results.add(new OrderCancellationResultV1(order.orderId(), result));
    }
    return Collections.unmodifiableList(results);
  }

  /** 创建恢复所需的每订单结果。 */
  private static List<OrderCancellationResultV1> batchRecovery(
      List<OrderV2> orders, String evidence) {
    return batchRejection(
        orders,
        OrderReasonCode.RECOVERY_REQUIRED,
        evidence == null ? "delist=rollback-unknown" : evidence);
  }

  /** {@inheritDoc} */
  @Override
  public MutationBarrierV1 mutationBarrier() {
    return mutationBarrier;
  }

  /**
   * 捕获聚合障碍下完整的已提交订单所有者状态。
   *
   * @return 不可变的完整现金订单快照
   * @throws IllegalStateException 如果提交的索引内部不一致
   */
  public RuntimeCashOrderSnapshotV1 captureSnapshot() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      RuntimeCashOrderSnapshotV1 snapshot = store.captureSnapshot();
      validateOrderSnapshot(snapshot);
      return snapshot;
    } finally {
      lease.close();
    }
  }

  /**
   * 将一个经过验证的现金订单快照安装到一项新服务中。
   *
   * @param snapshot 不可变的全订单快照
   * @throws IllegalStateException 如果此服务已包含已提交的订单状态
   * @throws IllegalArgumentException 如果快照索引或关系不一致
   */
  public void restoreSnapshot(RuntimeCashOrderSnapshotV1 snapshot) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      Objects.requireNonNull(snapshot, "snapshot");
      if (!store.isEmpty()) {
        throw new IllegalStateException("cash-order service already contains committed state");
      }
      validateOrderSnapshot(snapshot);
      store.restoreSnapshot(snapshot);
      RuntimeCashOrderSnapshotV1 reconstructed = store.captureSnapshot();
      if (!snapshot.equals(reconstructed)) {
        throw new IllegalArgumentException("restored cash-order snapshot does not match");
      }
    } finally {
      lease.close();
    }
  }

  /** 执行一个聚合发布及其回滚协议。 */
  private PublicationOutcome publishAtomic(
      InMemoryCashOrderStore.State previousState,
      InMemoryCashOrderStore.State nextState,
      PositionLotCandidate lotCandidate,
      LedgerTransaction transaction,
      GenerationId generationId,
      long expectedLedgerVersion) {
    List<LedgerAtomicTransactionRequestV1> requests =
        new ArrayList<LedgerAtomicTransactionRequestV1>();
    if (transaction != null) {
      requests.add(
          new LedgerAtomicTransactionRequestV1(
              transaction, generationId, LedgerPartitionVersion.of(expectedLedgerVersion)));
    }
    return publishAtomic(previousState, nextState, lotCandidate, requests);
  }

  /** 使用可选的分类帐批次执行一个完整的所有者发布。 */
  private PublicationOutcome publishAtomic(
      InMemoryCashOrderStore.State previousState,
      InMemoryCashOrderStore.State nextState,
      PositionLotCandidate lotCandidate,
      List<LedgerAtomicTransactionRequestV1> requests) {
    AtomicOwnerPublication publication =
        new AtomicOwnerPublication(previousState, nextState, lotCandidate);
    if (requests.isEmpty()) {
      try {
        publication.publish();
        return PublicationOutcome.committed();
      } catch (RuntimeException exception) {
        return publication.rollbackAndReport();
      }
    }
    LedgerAtomicCommitResultV1 result = ledger.executeAtomically(requests, publication);
    if (result.status() == LedgerAtomicCommitStatusV1.COMMITTED) {
      return PublicationOutcome.committed();
    }
    if (result.status() == LedgerAtomicCommitStatusV1.RECOVERY_REQUIRED) {
      return PublicationOutcome.recoveryRequired(
          result.recoveryEvidence().orElse("ledger=unknown"));
    }
    if (result.status() == LedgerAtomicCommitStatusV1.REPLAYED) {
      return PublicationOutcome.recoveryRequired("ledger=unexpected-replay");
    }
    return PublicationOutcome.rejected();
  }

  /** 执行一项可选的测试故障。 */
  private void checkFault(CashOrderPublicationFaultPointV1 point) {
    if (faultInjector != null) {
      faultInjector.check(point);
    }
  }

  /** 将一次发布失败转换为命令结果。 */
  private static OrderResultV1 submissionFailure(
      PublicationOutcome outcome, OrderReasonCode rejection) {
    if (outcome.status == PublicationStatus.RECOVERY_REQUIRED) {
      return OrderResultV1.recoveryRequired(
          OrderReasonCode.RECOVERY_REQUIRED,
          outcome.recoveryEvidence == null ? "publication=unknown" : outcome.recoveryEvidence);
    }
    return OrderResultV1.rejected(rejection);
  }

  /** 根据承诺的报价验证一份提交。 */
  private OrderReasonCode validateSubmission(
      OrderSubmissionCommandV1 command, CashMarketQuoteV1 quote) {
    if (!generationMatches(command.generationId())) {
      return OrderReasonCode.STALE_VERSION;
    }
    if (!command.instrumentId().equals(quote.instrumentId())
        || quote.tick() < command.createdMoment()) {
      return OrderReasonCode.INVALID_COMMAND;
    }
    if (quote.instrumentStatus() != InstrumentStatus.ACTIVE
        || quote.availability() != InstrumentAvailability.TRADABLE) {
      return OrderReasonCode.INSTRUMENT_NOT_TRADABLE;
    }
    return null;
  }

  /** 将观察限制为持久订单类型可达到的状态形状。 */
  private static OrderReasonCode validateObservation(OrderV2 order, OrderStatus targetStatus) {
    if (targetStatus == OrderStatus.PARTIALLY_FILLED) {
      return OrderReasonCode.INVALID_COMMAND;
    }
    boolean allowed;
    switch (order.orderType()) {
      case MARKET:
        allowed = targetStatus == OrderStatus.ACTIVE || targetStatus == OrderStatus.SUSPENDED;
        break;
      case LIMIT:
        allowed =
            targetStatus == OrderStatus.ACTIVE
                || targetStatus == OrderStatus.PENDING_PROTECTION
                || targetStatus == OrderStatus.SUSPENDED;
        break;
      case BASIC_STOP:
        allowed =
            targetStatus == OrderStatus.ACTIVE
                || targetStatus == OrderStatus.PENDING_TRIGGER
                || targetStatus == OrderStatus.PENDING_PROTECTION
                || targetStatus == OrderStatus.SUSPENDED;
        break;
      default:
        allowed = false;
        break;
    }
    return allowed ? null : OrderReasonCode.INVALID_COMMAND;
  }

  /** 在发布之前验证一份完整的现金订单所有者快照。 */
  private void validateOrderSnapshot(RuntimeCashOrderSnapshotV1 snapshot) {
    Map<String, OrderV2> orders = new TreeMap<String, OrderV2>();
    for (OrderV2 order : snapshot.orders()) {
      String key = InMemoryCashOrderStore.orderKey(order.accountId(), order.orderId());
      if (orders.put(key, order) != null) {
        throw new IllegalArgumentException("duplicate order in snapshot");
      }
      if (!generationMatches(order.generationId())) {
        throw new IllegalArgumentException("order snapshot generation mismatch");
      }
    }
    Map<String, ReservationV1> reservations = new TreeMap<String, ReservationV1>();
    for (ReservationV1 reservation : snapshot.reservations()) {
      if (reservations.put(reservation.reservationId(), reservation) != null) {
        throw new IllegalArgumentException("duplicate reservation in snapshot");
      }
      OrderV2 order =
          orders.get(
              InMemoryCashOrderStore.orderKey(reservation.accountId(), reservation.orderId()));
      if (order == null
          || !order.reservationId().isPresent()
          || !order.reservationId().get().equals(reservation.reservationId())
          || !generationMatches(reservation.generationId())) {
        throw new IllegalArgumentException("reservation does not match its order");
      }
    }
    for (RuntimeCashOrderSnapshotV1.OrderEventBucketV1 bucket : snapshot.eventBuckets()) {
      if (!orders.containsKey(
          InMemoryCashOrderStore.orderKey(bucket.accountId(), bucket.orderId()))) {
        throw new IllegalArgumentException("event bucket has no order");
      }
      long expectedSequence = 1L;
      for (OrderEventV1 event : bucket.events()) {
        if (!bucket.orderId().equals(event.orderId())
            || event.eventSequence() != expectedSequence++) {
          throw new IllegalArgumentException("order event history is not contiguous");
        }
      }
    }
    for (org.sectorbourse.contracts.runtime.RuntimeOrderSubmissionEvidenceV1 evidence :
        snapshot.submissions()) {
      OrderV2 order =
          orders.get(InMemoryCashOrderStore.orderKey(evidence.accountId(), evidence.orderId()));
      if (order == null
          || !order.idempotencyKey().equals(evidence.command().idempotencyKey())
          || !generationMatches(evidence.command().generationId())) {
        throw new IllegalArgumentException("submission evidence does not match its order");
      }
    }
    for (org.sectorbourse.contracts.runtime.RuntimeOrderFillEvidenceV1 evidence :
        snapshot.fills()) {
      OrderV2 order =
          orders.get(
              InMemoryCashOrderStore.orderKey(
                  evidence.command().accountId(), evidence.command().orderId()));
      if (order == null
          || !generationMatches(evidence.command().generationId())
          || !evidence.transaction().accountId().equals(evidence.command().accountId())) {
        throw new IllegalArgumentException("fill evidence does not match its order");
      }
    }
  }

  /** 返回一个订单的持续暂停前阶段。 */
  private static OrderStatus resumeStatus(InMemoryCashOrderStore.State state, OrderV2 order) {
    List<OrderEventV1> events = state.events(order.accountId(), order.orderId());
    for (int index = events.size() - 1; index >= 0; index--) {
      OrderEventV1 event = events.get(index);
      if (event.toStatus() == OrderStatus.SUSPENDED && event.fromStatus().isPresent()) {
        OrderStatus prior = event.fromStatus().get();
        if (prior == OrderStatus.PENDING_TRIGGER
            || prior == OrderStatus.PENDING_PROTECTION
            || prior == OrderStatus.ACTIVE) {
          return prior;
        }
      }
    }
    return OrderStatus.ACTIVE;
  }

  /** 建立一名保守派保留候选人。 */
  private ReservationV1 buildReservation(
      OrderSubmissionCommandV1 command, CashMarketQuoteV1 quote, String orderId, long sequenceNo) {
    String reservationId = "res-" + orderId;
    Price basePrice = conservativePrice(command, quote);
    if (command.side() == OrderSide.SELL) {
      return new ReservationV1(
          reservationId,
          command.accountId(),
          command.generationId(),
          orderId,
          command.instrumentId(),
          ReservationKind.CLOSE_LONG,
          command.requestedQuantity(),
          basePrice,
          Money.zero(),
          Money.zero(),
          Money.zero(),
          Money.zero(),
          reservationPolicy.policyId(),
          reservationPolicy.policyHash(),
          1L,
          sequenceNo,
          ReservationState.HELD);
    }

    CashBuyReservationEstimatorV1.EstimateV1 estimate =
        CashBuyReservationEstimatorV1.estimate(
            basePrice,
            command.requestedQuantity(),
            quote.baseVolumeAtOpenUnits(),
            quote.inventoryPressureBps(),
            reservationPolicy,
            quote.temporaryImpactCapBps());
    Money principal = estimate.principal();
    Money fee = estimate.fee();
    Money impact = estimate.impact();
    return new ReservationV1(
        reservationId,
        command.accountId(),
        command.generationId(),
        orderId,
        command.instrumentId(),
        ReservationKind.OPEN_CASH_BUY,
        command.requestedQuantity(),
        basePrice,
        principal,
        fee,
        impact,
        Money.zero(),
        reservationPolicy.policyId(),
        reservationPolicy.policyHash(),
        1L,
        sequenceNo,
        ReservationState.HELD);
  }

  /** 选择保守的可执行/保护价格。 */
  private static Price conservativePrice(
      OrderSubmissionCommandV1 command, CashMarketQuoteV1 quote) {
    Price result = quote.executablePrice();
    if (command.limitPrice().isPresent() && command.limitPrice().get().compareTo(result) > 0) {
      result = command.limitPrice().get();
    }
    if (command.triggerPrice().isPresent() && command.triggerPrice().get().compareTo(result) > 0) {
      result = command.triggerPrice().get();
    }
    if (command.orderType() == org.sectorbourse.contracts.execution.OrderType.BASIC_STOP
        && command.side() == OrderSide.BUY) {
      Price trigger = command.triggerPrice().get();
      long tolerance =
          FixedPointMath.mulDivHalfAway(
              trigger.raw(),
              command.protectionBps().get().minorUnits(),
              org.sectorbourse.contracts.market.RateBps.RATIO_DENOMINATOR);
      Price protectionCeiling = Price.ofRaw(FixedPointMath.checkedAdd(trigger.raw(), tolerance));
      if (protectionCeiling.compareTo(result) > 0) {
        result = protectionCeiling;
      }
    }
    return result;
  }

  /** 验证新的完整预留是否适合已提交状态。 */
  private OrderReasonCode validateReservationCapacity(
      InMemoryCashOrderStore.State state,
      OrderSubmissionCommandV1 command,
      ReservationV1 reservation) {
    if (reservation.kind() == ReservationKind.OPEN_CASH_BUY) {
      CashAccountSnapshotV1 snapshot = accountReadModel.snapshot(command.accountId());
      return reservation.totalCashReservation().compareTo(snapshot.cashFree()) > 0
          ? OrderReasonCode.INSUFFICIENT_CASH
          : null;
    }
    long owned = ownedInstrumentQuantity(command.accountId(), command.instrumentId());
    long alreadyReserved = state.reservedSellQuantity(command.accountId(), command.instrumentId());
    return owned < Math.addExact(alreadyReserved, command.requestedQuantity().units())
        ? OrderReasonCode.INSUFFICIENT_POSITION
        : null;
  }

  private OrderReasonCode validateActiveOrderCapacity(
      InMemoryCashOrderStore.State state, String accountId) {
    return state.activeOrderCount(accountId) >= capacityPolicy.maximumActiveOrdersPerAccount()
        ? OrderReasonCode.ACTIVE_ORDER_LIMIT
        : null;
  }

  /** 当暂停的订单恢复时，重新验证保留的预订。 */
  private OrderReasonCode heldReservationCapacityFailure(
      InMemoryCashOrderStore.State state, OrderV2 order) {
    ReservationV1 reservation = reservation(state, order);
    if (reservation == null || reservation.state() != ReservationState.HELD) {
      return OrderReasonCode.FILL_REJECTED;
    }
    if (reservation.kind() == ReservationKind.OPEN_CASH_BUY) {
      return accountReadModel
                  .snapshot(order.accountId())
                  .orderReserved()
                  .compareTo(reservation.totalCashReservation())
              >= 0
          ? null
          : OrderReasonCode.INSUFFICIENT_CASH;
    }
    return ownedInstrumentQuantity(order.accountId(), order.instrumentId())
            >= state.reservedSellQuantity(order.accountId(), order.instrumentId())
        ? null
        : OrderReasonCode.INSUFFICIENT_POSITION;
  }

  /** 为一种工具投入的总手数。 */
  private long ownedInstrumentQuantity(String accountId, String instrumentId) {
    long owned = 0L;
    for (PositionLotV1 lot : positionLots.lots(accountId)) {
      if (lot.instrumentId().equals(instrumentId)) {
        owned = Math.addExact(owned, lot.signedQuantity());
      }
    }
    return owned;
  }

  /** 建立账本交易，将自由现金转入储备。 */
  private static LedgerTransaction reservationTransaction(
      OrderSubmissionCommandV1 command, ReservationV1 reservation, long expectedLedgerVersion) {
    Money amount = reservation.totalCashReservation();
    return new LedgerTransaction(
        "reserve-" + reservation.orderId() + "-" + expectedLedgerVersion,
        command.accountId(),
        "reserve-" + reservation.reservationId(),
        command.createdMoment(),
        LedgerTransactionKind.ORDER_RESERVATION,
        LedgerStatus.COMMITTED,
        reservation.reservationId(),
        "order-reservation/" + reservation.reservationId(),
        java.util.Arrays.asList(
            LedgerPosting.debit(AccountCode.CASH_RESERVED_ORDER, amount),
            LedgerPosting.credit(AccountCode.CASH_FREE, amount)));
  }

  /** 建立账本交易，释放持有的买入现金。 */
  private static LedgerTransaction releaseTransaction(
      OrderCancelCommandV1 command, ReservationV1 reservation, long expectedLedgerVersion) {
    Money amount = reservation.totalCashReservation();
    return new LedgerTransaction(
        "release-" + reservation.orderId() + "-" + expectedLedgerVersion,
        command.accountId(),
        "release-" + reservation.reservationId() + "-" + expectedLedgerVersion,
        command.tick(),
        LedgerTransactionKind.ORDER_RESERVATION,
        LedgerStatus.COMMITTED,
        reservation.reservationId(),
        "order-release/" + reservation.reservationId(),
        java.util.Arrays.asList(
            LedgerPosting.debit(AccountCode.CASH_FREE, amount),
            LedgerPosting.credit(AccountCode.CASH_RESERVED_ORDER, amount)));
  }

  /** 为一批“全有或全无”的除名批次构建一个账户级版本。 */
  private static LedgerTransaction delistReleaseTransaction(
      String accountId, String instrumentId, long tick, Money amount, GenerationId generationId) {
    String transactionId =
        deterministicShortId(
            "delist-release", accountId, instrumentId, Long.toString(tick), generationId.value());
    return new LedgerTransaction(
        transactionId,
        accountId,
        "delist-release-idem/" + transactionId,
        tick,
        LedgerTransactionKind.ORDER_RESERVATION,
        LedgerStatus.COMMITTED,
        "delist:" + instrumentId,
        "order-delist/" + instrumentId + "/" + tick,
        java.util.Arrays.asList(
            LedgerPosting.debit(AccountCode.CASH_FREE, amount),
            LedgerPosting.credit(AccountCode.CASH_RESERVED_ORDER, amount)));
  }

  /** 验证一次填充提案和可信策略身份。 */
  private static OrderReasonCode validateFill(
      OrderV2 order,
      ReservationV1 reservation,
      CashFillExecutionCommandV1 command,
      CashMarketQuoteV1 quote) {
    FillProposalV1 proposal = command.proposal();
    if (!proposal.intentId().equals(order.orderId())
        || !proposal.generationId().equals(command.generationId())
        || proposal.executableQuantity().units() > order.remainingQuantity().units()
        || proposal.tick() != command.transactionTick()
        || !reservation.instrumentId().equals(order.instrumentId())
        || !quote.instrumentId().equals(order.instrumentId())
        || quote.tick() != command.transactionTick()
        || quote.instrumentStatus() != InstrumentStatus.ACTIVE
        || quote.availability() != InstrumentAvailability.TRADABLE
        || !proposal.referencePrice().equals(quote.referencePrice())
        || !proposal.fillPrice().equals(quote.executablePrice())
        || !proposal.marketBaseSnapshotHash().equals(command.executionSnapshotHash())
        || !quote.marketBaseSnapshotHash().equals(command.executionSnapshotHash())
        || !withinOrderProtection(order, quote.executablePrice())) {
      return OrderReasonCode.FILL_REJECTED;
    }
    return null;
  }

  /** 重新计算冻结的订单价格和基本止损保护范围。 */
  private static boolean withinOrderProtection(OrderV2 order, Price executablePrice) {
    if (order.orderType() == org.sectorbourse.contracts.execution.OrderType.MARKET) {
      return true;
    }
    if (order.orderType() == org.sectorbourse.contracts.execution.OrderType.LIMIT) {
      int comparison = executablePrice.compareTo(order.limitPrice().get());
      return order.side() == OrderSide.BUY ? comparison <= 0 : comparison >= 0;
    }
    Price trigger = order.triggerPrice().get();
    boolean triggered =
        order.side() == OrderSide.BUY
            ? executablePrice.compareTo(trigger) >= 0
            : executablePrice.compareTo(trigger) <= 0;
    if (!triggered) {
      return false;
    }
    long tolerance =
        FixedPointMath.mulDivHalfAway(
            trigger.raw(),
            order.protectionBps().get().minorUnits(),
            org.sectorbourse.contracts.market.RateBps.RATIO_DENOMINATOR);
    if (order.side() == OrderSide.BUY) {
      return executablePrice.raw() <= FixedPointMath.checkedAdd(trigger.raw(), tolerance);
    }
    long minimum = FixedPointMath.checkedSubtract(trigger.raw(), tolerance);
    return minimum <= 0L || executablePrice.raw() >= minimum;
  }

  /** 建立 FIFO 销售结果，包括准确的账面金额。 */
  private SellLots sellLots(
      OrderV2 order, CashFillExecutionCommandV1 command, FillProposalV1 proposal) {
    List<PositionLotV1> ordered =
        new ArrayList<PositionLotV1>(positionLots.lots(order.accountId()));
    Collections.sort(ordered, LOT_ORDER);
    long remaining = proposal.executableQuantity().units();
    Money carrying = Money.zero();
    List<PositionLotV1> consumedLots = new ArrayList<PositionLotV1>();
    List<PositionLotV1> result = new ArrayList<PositionLotV1>();
    for (PositionLotV1 lot : ordered) {
      if (remaining == 0L || !lot.instrumentId().equals(order.instrumentId())) {
        result.add(lot);
        continue;
      }
      long consumed = Math.min(remaining, lot.signedQuantity());
      remaining -= consumed;
      consumedLots.add(
          new PositionLotV1(
              lot.lotId(),
              lot.instrumentId(),
              consumed,
              lot.openedTick(),
              lot.costPerUnit(),
              lot.sourceFillId()));
      carrying =
          carrying.plus(
              Money.ofMinorUnits(Math.multiplyExact(lot.costPerUnit().minorUnits(), consumed)));
      long left = lot.signedQuantity() - consumed;
      if (left > 0L) {
        result.add(
            new PositionLotV1(
                lot.lotId(),
                lot.instrumentId(),
                left,
                lot.openedTick(),
                lot.costPerUnit(),
                lot.sourceFillId()));
      }
    }
    if (remaining != 0L) {
      throw new ArithmeticException("sell lot balance changed");
    }
    return new SellLots(
        Collections.unmodifiableList(result), Collections.unmodifiableList(consumedLots), carrying);
  }

  /** 从已承诺的批次中构建下一个买入批次列表。 */
  private List<PositionLotV1> appendBuyLot(
      OrderV2 order, CashFillExecutionCommandV1 command, FillProposalV1 proposal) {
    List<PositionLotV1> result = new ArrayList<PositionLotV1>(positionLots.lots(order.accountId()));
    result.add(
        new PositionLotV1(
            "lot-" + command.fillId(),
            order.instrumentId(),
            proposal.executableQuantity().units(),
            command.transactionTick(),
            Money.ofMinorUnits(proposal.fillPrice().raw()),
            command.fillId()));
    return Collections.unmodifiableList(result);
  }

  /** 构建一个订单/预订填充转换。 */
  private static FillTransition fillTransition(
      OrderV2 order,
      OrderStatus suspendedResume,
      ReservationV1 reservation,
      CashFillExecutionCommandV1 command,
      Quantity nextRemaining,
      boolean full) {
    OrderStatus finalStatus;
    OrderReasonCode fillReason;
    if (full) {
      finalStatus = OrderStatus.COMPLETED;
      fillReason = OrderReasonCode.COMPLETED;
    } else if (command.expireRemainder()) {
      finalStatus = OrderStatus.EXPIRED;
      fillReason = OrderReasonCode.DAY_EXPIRED;
    } else {
      finalStatus = OrderStatus.PARTIALLY_FILLED_CANCELLED;
      fillReason = OrderReasonCode.PARTIAL_CANCEL;
    }
    List<OrderV2> intermediates = new ArrayList<OrderV2>();
    OrderV2 transitionBase = order;
    if (order.status() == OrderStatus.SUSPENDED) {
      OrderStatus resume = suspendedResume == null ? OrderStatus.ACTIVE : suspendedResume;
      OrderReasonCode resumeReason =
          resume == OrderStatus.PENDING_TRIGGER
              ? OrderReasonCode.PENDING_TRIGGER
              : resume == OrderStatus.PENDING_PROTECTION
                  ? OrderReasonCode.PENDING_PROTECTION
                  : OrderReasonCode.ACCEPTED;
      transitionBase =
          transitionBase.transition(
              transitionBase.remainingQuantity(),
              resume,
              reservation.reservationId(),
              resumeReason);
      intermediates.add(transitionBase);
    }
    if (transitionBase.status() == OrderStatus.PENDING_TRIGGER
        || transitionBase.status() == OrderStatus.PENDING_PROTECTION) {
      OrderReasonCode priorReason =
          transitionBase.status() == OrderStatus.PENDING_TRIGGER
              ? OrderReasonCode.PENDING_TRIGGER
              : OrderReasonCode.PENDING_PROTECTION;
      transitionBase =
          transitionBase.transition(
              transitionBase.remainingQuantity(),
              OrderStatus.ACTIVE,
              reservation.reservationId(),
              priorReason);
      intermediates.add(transitionBase);
    }
    OrderV2 finalOrder =
        transitionBase.transition(
            nextRemaining, finalStatus, reservation.reservationId(), fillReason);
    ReservationV1 nextReservation =
        reservation.withState(full ? ReservationState.CONSUMED : ReservationState.RELEASED);
    return new FillTransition(finalOrder, intermediates, nextReservation, fillReason);
  }

  /** 在可选的活动转换事件之后附加填充事件。 */
  private static InMemoryCashOrderStore.State appendFillEvent(
      InMemoryCashOrderStore.State state,
      OrderV2 original,
      FillTransition transition,
      ReservationV1 reservation,
      CashFillExecutionCommandV1 command) {
    InMemoryCashOrderStore.State next = state;
    OrderStatus previousStatus = original.status();
    for (OrderV2 intermediate : transition.intermediateOrders) {
      next =
          next.withEvent(
              command.accountId(),
              event(
                  intermediate,
                  intermediate.version(),
                  previousStatus,
                  intermediate.status(),
                  command.transactionTick(),
                  command.fillId(),
                  Money.zero(),
                  null,
                  intermediate.reasonCode().orElse(OrderReasonCode.ACCEPTED),
                  command.fillId(),
                  command.executionSnapshotHash()));
      previousStatus = intermediate.status();
    }
    return next.withEvent(
        command.accountId(),
        event(
            transition.order,
            transition.order.version(),
            previousStatus,
            transition.order.status(),
            command.transactionTick(),
            command.fillId(),
            original.side() == OrderSide.BUY
                ? reservation.totalCashReservation().negated()
                : Money.zero(),
            command.fillId(),
            transition.fillReason,
            command.fillId(),
            command.executionSnapshotHash()));
  }

  /** 使用准确的 FIFO 账面金额构建平衡的现金交易过账。 */
  private static LedgerTransaction settlementTransaction(
      OrderV2 order,
      ReservationV1 reservation,
      CashFillExecutionCommandV1 command,
      Money notional,
      Money fee,
      SellLots sellLots) {
    List<LedgerPosting> postings = new ArrayList<LedgerPosting>();
    if (order.side() == OrderSide.BUY) {
      Money released = reservation.totalCashReservation().minus(notional).minus(fee);
      postings.add(
          new LedgerPosting(
              AccountCode.LONG_POSITION,
              notional,
              Money.zero(),
              order.instrumentId(),
              command.proposal().executableQuantity().units(),
              null,
              0,
              "trade.position"));
      if (fee.isPositive()) {
        postings.add(LedgerPosting.debit(AccountCode.FEE_EXPENSE, fee));
      }
      if (released.isPositive()) {
        postings.add(LedgerPosting.debit(AccountCode.CASH_FREE, released));
      }
      postings.add(
          LedgerPosting.credit(
              AccountCode.CASH_RESERVED_ORDER, reservation.totalCashReservation()));
    } else {
      Money carrying = Objects.requireNonNull(sellLots, "sellLots").carryingAmount;
      Money netCash = notional.minus(fee);
      if (netCash.isPositive()) {
        postings.add(LedgerPosting.debit(AccountCode.CASH_FREE, netCash));
      } else if (netCash.isNegative()) {
        postings.add(LedgerPosting.credit(AccountCode.CASH_FREE, netCash.negated()));
      }
      if (fee.isPositive()) {
        postings.add(LedgerPosting.debit(AccountCode.FEE_EXPENSE, fee));
      }
      int difference = notional.compareTo(carrying);
      if (difference < 0) {
        postings.add(LedgerPosting.debit(AccountCode.REALIZED_PNL, carrying.minus(notional)));
      }
      postings.add(
          new LedgerPosting(
              AccountCode.LONG_POSITION,
              Money.zero(),
              carrying,
              order.instrumentId(),
              command.proposal().executableQuantity().units(),
              null,
              0,
              "trade.position"));
      if (difference > 0) {
        postings.add(LedgerPosting.credit(AccountCode.REALIZED_PNL, notional.minus(carrying)));
      }
    }
    return new LedgerTransaction(
        command.transactionId(),
        order.accountId(),
        command.transactionIdempotencyKey(),
        command.transactionTick(),
        LedgerTransactionKind.TRADE_SETTLEMENT,
        LedgerStatus.COMMITTED,
        command.fillId(),
        "sector_bourse.fill/" + command.fillId(),
        postings);
  }

  /** 构建一个不可变的订单读取视图。 */
  private static OrderReadViewV1 readView(
      InMemoryCashOrderStore.State state, String accountId, String orderId) {
    OrderV2 order = state.order(accountId, orderId);
    return order == null
        ? null
        : new OrderReadViewV1(order, reservation(state, order), state.events(accountId, orderId));
  }

  /** 从不可变状态解析一项保留。 */
  private static ReservationV1 reservation(InMemoryCashOrderStore.State state, OrderV2 order) {
    return order == null || !order.reservationId().isPresent()
        ? null
        : state.reservation(order.reservationId().get());
  }

  /** 创建一个确定性事件。 */
  private static OrderEventV1 event(
      OrderV2 order,
      long eventSequence,
      OrderStatus fromStatus,
      OrderStatus toStatus,
      long tick,
      String attemptId,
      Money reservationDelta,
      String tradeId,
      OrderReasonCode reason,
      String correlationId,
      String snapshotHash) {
    return new OrderEventV1(
        order.orderId() + "-event-" + eventSequence,
        order.orderId(),
        eventSequence,
        fromStatus,
        toStatus,
        tick,
        attemptId,
        reservationDelta,
        tradeId,
        reason,
        correlationId,
        snapshotHash);
  }

  /** 创建一个有界确定性的独立于进程的标识符。 */
  private static String deterministicShortId(String kind, String... values) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      digest.update(kind.getBytes(StandardCharsets.US_ASCII));
      for (String value : values) {
        digest.update((byte) 0);
        digest.update(value.getBytes(StandardCharsets.UTF_8));
      }
      byte[] hash = digest.digest();
      StringBuilder result = new StringBuilder(kind.length() + 25);
      result.append(kind).append('-');
      for (int index = 0; index < 16; index++) {
        result.append(Character.forDigit((hash[index] >>> 4) & 0x0f, 16));
        result.append(Character.forDigit(hash[index] & 0x0f, 16));
      }
      return result.toString();
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  /** 将终端状态映射到重播兼容的命令状态。 */
  private static OrderCommandStatusV1 terminalStatus(OrderStatus status) {
    if (status == OrderStatus.EXPIRED) {
      return OrderCommandStatusV1.EXPIRED;
    }
    if (status == OrderStatus.CANCELLED || status == OrderStatus.PARTIALLY_FILLED_CANCELLED) {
      return OrderCommandStatusV1.CANCELLED;
    }
    return OrderCommandStatusV1.REPLAYED;
  }

  /** 创建一个需要恢复的填充结果。 */
  private static CashFillExecutionResultV1 recovery(OrderReasonCode reason, String evidence) {
    return new CashFillExecutionResultV1(
        CashFillExecutionStatusV1.RECOVERY_REQUIRED, null, reason, evidence);
  }

  /** 测试提交的事件是否保留准确的填充发布。 */
  private static boolean hasFillEvent(
      List<OrderEventV1> events, String fillId, OrderStatus resultingStatus) {
    for (OrderEventV1 event : events) {
      if (event.tradeId().isPresent()
          && event.tradeId().get().equals(fillId)
          && event.toStatus() == resultingStatus) {
        return true;
      }
    }
    return false;
  }

  /** 返回命令生成是否与持久所有者生成匹配。 */
  private boolean generationMatches(GenerationId generationId) {
    return currentGenerationId.equals(generationId);
  }

  /** 返回当前提交的账本版本。 */
  private long currentLedgerVersion(String accountId) {
    return ledger.currentVersion(accountId).value();
  }

  /** 解决一个统一的命令序列而不推进提交状态。 */
  private static long resolveGlobalSequence(
      InMemoryCashOrderStore.State state, long requestedGlobalSequence) {
    long next = state.peekGlobalSequence();
    return requestedGlobalSequence == 0L || requestedGlobalSequence == next ? next : -1L;
  }

  /** 需要一个精确的共享屏障。 */
  private void requireBarrier(String name, MutationBarrierV1 candidate) {
    if (candidate != mutationBarrier) {
      throw new IllegalArgumentException(name + " must use the exact cash-order aggregate barrier");
    }
  }

  /** 一项综合专业知识成果。 */
  private enum PublicationStatus {
    /** 所有所有者都做出了承诺，并且最终确定了账本候选者。 */
    COMMITTED,

    /** 发布在可见提交之前失败并被回滚。 */
    REJECTED,

    /** 即使在回滚之后，发布错误也需要恢复证据。 */
    RECOVERY_REQUIRED
  }

  /** 一项汇总的出版成果。 */
  private static final class PublicationOutcome {
    /** 结果类别。 */
    private final PublicationStatus status;

    /** 可选的恢复证据。 */
    private final String recoveryEvidence;

    /** 创造一种结果。 */
    private PublicationOutcome(PublicationStatus status) {
      this(status, null);
    }

    /** 使用可选的恢复证据创建一种结果。 */
    private PublicationOutcome(PublicationStatus status, String recoveryEvidence) {
      this.status = status;
      this.recoveryEvidence = recoveryEvidence;
    }

    /** 创造一个承诺的结果。 */
    private static PublicationOutcome committed() {
      return new PublicationOutcome(PublicationStatus.COMMITTED);
    }

    /** 创建结构化拒绝。 */
    private static PublicationOutcome rejected() {
      return new PublicationOutcome(PublicationStatus.REJECTED);
    }

    /** 创建恢复所需的结果。 */
    private static PublicationOutcome recoveryRequired(String evidence) {
      return new PublicationOutcome(PublicationStatus.RECOVERY_REQUIRED, evidence);
    }
  }

  /** 一种预先构建的非账本所有者发布回调。 */
  private final class CashOrderFillParticipant implements FillStagedCommitParticipantV1 {
    /** 发布前准确的已提交订单/批次状态。 */
    private final InMemoryCashOrderStore.State previousState;

    /** 发布后精确的预构建订单状态。 */
    private final InMemoryCashOrderStore.State nextState;

    /** 可选的预建批次候选者。 */
    private final PositionLotCandidate lotCandidate;

    /** 用于重放证据的精确填充命令。 */
    private final CashFillExecutionCommandV1 command;

    /** 成功或重播后返回准确的提交视图。 */
    private final OrderReadViewV1 committedView;

    /** 是否尝试发布批次。 */
    private boolean lotAttempted;

    /** 是否尝试发布订单。 */
    private boolean orderAttempted;

    /** 可选的回滚证据。 */
    private String recoveryEvidence;

    /** 创建一个完整的第 3 阶段填充参与者。 */
    private CashOrderFillParticipant(
        InMemoryCashOrderStore.State previousState,
        InMemoryCashOrderStore.State nextState,
        PositionLotCandidate lotCandidate,
        CashFillExecutionCommandV1 command) {
      this.previousState = previousState;
      this.nextState = nextState;
      this.lotCandidate = lotCandidate;
      this.command = command;
      this.committedView = readView(nextState, command.accountId(), command.orderId());
    }

    /** {@inheritDoc} */
    @Override
    public void publish() {
      checkFault(CashOrderPublicationFaultPointV1.AFTER_LEDGER_COMMIT);
      if (lotCandidate != null) {
        lotAttempted = true;
        positionLots.publishPrepared(lotCandidate);
        checkFault(CashOrderPublicationFaultPointV1.AFTER_LOTS_PUBLISH);
      }
      orderAttempted = true;
      store.publish(nextState);
      checkFault(CashOrderPublicationFaultPointV1.AFTER_ORDER_PUBLISH);
      checkFault(CashOrderPublicationFaultPointV1.BEFORE_FINALIZE);
    }

    /** {@inheritDoc} */
    @Override
    public void rollback() {
      boolean failed = false;
      if (orderAttempted) {
        try {
          store.publish(previousState);
          orderAttempted = false;
        } catch (RuntimeException exception) {
          failed = true;
        }
      }
      if (lotAttempted) {
        try {
          positionLots.rollbackPrepared(lotCandidate);
          lotAttempted = false;
        } catch (RuntimeException exception) {
          failed = true;
        }
      }
      if (failed) {
        recoveryEvidence = "order-lot-rollback";
      }
    }

    /** {@inheritDoc} */
    @Override
    public boolean matchesCommittedEvidence(FillStagedCommitContextV1 context) {
      InMemoryCashOrderStore.State current = store.snapshot();
      InMemoryCashOrderStore.StoredFill stored =
          current.fill(command.accountId(), command.transactionIdempotencyKey());
      if (stored == null
          || !stored.matches(command)
          || !stored.transaction().equals(context.ledgerTransaction())) {
        return false;
      }
      Optional<LedgerTransaction> committed =
          ledger.findCommittedTransaction(command.accountId(), command.transactionId());
      if (!committed.isPresent() || !committed.get().equals(context.ledgerTransaction())) {
        return false;
      }
      OrderReadViewV1 view = readView(current, command.accountId(), command.orderId());
      if (view == null
          || !view.reservation().isPresent()
          || view.reservation().get().state()
              != expectedFillReservationState(stored.resultingOrderStatus())
          || view.order().version() < stored.resultingOrderVersion()
          || !hasFillEvent(view.events(), command.fillId(), stored.resultingOrderStatus())) {
        return false;
      }
      long lotVersion = positionLots.committedVersion(command.accountId());
      return lotVersion >= stored.resultingLotVersion()
          && (lotVersion > stored.resultingLotVersion()
              || positionLots.lots(command.accountId()).equals(stored.resultingLots()));
    }

    /** 将一个提交的填充终端形状映射到其所需的保留状态。 */
    private ReservationState expectedFillReservationState(OrderStatus status) {
      return status == OrderStatus.COMPLETED
          ? ReservationState.CONSUMED
          : ReservationState.RELEASED;
    }

    /** {@inheritDoc} */
    @Override
    public Optional<String> recoveryEvidence() {
      return Optional.ofNullable(recoveryEvidence);
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return mutationBarrier;
    }

    /** 返回确切的提交成功或重播视图。 */
    private OrderReadViewV1 committedView() {
      return committedView;
    }
  }

  /** 一种预先构建的非账本所有者发布回调。 */
  private final class AtomicOwnerPublication implements LedgerAtomicPublicationV1 {
    /** 发布前准确承诺的订单所有者状态。 */
    private final InMemoryCashOrderStore.State previousState;

    /** 精确预先构建的下一个订单所有者状态。 */
    private final InMemoryCashOrderStore.State nextState;

    /** 可选的预建批次候选者。 */
    private final PositionLotCandidate lotCandidate;

    /** 是否尝试发布订单。 */
    private boolean orderPublicationAttempted;

    /** 创建一个发布回调。 */
    private AtomicOwnerPublication(
        InMemoryCashOrderStore.State previousState,
        InMemoryCashOrderStore.State nextState,
        PositionLotCandidate lotCandidate) {
      this.previousState = previousState;
      this.nextState = nextState;
      this.lotCandidate = lotCandidate;
    }

    /** {@inheritDoc} */
    @Override
    public void publish() {
      checkFault(CashOrderPublicationFaultPointV1.AFTER_LEDGER_COMMIT);
      if (lotCandidate != null) {
        positionLots.publishPrepared(lotCandidate);
        checkFault(CashOrderPublicationFaultPointV1.AFTER_LOTS_PUBLISH);
      }
      orderPublicationAttempted = true;
      store.publish(nextState);
      checkFault(CashOrderPublicationFaultPointV1.AFTER_ORDER_PUBLISH);
      checkFault(CashOrderPublicationFaultPointV1.BEFORE_FINALIZE);
    }

    /** {@inheritDoc} */
    @Override
    public void rollback() {
      RuntimeException failure = null;
      if (orderPublicationAttempted) {
        store.publish(previousState);
        orderPublicationAttempted = false;
      }
      if (lotCandidate != null) {
        try {
          positionLots.rollbackPrepared(lotCandidate);
        } catch (RuntimeException exception) {
          failure = exception;
        }
      }
      if (failure != null) {
        throw failure;
      }
    }

    /** 尝试每次回滚并将不确定的结果升级为需要恢复。 */
    private PublicationOutcome rollbackAndReport() {
      try {
        rollback();
        return PublicationOutcome.rejected();
      } catch (RuntimeException exception) {
        return PublicationOutcome.recoveryRequired("publication=rollback-failed");
      }
    }
  }

  /** 一种填充转换和事件序列。 */
  private static final class FillTransition {
    /** 最终订单状态。 */
    private final OrderV2 order;

    /** 有序的中间生命周期状态。 */
    private final List<OrderV2> intermediateOrders;

    /** 最终预订状态。 */
    private final ReservationV1 reservation;

    /** 最后填写原因。 */
    private final OrderReasonCode fillReason;

    /** 创建一个完整的过渡。 */
    private FillTransition(
        OrderV2 order,
        List<OrderV2> intermediateOrders,
        ReservationV1 reservation,
        OrderReasonCode fillReason) {
      this.order = order;
      this.intermediateOrders =
          Collections.unmodifiableList(new ArrayList<OrderV2>(intermediateOrders));
      this.reservation = reservation;
      this.fillReason = fillReason;
    }
  }

  /** 一份 FIFO 出售批次结果。 */
  private static final class SellLots {
    /** 剩余承诺地段。 */
    private final List<PositionLotV1> nextLots;

    /** 确切的 FIFO 消耗部分。 */
    private final List<PositionLotV1> consumedLots;

    /** 准确消耗的账面金额。 */
    private final Money carryingAmount;

    /** 创建一个销售结果。 */
    private SellLots(
        List<PositionLotV1> nextLots, List<PositionLotV1> consumedLots, Money carryingAmount) {
      this.nextLots = nextLots;
      this.consumedLots = consumedLots;
      this.carryingAmount = carryingAmount;
    }
  }

  /** 可按枚举 FIFO 批量比较器进行序列化。 */
  private enum LotComparator implements Comparator<PositionLotV1> {
    /** 共享无状态比较器。 */
    INSTANCE;

    /** {@inheritDoc} */
    @Override
    public int compare(PositionLotV1 left, PositionLotV1 right) {
      int compared = Long.compare(left.openedTick(), right.openedTick());
      return compared != 0 ? compared : left.lotId().compareTo(right.lotId());
    }
  }
}
