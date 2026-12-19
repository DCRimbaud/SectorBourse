/*
 * 文件职责：协调一次逻辑 staged fill commit 的候选准备、跨 owner 最终发布和失败补偿。
 * 关键契约：replay 检查、全部私有候选和 ledger/market/attribution/journal 发布共享同一屏障。
 * 失败语义：发布前失败必须清理候选；发布后失败按逆序回滚，无法证明状态时返回 recovery-required。
 * 边界：不提供进程终止或 Save 原子性，不暴露具体成功结果的公开构造能力。
 * 最近修改：2026-12-05。
 */
package org.sectorbourse.application.execution.fill;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.account.PositionLotStorePort;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillJournalEntryV1;
import org.sectorbourse.contracts.execution.fill.FillParticipantImpactRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedAttributionPort;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitArchiveMatchV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitArchivePortV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitBudgetStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitClosureValidatorV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitContextV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitFaultInjectorV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitFaultPointV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitParticipantV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitReasonCodeV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitResultV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3AuthorityV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3EvidenceV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3PermitPayloadV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3PermitV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitVisibilityV1;
import org.sectorbourse.contracts.execution.fill.FillStagedComponentCandidateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedComponentResultV1;
import org.sectorbourse.contracts.execution.fill.FillStagedComponentStatusV1;
import org.sectorbourse.contracts.execution.fill.FillStagedJournalPort;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStateMutationV1;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStatePort;
import org.sectorbourse.contracts.execution.fill.FillStagedRecoveryEvidenceV1;
import org.sectorbourse.contracts.ledger.LedgerAtomicCommitResultV1;
import org.sectorbourse.contracts.ledger.LedgerAtomicCommitStatusV1;
import org.sectorbourse.contracts.ledger.LedgerAtomicPublicationV1;
import org.sectorbourse.contracts.ledger.LedgerAtomicStagingPort;
import org.sectorbourse.contracts.ledger.LedgerAtomicTransactionRequestV1;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.market.FixedPointMath;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.OfflineMarketVerificationStatusV1;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.order.OrderQuantityRulesV1;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;

/**
 * 协调一次逻辑 Stage 2 FillStagedCommit。
 *
 * <p>调用方持有的 {@link MutationBarrierV1} 串行化 replay 检查、全部私有候选，以及 ledger 与 fill-owned
 * 状态的所有最终发布。普通异常路径的清理失败会报告为 recovery-required。 物理进程终止和 Save 原子性仍为 NOT_MEASURED。
 */
public final class FillStagedCommitCoordinator {
  private final LedgerAtomicStagingPort ledger;
  private final FillStagedMarketStatePort market;
  private final FillStagedAttributionPort attribution;
  private final FillStagedJournalPort journal;
  private final FillStagedCommitFaultInjectorV1 faultInjector;
  private final MutationBarrierV1 mutationBarrier;
  private final PositionLotStorePort positionLots;
  private final FillStagedCommitStage3AuthorityV1 stage3Authority;
  private final FillStagedCommitArchivePortV1 archivePort;
  private final Map<FillStagedCommitStage3PermitV1, Boolean> consumedStage3Permits =
      new IdentityHashMap<FillStagedCommitStage3PermitV1, Boolean>();

  /**
   * 使用全部参与 owner 共享的聚合屏障创建协调器。
   *
   * @param ledger 分阶段 ledger 端口
   * @param market 市场状态分阶段端口
   * @param attribution 归因分阶段端口
   * @param journal journal 分阶段端口
   * @param mutationBarrier 全部端口与 reader 共享的聚合屏障
   */
  public FillStagedCommitCoordinator(
      LedgerAtomicStagingPort ledger,
      FillStagedMarketStatePort market,
      FillStagedAttributionPort attribution,
      FillStagedJournalPort journal,
      MutationBarrierV1 mutationBarrier) {
    this(ledger, market, attribution, journal, null, null, null, mutationBarrier);
  }

  /**
   * 使用全部参与 owner 共享的聚合屏障创建带可选故障注入的协调器。
   *
   * @param ledger 分阶段 ledger 端口
   * @param market 市场状态分阶段端口
   * @param attribution 归因分阶段端口
   * @param journal journal 分阶段端口
   * @param faultInjector 可选测试故障注入器
   * @param mutationBarrier 全部端口与 reader 共享的聚合屏障
   */
  public FillStagedCommitCoordinator(
      LedgerAtomicStagingPort ledger,
      FillStagedMarketStatePort market,
      FillStagedAttributionPort attribution,
      FillStagedJournalPort journal,
      FillStagedCommitFaultInjectorV1 faultInjector,
      MutationBarrierV1 mutationBarrier) {
    this(ledger, market, attribution, journal, null, null, faultInjector, mutationBarrier);
  }

  /**
   * 使用精确已提交 lot 证据创建支持 Stage 3 的协调器。
   *
   * @param ledger 分阶段 ledger 端口
   * @param market 市场状态分阶段端口
   * @param attribution 归因分阶段端口
   * @param journal journal 分阶段端口
   * @param positionLots 已提交持仓 lot owner
   * @param mutationBarrier 全部端口与 reader 共享的聚合屏障
   */
  public FillStagedCommitCoordinator(
      LedgerAtomicStagingPort ledger,
      FillStagedMarketStatePort market,
      FillStagedAttributionPort attribution,
      FillStagedJournalPort journal,
      PositionLotStorePort positionLots,
      MutationBarrierV1 mutationBarrier) {
    this(ledger, market, attribution, journal, positionLots, null, null, mutationBarrier);
  }

  /**
   * 使用显式生命周期 authority 创建支持 Stage 3 的协调器。
   *
   * @param ledger 分阶段 ledger 端口
   * @param market 市场状态分阶段端口
   * @param attribution 归因分阶段端口
   * @param journal journal 分阶段端口
   * @param positionLots 已提交持仓 lot owner
   * @param stage3Authority 与现金订单生命周期共享的 bootstrap authority
   * @param mutationBarrier 全部端口与 reader 共享的聚合屏障
   */
  public FillStagedCommitCoordinator(
      LedgerAtomicStagingPort ledger,
      FillStagedMarketStatePort market,
      FillStagedAttributionPort attribution,
      FillStagedJournalPort journal,
      PositionLotStorePort positionLots,
      FillStagedCommitStage3AuthorityV1 stage3Authority,
      MutationBarrierV1 mutationBarrier) {
    this(
        ledger, market, attribution, journal, positionLots, stage3Authority, null, mutationBarrier);
  }

