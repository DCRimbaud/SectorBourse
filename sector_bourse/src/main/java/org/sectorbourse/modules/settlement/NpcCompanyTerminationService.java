/*
 * 职责：编排 NPC 公司终止的资格检查、报价/价格、执行批次、成交、账本和生命周期提交。
 * 事务：任一 owner 发布失败时按逆序恢复 prepared 资源，不得发布半结算或保留孤儿预占。
 */

package org.sectorbourse.modules.settlement;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.account.CashAccountEvidenceStatusV1;
import org.sectorbourse.contracts.account.CashAccountReadModelPort;
import org.sectorbourse.contracts.account.CashAccountSnapshotV1;
import org.sectorbourse.contracts.account.CommittedMarkPricePort;
import org.sectorbourse.contracts.account.CommittedMarketClockV1;
import org.sectorbourse.contracts.account.MarkPriceQuoteV1;
import org.sectorbourse.contracts.account.PositionLotPayloadHashVerifier;
import org.sectorbourse.contracts.account.PositionLotStorePort;
import org.sectorbourse.contracts.account.PositionLotStorePort.PositionLotCandidate;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerAtomicCommitResultV1;
import org.sectorbourse.contracts.ledger.LedgerAtomicCommitStatusV1;
import org.sectorbourse.contracts.ledger.LedgerAtomicPublicationV1;
import org.sectorbourse.contracts.ledger.LedgerAtomicStagingPort;
import org.sectorbourse.contracts.ledger.LedgerAtomicTransactionRequestV1;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceHistoryPort;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceHistoryStatusV1;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceHistoryV1;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceSnapshotV1;
import org.sectorbourse.contracts.settlement.CompanyTerminationEventV1;
import org.sectorbourse.contracts.settlement.NpcCompanyTerminationPortV1;
import org.sectorbourse.contracts.settlement.SettlementCashflowV1;
import org.sectorbourse.contracts.settlement.SettlementHashV1;
import org.sectorbourse.contracts.settlement.TerminationAuthorityReceiptV1;
import org.sectorbourse.contracts.settlement.TerminationCompanyLifecyclePort;
import org.sectorbourse.contracts.settlement.TerminationCompanyLifecyclePort.TerminationCompanySettlementCandidate;
import org.sectorbourse.contracts.settlement.TerminationEvidencePort;
import org.sectorbourse.contracts.settlement.TerminationExecutionBatchStatusV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionBatchV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanRefV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanRequestV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanResultV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanStatusV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionQueueV1;
import org.sectorbourse.contracts.settlement.TerminationGlobalPositionEvidencePort;
import org.sectorbourse.contracts.settlement.TerminationKindV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuotePort;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteStatusV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteV1;
import org.sectorbourse.contracts.settlement.TerminationMedianRuleV1;
import org.sectorbourse.contracts.settlement.TerminationOrderGuardPort;
import org.sectorbourse.contracts.settlement.TerminationPriceFallbackV1;
import org.sectorbourse.contracts.settlement.TerminationPriceReasonCodeV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordResultV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRequestV1;
import org.sectorbourse.contracts.settlement.TerminationPriceSampleStatusV1;
import org.sectorbourse.contracts.settlement.TerminationPriceSampleV1;
import org.sectorbourse.contracts.settlement.TerminationPriceStatusV1;
import org.sectorbourse.contracts.settlement.TerminationQueueStatusV1;
import org.sectorbourse.contracts.settlement.TerminationReferenceBasisV1;
import org.sectorbourse.contracts.settlement.TerminationReferencePricePolicyV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementCommandV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementReasonCodeV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementStatusV1;
import org.sectorbourse.contracts.settlement.TerminationStoreSnapshotV1;
import org.sectorbourse.contracts.settlement.TerminationValueKindV1;

/**
 * 确定性NPC公司普通退市现金结算服务。
 *
 * <p>该服务拥有仅附加的价格记录、不可变的计划、每个帐户的队列和批次， 和结算现金流量。账本、持仓手数、执行进度以及最终公司 生命周期转换通过 {@link
 * LedgerAtomicStagingPort#executeAtomically} 发布 精确共享突变屏障下的回调。该服务永远不会将最后一个刻度读取为 终止价格。
 */
public final class NpcCompanyTerminationService implements NpcCompanyTerminationPortV1 {
  private static final int CASHFLOW_VERSION = 1;
  private static final RatePpm EQUAL_SAMPLE_WEIGHT = RatePpm.ofUnitInterval(100000L);

  private static final Comparator<PositionLotV1> FIFO_ORDER =
      new Comparator<PositionLotV1>() {
        @Override
        public int compare(PositionLotV1 left, PositionLotV1 right) {
          int tickComparison = Long.compare(left.openedTick(), right.openedTick());
          if (tickComparison != 0) {
            return tickComparison;
          }
          int lotComparison = left.lotId().compareTo(right.lotId());
          return lotComparison != 0
              ? lotComparison
              : left.sourceFillId().compareTo(right.sourceFillId());
        }
      };

  private final MutationBarrierV1 mutationBarrier;
  private final GenerationId generationId;
  private final TerminationCompanyLifecyclePort companies;
  private final TerminationEvidencePort evidence;
  private final CommittedClosingPriceHistoryPort priceHistory;
  private final CommittedMarkPricePort marks;
  private final PositionLotStorePort positionLots;
  private final CashAccountReadModelPort cashAccounts;
  private final TerminationGlobalPositionEvidencePort globalPositions;
  private final TerminationOrderGuardPort orders;
  private final LedgerAtomicStagingPort ledger;
  private final TerminationLiquidityQuotePort liquidityQuotes;
  private final SettlementFaultInjectorV1 faultInjector;
  private final InMemoryTerminationStore store;

  /**
   * 在明确共享的生产端口上创建一项结算服务。
   *
   * @param mutationBarrier 精确聚合屏障
   * @param generationId 当前固定保存生成
   * @param companies 公司生命周期所有者
   * @param evidence 提交终止事件源
   * @param priceHistory 承诺官方关闭历史来源
   * @param marks 致力于清洁标记和市场时钟源
   * @param positionLots 承诺持仓所有者
   * @param cashAccounts 承诺现金账户读取模型
   * @param globalPositions 承诺全公司的立场证据
   * @param orders 承诺现金订单生命周期所有者
   * @param ledger 原子账本所有者
   * @param liquidityQuotes 承诺终止流动性报价所有者
   * @throws NullPointerException 如果参数是 {@code null}
   * @throws IllegalArgumentException 如果端口使用另一个屏障
   */
  public NpcCompanyTerminationService(
      MutationBarrierV1 mutationBarrier,
      GenerationId generationId,
      TerminationCompanyLifecyclePort companies,
      TerminationEvidencePort evidence,
      CommittedClosingPriceHistoryPort priceHistory,
      CommittedMarkPricePort marks,
      PositionLotStorePort positionLots,
      CashAccountReadModelPort cashAccounts,
      TerminationGlobalPositionEvidencePort globalPositions,
      TerminationOrderGuardPort orders,
      LedgerAtomicStagingPort ledger,
      TerminationLiquidityQuotePort liquidityQuotes) {
    this(
        mutationBarrier,
        generationId,
        companies,
        evidence,
        priceHistory,
        marks,
        positionLots,
        cashAccounts,
        globalPositions,
        orders,
        ledger,
        liquidityQuotes,
        null,
        null);
  }

  /** 使用可选的包专用测试故障挂钩创建一项服务。 */
  NpcCompanyTerminationService(
      MutationBarrierV1 mutationBarrier,
      GenerationId generationId,
      TerminationCompanyLifecyclePort companies,
      TerminationEvidencePort evidence,
      CommittedClosingPriceHistoryPort priceHistory,
      CommittedMarkPricePort marks,
      PositionLotStorePort positionLots,
      CashAccountReadModelPort cashAccounts,
      TerminationGlobalPositionEvidencePort globalPositions,
      TerminationOrderGuardPort orders,
      LedgerAtomicStagingPort ledger,
      TerminationLiquidityQuotePort liquidityQuotes,
      SettlementFaultInjectorV1 faultInjector) {
    this(
        mutationBarrier,
        generationId,
        companies,
        evidence,
        priceHistory,
        marks,
        positionLots,
        cashAccounts,
        globalPositions,
        orders,
        ledger,
        liquidityQuotes,
        faultInjector,
        null);
  }

  /** 使用可选的预先存在的存储创建一项服务，用于重新启动式测试。 */
  private NpcCompanyTerminationService(
      MutationBarrierV1 mutationBarrier,
      GenerationId generationId,
      TerminationCompanyLifecyclePort companies,
      TerminationEvidencePort evidence,
      CommittedClosingPriceHistoryPort priceHistory,
      CommittedMarkPricePort marks,
      PositionLotStorePort positionLots,
      CashAccountReadModelPort cashAccounts,
      TerminationGlobalPositionEvidencePort globalPositions,
      TerminationOrderGuardPort orders,
      LedgerAtomicStagingPort ledger,
      TerminationLiquidityQuotePort liquidityQuotes,
      SettlementFaultInjectorV1 faultInjector,
      InMemoryTerminationStore suppliedStore) {
    this.mutationBarrier = Objects.requireNonNull(mutationBarrier, "mutationBarrier");
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.companies = Objects.requireNonNull(companies, "companies");
    this.evidence = Objects.requireNonNull(evidence, "evidence");
    this.priceHistory = Objects.requireNonNull(priceHistory, "priceHistory");
    this.marks = Objects.requireNonNull(marks, "marks");
    this.positionLots = Objects.requireNonNull(positionLots, "positionLots");
    this.cashAccounts = Objects.requireNonNull(cashAccounts, "cashAccounts");
    this.globalPositions = Objects.requireNonNull(globalPositions, "globalPositions");
    this.orders = Objects.requireNonNull(orders, "orders");
    this.ledger = Objects.requireNonNull(ledger, "ledger");
    this.liquidityQuotes = Objects.requireNonNull(liquidityQuotes, "liquidityQuotes");
    this.faultInjector = faultInjector;
    requireBarrier("companies", companies.mutationBarrier());
    requireBarrier("evidence", evidence.mutationBarrier());
    requireBarrier("priceHistory", priceHistory.mutationBarrier());
    requireBarrier("marks", marks.mutationBarrier());
    requireBarrier("positionLots", positionLots.mutationBarrier());
    requireBarrier("cashAccounts", cashAccounts.mutationBarrier());
    requireBarrier("globalPositions", globalPositions.mutationBarrier());
    requireBarrier("orders", orders.mutationBarrier());
    requireBarrier("ledger", ledger.mutationBarrier());
    requireBarrier("liquidityQuotes", liquidityQuotes.mutationBarrier());
    this.store =
        suppliedStore == null ? new InMemoryTerminationStore(mutationBarrier) : suppliedStore;
  }