  /**
   * 创建支持 Stage 3 且可注入测试故障的协调器。
   *
   * @param ledger 分阶段 ledger 端口
   * @param market 市场状态分阶段端口
   * @param attribution 归因分阶段端口
   * @param journal journal 分阶段端口
   * @param positionLots 已提交持仓 lot owner
   * @param faultInjector 可选测试故障注入器
   * @param mutationBarrier 全部端口与 reader 共享的聚合屏障
   */
  public FillStagedCommitCoordinator(
      LedgerAtomicStagingPort ledger,
      FillStagedMarketStatePort market,
      FillStagedAttributionPort attribution,
      FillStagedJournalPort journal,
      PositionLotStorePort positionLots,
      FillStagedCommitFaultInjectorV1 faultInjector,
      MutationBarrierV1 mutationBarrier) {
    this(ledger, market, attribution, journal, positionLots, null, faultInjector, mutationBarrier);
  }

  /**
   * 创建同时具备 Stage 3 authority 与可选故障注入的协调器。
   *
   * @param ledger 分阶段 ledger 端口
   * @param market 市场状态分阶段端口
   * @param attribution 归因分阶段端口
   * @param journal journal 分阶段端口
   * @param positionLots 已提交持仓 lot owner
   * @param stage3Authority 与现金订单生命周期共享的 bootstrap authority
   * @param faultInjector 可选测试故障注入器
   * @param mutationBarrier 全部端口与 reader 共享的聚合屏障
   */
  public FillStagedCommitCoordinator(
      LedgerAtomicStagingPort ledger,
      FillStagedMarketStatePort market,
      FillStagedAttributionPort attribution,
      FillStagedJournalPort journal,
      PositionLotStorePort positionLots,
      FillStagedCommitStage3AuthorityV1 stage3Authority,
      FillStagedCommitFaultInjectorV1 faultInjector,
      MutationBarrierV1 mutationBarrier) {
    this(
        ledger,
        market,
        attribution,
        journal,
        positionLots,
        stage3Authority,
        faultInjector,
        null,
        mutationBarrier);
  }

  /**
   * 创建带旧前缀归档查询的协调器。
   *
   * @param ledger 分阶段 ledger 端口
   * @param market 市场状态分阶段端口
   * @param attribution 归因分阶段端口
   * @param journal 近期 journal 端口
   * @param positionLots 已提交持仓 lot owner
   * @param stage3Authority 与现金订单生命周期共享的 bootstrap authority
   * @param faultInjector 可选测试故障注入器
   * @param archivePort 可选已裁剪前缀只读封条端口
   * @param mutationBarrier 全部端口与 reader 共享的聚合屏障
   */
  public FillStagedCommitCoordinator(
      LedgerAtomicStagingPort ledger,
      FillStagedMarketStatePort market,
      FillStagedAttributionPort attribution,
      FillStagedJournalPort journal,
      PositionLotStorePort positionLots,
      FillStagedCommitStage3AuthorityV1 stage3Authority,
      FillStagedCommitFaultInjectorV1 faultInjector,
      FillStagedCommitArchivePortV1 archivePort,
      MutationBarrierV1 mutationBarrier) {
    this.ledger = Objects.requireNonNull(ledger, "ledger");
    this.market = Objects.requireNonNull(market, "market");
    this.attribution = Objects.requireNonNull(attribution, "attribution");
    this.journal = Objects.requireNonNull(journal, "journal");
    this.faultInjector = faultInjector;
    this.mutationBarrier = Objects.requireNonNull(mutationBarrier, "mutationBarrier");
    this.positionLots = positionLots;
    this.stage3Authority = stage3Authority;
    this.archivePort = archivePort;
    requireSharedBarrier("ledger", ledger.mutationBarrier(), mutationBarrier);
    requireSharedBarrier("market", market.mutationBarrier(), mutationBarrier);
    requireSharedBarrier("attribution", attribution.mutationBarrier(), mutationBarrier);
    requireSharedBarrier("journal", journal.mutationBarrier(), mutationBarrier);
    if (positionLots != null) {
      requireSharedBarrier("positionLots", positionLots.mutationBarrier(), mutationBarrier);
    }
    if (archivePort != null) {
      requireSharedBarrier("archivePort", archivePort.mutationBarrier(), mutationBarrier);
    }
  }

  /** 要求端口暴露与协调器完全相同的屏障实例，避免跨 owner 锁域。 */
  private static void requireSharedBarrier(
      String portName, MutationBarrierV1 portBarrier, MutationBarrierV1 expected) {
    if (portBarrier != expected) {
      throw new IllegalArgumentException(
          portName + " must use the exact coordinator mutation barrier");
    }
  }

  /**
   * 在共享聚合屏障内执行一次 staged fill commit。
   *
   * @param context 不可变成交上下文
   * @return committed、replayed、cleanup-failed、recovery-required 或 rejected 结果
   */
  public FillStagedCommitResultV1 commit(FillStagedCommitContextV1 context) {
    return commit(context, null);
  }

  /**
   * 执行一次 staged fill commit，并可附带一个额外 Stage 3 owner 的发布。
   *
   * @param context 不可变成交上下文
   * @param participant 预构造的额外 owner 参与者；不需要时为 {@code null}
   * @return committed、replayed、cleanup-failed、recovery-required 或 rejected 结果
   */
  public FillStagedCommitResultV1 commit(
      FillStagedCommitContextV1 context, FillStagedCommitParticipantV1 participant) {
    if (context == null) {
      return FillStagedCommitResultImplV1.rejected(FillStagedCommitReasonCodeV1.INVALID_CONTEXT);
    }
    if (participant != null && participant.mutationBarrier() != mutationBarrier) {
      return FillStagedCommitResultImplV1.rejected(
          FillStagedCommitReasonCodeV1.INTERNAL_INVARIANT_FAILURE);
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return commitHeld(context, participant, null);
    } finally {
      lease.close();
    }
  }

  /**
   * 消耗一个由生命周期签发的精确 Stage 3 permit 并执行发布。
   *
   * @param permit 已签发的精确 permit
   * @return committed、replay、recovery-required 或 rejected 结果
   */
  public FillStagedCommitResultV1 commitStage3(FillStagedCommitStage3PermitV1 permit) {
    if (permit == null) {
      return FillStagedCommitResultImplV1.rejected(FillStagedCommitReasonCodeV1.INVALID_CONTEXT);
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      FillStagedCommitStage3PermitPayloadV1 payload =
          stage3Authority == null ? null : stage3Authority.open(permit);
      if (payload == null
          || payload.participant().mutationBarrier() != mutationBarrier
          || positionLots == null
          || consumedStage3Permits.put(permit, Boolean.TRUE) != null) {
        return FillStagedCommitResultImplV1.rejected(FillStagedCommitReasonCodeV1.INVALID_CONTEXT);
      }
      FillStagedCommitClosureValidatorV1.validateStageThreeContext(
          payload.context(), payload.evidence());
      if (!evidenceMatchesStoreOrCommittedRecord(payload.context(), payload.evidence())) {
        return FillStagedCommitResultImplV1.rejected(FillStagedCommitReasonCodeV1.INVALID_CONTEXT);
      }
      return commitHeld(payload.context(), payload.participant(), payload.evidence());
    } catch (RuntimeException exception) {
      return FillStagedCommitResultImplV1.rejected(FillStagedCommitReasonCodeV1.INVALID_CONTEXT);
    } finally {
      lease.close();
    }
  }

  /** 在当前线程已持有聚合屏障时执行一次提交。 */
  private FillStagedCommitResultV1 commitHeld(
      FillStagedCommitContextV1 context,
      FillStagedCommitParticipantV1 participant,
      FillStagedCommitStage3EvidenceV1 evidence) {
    PreparedFill prepared = null;
    AggregatePublication publication = null;
    try {
      if (context.actualFillQuantity().units() == 0L) {
        return FillStagedCommitResultImplV1.rejected(FillStagedCommitReasonCodeV1.ZERO_FILL);
      }
      if (evidence == null && positionLots != null) {
        return FillStagedCommitResultImplV1.rejected(FillStagedCommitReasonCodeV1.INVALID_CONTEXT);
      }
      validateBeforeState(context, evidence);
      FillStagedCommitMarketStateV1 nextState = buildNextMarketState(context);
      FillStagedCommitResultV1 replay = replayOrConflict(context, nextState, participant, evidence);
      if (replay != null) {
        return replay;
      }

      checkFault(FillStagedCommitFaultPointV1.BEFORE_LEDGER_PREPARE);
      checkFault(FillStagedCommitFaultPointV1.AFTER_LEDGER_PREPARE);

      prepared = prepareComponents(context, nextState, evidence);
      List<LedgerAtomicTransactionRequestV1> requests =
          java.util.Collections.singletonList(
              new LedgerAtomicTransactionRequestV1(
                  context.ledgerTransaction(),
                  context.generationId(),
                  context.expectedLedgerVersion()));
      publication = new AggregatePublication(prepared, participant);
      LedgerAtomicCommitResultV1 atomicResult = ledger.executeAtomically(requests, publication);
      if (atomicResult.status() == LedgerAtomicCommitStatusV1.COMMITTED) {
        return publication.committed
            ? prepared.committedResult
            : recovery(
                prepared,
                FillStagedCommitReasonCodeV1.INTERNAL_INVARIANT_FAILURE,
                "publish=incomplete");
      }
      if (atomicResult.status() == LedgerAtomicCommitStatusV1.RECOVERY_REQUIRED) {
        return recovery(
            prepared,
            FillStagedCommitReasonCodeV1.RECOVERY_REQUIRED,
            atomicResult.recoveryEvidence().orElse("atomic=recovery-unknown")
                + (publication.rollbackEvidence == null ? "" : "," + publication.rollbackEvidence),
            ledgerVisibility(context));
      }
      if (publication.rollbackEvidence != null) {
        return recovery(
            prepared, FillStagedCommitReasonCodeV1.RECOVERY_REQUIRED, publication.rollbackEvidence);
      }
      discardComponents(
          prepared.marketCandidate, prepared.attributionCandidate, prepared.journalCandidate);
      if (atomicResult.status() == LedgerAtomicCommitStatusV1.REPLAYED) {
        return FillStagedCommitResultImplV1.rejected(FillStagedCommitReasonCodeV1.JOURNAL_CONFLICT);
      }
      if (publication.failureReason != null) {
        return FillStagedCommitResultImplV1.rejected(publication.failureReason);
      }
      return FillStagedCommitResultImplV1.rejected(
          atomicResult.error().isPresent()
                  && atomicResult.error().get().code()
                      == org.sectorbourse.contracts.ledger.LedgerErrorCode
                          .STAGING_GENERATION_MISMATCH
              ? FillStagedCommitReasonCodeV1.GENERATION_MISMATCH
              : FillStagedCommitReasonCodeV1.LEDGER_PREPARE_REJECTED);
    } catch (PreparationFailure failure) {
      return cleanupAfterPreparationFailure(prepared, failure.reasonCode);
    } catch (InjectedFailure failure) {
      return cleanupAfterPreparationFailure(
          prepared, FillStagedCommitReasonCodeV1.INJECTED_FAILURE);
    } catch (RuntimeException exception) {
      if (publication != null && publication.wasAttempted()) {
        FillStagedCommitVisibilityV1 visibility = ledgerVisibility(context);
        publication.rollback();
        return recovery(
            prepared,
            FillStagedCommitReasonCodeV1.RECOVERY_REQUIRED,
            publication.rollbackEvidence == null
                ? "atomic=exception-visible-unknown"
                : publication.rollbackEvidence,
            visibility);
      }
      if (publication != null) {
        return cleanupAfterPreparationFailure(
            prepared, FillStagedCommitReasonCodeV1.LEDGER_PREPARE_REJECTED);
      }
      return cleanupAfterPreparationFailure(
          prepared, FillStagedCommitReasonCodeV1.INTERNAL_INVARIANT_FAILURE);
    }
  }

  /** 要求 Stage 3 证据匹配当前 lot owner，或匹配一条精确的已提交记录。 */
  private boolean evidenceMatchesStoreOrCommittedRecord(
      FillStagedCommitContextV1 context, FillStagedCommitStage3EvidenceV1 evidence) {
    Optional<FillStagedCommitRecordV1> record = journal.findRecord(context.journalIdempotencyKey());
    if (record.isPresent()) {
      return record.get().stage3Evidence().isPresent()
          && record.get().stage3Evidence().get().equals(evidence);
    }
    if (archivePort != null
        && archivePort.hasAnyIdentity(
            context.journalIdempotencyKey(),
            context.fillId(),
            context.ledgerTransaction().transactionId())) {
      return true;
    }
    return evidence.committedLotVersion() == positionLots.committedVersion(context.accountId())
        && evidence
            .committedLotPayloadHash()
            .equals(positionLots.committedPayloadHash(context.accountId()))
        && evidence.committedLots().equals(positionLots.lots(context.accountId()));
  }

  /** 校验对象哈希、身份、预算，以及完整的 ImpactState 转移证明。 */
  private void validateBeforeState(
      FillStagedCommitContextV1 context, FillStagedCommitStage3EvidenceV1 evidence) {
    if (evidence == null) {
      FillStagedCommitClosureValidatorV1.validateStageTwoContext(context);
    } else {
      FillStagedCommitClosureValidatorV1.validateStageThreeContext(context, evidence);
    }
    validateProjectedBeforeState(context);
  }