  /** 在同一内存中提交的所有者上创建一个新的服务外观以进行重放测试。 */
  NpcCompanyTerminationService restartForTest() {
    return new NpcCompanyTerminationService(
        mutationBarrier,
        generationId,
        companies,
        evidence,
        priceHistory,
        marks,
        positionLots,
        cashAccounts,
        globalPositions,
        orders,
        ledger,
        liquidityQuotes,
        faultInjector,
        store);
  }

  /**
   * 捕获所有终止记录、计划、队列、批次和现金流。
   *
   * @return 不可变的完整终止存储快照
   */
  public TerminationStoreSnapshotV1 captureSnapshot() {
    return store.captureSnapshot();
  }

  /**
   * 使用提供的提交报价捕获所有终止状态。
   *
   * @param quotes 承诺终止流动性报价
   * @return 不可变的完整终止存储快照
   */
  public TerminationStoreSnapshotV1 captureSnapshot(
      java.util.List<TerminationLiquidityQuoteV1> quotes) {
    return store.captureSnapshot(quotes);
  }

  /**
   * 从完整的存储快照恢复一项终止服务。
   *
   * @param mutationBarrier 精确聚合屏障
   * @param generationId 当前保存生成
   * @param companies 生命周期所有者
   * @param evidence 提交终止证据
   * @param priceHistory 提交了正式关闭历史记录
   * @param marks 致力于清洁标记和市场时钟源
   * @param positionLots 承诺持仓所有者
   * @param cashAccounts 承诺现金账户读取模型
   * @param globalPositions 承诺全公司的立场证据
   * @param orders 承诺现金订单警卫
   * @param ledger 原子账本所有者
   * @param liquidityQuotes 承诺终止流动性报价来源
   * @param snapshot 完整的终端存储快照
   * @return 恢复服务
   */
  public static NpcCompanyTerminationService restore(
      MutationBarrierV1 mutationBarrier,
      GenerationId generationId,
      TerminationCompanyLifecyclePort companies,
      TerminationEvidencePort evidence,
      CommittedClosingPriceHistoryPort priceHistory,
      CommittedMarkPricePort marks,
      PositionLotStorePort positionLots,
      CashAccountReadModelPort cashAccounts,
      TerminationGlobalPositionEvidencePort globalPositions,
      TerminationOrderGuardPort orders,
      LedgerAtomicStagingPort ledger,
      TerminationLiquidityQuotePort liquidityQuotes,
      TerminationStoreSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    InMemoryTerminationStore restoredStore =
        InMemoryTerminationStore.restoreSnapshot(mutationBarrier, snapshot);
    return new NpcCompanyTerminationService(
        mutationBarrier,
        generationId,
        companies,
        evidence,
        priceHistory,
        marks,
        positionLots,
        cashAccounts,
        globalPositions,
        orders,
        ledger,
        liquidityQuotes,
        null,
        restoredStore);
  }