  /** 在共享闭包后校验已提交对象哈希与成交投影。 */
  private void validateProjectedBeforeState(FillStagedCommitContextV1 context) {
    FillStagedCommitMarketStateV1 before = context.beforeMarketState();
    requireHash(
        MarketObjectHashVerifier.verifyLiquiditySnapshot(before.snapshot()),
        FillStagedCommitReasonCodeV1.HASH_MISMATCH);
    requireHash(
        MarketObjectHashVerifier.verifyLiquidityDayState(before.dayState()),
        FillStagedCommitReasonCodeV1.HASH_MISMATCH);
    requireHash(
        MarketObjectHashVerifier.verifyImpactState(before.impactState()),
        FillStagedCommitReasonCodeV1.HASH_MISMATCH);
    requireHash(
        MarketObjectHashVerifier.verifyImpactState(context.afterImpactState()),
        FillStagedCommitReasonCodeV1.HASH_MISMATCH);

    LiquiditySnapshot snapshot = before.snapshot();
    LiquidityDayState dayState = before.dayState();
    FillStagedCommitBudgetStateV1 budget = context.beforeBudget();
    fillSequenceCheck(context);

    int tickIndex = tickIndex(budget.tick(), dayState.ticksPerDay());
    if (snapshot.baseVolumeAtOpen().units() <= 0L
        || !OrderQuantityRulesV1.isValidQuantity(
            context.intent().side(),
            context.actualFillQuantity().units(),
            snapshot.lotSizeUnits().units())
        || context.actualFillQuantity().units() > context.intent().quantity().units()) {
      throw new PreparationFailure(FillStagedCommitReasonCodeV1.FILL_QUANTITY_MISMATCH);
    }
    if (budget.tickConsumed().units() != dayState.tickConsumed().get(tickIndex).units()
        || budget.dayConsumed().units() != dayState.dailyPlayerConsumed().units()
        || snapshot.dailyPlayerConsumed().units() != budget.dayConsumed().units()
        || !snapshot.tickBudget().equals(dayState.tickBudget().get(tickIndex))
        || budget.fillSequence() != dayState.lastCommittedFillSeq()
        || budget.fillSequence() != before.impactState().lastFillSeq()
        || budget.tick() < dayState.tickCursor()
        || context.afterBudget().tickConsumed().units()
            > dayState.tickBudget().get(tickIndex).units()
        || context.afterBudget().dayConsumed().units() > dayState.dailyPlayerBudget().units()) {
      throw new PreparationFailure(FillStagedCommitReasonCodeV1.BUDGET_CONSERVATION_MISMATCH);
    }

    FillImpactTransitionPolicyV1 policy = context.impactTransitionPolicy();
    ImpactState expectedAfter;
    try {
      expectedAfter =
          market
              .priceTransitionPort()
              .transitionImpact(
                  policy,
                  before.impactState(),
                  context.intent().side(),
                  context.actualFillQuantity(),
                  snapshot.baseVolumeAtOpen(),
                  context.participantLiquidityInputHash(),
                  context.fillId(),
                  budget.tick(),
                  context.afterBudget().fillSequence(),
                  context.proposal().realizedPermanentImpactBps(),
                  FixedPointMath.checkedAdd(before.impactState().stateVersion(), 1L));
    } catch (RuntimeException exception) {
      throw new PreparationFailure(FillStagedCommitReasonCodeV1.IMPACT_MISMATCH);
    }
    if (!expectedAfter.equals(context.afterImpactState())) {
      throw new PreparationFailure(FillStagedCommitReasonCodeV1.IMPACT_MISMATCH);
    }
  }

  /** 校验成交 sequence 递增 1 且未溢出。 */
  private static void fillSequenceCheck(FillStagedCommitContextV1 context) {
    if (FixedPointMath.checkedSubtract(
                context.afterBudget().fillSequence(), context.beforeBudget().fillSequence())
            != 1L
        || FixedPointMath.checkedSubtract(
                context.afterBudget().tickConsumed().units(),
                context.beforeBudget().tickConsumed().units())
            != context.actualFillQuantity().units()
        || FixedPointMath.checkedSubtract(
                context.afterBudget().dayConsumed().units(),
                context.beforeBudget().dayConsumed().units())
            != context.actualFillQuantity().units()) {
      throw new PreparationFailure(FillStagedCommitReasonCodeV1.BUDGET_CONSERVATION_MISMATCH);
    }
  }

  /** 接受 replay 前重建完整预期记录，并逐项核对已提交证据。 */
  private FillStagedCommitResultV1 replayOrConflict(
      FillStagedCommitContextV1 context,
      FillStagedCommitMarketStateV1 nextState,
      FillStagedCommitParticipantV1 participant,
      FillStagedCommitStage3EvidenceV1 evidence) {
    Optional<FillJournalEntryV1> byKey = journal.findByKey(context.journalIdempotencyKey());
    Optional<FillJournalEntryV1> byFill = journal.findByFillId(context.fillId());
    if (!byKey.isPresent() && !byFill.isPresent()) {
      return replayArchivedOrNull(context, nextState, participant, evidence);
    }
    if (!byKey.isPresent()
        || !byFill.isPresent()
        || !byKey.get().equals(byFill.get())
        || !byKey.get().journalIdempotencyKey().equals(context.journalIdempotencyKey())
        || !byFill.get().fillId().equals(context.fillId())) {
      return FillStagedCommitResultImplV1.rejected(FillStagedCommitReasonCodeV1.JOURNAL_CONFLICT);
    }
    Optional<FillStagedCommitRecordV1> stored = journal.findRecord(context.journalIdempotencyKey());
    if (!stored.isPresent()) {
      return FillStagedCommitResultImplV1.rejected(FillStagedCommitReasonCodeV1.JOURNAL_CONFLICT);
    }
    FillStagedCommitRecordV1 expected =
        buildRecord(context, nextState, stored.get().ledgerStagingTokenId(), evidence);
    Optional<FillParticipantImpactRecordV1> storedAttribution =
        attribution.find(context.participantImpactRecordId());
    if (!byKey.get().equals(expected.journalEntry())
        || !expected.equals(stored.get())
        || !storedAttribution.isPresent()
        || !storedAttribution.get().equals(expected.attributionRecord())
        || !journal.findRecord(context.journalIdempotencyKey()).isPresent()
        || !market.current().isPresent()
        || !market.containsCommittedState(expected.afterMarketState())
        || (participant != null && !participant.matchesCommittedEvidence(context))) {
      return FillStagedCommitResultImplV1.rejected(FillStagedCommitReasonCodeV1.JOURNAL_CONFLICT);
    }
    if (!ledgerCommittedTransactionMatches(context, stored.get())) {
      return FillStagedCommitResultImplV1.rejected(FillStagedCommitReasonCodeV1.JOURNAL_CONFLICT);
    }
    return FillStagedCommitResultImplV1.replayed(stored.get());
  }

  /** 近期窗口未命中时，仅对归档身份重叠请求重建并核对完整候选。 */
  private FillStagedCommitResultV1 replayArchivedOrNull(
      FillStagedCommitContextV1 context,
      FillStagedCommitMarketStateV1 nextState,
      FillStagedCommitParticipantV1 participant,
      FillStagedCommitStage3EvidenceV1 evidence) {
    if (archivePort == null
        || !archivePort.hasAnyIdentity(
            context.journalIdempotencyKey(),
            context.fillId(),
            context.ledgerTransaction().transactionId())) {
      return null;
    }
    FillStagedCommitRecordV1 expected =
        buildRecord(context, nextState, context.ledgerTransaction().transactionId(), evidence);
    if (archivePort.classify(expected) != FillStagedCommitArchiveMatchV1.EXACT_MATCH
        || (participant != null && !participant.matchesCommittedEvidence(context))
        || !ledgerCommittedTransactionMatches(context, expected)) {
      return FillStagedCommitResultImplV1.rejected(FillStagedCommitReasonCodeV1.JOURNAL_CONFLICT);
    }
    return FillStagedCommitResultImplV1.replayed(expected);
  }

  /** 在不可分割的发布调用前构造并准备全部非 ledger 候选。 */
  private PreparedFill prepareComponents(
      FillStagedCommitContextV1 context,
      FillStagedCommitMarketStateV1 nextState,
      FillStagedCommitStage3EvidenceV1 evidence) {
    FillStagedComponentCandidateV1 marketHandle = null;
    FillStagedComponentCandidateV1 attributionHandle = null;
    FillStagedComponentCandidateV1 journalHandle = null;
    try {
      FillStagedComponentResultV1 marketCandidate =
          market.prepare(
              new FillStagedMarketStateMutationV1(context.beforeMarketState(), nextState));
      marketHandle = requirePrepared(marketCandidate);
      checkFault(FillStagedCommitFaultPointV1.AFTER_MARKET_CANDIDATE);

      FillParticipantImpactRecordV1 attributionRecord = buildAttributionRecord(context, nextState);
      FillStagedComponentResultV1 attributionCandidate = attribution.prepare(attributionRecord);
      attributionHandle = requirePrepared(attributionCandidate);
      checkFault(FillStagedCommitFaultPointV1.AFTER_ATTRIBUTION_CANDIDATE);

      FillJournalEntryV1 stageJournalEntry = buildJournalEntry(context, nextState, evidence);
      FillStagedCommitRecordV1 record =
          buildRecord(
              context,
              nextState,
              context.ledgerTransaction().transactionId(),
              attributionRecord,
              stageJournalEntry,
              evidence);
      FillStagedComponentResultV1 journalCandidate = journal.prepare(stageJournalEntry, record);
      journalHandle = requirePrepared(journalCandidate);
      checkFault(FillStagedCommitFaultPointV1.AFTER_JOURNAL_CANDIDATE);
      checkFault(FillStagedCommitFaultPointV1.BEFORE_FINAL_PUBLISH);
      return new PreparedFill(
          marketHandle,
          attributionHandle,
          journalHandle,
          FillStagedCommitResultImplV1.committed(record),
          context);
    } catch (RuntimeException exception) {
      boolean cleaned = discardComponents(marketHandle, attributionHandle, journalHandle);
      if (!cleaned) {
        throw new PreparationFailure(FillStagedCommitReasonCodeV1.CLEANUP_FAILED);
      }
      throw exception;
    }
  }

  /** 构造下一份不可变 snapshot、day 与 impact 组合状态。 */
  private static FillStagedCommitMarketStateV1 buildNextMarketState(
      FillStagedCommitContextV1 context) {
    LiquiditySnapshot beforeSnapshot = context.beforeMarketState().snapshot();
    LiquidityDayState beforeDay = context.beforeMarketState().dayState();
    ImpactState afterImpact = context.afterImpactState();
    FillStagedCommitBudgetStateV1 beforeBudget = context.beforeBudget();
    int tickIndex = tickIndex(beforeBudget.tick(), beforeDay.ticksPerDay());
    List<Quantity> consumed = new ArrayList<Quantity>(beforeDay.tickConsumed());
    consumed.set(tickIndex, context.afterBudget().tickConsumed());
    long nextCursor = Math.max(beforeDay.tickCursor(), beforeBudget.tick() + 1L);
    long nextDayVersion = FixedPointMath.checkedAdd(beforeDay.stateVersion(), 1L);
    long nextSnapshotVersion = FixedPointMath.checkedAdd(beforeSnapshot.stateVersion(), 1L);
    LiquidityDayState nextDay =
        LiquidityDayState.create(
            beforeDay.schemaVersion(),
            beforeDay.canonicalEncodingVersion(),
            beforeDay.instrumentId(),
            beforeDay.dayId(),
            beforeDay.generationId(),
            beforeDay.liquidityPolicyVersion(),
            beforeDay.liquidityPolicyHash(),
            beforeDay.participantOpenInputId(),
            beforeDay.participantOpenInputHash(),
            beforeDay.baseVolumeAtOpen(),
            beforeDay.ticksPerDay(),
            beforeDay.tickAllocationPolicyVersion(),
            beforeDay.tickAllocationPolicyHash(),
            beforeDay.tickCumulativeBudget(),
            beforeDay.tickBudget(),
            beforeDay.tickAllocationCurveHash(),
            beforeDay.effectivePlayerParticipationPpm(),
            beforeDay.dailyPlayerBudget(),
            context.afterBudget().dayConsumed(),
            consumed,
            nextCursor,
            context.afterBudget().fillSequence(),
            nextDayVersion);
    LiquiditySnapshot nextSnapshot =
        LiquiditySnapshot.create(
            beforeSnapshot.schemaVersion(),
            beforeSnapshot.canonicalEncodingVersion(),
            beforeSnapshot.instrumentId(),
            beforeSnapshot.tick(),
            beforeSnapshot.dayId(),
            beforeSnapshot.generationId(),
            beforeSnapshot.cleanMark(),
            beforeSnapshot.bid(),
            beforeSnapshot.ask(),
            beforeSnapshot.spreadBps(),
            beforeSnapshot.effectiveSpreadBps(),
            beforeSnapshot.lotSizeUnits(),
            beforeSnapshot.baseVolumeAtOpen(),
            beforeSnapshot.tickBudget(),
            beforeSnapshot.dailyPlayerBudget(),
            context.afterBudget().dayConsumed(),
            afterImpact.permanentImpact(),
            beforeSnapshot.temporaryImpactCapBps(),
            afterImpact.permanentImpactCapBps(),
            afterImpact.inventoryPressureBps(),
            afterImpact.inventoryPressureCapBps(),
            afterImpact.stateVersion(),
            afterImpact.impactStateHash(),
            beforeSnapshot.liquidityPolicyVersion(),
            beforeSnapshot.liquidityPolicyHash(),
            beforeSnapshot.marketBaseSnapshotHash(),
            beforeSnapshot.participantOpenInputId(),
            beforeSnapshot.participantOpenInputHash(),
            beforeSnapshot.participantLiquidityInputId(),
            beforeSnapshot.participantLiquidityInputHash(),
            nextSnapshotVersion);
    requireHash(
        MarketObjectHashVerifier.verifyLiquidityDayState(nextDay),
        FillStagedCommitReasonCodeV1.HASH_MISMATCH);
    requireHash(
        MarketObjectHashVerifier.verifyLiquiditySnapshot(nextSnapshot),
        FillStagedCommitReasonCodeV1.HASH_MISMATCH);
    return new FillStagedCommitMarketStateV1(
        nextSnapshot,
        nextDay,
        afterImpact,
        context.beforeMarketState().instrumentStatus(),
        context.beforeMarketState().availability(),
        context.beforeMarketState().executablePrice(),
        context.beforeMarketState().participantContext());
  }