  /** {@inheritDoc} */
  @Override
  public TerminationPriceRecordResultV1 evaluatePrice(
      TerminationPriceRequestV1 request, TerminationReferencePricePolicyV1 policy) {
    if (request == null || policy == null) {
      return TerminationPriceRecordResultV1.rejected(TerminationPriceReasonCodeV1.INVALID_REQUEST);
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      Optional<CompanyTerminationEventV1> foundEvent =
          evidence.terminationEvent(request.terminationEventId());
      if (!foundEvent.isPresent()) {
        return TerminationPriceRecordResultV1.rejected(
            TerminationPriceReasonCodeV1.INVALID_REQUEST);
      }
      CompanyTerminationEventV1 event = foundEvent.get();
      if (!SettlementHashV1.recomputeEventHash(event).equals(event.eventHash())
          || !event.instrumentId().equals(request.instrumentId())
          || event.kind() != TerminationKindV1.STOCK_DELIST
          || event.gameDay() > request.gameDay()) {
        return TerminationPriceRecordResultV1.rejected(
            SettlementHashV1.recomputeEventHash(event).equals(event.eventHash())
                ? TerminationPriceReasonCodeV1.INVALID_REQUEST
                : TerminationPriceReasonCodeV1.HASH_MISMATCH);
      }
      if (request.collectionEndGameDay() - request.gameDay() > policy.maxDeferredCollectionDays()) {
        return TerminationPriceRecordResultV1.rejected(
            TerminationPriceReasonCodeV1.INVALID_REQUEST);
      }
      CommittedClosingPriceHistoryV1 history =
          priceHistory.history(
              request.instrumentId(), request.collectionEndGameDay(), policy.targetWindowDays());
      if (!history.instrumentId().equals(request.instrumentId())
          || history.throughGameDay() != request.collectionEndGameDay()
          || !SettlementHashV1.recomputeClosingPriceHistoryHash(history)
              .equals(history.historyHash())) {
        return TerminationPriceRecordResultV1.rejected(TerminationPriceReasonCodeV1.HASH_MISMATCH);
      }
      List<TerminationPriceSampleV1> selected = selectSamples(history, policy);
      TerminationPriceReasonCodeV1 deferralReason =
          deferralReason(history, selected, request, policy);
      TerminationPriceStatusV1 status =
          deferralReason == null
              ? TerminationPriceStatusV1.CERTIFIED
              : TerminationPriceStatusV1.DEFERRED;
      Price median = status == TerminationPriceStatusV1.CERTIFIED ? median(selected, policy) : null;
      TerminationReferenceBasisV1 basis =
          status == TerminationPriceStatusV1.CERTIFIED
              ? referenceBasis(selected, request.gameDay())
              : null;
      String sampleWindowHash =
          SettlementHashV1.recomputeSampleWindowHash(
              selected, request.collectionEndGameDay(), policy);
      String seriesId =
          SettlementHashV1.derivedId("termination-price-series", seriesInput(request, policy));
      String exactCandidateKey =
          SettlementHashV1.recomputeExactCandidateKey(
              seriesId,
              request.collectionEndGameDay(),
              sampleWindowHash,
              policy.policyHash(),
              policy.policyVersion(),
              policy.algorithmVersion());
      Optional<TerminationPriceRecordV1> existing = store.priceRecordByCandidate(exactCandidateKey);
      if (existing.isPresent()) {
        TerminationPriceRecordV1 record = existing.get();
        if (!SettlementHashV1.recomputePriceRecordHash(record).equals(record.recordHash())) {
          return TerminationPriceRecordResultV1.conflict(
              TerminationPriceReasonCodeV1.HASH_MISMATCH);
        }
        return TerminationPriceRecordResultV1.existing(record, exactCandidateKey);
      }
      Optional<TerminationPriceRecordV1> head = store.priceRecordHead(seriesId);
      int recordVersion = head.isPresent() ? head.get().recordVersion() + 1 : 1;
      String idempotencyKey = seriesId + "|v" + recordVersion;
      String recordId = SettlementHashV1.derivedId("termination-price-record", idempotencyKey);
      TerminationPriceRecordV1 record =
          new TerminationPriceRecordV1(
              seriesId,
              recordVersion,
              recordId,
              idempotencyKey,
              request.instrumentId(),
              request.terminationEventId(),
              TerminationKindV1.STOCK_DELIST,
              TerminationValueKindV1.OFFICIAL_CLOSE,
              request.gameDay(),
              request.collectionEndGameDay(),
              policy.targetWindowDays(),
              policy.minimumCertifiedDays(),
              policy.maxLatestSnapshotAgeDays(),
              policy.maxDeferredCollectionDays(),
              policy.priceQuantum(),
              policy.policyId(),
              policy.policyVersion(),
              policy.policyHash(),
              policy.algorithmVersion(),
              policy.medianRule(),
              selected,
              sampleWindowHash,
              median,
              basis,
              request.recordStateGeneration(),
              status,
              status == TerminationPriceStatusV1.CERTIFIED
                  ? TerminationPriceReasonCodeV1.CERTIFIED
                  : deferralReason,
              head.isPresent() ? head.get().recordId() : null,
              request.createdTick(),
              status == TerminationPriceStatusV1.CERTIFIED ? request.createdTick() : -1L);
      InMemoryTerminationStore.PriceCandidate candidate =
          store.preparePriceRecord(record, exactCandidateKey);
      store.publishPrepared(candidate);
      return status == TerminationPriceStatusV1.CERTIFIED
          ? TerminationPriceRecordResultV1.created(record, exactCandidateKey)
          : TerminationPriceRecordResultV1.deferred(record, exactCandidateKey);
    } catch (ArithmeticException overflow) {
      return TerminationPriceRecordResultV1.rejected(TerminationPriceReasonCodeV1.INVALID_REQUEST);
    } catch (RuntimeException conflict) {
      return TerminationPriceRecordResultV1.conflict(TerminationPriceReasonCodeV1.CONFLICT);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public TerminationExecutionPlanResultV1 issuePlan(TerminationExecutionPlanRequestV1 request) {
    if (request == null) {
      return TerminationExecutionPlanResultV1.rejected();
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      Optional<TerminationPriceRecordV1> foundRecord = store.priceRecord(request.priceRecordId());
      if (!foundRecord.isPresent()
          || foundRecord.get().status() != TerminationPriceStatusV1.CERTIFIED
          || !SettlementHashV1.recomputePriceRecordHash(foundRecord.get())
              .equals(foundRecord.get().recordHash())) {
        return TerminationExecutionPlanResultV1.rejected();
      }
      TerminationPriceRecordV1 record = foundRecord.get();
      Optional<CompanyTerminationEventV1> foundEvent =
          evidence.terminationEvent(request.terminationEventId());
      if (!foundEvent.isPresent()
          || !foundEvent.get().eventId().equals(record.terminationEventId())
          || !foundEvent.get().instrumentId().equals(record.instrumentId())
          || !SettlementHashV1.recomputeEventHash(foundEvent.get())
              .equals(foundEvent.get().eventHash())
          || !request.feePolicy().feePolicyHash().equals(foundEvent.get().feePolicyHash())
          || !request.feePolicy().fixedFee().equals(foundEvent.get().terminationFee())) {
        return TerminationExecutionPlanResultV1.rejected();
      }
      String planId =
          SettlementHashV1.derivedId(
              "termination-execution-plan",
              request.terminationEventId()
                  + "|"
                  + record.recordId()
                  + "|"
                  + request.planPolicyVersion());
      TerminationExecutionPlanV1 candidate =
          new TerminationExecutionPlanV1(
              planId,
              planId,
              request.planPolicyVersion(),
              record,
              request.feePolicy(),
              request.budgetPolicyId(),
              request.budgetPolicyVersion(),
              request.budgetPolicyHash(),
              request.issuedTick(),
              request.stateGeneration());
      Optional<TerminationExecutionPlanV1> existing = store.plan(planId);
      if (existing.isPresent()) {
        TerminationExecutionPlanV1 plan = existing.get();
        if (plan.planHash().equals(candidate.planHash())) {
          return TerminationExecutionPlanResultV1.existing(plan, record);
        }
        return TerminationExecutionPlanResultV1.conflict();
      }
      InMemoryTerminationStore.PlanCandidate prepared = store.preparePlan(candidate);
      store.publishPrepared(prepared);
      return TerminationExecutionPlanResultV1.created(candidate, record);
    } catch (RuntimeException failure) {
      return TerminationExecutionPlanResultV1.rejected();
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public TerminationSettlementResultV1 settle(TerminationSettlementCommandV1 command) {
    if (command == null) {
      return TerminationSettlementResultV1.rejected(
          TerminationSettlementReasonCodeV1.INVALID_COMMAND);
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      Optional<TerminationSettlementResultV1> existing = store.settlement(command.idempotencyKey());
      if (existing.isPresent()) {
        Optional<TerminationSettlementCommandV1> storedCommand =
            store.settlementCommand(command.idempotencyKey());
        if (!storedCommand.isPresent() || !storedCommand.get().equals(command)) {
          return TerminationSettlementResultV1.conflict();
        }
        return replay(command, existing.get());
      }
      Optional<TerminationSettlementCommandV1> commandOnly =
          store.settlementCommand(command.idempotencyKey());
      if (commandOnly.isPresent()) {
        return TerminationSettlementResultV1.recoveryRequired("settlement=command-without-result");
      }
      if (!SettlementHashV1.recomputeSettlementCommandHash(command).equals(command.commandHash())) {
        return TerminationSettlementResultV1.rejected(
            TerminationSettlementReasonCodeV1.INVALID_COMMAND);
      }
      if (!command.expectedGenerationId().equals(generationId)) {
        return TerminationSettlementResultV1.rejected(
            TerminationSettlementReasonCodeV1.STALE_GENERATION);
      }
      Optional<CompanyLifecycleStateV1> foundCompany = companies.find(command.companyId());
      if (!foundCompany.isPresent()) {
        return TerminationSettlementResultV1.rejected(
            TerminationSettlementReasonCodeV1.COMPANY_UNAVAILABLE);
      }
      CompanyLifecycleStateV1 company = foundCompany.get();
      if (company.instrumentLifecycle() != InstrumentLifecycle.DELIST_PENDING || company.listed()) {
        return TerminationSettlementResultV1.rejected(
            TerminationSettlementReasonCodeV1.ILLEGAL_LIFECYCLE);
      }
      if (!company.stateHash().equals(command.expectedCompanyStateHash())) {
        return TerminationSettlementResultV1.rejected(
            TerminationSettlementReasonCodeV1.COMPANY_STATE_MISMATCH);
      }
      Optional<TerminationExecutionPlanV1> foundPlan = store.plan(command.planId());
      if (!foundPlan.isPresent()) {
        return TerminationSettlementResultV1.rejected(
            TerminationSettlementReasonCodeV1.PLAN_UNAVAILABLE);
      }
      TerminationExecutionPlanV1 plan = foundPlan.get();
      if (plan.status() != TerminationExecutionPlanStatusV1.ISSUED
          || !SettlementHashV1.recomputeExecutionPlanHash(plan).equals(plan.planHash())) {
        return TerminationSettlementResultV1.rejected(
            TerminationSettlementReasonCodeV1.PLAN_NOT_ISSUED);
      }
      Optional<TerminationPriceRecordV1> foundRecord =
          store.priceRecord(plan.terminationPriceRecordId());
      if (!foundRecord.isPresent()
          || foundRecord.get().status() != TerminationPriceStatusV1.CERTIFIED
          || !SettlementHashV1.recomputePriceRecordHash(foundRecord.get())
              .equals(foundRecord.get().recordHash())
          || !plan.recordHash().equals(foundRecord.get().recordHash())
          || !plan.terminationEventId().equals(foundRecord.get().terminationEventId())
          || !plan.instrumentId().equals(foundRecord.get().instrumentId())) {
        return TerminationSettlementResultV1.rejected(
            TerminationSettlementReasonCodeV1.PRICE_RECORD_MISMATCH);
      }
      TerminationPriceRecordV1 record = foundRecord.get();
      Optional<CompanyTerminationEventV1> foundEvent =
          evidence.terminationEvent(plan.terminationEventId());
      if (!foundEvent.isPresent()) {
        return TerminationSettlementResultV1.rejected(
            TerminationSettlementReasonCodeV1.TERMINATION_EVENT_UNAVAILABLE);
      }
      CompanyTerminationEventV1 event = foundEvent.get();
      if (!event.companyId().equals(command.companyId())
          || !event.instrumentId().equals(plan.instrumentId())
          || !event.eventId().equals(plan.terminationEventId())
          || !SettlementHashV1.recomputeEventHash(event).equals(event.eventHash())) {
        return TerminationSettlementResultV1.rejected(
            TerminationSettlementReasonCodeV1.TERMINATION_EVENT_MISMATCH);
      }
      Optional<TerminationLiquidityQuoteV1> foundQuote = liquidityQuotes.quote(command.quoteId());
      if (!foundQuote.isPresent()) {
        return TerminationSettlementResultV1.rejected(
            TerminationSettlementReasonCodeV1.TERMINATION_QUOTE_MISMATCH);
      }
      TerminationLiquidityQuoteV1 quote = foundQuote.get();
      if (!SettlementHashV1.recomputeLiquidityQuoteHash(quote).equals(quote.quoteHash())
          || !command.quoteHash().equals(quote.quoteHash())
          || !quote.planId().equals(plan.planId())
          || !quote.planHash().equals(plan.planHash())
          || !quote.accountId().equals(command.accountId())
          || !quote.instrumentId().equals(command.instrumentId())
          || !quote.terminationEventId().equals(event.eventId())
          || !quote.terminationEventHash().equals(event.eventHash())
          || !quote.terminationPriceRecordId().equals(record.recordId())
          || !quote.recordSeriesId().equals(record.recordSeriesId())
          || quote.recordVersion() != record.recordVersion()
          || !quote.recordHash().equals(record.recordHash())
          || quote.gameDay() != record.gameDay()
          || quote.collectionEndGameDay() != record.collectionEndGameDay()
          || !quote.sampleWindowHash().equals(record.sampleWindowHash())
          || quote.recordStateGeneration() != record.stateGeneration()
          || !quote.feePolicyHash().equals(plan.feePolicyHash())
          || quote.feePolicyVersion() != plan.feePolicyVersion()
          || quote.settlementFeeRate().ppm() != plan.settlementFeeRate().ppm()
          || !quote.fixedFee().equals(plan.fixedFee())
          || quote.explicitTerminationHaircut().minorUnits()
              != plan.explicitTerminationHaircut().minorUnits()
          || quote.settlementMode() != plan.settlementMode()
          || quote.budgetPolicyVersion() != plan.settlementQueuePolicyVersion()
          || !quote.budgetPolicyHash().equals(plan.settlementBudgetPolicyHash())) {
        return TerminationSettlementResultV1.rejected(
            TerminationSettlementReasonCodeV1.TERMINATION_QUOTE_MISMATCH);
      }
      Optional<CommittedMarketClockV1> foundClock = marks.clock();
      if (!foundClock.isPresent()
          || !foundClock.get().marketEvidenceHash().equals(command.expectedMarketEvidenceHash())
          || !foundClock.get().marketEvidenceHash().equals(quote.marketEvidenceHash())) {
        return TerminationSettlementResultV1.rejected(
            TerminationSettlementReasonCodeV1.STALE_MARKET_CLOCK);
      }
      CommittedMarketClockV1 clock = foundClock.get();
      if (!quote.usableAt(clock.tick())
          || quote.status() != TerminationLiquidityQuoteStatusV1.CERTIFIED
          || quote.stateGeneration() != command.stateGeneration()) {
        return TerminationSettlementResultV1.rejected(
            TerminationSettlementReasonCodeV1.STALE_TERMINATION_QUOTE);
      }
      if (command.settlementGameDay() != clock.dayId()
          || quote.settlementGameDay() != command.settlementGameDay()
          || command.settlementGameDay() < event.gameDay()
          || command.settlementGameDay() < plan.gameDay()) {
        return TerminationSettlementResultV1.rejected(
            TerminationSettlementReasonCodeV1.SETTLEMENT_DAY_MISMATCH);
      }
      Optional<MarkPriceQuoteV1> foundMark = marks.mark(plan.instrumentId());
      if (!foundMark.isPresent()
          || !clock.markQuoteHashesByInstrument().containsKey(plan.instrumentId())
          || !clock
              .markQuoteHashesByInstrument()
              .get(plan.instrumentId())
              .equals(foundMark.get().markQuoteHash())
          || foundMark.get().snapshotStateVersion() != command.stateGeneration()) {
        return TerminationSettlementResultV1.rejected(
            TerminationSettlementReasonCodeV1.STALE_MARKET_CLOCK);
      }
      if (hasActiveOrder(command.accountId(), plan.instrumentId())) {
        return TerminationSettlementResultV1.rejected(
            TerminationSettlementReasonCodeV1.ACTIVE_ORDERS);
      }
      return settleLocked(command, plan, quote, record, event, clock, company);
    } catch (ArithmeticException overflow) {
      return TerminationSettlementResultV1.rejected(TerminationSettlementReasonCodeV1.OVERFLOW);
    } catch (RuntimeException failure) {
      return TerminationSettlementResultV1.rejected(
          TerminationSettlementReasonCodeV1.INVALID_COMMAND);
    } finally {
      lease.close();
    }
  }

  /**
   * 使用已提交的 Rust authority 回执发布 Java 终止审计状态。
   *
   * <p>该方法不读取 Java 持仓决定账户数量，也不写 Java 账本或持仓。它只把 Rust 已提交的交易、数量、现金瀑布和持仓前后证据映射到现有 queue/batch/cashflow
   * 审计模型，并在同一屏障内发布 termination store 与公司生命周期。Rust 已经提交而 Java 发布失败时返回 {@code
   * RECOVERY_REQUIRED}，调用方必须使用原幂等键重试。
   *
   * @param command 已冻结的终止命令
   * @param receipt Rust 权威终止回执
   * @return 已应用、重放或需要恢复的审计结果
   */
  public TerminationSettlementResultV1 settleFromAuthorityReceipt(
      TerminationSettlementCommandV1 command, TerminationAuthorityReceiptV1 receipt) {
    if (command == null || receipt == null) {
      return TerminationSettlementResultV1.rejected(
          TerminationSettlementReasonCodeV1.INVALID_COMMAND);
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      if (!SettlementHashV1.recomputeSettlementCommandHash(command).equals(command.commandHash())) {
        return TerminationSettlementResultV1.rejected(
            TerminationSettlementReasonCodeV1.INVALID_COMMAND);
      }
      Optional<TerminationSettlementResultV1> existing = store.settlement(command.idempotencyKey());
      if (existing.isPresent()) {
        return replayAuthorityReceipt(command, receipt, existing.get());
      }
      if (store.settlementCommand(command.idempotencyKey()).isPresent()) {
        return TerminationSettlementResultV1.recoveryRequired("settlement=command-without-result");
      }
      if (!command.expectedGenerationId().equals(generationId)) {
        return TerminationSettlementResultV1.rejected(
            TerminationSettlementReasonCodeV1.STALE_GENERATION);
      }
      validateAuthorityReceiptBoundary(command, receipt);
      AuthorityPublication publication = buildAuthorityPublication(command, receipt);
      InMemoryTerminationStore.SettlementCandidate storeCandidate =
          store.prepareSettlement(
              command,
              publication.result(),
              publication.queue(),
              publication.batch(),
              publication.cashflow());
      TerminationCompanySettlementCandidate companyCandidate = publication.companyCandidate();
      try {
        store.publishPrepared(storeCandidate);
        if (companyCandidate != null) {
          companies.publishPrepared(companyCandidate);
        }
        if (!authorityPublicationVisible(command, publication)) {
          throw new IllegalStateException("authority audit publication is not readable");
        }
      } catch (RuntimeException failure) {
        String rollbackEvidence = rollbackAuthorityPublication(storeCandidate, companyCandidate);
        return TerminationSettlementResultV1.recoveryRequired(
            "authority-audit-publish-failed:"
                + safeFailure(failure)
                + (rollbackEvidence.length() == 0 ? "" : ";" + rollbackEvidence));
      }
      return receipt.replayed()
          ? TerminationSettlementResultV1.replayed(
              publication.batch(), publication.cashflow(), publication.queue())
          : publication.result();
    } catch (ArithmeticException overflow) {
      return TerminationSettlementResultV1.rejected(TerminationSettlementReasonCodeV1.OVERFLOW);
    } catch (IllegalArgumentException invalidEvidence) {
      return TerminationSettlementResultV1.recoveryRequired(
          "authority-receipt-invalid:" + safeFailure(invalidEvidence));
    } catch (RuntimeException failure) {
      return TerminationSettlementResultV1.recoveryRequired(
          "authority-receipt-recovery:" + safeFailure(failure));
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public Optional<TerminationPriceRecordV1> priceRecord(String recordId) {
    return store.priceRecord(recordId);
  }

  /** {@inheritDoc} */
  @Override
  public List<TerminationPriceRecordV1> priceRecordVersions(String recordSeriesId) {
    return store.priceRecordVersions(recordSeriesId);
  }

  /** {@inheritDoc} */
  @Override
  public Optional<TerminationExecutionPlanV1> executionPlan(String planId) {
    return store.plan(planId);
  }

  /** {@inheritDoc} */
  @Override
  public Optional<TerminationExecutionQueueV1> executionQueue(String planId, String accountId) {
    return store.queue(planId, accountId);
  }

  /** {@inheritDoc} */
  @Override
  public List<TerminationExecutionBatchV1> executionBatches(String planId, String accountId) {
    return store.batches(planId, accountId);
  }

  /** {@inheritDoc} */
  @Override
  public List<SettlementCashflowV1> cashflows(String planId, String accountId) {
    return store.cashflows(planId, accountId);
  }

  /**
   * 从已提交计划、价格记录和报价重新计算 authority 终止批次身份。
   *
   * <p>该身份必须由 Java 终止领域在调用 Rust 前冻结，并与后续 {@link
   * SettlementCashflowV1#terminationBatchIdentityHash()}、 {@link
   * TerminationExecutionBatchV1#terminationBatchIdentityHash()} 和 Rust ledger 完全一致。
   *
   * @param command 已构造但尚未提交的终止命令
   * @return 小写 SHA-256 批次身份
   * @throws IllegalArgumentException 命令、计划、记录、报价或代次不闭合时抛出
   */
  public String terminationBatchIdentityHash(TerminationSettlementCommandV1 command) {
    Objects.requireNonNull(command, "command");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      TerminationExecutionPlanV1 plan =
          store
              .plan(command.planId())
              .orElseThrow(() -> new IllegalArgumentException("termination plan is missing"));
      TerminationPriceRecordV1 record =
          store
              .priceRecord(plan.terminationPriceRecordId())
              .orElseThrow(
                  () -> new IllegalArgumentException("termination price record is missing"));
      TerminationLiquidityQuoteV1 quote =
          liquidityQuotes
              .quote(command.quoteId())
              .orElseThrow(
                  () -> new IllegalArgumentException("termination liquidity quote is missing"));
      if (plan.status() != TerminationExecutionPlanStatusV1.ISSUED
          || !SettlementHashV1.recomputeExecutionPlanHash(plan).equals(plan.planHash())
          || record.status() != TerminationPriceStatusV1.CERTIFIED
          || !plan.recordHash().equals(record.recordHash())
          || !plan.terminationEventId().equals(record.terminationEventId())
          || !plan.instrumentId().equals(record.instrumentId())
          || !quote.planId().equals(plan.planId())
          || !quote.planHash().equals(plan.planHash())
          || !quote.accountId().equals(command.accountId())
          || !quote.quoteHash().equals(command.quoteHash())
          || !quote.instrumentId().equals(command.instrumentId())
          || !quote.marketEvidenceHash().equals(command.expectedMarketEvidenceHash())
          || quote.stateGeneration() != command.stateGeneration()
          || quote.status() != TerminationLiquidityQuoteStatusV1.CERTIFIED
          || !SettlementHashV1.recomputeLiquidityQuoteHash(quote).equals(quote.quoteHash())) {
        throw new IllegalArgumentException(
            "termination command, plan, record, and quote do not close");
      }
      int batchSequence =
          store
              .queue(plan.planId(), command.accountId())
              .map(TerminationExecutionQueueV1::nextBatchSequence)
              .orElse(1);
      return SettlementHashV1.terminationBatchIdentityHash(
          plan.reference(),
          record,
          command.accountId(),
          batchSequence,
          quote.marketEvidenceHash(),
          command.stateGeneration());
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public Optional<TerminationSettlementResultV1> settlementByIdempotencyKey(String idempotencyKey) {
    return store.settlement(idempotencyKey);
  }

  /**
   * 返回与一个已发布或未完成结算键绑定的冻结命令。
   *
   * @param idempotencyKey 原终止命令幂等键
   * @return 已保存命令；不存在时为空
   */
  public Optional<TerminationSettlementCommandV1> settlementCommand(String idempotencyKey) {
    return store.settlementCommand(idempotencyKey);
  }

  /** {@inheritDoc} */
  @Override
  public MutationBarrierV1 mutationBarrier() {
    return mutationBarrier;
  }

  private TerminationSettlementResultV1 settleLocked(
      TerminationSettlementCommandV1 command,
      TerminationExecutionPlanV1 plan,
      TerminationLiquidityQuoteV1 quote,
      TerminationPriceRecordV1 record,
      CompanyTerminationEventV1 event,
      CommittedMarketClockV1 clock,
      CompanyLifecycleStateV1 company) {
    long beforeVersion = positionLots.committedVersion(command.accountId());
    String beforeHash = positionLots.committedPayloadHash(command.accountId());
    List<PositionLotV1> committedLots = positionLots.lots(command.accountId());
    if (!PositionLotPayloadHashVerifier.matches(
        beforeHash, command.accountId(), beforeVersion, committedLots)) {
      return TerminationSettlementResultV1.rejected(
          TerminationSettlementReasonCodeV1.POSITION_EVIDENCE_MISMATCH);
    }
    List<PositionLotV1> instrumentLots = instrumentLots(committedLots, plan.instrumentId());
    long totalQuantity = totalQuantity(instrumentLots);
    if (totalQuantity == 0L) {
      return TerminationSettlementResultV1.rejected(TerminationSettlementReasonCodeV1.NO_POSITION);
    }
    Optional<TerminationExecutionQueueV1> existingQueue =
        store.queue(plan.planId(), command.accountId());
    if (existingQueue.isPresent()) {
      TerminationExecutionQueueV1 queue = existingQueue.get();
      if (!queue.plan().planId().equals(plan.planId())
          || !queue.plan().planHash().equals(plan.planHash())
          || !queue.recordHash().equals(record.recordHash())
          || queue.remainingQuantity().units() != totalQuantity) {
        return TerminationSettlementResultV1.rejected(
            TerminationSettlementReasonCodeV1.QUEUE_MISMATCH);
      }
    }
    Money dailyConsumed = Money.zero();
    for (SettlementCashflowV1 previous : store.cashflows(plan.planId(), command.accountId())) {
      if (previous.settlementGameDay() != command.settlementGameDay()
          || !previous.netCashflow().isPositive()) {
        continue;
      }
      if (!previous.quoteId().equals(quote.quoteId())
          || !previous.quoteHash().equals(quote.quoteHash())
          || !SettlementHashV1.recomputeCashflowPayloadHash(previous)
              .equals(previous.cashflowPayloadHash())) {
        return TerminationSettlementResultV1.rejected(
            TerminationSettlementReasonCodeV1.TERMINATION_QUOTE_MISMATCH);
      }
      dailyConsumed = dailyConsumed.plus(previous.grossNotional());
    }
    if (dailyConsumed.compareTo(quote.remainingDailyNotional()) > 0) {
      return TerminationSettlementResultV1.rejected(
          TerminationSettlementReasonCodeV1.TERMINATION_QUOTE_MISMATCH);
    }
    Money effectiveDailyRemaining = quote.remainingDailyNotional().minus(dailyConsumed);
    CashAccountSnapshotV1 accountSnapshot = cashAccounts.snapshot(command.accountId());
    CashAccountEvidenceStatusV1 cashEvidence = cashAccounts.verifyEvidence(accountSnapshot);
    if (cashEvidence != CashAccountEvidenceStatusV1.MATCH
        || !accountSnapshot.ledgerVersion().equals(ledger.currentVersion(command.accountId()))) {
      return TerminationSettlementResultV1.rejected(
          TerminationSettlementReasonCodeV1.CASH_EVIDENCE_MISMATCH);
    }
    TerminationExecutionPlanRefV1 planRef = plan.reference();
    long remaining =
        existingQueue.isPresent() ? existingQueue.get().remainingQuantity().units() : totalQuantity;
    int batchSequence = existingQueue.isPresent() ? existingQueue.get().nextBatchSequence() : 1;
    Price referencePrice = record.certifiedMedian().get();
    Money fullNet =
        batchNetCashflow(
            remaining,
            referencePrice,
            plan.fixedFee(),
            plan.settlementFeeRate(),
            plan.explicitTerminationHaircut());
    long batchQuantity;
    if (fullNet.isNegative()) {
      batchQuantity = remaining;
    } else {
      long budgetByBatch = quote.notionalBudget().minorUnits() / referencePrice.raw();
      long budgetByDay = effectiveDailyRemaining.minorUnits() / referencePrice.raw();
      long budgetQuantity = Math.min(remaining, Math.min(budgetByBatch, budgetByDay));
      long minimumQuantity =
          minimumNonNegativeBatchQuantity(
              remaining,
              referencePrice,
              plan.fixedFee(),
              plan.settlementFeeRate(),
              plan.explicitTerminationHaircut());
      batchQuantity =
          minimumQuantity > 0L && budgetQuantity >= minimumQuantity ? budgetQuantity : 0L;
    }
    if (batchQuantity <= 0L) {
      return TerminationSettlementResultV1.deferred(TerminationSettlementReasonCodeV1.NO_LIQUIDITY);
    }
    long batchNotional = Math.multiplyExact(batchQuantity, referencePrice.raw());
    long haircut =
        ratioHalfAway(batchNotional, plan.explicitTerminationHaircut().minorUnits(), 100000000L);
    long gross = Math.subtractExact(batchNotional, haircut);
    Money fee = terminationFee(gross, plan.fixedFee(), plan.settlementFeeRate());
    Money netCashflow = Money.ofMinorUnits(gross).minus(fee);
    Money cashDecrease = Money.zero();
    Money debtIncrease = Money.zero();
    if (netCashflow.isNegative()) {
      long obligation = netCashflow.negated().minorUnits();
      long cashPaid = Math.min(accountSnapshot.cashFree().minorUnits(), obligation);
      cashDecrease = Money.ofMinorUnits(cashPaid);
      debtIncrease = Money.ofMinorUnits(Math.subtractExact(obligation, cashPaid));
    }
    ConsumedLots consumed = consumeFifo(instrumentLots, batchQuantity);
    List<PositionLotV1> nextLots =
        replaceInstrumentLots(committedLots, plan.instrumentId(), consumed.remainingLots);
    long afterVersion = Math.addExact(beforeVersion, 1L);
    String afterHash =
        PositionLotPayloadHashVerifier.recompute(command.accountId(), afterVersion, nextLots);
    long settledTotal =
        (existingQueue.isPresent() ? existingQueue.get().settledQuantity().units() : 0L)
            + batchQuantity;
    long preSettlementRemaining =
        existingQueue.isPresent()
            ? existingQueue.get().preSettlementRemaining().units()
            : totalQuantity;
    long remainingAfter = Math.subtractExact(preSettlementRemaining, settledTotal);
    int lastSequence = batchSequence;
    int nextSequence = Math.addExact(lastSequence, 1);
    TerminationQueueStatusV1 queueStatus =
        remainingAfter == 0L
            ? TerminationQueueStatusV1.SETTLED
            : TerminationQueueStatusV1.PARTIALLY_SETTLED;
    String queueId =
        SettlementHashV1.derivedId(
            "termination-execution-queue", plan.planId() + "|" + command.accountId());
    TerminationExecutionQueueV1 queue =
        new TerminationExecutionQueueV1(
            queueId,
            planRef,
            command.accountId(),
            record,
            command.stateGeneration(),
            command.stateGeneration(),
            Quantity.ofUnits(preSettlementRemaining),
            Quantity.ofUnits(settledTotal),
            Quantity.ofUnits(remainingAfter),
            nextSequence,
            lastSequence,
            quote.quoteId(),
            queueStatus);
    String identityHash =
        SettlementHashV1.terminationBatchIdentityHash(
            planRef,
            record,
            command.accountId(),
            batchSequence,
            clock.marketEvidenceHash(),
            command.stateGeneration());
    String cashflowId =
        SettlementHashV1.derivedId("termination-cashflow", identityHash + "|v" + CASHFLOW_VERSION);
    String ledgerTransactionId =
        SettlementHashV1.derivedId(
            "termination-ledger-transaction", identityHash + "|v" + CASHFLOW_VERSION);
    List<LedgerPosting> postings =
        postings(
            plan,
            identityHash,
            batchQuantity,
            Money.ofMinorUnits(gross),
            consumed.carryingAmount,
            fee,
            cashDecrease,
            debtIncrease);
    LedgerTransaction transaction =
        new LedgerTransaction(
            ledgerTransactionId,
            command.accountId(),
            ledgerTransactionId,
            clock.tick(),
            LedgerTransactionKind.TERMINATION_SETTLEMENT,
            LedgerStatus.COMMITTED,
            event.eventId(),
            "sector_bourse.termination-batch/" + identityHash + "/v" + CASHFLOW_VERSION,
            identityHash,
            CASHFLOW_VERSION,
            postings);
    SettlementCashflowV1 cashflow =
        new SettlementCashflowV1(
            cashflowId,
            cashflowId,
            identityHash,
            planRef,
            record,
            quote,
            command.accountId(),
            batchSequence,
            CASHFLOW_VERSION,
            command.settlementGameDay(),
            command.stateGeneration(),
            Quantity.ofUnits(batchQuantity),
            referencePrice,
            Money.ofMinorUnits(batchNotional),
            Money.ofMinorUnits(haircut),
            Money.ofMinorUnits(gross),
            consumed.carryingAmount,
            fee,
            cashDecrease,
            debtIncrease,
            beforeVersion,
            beforeHash,
            afterVersion,
            afterHash,
            transaction);
    String batchId =
        SettlementHashV1.derivedId(
            "termination-execution-batch",
            plan.planId() + "|" + command.accountId() + "|" + batchSequence);
    TerminationExecutionBatchV1 batch =
        new TerminationExecutionBatchV1(
            batchId,
            planRef,
            quote,
            command.accountId(),
            batchSequence,
            command.settlementGameDay(),
            command.stateGeneration(),
            clock.marketEvidenceHash(),
            identityHash,
            Quantity.ofUnits(batchQuantity),
            Money.ofMinorUnits(batchNotional),
            referencePrice,
            CASHFLOW_VERSION,
            cashflow.cashflowPayloadHash(),
            cashflowId,
            ledgerTransactionId,
            batchId,
            TerminationExecutionBatchStatusV1.COMMITTED);
    TerminationSettlementResultV1 result =
        TerminationSettlementResultV1.applied(batch, cashflow, queue);
    InMemoryTerminationStore.SettlementCandidate storeCandidate =
        store.prepareSettlement(command, result, queue, batch, cashflow);
    PositionLotCandidate lotCandidate =
        positionLots.prepareLots(command.accountId(), afterVersion, nextLots);
    TerminationCompanySettlementCandidate companyCandidate =
        remainingAfter == 0L
                && !globalPositions.hasOutstandingLongPosition(
                    command.companyId(),
                    plan.instrumentId(),
                    company.stateHash(),
                    command.accountId())
            ? companies.prepareSettled(
                command.companyId(),
                company.stateHash(),
                cashflowId,
                cashflow.cashflowPayloadHash(),
                command.settlementGameDay())
            : null;
    checkFault(SettlementFaultPointV1.BEFORE_LEDGER);
    List<LedgerAtomicTransactionRequestV1> requests =
        Collections.singletonList(
            new LedgerAtomicTransactionRequestV1(
                transaction,
                command.expectedGenerationId(),
                ledger.currentVersion(command.accountId())));
    AtomicPublication publication =
        new AtomicPublication(storeCandidate, lotCandidate, companyCandidate);
    LedgerAtomicCommitResultV1 committed = ledger.executeAtomically(requests, publication);
    if (committed.status() == LedgerAtomicCommitStatusV1.REJECTED) {
      return TerminationSettlementResultV1.rejected(
          TerminationSettlementReasonCodeV1.LEDGER_REJECTED);
    }
    if (committed.status() == LedgerAtomicCommitStatusV1.RECOVERY_REQUIRED) {
      return TerminationSettlementResultV1.recoveryRequired(
          committed.recoveryEvidence().orElse("settlement=rollback-unknown"));
    }
    if (committed.status() == LedgerAtomicCommitStatusV1.REPLAYED) {
      return TerminationSettlementResultV1.recoveryRequired(
          "ledger=replayed-without-settlement-owner-state");
    }
    Optional<TerminationSettlementResultV1> committedResult =
        store.settlement(command.idempotencyKey());
    if (!committedResult.isPresent()
        || committedResult.get().status() != TerminationSettlementStatusV1.APPLIED
        || !ledger
            .findCommittedTransaction(command.accountId(), ledgerTransactionId)
            .equals(Optional.of(transaction))
        || positionLots.committedVersion(command.accountId()) != afterVersion
        || !positionLots.committedPayloadHash(command.accountId()).equals(afterHash)
        || (companyCandidate != null
            && companies
                .find(command.companyId())
                .map(state -> state.instrumentLifecycle() != InstrumentLifecycle.SETTLED)
                .orElse(true))) {
      return TerminationSettlementResultV1.recoveryRequired(
          "settlement=post-commit-evidence-mismatch");
    }
    return result;
  }

  /**
   * 将 Rust 回执映射为 Java 终止审计对象。
   *
   * <p>所有引用先从已提交 Java 终止域重新读取并校验；回执只提供 Rust 已经提交的 数量、经济金额、账本交易和持仓前后证据。由于 Rust 结算的是当前整个多头， 首个
   * authority 批次使用回执数量作为原始数量；兼容已有队列时则只追加剩余数量。
   */
  private AuthorityPublication buildAuthorityPublication(
      TerminationSettlementCommandV1 command, TerminationAuthorityReceiptV1 receipt) {
    CompanyLifecycleStateV1 company =
        companies
            .find(command.companyId())
            .orElseThrow(() -> new IllegalArgumentException("termination company is unavailable"));
    if (company.instrumentLifecycle() != InstrumentLifecycle.DELIST_PENDING || company.listed()) {
      throw new IllegalArgumentException("company is not pending delisting settlement");
    }
    if (!company.stateHash().equals(command.expectedCompanyStateHash())) {
      throw new IllegalArgumentException("company state hash does not match command");
    }

    TerminationExecutionPlanV1 plan =
        store
            .plan(command.planId())
            .orElseThrow(() -> new IllegalArgumentException("termination plan is unavailable"));
    if (plan.status() != TerminationExecutionPlanStatusV1.ISSUED
        || !SettlementHashV1.recomputeExecutionPlanHash(plan).equals(plan.planHash())
        || !plan.instrumentId().equals(command.instrumentId())
        || plan.gameDay() > command.settlementGameDay()) {
      throw new IllegalArgumentException("termination plan does not close over command");
    }

    TerminationPriceRecordV1 record =
        store
            .priceRecord(plan.terminationPriceRecordId())
            .orElseThrow(() -> new IllegalArgumentException("termination price record is missing"));
    if (record.status() != TerminationPriceStatusV1.CERTIFIED
        || !SettlementHashV1.recomputePriceRecordHash(record).equals(record.recordHash())
        || !plan.recordHash().equals(record.recordHash())
        || !plan.terminationEventId().equals(record.terminationEventId())
        || !plan.instrumentId().equals(record.instrumentId())
        || !plan.terminationKind().equals(record.terminationKind())
        || record.terminationKind() != TerminationKindV1.STOCK_DELIST
        || !record.certifiedMedian().isPresent()
        || !record.certifiedMedian().get().equals(receipt.referencePrice())) {
      throw new IllegalArgumentException("termination price record does not close over receipt");
    }

    CompanyTerminationEventV1 event =
        evidence
            .terminationEvent(plan.terminationEventId())
            .orElseThrow(() -> new IllegalArgumentException("termination event is unavailable"));
    if (!event.companyId().equals(command.companyId())
        || !event.instrumentId().equals(command.instrumentId())
        || !event.eventId().equals(plan.terminationEventId())
        || !SettlementHashV1.recomputeEventHash(event).equals(event.eventHash())) {
      throw new IllegalArgumentException("termination event does not close over command");
    }

    TerminationLiquidityQuoteV1 quote =
        liquidityQuotes
            .quote(command.quoteId())
            .orElseThrow(
                () -> new IllegalArgumentException("termination liquidity quote is missing"));
    if (!SettlementHashV1.recomputeLiquidityQuoteHash(quote).equals(quote.quoteHash())
        || !quote.quoteHash().equals(command.quoteHash())
        || !quote.planId().equals(plan.planId())
        || !quote.planHash().equals(plan.planHash())
        || !quote.accountId().equals(command.accountId())
        || !quote.instrumentId().equals(command.instrumentId())
        || !quote.terminationEventId().equals(event.eventId())
        || !quote.terminationEventHash().equals(event.eventHash())
        || !quote.terminationPriceRecordId().equals(record.recordId())
        || !quote.recordSeriesId().equals(record.recordSeriesId())
        || quote.recordVersion() != record.recordVersion()
        || !quote.recordHash().equals(record.recordHash())
        || quote.gameDay() != record.gameDay()
        || quote.collectionEndGameDay() != record.collectionEndGameDay()
        || !quote.sampleWindowHash().equals(record.sampleWindowHash())
        || quote.recordStateGeneration() != record.stateGeneration()
        || !quote.feePolicyHash().equals(plan.feePolicyHash())
        || quote.feePolicyVersion() != plan.feePolicyVersion()
        || quote.settlementFeeRate().ppm() != plan.settlementFeeRate().ppm()
        || !quote.fixedFee().equals(plan.fixedFee())
        || quote.explicitTerminationHaircut().minorUnits()
            != plan.explicitTerminationHaircut().minorUnits()
        || quote.settlementMode() != plan.settlementMode()
        || quote.budgetPolicyVersion() != plan.settlementQueuePolicyVersion()
        || !quote.budgetPolicyHash().equals(plan.settlementBudgetPolicyHash())
        || quote.stateGeneration() != command.stateGeneration()
        || !quote.marketEvidenceHash().equals(command.expectedMarketEvidenceHash())
        || quote.settlementGameDay() != command.settlementGameDay()
        || quote.status() != TerminationLiquidityQuoteStatusV1.CERTIFIED) {
      throw new IllegalArgumentException("termination quote does not close over command");
    }

    CommittedMarketClockV1 clock =
        marks
            .clock()
            .orElseThrow(() -> new IllegalArgumentException("committed market clock is missing"));
    if (!clock.marketEvidenceHash().equals(command.expectedMarketEvidenceHash())
        || clock.dayId() != command.settlementGameDay()
        || !quote.usableAt(clock.tick())) {
      throw new IllegalArgumentException("termination market clock is stale");
    }

    Optional<TerminationExecutionQueueV1> existingQueue =
        store.queue(plan.planId(), command.accountId());
    long previousSettled =
        existingQueue.isPresent() ? existingQueue.get().settledQuantity().units() : 0L;
    long preSettlementRemaining =
        existingQueue.isPresent()
            ? existingQueue.get().preSettlementRemaining().units()
            : receipt.settledQuantity();
    long settledAfter = Math.addExact(previousSettled, receipt.settledQuantity());
    if (preSettlementRemaining <= 0L || settledAfter > preSettlementRemaining) {
      throw new IllegalArgumentException("authority quantity does not close over queue");
    }
    long remainingAfter = Math.subtractExact(preSettlementRemaining, settledAfter);
    int batchSequence = existingQueue.isPresent() ? existingQueue.get().nextBatchSequence() : 1;
    int nextBatchSequence = Math.addExact(batchSequence, 1);
    TerminationQueueStatusV1 queueStatus =
        remainingAfter == 0L
            ? TerminationQueueStatusV1.SETTLED
            : TerminationQueueStatusV1.PARTIALLY_SETTLED;
    if (existingQueue.isPresent()
        && (!existingQueue.get().plan().planId().equals(plan.planId())
            || !existingQueue.get().plan().planHash().equals(plan.planHash())
            || !existingQueue.get().recordHash().equals(record.recordHash())
            || existingQueue.get().remainingQuantity().units()
                != preSettlementRemaining - previousSettled)) {
      throw new IllegalArgumentException("existing termination queue does not close");
    }

    String identityHash = receipt.auditBatchIdentityHash();
    String queueId =
        SettlementHashV1.derivedId(
            "termination-execution-queue", plan.planId() + "|" + command.accountId());
    TerminationExecutionQueueV1 queue =
        new TerminationExecutionQueueV1(
            queueId,
            plan.reference(),
            command.accountId(),
            record,
            command.stateGeneration(),
            command.stateGeneration(),
            Quantity.ofUnits(preSettlementRemaining),
            Quantity.ofUnits(settledAfter),
            Quantity.ofUnits(remainingAfter),
            nextBatchSequence,
            batchSequence,
            quote.quoteId(),
            queueStatus);

    String cashflowId =
        SettlementHashV1.derivedId("termination-cashflow", identityHash + "|v" + CASHFLOW_VERSION);
    SettlementCashflowV1 cashflow =
        new SettlementCashflowV1(
            cashflowId,
            cashflowId,
            identityHash,
            plan.reference(),
            record,
            quote,
            command.accountId(),
            batchSequence,
            CASHFLOW_VERSION,
            command.settlementGameDay(),
            command.stateGeneration(),
            Quantity.ofUnits(receipt.settledQuantity()),
            receipt.referencePrice(),
            receipt.grossNotional(),
            receipt.explicitHaircut(),
            receipt.grossCashflow(),
            receipt.carryingAmount(),
            receipt.terminationFee(),
            receipt.cashDecrease(),
            receipt.debtIncrease(),
            receipt.beforePositionVersion(),
            receipt.beforePositionHash(),
            receipt.afterPositionVersion(),
            receipt.afterPositionHash(),
            receipt.ledgerTransaction());

    String batchId =
        SettlementHashV1.derivedId(
            "termination-execution-batch",
            plan.planId() + "|" + command.accountId() + "|" + batchSequence);
    TerminationExecutionBatchV1 batch =
        new TerminationExecutionBatchV1(
            batchId,
            plan.reference(),
            quote,
            command.accountId(),
            batchSequence,
            command.settlementGameDay(),
            command.stateGeneration(),
            command.expectedMarketEvidenceHash(),
            identityHash,
            Quantity.ofUnits(receipt.settledQuantity()),
            receipt.grossNotional(),
            receipt.referencePrice(),
            CASHFLOW_VERSION,
            cashflow.cashflowPayloadHash(),
            cashflowId,
            receipt.transactionId(),
            batchId,
            TerminationExecutionBatchStatusV1.COMMITTED);
    CompanyLifecycleStateV1 currentCompany =
        companies
            .find(command.companyId())
            .orElseThrow(() -> new IllegalArgumentException("company disappeared during audit"));
    TerminationCompanySettlementCandidate companyCandidate =
        remainingAfter == 0L
                && !globalPositions.hasOutstandingLongPosition(
                    command.companyId(),
                    command.instrumentId(),
                    currentCompany.stateHash(),
                    command.accountId())
            ? companies.prepareSettled(
                command.companyId(),
                currentCompany.stateHash(),
                cashflowId,
                cashflow.cashflowPayloadHash(),
                command.settlementGameDay())
            : null;
    return new AuthorityPublication(batch, cashflow, queue, companyCandidate);
  }

  /** 验证 Rust 回执与冻结命令的基本边界。 */
  private static void validateAuthorityReceiptBoundary(
      TerminationSettlementCommandV1 command, TerminationAuthorityReceiptV1 receipt) {
    if (!receipt.ledgerTransaction().accountId().equals(command.accountId())
        || !receipt.ledgerTransaction().idempotencyKey().equals(command.idempotencyKey())
        || receipt.ledgerTransaction().tick() != command.stateGeneration()
        || !receipt
            .auditBatchIdentityHash()
            .equals(receipt.ledgerTransaction().terminationBatchIdentityHash().orElse(""))) {
      throw new IllegalArgumentException("authority receipt does not close over command fence");
    }
  }

  /** 重放已经发布的 authority 审计状态。 */
  private TerminationSettlementResultV1 replayAuthorityReceipt(
      TerminationSettlementCommandV1 command,
      TerminationAuthorityReceiptV1 receipt,
      TerminationSettlementResultV1 existing) {
    Optional<TerminationSettlementCommandV1> storedCommand =
        store.settlementCommand(command.idempotencyKey());
    if (!storedCommand.isPresent() || !storedCommand.get().equals(command)) {
      return TerminationSettlementResultV1.conflict();
    }
    if (!existing.batch().isPresent()
        || !existing.cashflow().isPresent()
        || !existing.queue().isPresent()) {
      return TerminationSettlementResultV1.recoveryRequired("authority-audit=incomplete");
    }
    try {
      validateAuthorityReceiptBoundary(command, receipt);
    } catch (RuntimeException failure) {
      return TerminationSettlementResultV1.conflict();
    }
    TerminationExecutionBatchV1 batch = existing.batch().get();
    SettlementCashflowV1 cashflow = existing.cashflow().get();
    TerminationExecutionQueueV1 queue = existing.queue().get();
    if (existing.status() != TerminationSettlementStatusV1.APPLIED
        || !batch.accountId().equals(command.accountId())
        || !batch.plan().planId().equals(command.planId())
        || !batch.quoteId().equals(command.quoteId())
        || batch.batchQuantity().units() != receipt.settledQuantity()
        || !batch.batchNotional().equals(receipt.grossNotional())
        || !batch.referencePrice().equals(receipt.referencePrice())
        || !batch.terminationBatchIdentityHash().equals(receipt.auditBatchIdentityHash())
        || !cashflow.accountId().equals(command.accountId())
        || !cashflow.planId().equals(command.planId())
        || !cashflow.quoteId().equals(command.quoteId())
        || cashflow.settledQuantity().units() != receipt.settledQuantity()
        || !cashflow.referencePrice().equals(receipt.referencePrice())
        || !cashflow.grossNotional().equals(receipt.grossNotional())
        || !cashflow.explicitHaircut().equals(receipt.explicitHaircut())
        || !cashflow.grossCashflow().equals(receipt.grossCashflow())
        || !cashflow.carryingAmount().equals(receipt.carryingAmount())
        || !cashflow.terminationFee().equals(receipt.terminationFee())
        || !cashflow.netCashflow().equals(receipt.netCashflow())
        || !cashflow.cashIncrease().equals(receipt.cashIncrease())
        || !cashflow.cashDecrease().equals(receipt.cashDecrease())
        || !cashflow.debtIncrease().equals(receipt.debtIncrease())
        || !cashflow.realizedPnl().equals(receipt.realizedPnl())
        || cashflow.beforePositionVersion() != receipt.beforePositionVersion()
        || !cashflow.beforePositionHash().equals(receipt.beforePositionHash())
        || cashflow.afterPositionVersion() != receipt.afterPositionVersion()
        || !cashflow.afterPositionHash().equals(receipt.afterPositionHash())
        || !cashflow.ledgerTransaction().equals(receipt.ledgerTransaction())
        || !queue.plan().planId().equals(command.planId())
        || !queue.accountId().equals(command.accountId())) {
      return TerminationSettlementResultV1.conflict();
    }
    return TerminationSettlementResultV1.replayed(batch, cashflow, queue);
  }

  /** 确认已发布的 store/company 读回与本次候选完全一致。 */
  private boolean authorityPublicationVisible(
      TerminationSettlementCommandV1 command, AuthorityPublication publication) {
    Optional<TerminationSettlementResultV1> stored = store.settlement(command.idempotencyKey());
    if (!stored.isPresent()
        || (!stored.get().batch().isPresent()
            || !stored.get().batch().get().equals(publication.batch()))
        || (!stored.get().cashflow().isPresent()
            || !stored.get().cashflow().get().equals(publication.cashflow()))
        || (!stored.get().queue().isPresent()
            || !stored.get().queue().get().equals(publication.queue()))) {
      return false;
    }
    if (publication.companyCandidate() == null) {
      return true;
    }
    return companies
        .find(command.companyId())
        .map(state -> state.instrumentLifecycle() == InstrumentLifecycle.SETTLED)
        .orElse(false);
  }

  /** 逆序回滚 authority 审计发布，返回无法回滚的证据。 */
  private String rollbackAuthorityPublication(
      InMemoryTerminationStore.SettlementCandidate storeCandidate,
      TerminationCompanySettlementCandidate companyCandidate) {
    StringBuilder evidence = new StringBuilder();
    if (companyCandidate != null) {
      try {
        companies.rollbackPrepared(companyCandidate);
      } catch (RuntimeException failure) {
        evidence.append("company-rollback=").append(safeFailure(failure));
      }
    }
    try {
      store.rollbackPrepared(storeCandidate);
    } catch (RuntimeException failure) {
      if (evidence.length() > 0) {
        evidence.append(';');
      }
      evidence.append("store-rollback=").append(safeFailure(failure));
    }
    return evidence.toString();
  }

  private static String safeFailure(RuntimeException failure) {
    String message = failure.getMessage();
    if (message == null || message.trim().isEmpty()) {
      return failure.getClass().getSimpleName();
    }
    return message.length() > 180 ? message.substring(0, 180) : message;
  }

  /** authority 审计发布的完整候选。 */
  private static final class AuthorityPublication {
    private final TerminationExecutionBatchV1 batch;
    private final SettlementCashflowV1 cashflow;
    private final TerminationExecutionQueueV1 queue;
    private final TerminationCompanySettlementCandidate companyCandidate;

    private AuthorityPublication(
        TerminationExecutionBatchV1 batch,
        SettlementCashflowV1 cashflow,
        TerminationExecutionQueueV1 queue,
        TerminationCompanySettlementCandidate companyCandidate) {
      this.batch = batch;
      this.cashflow = cashflow;
      this.queue = queue;
      this.companyCandidate = companyCandidate;
    }

    private TerminationSettlementResultV1 result() {
      return TerminationSettlementResultV1.applied(batch, cashflow, queue);
    }

    private TerminationExecutionBatchV1 batch() {
      return batch;
    }

    private SettlementCashflowV1 cashflow() {
      return cashflow;
    }

    private TerminationExecutionQueueV1 queue() {
      return queue;
    }

    private TerminationCompanySettlementCandidate companyCandidate() {
      return companyCandidate;
    }
  }

  private TerminationSettlementResultV1 replay(
      TerminationSettlementCommandV1 command, TerminationSettlementResultV1 existing) {
    if (existing.status() != TerminationSettlementStatusV1.APPLIED
        || !existing.batch().isPresent()
        || !existing.cashflow().isPresent()
        || !existing.queue().isPresent()) {
      return TerminationSettlementResultV1.recoveryRequired("settlement=incomplete-journal");
    }
    TerminationExecutionBatchV1 batch = existing.batch().get();
    SettlementCashflowV1 cashflow = existing.cashflow().get();
    TerminationExecutionQueueV1 queue = existing.queue().get();
    if (!batch.accountId().equals(command.accountId())
        || !batch.plan().planId().equals(command.planId())
        || !batch.quoteId().equals(command.quoteId())
        || !batch.quoteHash().equals(command.quoteHash())
        || !cashflow.accountId().equals(command.accountId())
        || !cashflow.planId().equals(command.planId())
        || !cashflow.quoteId().equals(command.quoteId())
        || !cashflow.quoteHash().equals(command.quoteHash())
        || cashflow.settlementGameDay() != command.settlementGameDay()
        || !queue.accountId().equals(command.accountId())
        || !queue.plan().planId().equals(command.planId())
        || !SettlementHashV1.recomputeExecutionBatchHash(batch).equals(batch.batchHash())
        || !SettlementHashV1.recomputeCashflowPayloadHash(cashflow)
            .equals(cashflow.cashflowPayloadHash())
        || !SettlementHashV1.recomputeExecutionQueueHash(queue).equals(queue.queueHash())) {
      return TerminationSettlementResultV1.conflict();
    }
    Optional<LedgerTransaction> ledgerTransaction =
        ledger.findCommittedTransaction(command.accountId(), cashflow.ledgerTransactionId());
    if (!ledgerTransaction.isPresent()
        || !ledgerTransaction.get().equals(cashflow.ledgerTransaction())
        || positionLots.committedVersion(command.accountId()) != cashflow.afterPositionVersion()
        || !positionLots
            .committedPayloadHash(command.accountId())
            .equals(cashflow.afterPositionHash())) {
      return TerminationSettlementResultV1.recoveryRequired(
          "settlement=journal-ledger-or-lot-conflict");
    }
    Optional<TerminationExecutionQueueV1> storedQueue =
        store.queue(command.planId(), command.accountId());
    if (!storedQueue.isPresent() || !storedQueue.get().equals(queue)) {
      return TerminationSettlementResultV1.recoveryRequired("settlement=queue-evidence-mismatch");
    }
    return TerminationSettlementResultV1.replayed(batch, cashflow, queue);
  }

  private boolean hasActiveOrder(String accountId, String instrumentId) {
    return orders.hasActiveOrder(accountId, instrumentId);
  }

  private static List<TerminationPriceSampleV1> selectSamples(
      CommittedClosingPriceHistoryV1 history, TerminationReferencePricePolicyV1 policy) {
    List<CommittedClosingPriceSnapshotV1> certified =
        new ArrayList<CommittedClosingPriceSnapshotV1>();
    for (CommittedClosingPriceSnapshotV1 sample : history.samples()) {
      if (sample.certified()) {
        certified.add(sample);
      }
    }
    int start = Math.max(0, certified.size() - policy.targetWindowDays());
    List<TerminationPriceSampleV1> selected = new ArrayList<TerminationPriceSampleV1>();
    for (int index = start; index < certified.size(); index++) {
      CommittedClosingPriceSnapshotV1 sample = certified.get(index);
      selected.add(
          new TerminationPriceSampleV1(
              sample.snapshotId(),
              sample.gameDay(),
              sample.officialClose(),
              sample.officialClose(),
              EQUAL_SAMPLE_WEIGHT,
              sample.sourceHash(),
              TerminationPriceSampleStatusV1.CERTIFIED));
    }
    return selected;
  }

  private static TerminationPriceReasonCodeV1 deferralReason(
      CommittedClosingPriceHistoryV1 history,
      List<TerminationPriceSampleV1> selected,
      TerminationPriceRequestV1 request,
      TerminationReferencePricePolicyV1 policy) {
    if (history.status() == CommittedClosingPriceHistoryStatusV1.GAPPED) {
      return TerminationPriceReasonCodeV1.HISTORY_GAPPED;
    }
    if (history.status() == CommittedClosingPriceHistoryStatusV1.STALE) {
      return TerminationPriceReasonCodeV1.HISTORY_STALE;
    }
    if (request.collectionEndGameDay() > request.gameDay()
        && policy.fallback() == TerminationPriceFallbackV1.FORBID) {
      return TerminationPriceReasonCodeV1.SAMPLE_INSUFFICIENT;
    }
    if (selected.size() < policy.minimumCertifiedDays()) {
      return TerminationPriceReasonCodeV1.SAMPLE_INSUFFICIENT;
    }
    long latestDay = selected.get(selected.size() - 1).gameDay();
    if (request.collectionEndGameDay() - latestDay > policy.maxLatestSnapshotAgeDays()) {
      return TerminationPriceReasonCodeV1.SAMPLE_STALE;
    }
    return null;
  }

  private static Price median(
      List<TerminationPriceSampleV1> samples, TerminationReferencePricePolicyV1 policy) {
    if (samples.isEmpty()) {
      throw new IllegalArgumentException("median requires samples");
    }
    int middle = samples.size() / 2;
    long value;
    if ((samples.size() & 1) == 1) {
      value = samples.get(middle).adjustedValue().raw();
    } else if (policy.medianRule() == TerminationMedianRuleV1.LOWER_CENTER) {
      value = samples.get(middle - 1).adjustedValue().raw();
    } else {
      long sum =
          Math.addExact(
              samples.get(middle - 1).adjustedValue().raw(),
              samples.get(middle).adjustedValue().raw());
      value = (sum + 1L) / 2L;
    }
    long quantum = policy.priceQuantum().raw();
    long quotient = value / quantum;
    long remainder = value % quantum;
    if (Math.multiplyExact(remainder, 2L) >= quantum) {
      quotient = Math.addExact(quotient, 1L);
    }
    return Price.ofRaw(Math.multiplyExact(quotient, quantum));
  }

  private static TerminationReferenceBasisV1 referenceBasis(
      List<TerminationPriceSampleV1> samples, long cutoffDay) {
    for (TerminationPriceSampleV1 sample : samples) {
      if (sample.gameDay() > cutoffDay) {
        return TerminationReferenceBasisV1.POST_CUTOFF_DEFERRED_MEDIAN;
      }
    }
    return TerminationReferenceBasisV1.OBSERVED_WINDOW;
  }

  private static String seriesInput(
      TerminationPriceRequestV1 request, TerminationReferencePricePolicyV1 policy) {
    return request.instrumentId()
        + "|"
        + request.terminationEventId()
        + "|"
        + request.gameDay()
        + "|"
        + policy.policyId()
        + "|"
        + policy.policyVersion();
  }

  private static List<PositionLotV1> instrumentLots(
      List<PositionLotV1> committedLots, String instrumentId) {
    List<PositionLotV1> selected = new ArrayList<PositionLotV1>();
    for (PositionLotV1 lot : committedLots) {
      if (lot.instrumentId().equals(instrumentId)) {
        selected.add(lot);
      }
    }
    Collections.sort(selected, FIFO_ORDER);
    return selected;
  }

  private static long totalQuantity(List<PositionLotV1> lots) {
    long total = 0L;
    for (PositionLotV1 lot : lots) {
      total = Math.addExact(total, lot.signedQuantity());
    }
    return total;
  }

  private static ConsumedLots consumeFifo(List<PositionLotV1> lots, long quantity) {
    List<PositionLotV1> remaining = new ArrayList<PositionLotV1>();
    Money carrying = Money.zero();
    long left = quantity;
    for (PositionLotV1 lot : lots) {
      if (left == 0L) {
        remaining.add(lot);
        continue;
      }
      long consumed = Math.min(left, lot.signedQuantity());
      Money lotCarrying =
          Money.ofMinorUnits(Math.multiplyExact(consumed, lot.costPerUnit().minorUnits()));
      carrying = carrying.plus(lotCarrying);
      long rest = lot.signedQuantity() - consumed;
      if (rest > 0L) {
        remaining.add(copyLot(lot, rest));
      }
      left -= consumed;
    }
    if (left != 0L) {
      throw new IllegalArgumentException("insufficient FIFO lots");
    }
    return new ConsumedLots(remaining, carrying);
  }

  private static PositionLotV1 copyLot(PositionLotV1 lot, long quantity) {
    return new PositionLotV1(
        lot.lotId(),
        lot.instrumentId(),
        quantity,
        lot.openedTick(),
        lot.costPerUnit(),
        lot.sourceFillId());
  }

  private static List<PositionLotV1> replaceInstrumentLots(
      List<PositionLotV1> committedLots, String instrumentId, List<PositionLotV1> replacement) {
    List<PositionLotV1> result = new ArrayList<PositionLotV1>();
    for (PositionLotV1 lot : committedLots) {
      if (!lot.instrumentId().equals(instrumentId)) {
        result.add(lot);
      }
    }
    result.addAll(replacement);
    Collections.sort(result, FIFO_ORDER);
    return result;
  }

  private static Money terminationFee(long gross, Money fixedFee, RatePpm rate) {
    BigInteger proportional =
        ceilDiv(
            BigInteger.valueOf(gross).multiply(BigInteger.valueOf(rate.ppm())),
            BigInteger.valueOf(1000000L));
    return fixedFee.plus(Money.ofMinorUnits(asLong(proportional)));
  }

  private static Money batchNetCashflow(
      long quantity,
      Price referencePrice,
      Money fixedFee,
      RatePpm feeRate,
      RateBps explicitHaircut) {
    long notional = Math.multiplyExact(quantity, referencePrice.raw());
    long haircut = ratioHalfAway(notional, explicitHaircut.minorUnits(), 100000000L);
    long gross = Math.subtractExact(notional, haircut);
    return Money.ofMinorUnits(gross).minus(terminationFee(gross, fixedFee, feeRate));
  }

  private static long minimumNonNegativeBatchQuantity(
      long maximum,
      Price referencePrice,
      Money fixedFee,
      RatePpm feeRate,
      RateBps explicitHaircut) {
    if (maximum <= 0L
        || batchNetCashflow(maximum, referencePrice, fixedFee, feeRate, explicitHaircut)
            .isNegative()) {
      return 0L;
    }
    long low = 1L;
    long high = maximum;
    while (low < high) {
      long middle = low + (high - low) / 2L;
      if (batchNetCashflow(middle, referencePrice, fixedFee, feeRate, explicitHaircut)
          .isNegative()) {
        low = middle + 1L;
      } else {
        high = middle;
      }
    }
    return low;
  }

  private static long ratioHalfAway(long value, long numerator, long denominator) {
    BigInteger product = BigInteger.valueOf(value).multiply(BigInteger.valueOf(numerator));
    BigInteger quotient = product.divide(BigInteger.valueOf(denominator));
    BigInteger remainder = product.remainder(BigInteger.valueOf(denominator));
    if (remainder.shiftLeft(1).compareTo(BigInteger.valueOf(denominator)) >= 0) {
      quotient = quotient.add(BigInteger.ONE);
    }
    return asLong(quotient);
  }

  private static BigInteger ceilDiv(BigInteger numerator, BigInteger denominator) {
    if (numerator.signum() == 0) {
      return BigInteger.ZERO;
    }
    return numerator.add(denominator).subtract(BigInteger.ONE).divide(denominator);
  }

  private static long asLong(BigInteger value) {
    if (value.bitLength() > 63) {
      throw new ArithmeticException("settlement amount overflow");
    }
    return value.longValue();
  }

  private static List<LedgerPosting> postings(
      TerminationExecutionPlanV1 plan,
      String identityHash,
      long quantity,
      Money gross,
      Money carrying,
      Money fee,
      Money cashDecrease,
      Money debtIncrease) {
    List<LedgerPosting> postings = new ArrayList<LedgerPosting>();
    if (fee.isPositive()) {
      postings.add(
          posting(
              AccountCode.FEE_EXPENSE,
              fee,
              Money.zero(),
              plan.instrumentId(),
              0L,
              identityHash,
              "npc-termination-fee"));
    }
    postings.add(
        posting(
            AccountCode.LONG_POSITION,
            Money.zero(),
            carrying,
            plan.instrumentId(),
            quantity,
            identityHash,
            "npc-termination-position"));
    Money net = gross.minus(fee);
    if (net.isPositive()) {
      postings.add(
          posting(
              AccountCode.CASH_FREE,
              net,
              Money.zero(),
              plan.instrumentId(),
              0L,
              identityHash,
              "npc-termination-cash"));
    } else if (cashDecrease.isPositive()) {
      postings.add(
          posting(
              AccountCode.CASH_FREE,
              Money.zero(),
              cashDecrease,
              plan.instrumentId(),
              0L,
              identityHash,
              "npc-termination-cash"));
    }
    if (debtIncrease.isPositive()) {
      postings.add(
          posting(
              AccountCode.DEBT,
              Money.zero(),
              debtIncrease,
              plan.instrumentId(),
              0L,
              identityHash,
              "npc-termination-debt"));
    }
    if (gross.compareTo(carrying) > 0) {
      postings.add(
          posting(
              AccountCode.REALIZED_PNL,
              Money.zero(),
              gross.minus(carrying),
              plan.instrumentId(),
              0L,
              identityHash,
              "npc-termination-pnl"));
    } else if (gross.compareTo(carrying) < 0) {
      postings.add(
          posting(
              AccountCode.REALIZED_PNL,
              carrying.minus(gross),
              Money.zero(),
              plan.instrumentId(),
              0L,
              identityHash,
              "npc-termination-pnl"));
    }
    return postings;
  }

  private static LedgerPosting posting(
      AccountCode accountCode,
      Money debit,
      Money credit,
      String instrumentId,
      long quantity,
      String identityHash,
      String memoKey) {
    return new LedgerPosting(
        accountCode,
        debit,
        credit,
        instrumentId,
        quantity,
        identityHash,
        CASHFLOW_VERSION,
        memoKey);
  }

  private void checkFault(SettlementFaultPointV1 point) {
    if (faultInjector != null) {
      faultInjector.check(point);
    }
  }

  private void requireBarrier(String label, MutationBarrierV1 candidate) {
    if (candidate != mutationBarrier) {
      throw new IllegalArgumentException(label + " must share the exact settlement barrier");
    }
  }

  /** 一个 FIFO 消费结果。 */
  private static final class ConsumedLots {
    private final List<PositionLotV1> remainingLots;
    private final Money carryingAmount;

    private ConsumedLots(List<PositionLotV1> remainingLots, Money carryingAmount) {
      this.remainingLots = remainingLots;
      this.carryingAmount = carryingAmount;
    }
  }

  /** 一种预构建的跨所有者发布回调。 */
  private final class AtomicPublication implements LedgerAtomicPublicationV1 {
    private final InMemoryTerminationStore.SettlementCandidate storeCandidate;
    private final PositionLotCandidate lotCandidate;
    private final TerminationCompanySettlementCandidate companyCandidate;
    private boolean lotsPublished;
    private boolean storePublished;
    private boolean companyPublished;

    private AtomicPublication(
        InMemoryTerminationStore.SettlementCandidate storeCandidate,
        PositionLotCandidate lotCandidate,
        TerminationCompanySettlementCandidate companyCandidate) {
      this.storeCandidate = storeCandidate;
      this.lotCandidate = lotCandidate;
      this.companyCandidate = companyCandidate;
    }

    /** {@inheritDoc} */
    @Override
    public void publish() {
      checkFault(SettlementFaultPointV1.AFTER_LEDGER);
      positionLots.publishPrepared(lotCandidate);
      lotsPublished = true;
      checkFault(SettlementFaultPointV1.AFTER_LOTS);
      store.publishPrepared(storeCandidate);
      storePublished = true;
      checkFault(SettlementFaultPointV1.AFTER_STORE);
      if (companyCandidate != null) {
        companies.publishPrepared(companyCandidate);
        companyPublished = true;
      }
      checkFault(SettlementFaultPointV1.AFTER_COMPANY);
      checkFault(SettlementFaultPointV1.BEFORE_FINALIZE);
    }

    /** {@inheritDoc} */
    @Override
    public void rollback() {
      RuntimeException failure = null;
      if (companyPublished) {
        try {
          companies.rollbackPrepared(companyCandidate);
          companyPublished = false;
        } catch (RuntimeException exception) {
          failure = exception;
        }
      }
      if (storePublished) {
        try {
          store.rollbackPrepared(storeCandidate);
          storePublished = false;
        } catch (RuntimeException exception) {
          failure = exception;
        }
      }
      if (lotsPublished) {
        try {
          positionLots.rollbackPrepared(lotCandidate);
          lotsPublished = false;
        } catch (RuntimeException exception) {
          failure = exception;
        }
      }
      if (failure != null) {
        throw failure;
      }
    }
  }
}