  /** 使用候选中的已提交事实构造不可变归因记录。 */
  private static FillParticipantImpactRecordV1 buildAttributionRecord(
      FillStagedCommitContextV1 context, FillStagedCommitMarketStateV1 nextState) {
    FillStagedCommitMarketStateV1 before = context.beforeMarketState();
    return new FillParticipantImpactRecordV1(
        context.participantImpactRecordId(),
        context.fillId(),
        context.generationId(),
        context.intent().instrumentId(),
        context.beforeBudget().tick(),
        context.beforeBudget().dayId(),
        context.participantLiquidityInputHash(),
        context.marketBaseSnapshotHash(),
        context.actualFillQuantity(),
        context.actualFillPrice(),
        context.beforeBudget().tickConsumed(),
        context.afterBudget().tickConsumed(),
        context.beforeBudget().dayConsumed(),
        context.afterBudget().dayConsumed(),
        before.impactState().permanentImpact(),
        nextState.impactState().permanentImpact(),
        before.impactState().inventoryPressureBps(),
        nextState.impactState().inventoryPressureBps(),
        before.snapshot().snapshotHash(),
        nextState.snapshot().snapshotHash(),
        before.dayState().liquidityDayStateHash(),
        nextState.dayState().liquidityDayStateHash(),
        before.impactState().impactStateHash(),
        nextState.impactState().impactStateHash(),
        context.ledgerTransaction().transactionId());
  }

  /** 构造一条 journal entry，并绑定可选的 Stage 3 审计证据。 */
  private static FillJournalEntryV1 buildJournalEntry(
      FillStagedCommitContextV1 context,
      FillStagedCommitMarketStateV1 nextState,
      FillStagedCommitStage3EvidenceV1 evidence) {
    return new FillJournalEntryV1(
        context.journalIdempotencyKey(),
        context.fillId(),
        context.generationId(),
        context.participantLiquidityInputHash(),
        context.marketBaseSnapshotHash(),
        context.ledgerTransaction().transactionId(),
        context.expectedLedgerVersion().value(),
        context.participantImpactRecordId(),
        context.proposal().proposalId(),
        context.proposal().remainderInstructionId().orElse(null),
        context.actualFillQuantity(),
        context.actualFillPrice(),
        context.beforeMarketState().snapshot().snapshotHash(),
        nextState.snapshot().snapshotHash(),
        context.beforeMarketState().dayState().liquidityDayStateHash(),
        nextState.dayState().liquidityDayStateHash(),
        context.beforeMarketState().impactState().impactStateHash(),
        nextState.impactState().impactStateHash(),
        context.impactTransitionPolicy().policyHash(),
        evidence == null ? null : evidence.evidenceHash());
  }

  /** 使用可选 Stage 3 证据构造完整预期记录。 */
  private static FillStagedCommitRecordV1 buildRecord(
      FillStagedCommitContextV1 context,
      FillStagedCommitMarketStateV1 nextState,
      String tokenValue,
      FillStagedCommitStage3EvidenceV1 evidence) {
    return buildRecord(
        context,
        nextState,
        tokenValue,
        buildAttributionRecord(context, nextState),
        buildJournalEntry(context, nextState, evidence),
        evidence);
  }

  /** 使用已构造的子记录与证据组装完整预期记录。 */
  private static FillStagedCommitRecordV1 buildRecord(
      FillStagedCommitContextV1 context,
      FillStagedCommitMarketStateV1 nextState,
      String tokenValue,
      FillParticipantImpactRecordV1 attributionRecord,
      FillJournalEntryV1 journalEntry,
      FillStagedCommitStage3EvidenceV1 evidence) {
    return FillStagedCommitRecordImplV1.create(
        context.fillId(),
        context.accountId(),
        context.generationId(),
        context.beforeMarketState(),
        nextState,
        context.intent(),
        context.proposal(),
        context.remainderInstruction().orElse(null),
        context.ledgerTransaction(),
        context.fee(),
        tokenValue,
        attributionRecord,
        journalEntry,
        context.impactTransitionPolicy(),
        evidence);
  }

  /** 检查组件发布返回的正是先前准备的候选实例，拒绝陈旧替换。 */
  private static boolean matchesCandidate(
      FillStagedComponentResultV1 result, FillStagedComponentCandidateV1 candidate) {
    return result.status() == FillStagedComponentStatusV1.COMMITTED
        && result.candidate().isPresent()
        && result.candidate().get() == candidate;
  }

  /** 要求组件返回预期类型的已准备候选。 */
  private static FillStagedComponentCandidateV1 requirePrepared(
      FillStagedComponentResultV1 result) {
    if (result.status() != FillStagedComponentStatusV1.PREPARED
        || !result.candidate().isPresent()) {
      FillStagedCommitReasonCodeV1 reason =
          result.reasonCode().orElse(FillStagedCommitReasonCodeV1.INTERNAL_INVARIANT_FAILURE);
      throw new PreparationFailure(reason);
    }
    return result.candidate().get();
  }

  /** 要求市场对象保存的哈希与 canonical 重算结果一致。 */
  private static void requireHash(
      MarketObjectHashVerifier.MarketObjectHashVerificationResultV1 verification,
      FillStagedCommitReasonCodeV1 reasonCode) {
    if (verification.status() != OfflineMarketVerificationStatusV1.MATCH) {
      throw new PreparationFailure(reasonCode);
    }
  }

  /** 在边界校验后把非负 tick 转换为列表索引。 */
  private static int tickIndex(long tick, int ticksPerDay) {
    if (tick < 0L || tick >= (long) ticksPerDay || tick > Integer.MAX_VALUE) {
      throw new PreparationFailure(FillStagedCommitReasonCodeV1.IDENTITY_MISMATCH);
    }
    return (int) tick;
  }

  /** 调用可选故障注入，并把普通异常显式标记为注入失败。 */
  private void checkFault(FillStagedCommitFaultPointV1 point) {
    if (faultInjector == null) {
      return;
    }
    try {
      faultInjector.check(point);
    } catch (RuntimeException exception) {
      throw new InjectedFailure(exception);
    }
  }

  /** 把发布前失败映射为清理结果；清理失败不得伪装成普通拒绝。 */
  private FillStagedCommitResultV1 cleanupAfterPreparationFailure(
      PreparedFill prepared, FillStagedCommitReasonCodeV1 reasonCode) {
    boolean cleaned =
        prepared == null
            || discardComponents(
                prepared.marketCandidate, prepared.attributionCandidate, prepared.journalCandidate);
    return FillStagedCommitResultImplV1.rejected(
        cleaned ? reasonCode : FillStagedCommitReasonCodeV1.CLEANUP_FAILED);
  }

  /** 验证 replay 由精确一致的已提交 ledger transaction 支撑。 */
  private boolean ledgerCommittedTransactionMatches(
      FillStagedCommitContextV1 context, FillStagedCommitRecordV1 storedRecord) {
    try {
      Optional<LedgerTransaction> committed =
          ledger.findCommittedTransaction(
              storedRecord.accountId(), storedRecord.ledgerTransaction().transactionId());
      return committed.isPresent() && committed.get().equals(context.ledgerTransaction());
    } catch (RuntimeException exception) {
      return false;
    }
  }

  /** 丢弃全部未提交的 fill 组件候选，并报告是否有清理失败。 */
  private boolean discardComponents(
      FillStagedComponentCandidateV1 marketCandidate,
      FillStagedComponentCandidateV1 attributionCandidate,
      FillStagedComponentCandidateV1 journalCandidate) {
    boolean marketDiscarded = discardMarketCandidate(marketCandidate);
    boolean attributionDiscarded = discardAttributionCandidate(attributionCandidate);
    boolean journalDiscarded = discardJournalCandidate(journalCandidate);
    return marketDiscarded && attributionDiscarded && journalDiscarded;
  }

  /** 丢弃一个市场候选；终止态私有 tombstone 也视为清理成功。 */
  private boolean discardMarketCandidate(FillStagedComponentCandidateV1 candidate) {
    if (candidate == null) {
      return true;
    }
    try {
      FillStagedComponentResultV1 result = market.discard(candidate);
      return result.status() == FillStagedComponentStatusV1.DISCARDED
          || (result.status() == FillStagedComponentStatusV1.REJECTED
              && result.reasonCode().isPresent()
              && result.reasonCode().get() == FillStagedCommitReasonCodeV1.STALE_COMPONENT);
    } catch (RuntimeException exception) {
      return false;
    }
  }

  /** 丢弃一个归因候选；终止态私有 tombstone 也视为清理成功。 */
  private boolean discardAttributionCandidate(FillStagedComponentCandidateV1 candidate) {
    if (candidate == null) {
      return true;
    }
    try {
      FillStagedComponentResultV1 result = attribution.discard(candidate);
      return result.status() == FillStagedComponentStatusV1.DISCARDED
          || (result.status() == FillStagedComponentStatusV1.REJECTED
              && result.reasonCode().isPresent()
              && result.reasonCode().get() == FillStagedCommitReasonCodeV1.STALE_COMPONENT);
    } catch (RuntimeException exception) {
      return false;
    }
  }

  /** 丢弃一个 journal 候选；终止态私有 tombstone 也视为清理成功。 */
  private boolean discardJournalCandidate(FillStagedComponentCandidateV1 candidate) {
    if (candidate == null) {
      return true;
    }
    try {
      FillStagedComponentResultV1 result = journal.discard(candidate);
      return result.status() == FillStagedComponentStatusV1.DISCARDED
          || (result.status() == FillStagedComponentStatusV1.REJECTED
              && result.reasonCode().isPresent()
              && result.reasonCode().get() == FillStagedCommitReasonCodeV1.STALE_COMPONENT);
    } catch (RuntimeException exception) {
      return false;
    }
  }

  /** 为结果不确定的聚合发布构造保守 recovery 证据。 */
  private static FillStagedCommitResultV1 recovery(
      PreparedFill prepared, FillStagedCommitReasonCodeV1 reasonCode, String evidence) {
    return recovery(prepared, reasonCode, evidence, FillStagedCommitVisibilityV1.UNKNOWN);
  }

  /** 构造带保守 ledger 可见性判断的 recovery 证据。 */
  private static FillStagedCommitResultV1 recovery(
      PreparedFill prepared,
      FillStagedCommitReasonCodeV1 reasonCode,
      String evidence,
      FillStagedCommitVisibilityV1 visibility) {
    FillStagedRecoveryEvidenceV1 recoveryEvidence =
        new FillStagedRecoveryEvidenceV1(
            prepared.context.fillId(),
            prepared.context.ledgerTransaction().transactionId(),
            visibility,
            true,
            reasonCode);
    return FillStagedCommitResultImplV1.rejected(
        FillStagedCommitReasonCodeV1.RECOVERY_REQUIRED, recoveryEvidence);
  }

  /** atomic 端口仍可查询时，判定 ledger transaction 的精确可见性。 */
  private FillStagedCommitVisibilityV1 ledgerVisibility(FillStagedCommitContextV1 context) {
    try {
      Optional<LedgerTransaction> committed =
          ledger.findCommittedTransaction(
              context.accountId(), context.ledgerTransaction().transactionId());
      if (!committed.isPresent()) {
        return FillStagedCommitVisibilityV1.KNOWN_ABSENT;
      }
      return committed.get().equals(context.ledgerTransaction())
          ? FillStagedCommitVisibilityV1.KNOWN_VISIBLE
          : FillStagedCommitVisibilityV1.UNKNOWN;
    } catch (RuntimeException exception) {
      return FillStagedCommitVisibilityV1.UNKNOWN;
    }
  }

  /** 最终回调：发布全部已准备的跨 owner 引用，并在失败时执行补偿回滚。 */
  private final class AggregatePublication implements LedgerAtomicPublicationV1 {
    /** 完整已准备候选集合。 */
    private final PreparedFill prepared;

    /** 可选的额外 Stage 3 发布参与者。 */
    private final FillStagedCommitParticipantV1 participant;

    /** 是否已尝试发布市场状态。 */
    private boolean marketAttempted;

    /** 是否已尝试发布归因记录。 */
    private boolean attributionAttempted;

    /** 是否已尝试发布 journal。 */
    private boolean journalAttempted;

    /** 是否已要求额外 owner 发布。 */
    private boolean participantAttempted;

    /** 完整发布是否到达最终成功点。 */
    private boolean committed;

    /** 发布或回滚失败后收集的可选回滚诊断。 */
    private String rollbackEvidence;

    /** 最终回调内捕获的可选稳定失败原因。 */
    private FillStagedCommitReasonCodeV1 failureReason;

    /** 创建一个预构造的聚合回调。 */
    private AggregatePublication(PreparedFill prepared, FillStagedCommitParticipantV1 participant) {
      this.prepared = prepared;
      this.participant = participant;
    }

    /** 返回是否已尝试任一 owner 的发布。 */
    private boolean wasAttempted() {
      return marketAttempted || attributionAttempted || journalAttempted || participantAttempted;
    }

    /** 在共享屏障内按确定性顺序发布候选；任一步失败后由外层补偿。 */
    @Override
    public void publish() {
      try {
        marketAttempted = true;
        if (!matchesCandidate(market.commit(prepared.marketCandidate), prepared.marketCandidate)) {
          throw new PublicationStepFailure("market");
        }
        checkFault(FillStagedCommitFaultPointV1.AFTER_MARKET_PUBLISH);

        attributionAttempted = true;
        if (!matchesCandidate(
            attribution.commit(prepared.attributionCandidate), prepared.attributionCandidate)) {
          throw new PublicationStepFailure("attribution");
        }
        checkFault(FillStagedCommitFaultPointV1.AFTER_ATTRIBUTION_PUBLISH);

        journalAttempted = true;
        if (!matchesCandidate(
            journal.commit(prepared.journalCandidate), prepared.journalCandidate)) {
          throw new PublicationStepFailure("journal");
        }
        checkFault(FillStagedCommitFaultPointV1.AFTER_JOURNAL_PUBLISH);

        if (participant != null) {
          participantAttempted = true;
          participant.publish();
          checkFault(FillStagedCommitFaultPointV1.AFTER_ADDITIONAL_OWNER_PUBLISH);
        }
        committed = true;
      } catch (InjectedFailure failure) {
        failureReason = FillStagedCommitReasonCodeV1.INJECTED_FAILURE;
        throw failure;
      } catch (PublicationStepFailure failure) {
        failureReason = FillStagedCommitReasonCodeV1.STALE_COMPONENT;
        throw failure;
      } catch (RuntimeException failure) {
        failureReason = FillStagedCommitReasonCodeV1.INTERNAL_INVARIANT_FAILURE;
        throw failure;
      }
    }

    /** 按逆发布顺序回滚，并合并全部补偿失败证据。 */
    @Override
    public void rollback() {
      StringBuilder failures = new StringBuilder();
      if (participantAttempted) {
        try {
          participant.rollback();
          if (participant.recoveryEvidence().isPresent()) {
            failures = appendEvidence(failures, "additional-owner");
          }
        } catch (RuntimeException exception) {
          failures = appendEvidence(failures, "additional-owner");
        }
      }
      if (journalAttempted && !rollbackJournalCandidate(prepared.journalCandidate)) {
        failures = appendEvidence(failures, "journal");
      }
      if (attributionAttempted && !rollbackAttributionCandidate(prepared.attributionCandidate)) {
        failures = appendEvidence(failures, "attribution");
      }
      if (marketAttempted && !rollbackMarketCandidate(prepared.marketCandidate)) {
        failures = appendEvidence(failures, "market");
      }
      committed = false;
      rollbackEvidence = failures.length() == 0 ? null : "rollback=" + failures.toString();
    }

    /** 追加失败 owner 名称，保持确定性且不依赖哈希 map 遍历顺序。 */
    private StringBuilder appendEvidence(StringBuilder current, String owner) {
      if (current.length() > 0) {
        current.append('+');
      }
      return current.append(owner);
    }
  }

  /** 回滚一个市场候选并报告精确失败。 */
  private boolean rollbackMarketCandidate(FillStagedComponentCandidateV1 candidate) {
    try {
      FillStagedComponentResultV1 result = market.rollback(candidate);
      return result.status() == FillStagedComponentStatusV1.DISCARDED;
    } catch (RuntimeException exception) {
      return false;
    }
  }

  /** 回滚一个归因候选并报告精确失败。 */
  private boolean rollbackAttributionCandidate(FillStagedComponentCandidateV1 candidate) {
    try {
      FillStagedComponentResultV1 result = attribution.rollback(candidate);
      return result.status() == FillStagedComponentStatusV1.DISCARDED;
    } catch (RuntimeException exception) {
      return false;
    }
  }

  /** 回滚一个 journal 候选并报告精确失败。 */
  private boolean rollbackJournalCandidate(FillStagedComponentCandidateV1 candidate) {
    try {
      FillStagedComponentResultV1 result = journal.rollback(candidate);
      return result.status() == FillStagedComponentStatusV1.DISCARDED;
    } catch (RuntimeException exception) {
      return false;
    }
  }

  /** 已完整准备的跨域候选集合及其可复用结果。 */
  private static final class PreparedFill {
    private final FillStagedComponentCandidateV1 marketCandidate;
    private final FillStagedComponentCandidateV1 attributionCandidate;
    private final FillStagedComponentCandidateV1 journalCandidate;
    private final FillStagedCommitResultV1 committedResult;
    private final FillStagedCommitContextV1 context;

    private PreparedFill(
        FillStagedComponentCandidateV1 marketCandidate,
        FillStagedComponentCandidateV1 attributionCandidate,
        FillStagedComponentCandidateV1 journalCandidate,
        FillStagedCommitResultV1 committedResult,
        FillStagedCommitContextV1 context) {
      this.marketCandidate = marketCandidate;
      this.attributionCandidate = attributionCandidate;
      this.journalCandidate = journalCandidate;
      this.committedResult = committedResult;
      this.context = context;
    }
  }

  /** 最终发布步骤返回陈旧候选时的类型化拒绝。 */
  private static final class PublicationStepFailure extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private PublicationStepFailure(String owner) {
      super(owner + " publication returned a stale candidate");
    }
  }

  /** 本地校验失败的类型化异常。 */
  private static final class PreparationFailure extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final FillStagedCommitReasonCodeV1 reasonCode;

    private PreparationFailure(FillStagedCommitReasonCodeV1 reasonCode) {
      super(reasonCode.name());
      this.reasonCode = reasonCode;
    }
  }

  /** 对测试故障钩子抛出的普通异常做显式包装。 */
  private static final class InjectedFailure extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private InjectedFailure(RuntimeException cause) {
      super(cause);
    }
  }
}
