// 只读的成交闭包共享校验器，私有构造，全部为静态方法。
// 校验标识、上游市场引用哈希、预算代数、影响转换、余项闭包、日志/归因引用与账本经济性；不构造或发布记录。
// validateStageTwoContext 额外拒绝预留/损益结算账户；validateStageThreeContext 针对已提交批次证据校验 FIFO 消耗与账面金额。
// validateRecord 将已提交记录作为完整可重放对象校验，含 Stage 3 证据哈希与影响策略哈希一致性。
// 卖出方向按 openedTick 与 lotId 排序做 FIFO 批次消耗，批次不足以覆盖卖出数量时抛异常。

package org.sectorbourse.contracts.execution.fill;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.execution.ExecutionIntentV1;
import org.sectorbourse.contracts.execution.FillProposalV1;
import org.sectorbourse.contracts.execution.RemainderInstructionV1;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.FixedPointMath;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.OfflineMarketVerificationStatusV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.order.OrderQuantityRulesV1;
import org.sectorbourse.contracts.persistence.GenerationId;

/**
 * 针对填充上下文及其不可变已提交记录的共享闭包校验。
 *
 * <p>该校验器检查标识、所有上游市场引用、预算代数、精确的 影响转换、余项闭包、日志/归因引用以及账本经济性。它 有意作为只读的契约辅助工具；它不构造或发布记录。
 */
public final class FillStagedCommitClosureValidatorV1 {
  private FillStagedCommitClosureValidatorV1() {}

  /**
   * 校验一个本地构造的上下文。
   *
   * @param context 要校验的上下文
   */
  static void validateContext(FillStagedCommitContextV1 context) {
    Objects.requireNonNull(context, "context");
    validate(contextClosure(context));
  }

  /**
   * 校验 Stage 2 上下文并拒绝预留/损益结算账户。
   *
   * @param context 要校验的上下文
   */
  public static void validateStageTwoContext(FillStagedCommitContextV1 context) {
    validateContext(context);
    FillLedgerEconomicsValidator.validateStageTwo(
        context.accountId(),
        context.fillId(),
        context.beforeBudget().tick(),
        context.intent().side(),
        context.actualFillQuantity(),
        context.actualFillPrice(),
        context.fee(),
        context.ledgerTransaction());
  }

  /**
   * 针对精确的已提交批次证据校验 Stage 3 上下文。
   *
   * @param context 要校验的上下文
   * @param evidence 精确的已提交批次证据
   */
  public static void validateStageThreeContext(
      FillStagedCommitContextV1 context, FillStagedCommitStage3EvidenceV1 evidence) {
    validateContext(context);
    validateStageThreeEvidence(context, evidence);
  }

  /**
   * 将一个已提交的填充记录校验为完整的可重放对象。
   *
   * @param record 要校验的已提交记录
   * @throws NullPointerException 如果必需的记录字段为 {@code null}
   * @throws IllegalArgumentException 如果任何标识、引用、哈希、预算、影响或账本 闭包不一致
   */
  public static void validateRecord(FillStagedCommitRecordV1 record) {
    Objects.requireNonNull(record, "record");
    FillContractText.requireIdentifier(record.ledgerStagingTokenId(), "ledgerStagingTokenId", 128);
    if (!record.impactTransitionPolicyHash().equals(record.impactTransitionPolicy().policyHash())) {
      throw new IllegalArgumentException("record impact policy hash is inconsistent");
    }
    if (record.stage3Evidence().isPresent()
            != record.journalEntry().stage3EvidenceHash().isPresent()
        || (record.stage3Evidence().isPresent()
            && !record
                .journalEntry()
                .stage3EvidenceHash()
                .get()
                .equals(record.stage3Evidence().get().evidenceHash()))) {
      throw new IllegalArgumentException("record Stage 3 evidence hash is inconsistent");
    }
    validate(recordClosure(record));
    if (record.stage3Evidence().isPresent()) {
      validateStageThreeEvidence(recordContext(record), record.stage3Evidence().get());
    }
  }

  /**
   * 校验已提交记录的冲击状态确实由冻结策略和成交输入推导得出。
   *
   * @param record 已提交成交记录
   * @param priceTransition 由 Rust 单源提供的价格与冲击转移端口
   */
  public static void validateRecordImpactTransition(
      FillStagedCommitRecordV1 record,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition) {
    validateImpactTransition(
        recordClosure(Objects.requireNonNull(record, "record")), priceTransition);
  }

  /** 从已提交记录构造统一闭包形状。 */
  private static Closure recordClosure(FillStagedCommitRecordV1 record) {
    FillParticipantImpactRecordV1 attribution = record.attributionRecord();
    FillJournalEntryV1 journal = record.journalEntry();
    Quantity tickConsumedBefore = attribution.tickConsumedBefore();
    Quantity dayConsumedBefore = attribution.dayConsumedBefore();
    Quantity tickConsumedAfter = attribution.tickConsumedAfter();
    Quantity dayConsumedAfter = attribution.dayConsumedAfter();
    FillStagedCommitBudgetStateV1 beforeBudget =
        new FillStagedCommitBudgetStateV1(
            attribution.tick(),
            attribution.dayId(),
            tickConsumedBefore,
            dayConsumedBefore,
            record.beforeMarketState().impactState().lastFillSeq());
    FillStagedCommitBudgetStateV1 afterBudget =
        new FillStagedCommitBudgetStateV1(
            attribution.tick(),
            attribution.dayId(),
            tickConsumedAfter,
            dayConsumedAfter,
            record.afterMarketState().impactState().lastFillSeq());
    return new Closure(
        record.fillId(),
        record.accountId(),
        record.generationId(),
        journal.participantLiquidityInputHash(),
        journal.marketBaseSnapshotHash(),
        beforeBudget,
        afterBudget,
        record.beforeMarketState(),
        record.afterMarketState(),
        record.afterMarketState().impactState(),
        record.impactTransitionPolicy(),
        record.proposal().executableQuantity(),
        record.proposal().fillPrice(),
        record.fee(),
        record.intent(),
        record.proposal(),
        record.remainderInstruction().orElse(null),
        record.ledgerTransaction(),
        record.attributionRecord().participantImpactRecordId(),
        journal.journalIdempotencyKey(),
        record.ledgerStagingTokenId(),
        attribution,
        journal);
  }

  /** 从不可变成交上下文构造统一闭包形状。 */
  private static Closure contextClosure(FillStagedCommitContextV1 context) {
    return new Closure(
        context.fillId(),
        context.accountId(),
        context.generationId(),
        context.participantLiquidityInputHash(),
        context.marketBaseSnapshotHash(),
        context.beforeBudget(),
        context.afterBudget(),
        context.beforeMarketState(),
        null,
        context.afterImpactState(),
        context.impactTransitionPolicy(),
        context.actualFillQuantity(),
        context.actualFillPrice(),
        context.fee(),
        context.intent(),
        context.proposal(),
        context.remainderInstruction().orElse(null),
        context.ledgerTransaction(),
        context.participantImpactRecordId(),
        context.journalIdempotencyKey(),
        null,
        null,
        null);
  }

  /** 校验特定于 Stage 3 上下文的批次与账本闭包。 */
  private static void validateStageThreeEvidence(
      FillStagedCommitContextV1 context, FillStagedCommitStage3EvidenceV1 evidence) {
    Objects.requireNonNull(evidence, "stage3Evidence");
    if (!context.accountId().equals(evidence.accountId())
        || !context.intent().instrumentId().equals(evidence.instrumentId())) {
      throw new IllegalArgumentException("Stage 3 evidence account or instrument is inconsistent");
    }
    if (context.intent().side() == org.sectorbourse.contracts.execution.OrderSide.BUY) {
      if (!evidence.consumedLots().isEmpty() || !evidence.carryingAmount().isZero()) {
        throw new IllegalArgumentException("buy fill must not consume committed lots");
      }
    } else {
      List<PositionLotV1> expectedConsumed =
          fifoConsumedLots(
              evidence.committedLots(),
              evidence.instrumentId(),
              context.actualFillQuantity().units());
      if (!expectedConsumed.equals(evidence.consumedLots())
          || evidence.consumedQuantity() != context.actualFillQuantity().units()
          || !evidence.carryingAmount().equals(carryingAmount(expectedConsumed))) {
        throw new IllegalArgumentException("sell FIFO lot evidence is inconsistent");
      }
    }
    FillLedgerEconomicsValidator.validateStageThree(
        context.accountId(),
        context.fillId(),
        context.beforeBudget().tick(),
        context.intent().side(),
        context.actualFillQuantity(),
        context.actualFillPrice(),
        context.fee(),
        context.ledgerTransaction(),
        evidence.instrumentId(),
        evidence.carryingAmount());
  }

  /** 从已提交记录构建上下文形状的闭包以用于证据校验。 */
  private static FillStagedCommitContextV1 recordContext(FillStagedCommitRecordV1 record) {
    Quantity tickBefore = record.attributionRecord().tickConsumedBefore();
    Quantity dayBefore = record.attributionRecord().dayConsumedBefore();
    Quantity tickAfter = record.attributionRecord().tickConsumedAfter();
    Quantity dayAfter = record.attributionRecord().dayConsumedAfter();
    FillStagedCommitBudgetStateV1 before =
        new FillStagedCommitBudgetStateV1(
            record.attributionRecord().tick(),
            record.attributionRecord().dayId(),
            tickBefore,
            dayBefore,
            record.beforeMarketState().impactState().lastFillSeq());
    FillStagedCommitBudgetStateV1 after =
        new FillStagedCommitBudgetStateV1(
            record.attributionRecord().tick(),
            record.attributionRecord().dayId(),
            tickAfter,
            dayAfter,
            record.afterMarketState().impactState().lastFillSeq());
    return new FillStagedCommitContextV1(
        record.fillId(),
        record.accountId(),
        record.generationId(),
        record.journalEntry().participantLiquidityInputHash(),
        record.journalEntry().marketBaseSnapshotHash(),
        before,
        after,
        record.beforeMarketState(),
        record.afterMarketState().impactState(),
        record.impactTransitionPolicy(),
        record.proposal().executableQuantity(),
        record.proposal().fillPrice(),
        record.fee(),
        record.intent(),
        record.proposal(),
        record.remainderInstruction().orElse(null),
        record.ledgerTransaction(),
        org.sectorbourse.contracts.ledger.LedgerPartitionVersion.of(
            record.journalEntry().expectedLedgerVersion()),
        record.attributionRecord().participantImpactRecordId(),
        record.journalEntry().journalIdempotencyKey());
  }

  /** 选择精确的 FIFO 已消耗批次份额。 */
  private static List<PositionLotV1> fifoConsumedLots(
      List<PositionLotV1> committedLots, String instrumentId, long quantity) {
    long remaining = quantity;
    List<PositionLotV1> consumed = new ArrayList<PositionLotV1>();
    List<PositionLotV1> ordered = new ArrayList<PositionLotV1>(committedLots);
    Collections.sort(
        ordered,
        new java.util.Comparator<PositionLotV1>() {
          @Override
          public int compare(PositionLotV1 left, PositionLotV1 right) {
            int compared = Long.compare(left.openedTick(), right.openedTick());
            return compared != 0 ? compared : left.lotId().compareTo(right.lotId());
          }
        });
    for (PositionLotV1 lot : ordered) {
      if (remaining == 0L || !lot.instrumentId().equals(instrumentId)) {
        continue;
      }
      long quantityToConsume = Math.min(remaining, lot.signedQuantity());
      remaining -= quantityToConsume;
      consumed.add(
          new PositionLotV1(
              lot.lotId(),
              lot.instrumentId(),
              quantityToConsume,
              lot.openedTick(),
              lot.costPerUnit(),
              lot.sourceFillId()));
    }
    if (remaining != 0L) {
      throw new IllegalArgumentException("committed lots do not cover the sell quantity");
    }
    return Collections.unmodifiableList(consumed);
  }

  /** 返回已消耗份额的精确账面金额。 */
  private static Money carryingAmount(List<PositionLotV1> consumed) {
    Money total = Money.zero();
    for (PositionLotV1 lot : consumed) {
      total =
          total.plus(
              Money.ofMinorUnits(
                  Math.multiplyExact(lot.costPerUnit().minorUnits(), lot.signedQuantity())));
    }
    return total;
  }

  private static void validate(Closure value) {
    validateTextFields(value);
    validateMarketObjects(value);
    validateImpactPolicyHash(value);
    validateBudgetFences(value);
    validateIdentityFences(value);
    validateProposalAndRemainder(value);
    FillLedgerEconomicsValidator.validate(
        value.accountId,
        value.fillId,
        value.beforeBudget.tick(),
        value.intent.side(),
        value.quantity,
        value.price,
        value.fee,
        value.ledgerTransaction);
    validateChildRecords(value);
  }

  private static void validateTextFields(Closure value) {
    FillContractText.requireIdentifier(value.fillId, "fillId", 128);
    FillContractText.requireIdentifier(value.accountId, "accountId", 64);
    FillContractText.requireSha256(
        value.participantLiquidityInputHash, "participantLiquidityInputHash");
    FillContractText.requireSha256(value.marketBaseSnapshotHash, "marketBaseSnapshotHash");
    FillContractText.requireIdentifier(value.impactRecordId, "participantImpactRecordId", 128);
    FillContractText.requireIdentifier(value.journalIdempotencyKey, "journalIdempotencyKey", 256);
    if (value.ledgerStagingTokenId != null) {
      FillContractText.requireIdentifier(value.ledgerStagingTokenId, "ledgerStagingTokenId", 128);
    }
  }

  private static void validateMarketObjects(Closure value) {
    LiquiditySnapshot beforeSnapshot = value.beforeMarketState.snapshot();
    LiquidityDayState beforeDay = value.beforeMarketState.dayState();
    ImpactState beforeImpact = value.beforeMarketState.impactState();
    requireHash(MarketObjectHashVerifier.verifyLiquiditySnapshot(beforeSnapshot));
    requireHash(MarketObjectHashVerifier.verifyLiquidityDayState(beforeDay));
    requireHash(MarketObjectHashVerifier.verifyImpactState(beforeImpact));
    requireHash(MarketObjectHashVerifier.verifyImpactState(value.afterImpact));
    validateImpactSnapshotProjection(beforeSnapshot, beforeImpact, "before");
    validateDaySnapshotReferences(beforeSnapshot, beforeDay);

    if (value.afterMarketState != null) {
      LiquiditySnapshot afterSnapshot = value.afterMarketState.snapshot();
      LiquidityDayState afterDay = value.afterMarketState.dayState();
      ImpactState afterImpact = value.afterMarketState.impactState();
      requireHash(MarketObjectHashVerifier.verifyLiquiditySnapshot(afterSnapshot));
      requireHash(MarketObjectHashVerifier.verifyLiquidityDayState(afterDay));
      requireHash(MarketObjectHashVerifier.verifyImpactState(afterImpact));
      if (!afterImpact.equals(value.afterImpact)) {
        throw new IllegalArgumentException("record after impact state is not the stored state");
      }
      validateImpactSnapshotProjection(afterSnapshot, afterImpact, "after");
      validateDaySnapshotReferences(afterSnapshot, afterDay);
      validateUnchangedUpstreamReferences(beforeSnapshot, afterSnapshot);
      validateUnchangedDayReferences(beforeDay, afterDay);
    }
  }

  private static void validateImpactSnapshotProjection(
      LiquiditySnapshot snapshot, ImpactState impact, String label) {
    if (!snapshot.impactStateHash().equals(impact.impactStateHash())
        || snapshot.impactStateVersion() != impact.stateVersion()
        || !snapshot.permanentImpact().equals(impact.permanentImpact())
        || !snapshot.permanentImpactCapBps().equals(impact.permanentImpactCapBps())
        || !snapshot.inventoryPressureBps().equals(impact.inventoryPressureBps())
        || !snapshot.inventoryPressureCapBps().equals(impact.inventoryPressureCapBps())) {
      throw new IllegalArgumentException(label + " snapshot impact projection is inconsistent");
    }
  }

  private static void validateDaySnapshotReferences(
      LiquiditySnapshot snapshot, LiquidityDayState dayState) {
    if (snapshot.tick() < 0L
        || snapshot.tick() >= (long) dayState.ticksPerDay()
        || snapshot.tick() > Integer.MAX_VALUE) {
      throw new IllegalArgumentException("snapshot tick is outside the day");
    }
    if (!snapshot.instrumentId().equals(dayState.instrumentId())
        || snapshot.dayId() != dayState.dayId()
        || !snapshot.generationId().equals(dayState.generationId())
        || snapshot.liquidityPolicyVersion() != dayState.liquidityPolicyVersion()
        || !snapshot.liquidityPolicyHash().equals(dayState.liquidityPolicyHash())
        || !snapshot.participantOpenInputId().equals(dayState.participantOpenInputId())
        || !snapshot.participantOpenInputHash().equals(dayState.participantOpenInputHash())
        || !snapshot.baseVolumeAtOpen().equals(dayState.baseVolumeAtOpen())
        || snapshot.lotSizeUnits().units() <= 0L
        || snapshot.dailyPlayerBudget().units() != dayState.dailyPlayerBudget().units()
        || snapshot.dailyPlayerConsumed().units() != dayState.dailyPlayerConsumed().units()
        || snapshot.tickBudget().units()
            != dayState.tickBudget().get((int) snapshot.tick()).units()) {
      throw new IllegalArgumentException("snapshot/day-state upstream references disagree");
    }
  }

  private static void validateUnchangedUpstreamReferences(
      LiquiditySnapshot before, LiquiditySnapshot after) {
    if (!before.instrumentId().equals(after.instrumentId())
        || before.dayId() != after.dayId()
        || !before.generationId().equals(after.generationId())
        || !before.cleanMark().equals(after.cleanMark())
        || !before.liquidityPolicyHash().equals(after.liquidityPolicyHash())
        || before.liquidityPolicyVersion() != after.liquidityPolicyVersion()
        || !before.marketBaseSnapshotHash().equals(after.marketBaseSnapshotHash())
        || !before.participantOpenInputId().equals(after.participantOpenInputId())
        || !before.participantOpenInputHash().equals(after.participantOpenInputHash())
        || !before.participantLiquidityInputId().equals(after.participantLiquidityInputId())
        || !before.participantLiquidityInputHash().equals(after.participantLiquidityInputHash())
        || !before.baseVolumeAtOpen().equals(after.baseVolumeAtOpen())
        || !before.tickBudget().equals(after.tickBudget())
        || !before.dailyPlayerBudget().equals(after.dailyPlayerBudget())) {
      throw new IllegalArgumentException("before/after snapshot upstream references disagree");
    }
  }

  private static void validateUnchangedDayReferences(
      LiquidityDayState before, LiquidityDayState after) {
    if (!before.instrumentId().equals(after.instrumentId())
        || before.dayId() != after.dayId()
        || !before.generationId().equals(after.generationId())
        || before.liquidityPolicyVersion() != after.liquidityPolicyVersion()
        || !before.liquidityPolicyHash().equals(after.liquidityPolicyHash())
        || !before.participantOpenInputId().equals(after.participantOpenInputId())
        || !before.participantOpenInputHash().equals(after.participantOpenInputHash())
        || !before.baseVolumeAtOpen().equals(after.baseVolumeAtOpen())
        || before.ticksPerDay() != after.ticksPerDay()
        || before.tickAllocationPolicyVersion() != after.tickAllocationPolicyVersion()
        || !before.tickAllocationPolicyHash().equals(after.tickAllocationPolicyHash())
        || !before.tickCumulativeBudget().equals(after.tickCumulativeBudget())
        || !before.tickBudget().equals(after.tickBudget())
        || !before.tickAllocationCurveHash().equals(after.tickAllocationCurveHash())
        || !before.effectivePlayerParticipationPpm().equals(after.effectivePlayerParticipationPpm())
        || !before.dailyPlayerBudget().equals(after.dailyPlayerBudget())) {
      throw new IllegalArgumentException("before/after day-state upstream references disagree");
    }
  }

  private static void validateImpactPolicyHash(Closure value) {
    Objects.requireNonNull(value.impactPolicy, "impactTransitionPolicy");
    if (!value
            .impactPolicy
            .mathAlgorithmVersion()
            .equals(value.beforeMarketState.impactState().mathAlgorithmVersion())
        || !value
            .impactPolicy
            .mathAlgorithmVersion()
            .equals(value.afterImpact.mathAlgorithmVersion())) {
      throw new IllegalArgumentException("impact policy mathematics version is inconsistent");
    }
    if (!FillImpactTransitionCanonicalHash.policyHash(value.impactPolicy)
        .equals(value.impactPolicy.policyHash())) {
      throw new IllegalArgumentException("impact policy hash does not re-derive");
    }
  }

  private static void validateBudgetFences(Closure value) {
    LiquiditySnapshot beforeSnapshot = value.beforeMarketState.snapshot();
    LiquidityDayState beforeDay = value.beforeMarketState.dayState();
    FillStagedCommitBudgetStateV1 beforeBudget = value.beforeBudget;
    FillStagedCommitBudgetStateV1 afterBudget = value.afterBudget;
    if (beforeBudget.tick() != afterBudget.tick()
        || beforeBudget.dayId() != afterBudget.dayId()
        || beforeBudget.tick() != beforeSnapshot.tick()
        || beforeBudget.dayId() != beforeSnapshot.dayId()
        || beforeBudget.dayId() != beforeDay.dayId()
        || beforeBudget.tick() < value.beforeMarketState.impactState().lastDecayTick()
        || beforeBudget.tick() > Integer.MAX_VALUE) {
      throw new IllegalArgumentException("fill budget identity or decay fence is inconsistent");
    }
    int tickIndex = (int) beforeBudget.tick();
    if (tickIndex >= beforeDay.ticksPerDay()
        || !beforeBudget.tickConsumed().equals(beforeDay.tickConsumed().get(tickIndex))
        || !beforeBudget.dayConsumed().equals(beforeDay.dailyPlayerConsumed())
        || !beforeBudget.dayConsumed().equals(beforeSnapshot.dailyPlayerConsumed())
        || !beforeSnapshot.tickBudget().equals(beforeDay.tickBudget().get(tickIndex))
        || beforeBudget.fillSequence() != beforeDay.lastCommittedFillSeq()
        || beforeBudget.fillSequence() != value.beforeMarketState.impactState().lastFillSeq()
        || value.quantity.units() <= 0L
        || !OrderQuantityRulesV1.isValidQuantity(
            value.intent.side(), value.quantity.units(), beforeSnapshot.lotSizeUnits().units())
        || value.quantity.units() > value.intent.quantity().units()
        || value.quantity.units()
            > beforeDay.tickBudget().get(tickIndex).units() - beforeBudget.tickConsumed().units()
        || value.quantity.units()
            > beforeDay.dailyPlayerBudget().units() - beforeBudget.dayConsumed().units()
        || FixedPointMath.checkedSubtract(
                afterBudget.tickConsumed().units(), beforeBudget.tickConsumed().units())
            != value.quantity.units()
        || FixedPointMath.checkedSubtract(
                afterBudget.dayConsumed().units(), beforeBudget.dayConsumed().units())
            != value.quantity.units()
        || FixedPointMath.checkedSubtract(afterBudget.fillSequence(), beforeBudget.fillSequence())
            != 1L
        || afterBudget.tickConsumed().units() > beforeDay.tickBudget().get(tickIndex).units()
        || afterBudget.dayConsumed().units() > beforeDay.dailyPlayerBudget().units()) {
      throw new IllegalArgumentException("fill budget conservation is inconsistent");
    }
    if (value.afterMarketState != null) {
      LiquidityDayState afterDay = value.afterMarketState.dayState();
      LiquiditySnapshot afterSnapshot = value.afterMarketState.snapshot();
      long expectedCursor = Math.max(beforeDay.tickCursor(), beforeBudget.tick() + 1L);
      if (afterDay.tickCursor() != expectedCursor
          || !afterDay.tickConsumed().get(tickIndex).equals(afterBudget.tickConsumed())
          || !afterDay.dailyPlayerConsumed().equals(afterBudget.dayConsumed())
          || !afterSnapshot.dailyPlayerConsumed().equals(afterBudget.dayConsumed())
          || afterSnapshot.tick() != beforeSnapshot.tick()
          || afterDay.lastCommittedFillSeq() != afterBudget.fillSequence()
          || afterDay.baseVolumeAtOpen().units() <= 0L) {
        throw new IllegalArgumentException("after market-state budget projection is inconsistent");
      }
    }
  }

  private static void validateIdentityFences(Closure value) {
    if (!value.fillId.equals(value.attribution == null ? value.fillId : value.attribution.fillId())
        || (value.journal != null && !value.fillId.equals(value.journal.fillId()))
        || !value.generationId.equals(value.intent.generationId())
        || !value.generationId.equals(value.proposal.generationId())
        || !value.generationId.value().equals(value.beforeMarketState.snapshot().generationId())
        || !value.generationId.value().equals(value.beforeMarketState.dayState().generationId())
        || !value.intent.intentId().equals(value.proposal.intentId())
        || !value.intent.instrumentId().equals(value.beforeMarketState.snapshot().instrumentId())
        || !value.intent.instrumentId().equals(value.beforeMarketState.dayState().instrumentId())
        || !value.intent.instrumentId().equals(value.beforeMarketState.impactState().instrumentId())
        || !value.intent.instrumentId().equals(value.afterImpact.instrumentId())
        || value.intent.sortKey().createdMoment() > value.beforeBudget.tick()
        || value.proposal.tick() != value.beforeBudget.tick()
        || !value.participantLiquidityInputHash.equals(
            value.beforeMarketState.snapshot().participantLiquidityInputHash())
        || !value.participantLiquidityInputHash.equals(
            value.proposal.participantLiquidityInputHash())
        || !value.marketBaseSnapshotHash.equals(
            value.beforeMarketState.snapshot().marketBaseSnapshotHash())
        || !value.marketBaseSnapshotHash.equals(value.proposal.marketBaseSnapshotHash())
        || !value.intent.instrumentId().equals(value.beforeMarketState.snapshot().instrumentId())
        || !value.intent.instrumentId().equals(value.beforeMarketState.dayState().instrumentId())
        || !value.intent.instrumentId().equals(value.afterImpact.instrumentId())) {
      throw new IllegalArgumentException("fill identity or upstream hash closure is inconsistent");
    }
    if (value.afterMarketState != null
        && (!value.generationId.value().equals(value.afterMarketState.snapshot().generationId())
            || !value.generationId.value().equals(value.afterMarketState.dayState().generationId())
            || !value.intent.instrumentId().equals(value.afterMarketState.snapshot().instrumentId())
            || !value.intent.instrumentId().equals(value.afterMarketState.dayState().instrumentId())
            || !value
                .intent
                .instrumentId()
                .equals(value.afterMarketState.impactState().instrumentId()))) {
      throw new IllegalArgumentException("after-state identity closure is inconsistent");
    }
  }

  private static void validateProposalAndRemainder(Closure value) {
    if (!value.quantity.equals(value.proposal.executableQuantity())
        || !value.price.equals(value.proposal.fillPrice())
        || value.proposal.realizedPermanentImpactBps().minorUnits() < 0L
        || value.proposal.temporaryImpactBps().minorUnits() < 0L
        || value.proposal.requestedPermanentImpactBps().minorUnits() < 0L) {
      throw new IllegalArgumentException("actual fill does not match the proposal");
    }
    if (value.remainder == null) {
      if (value.proposal.remainderInstructionId().isPresent()) {
        throw new IllegalArgumentException("a partial proposal requires a remainder instruction");
      }
      return;
    }
    if (!value.proposal.remainderInstructionId().isPresent()
        || !value
            .proposal
            .remainderInstructionId()
            .get()
            .equals(value.remainder.remainderInstructionId())
        || !value.intent.intentId().equals(value.remainder.intentId())) {
      throw new IllegalArgumentException("proposal remainder closure is inconsistent");
    }
  }

  private static void validateChildRecords(Closure value) {
    if (value.attribution == null || value.journal == null) {
      return;
    }
    if (value.ledgerStagingTokenId != null) {
      FillContractText.requireIdentifier(value.ledgerStagingTokenId, "ledgerStagingTokenId", 128);
    }
    FillParticipantImpactRecordV1 attribution = value.attribution;
    FillJournalEntryV1 journal = value.journal;
    String canonicalKey =
        FillStagedCommitContextV1.canonicalJournalIdempotencyKey(
            value.generationId,
            value.fillId,
            value.ledgerTransaction.transactionId(),
            value.impactRecordId);
    if (!canonicalKey.equals(value.journalIdempotencyKey)
        || !value.journalIdempotencyKey.equals(journal.journalIdempotencyKey())
        || !value.fillId.equals(attribution.fillId())
        || !value.generationId.equals(attribution.generationId())
        || !value.generationId.equals(journal.generationId())
        || !value.intent.instrumentId().equals(attribution.instrumentId())
        || attribution.tick() != value.beforeBudget.tick()
        || attribution.dayId() != value.beforeBudget.dayId()
        || !attribution.participantLiquidityInputHash().equals(value.participantLiquidityInputHash)
        || !attribution.marketBaseSnapshotHash().equals(value.marketBaseSnapshotHash)
        || !attribution.fillQuantity().equals(value.quantity)
        || !attribution.fillPrice().equals(value.price)
        || !value.ledgerTransaction.transactionId().equals(attribution.ledgerTransactionId())
        || !value.ledgerTransaction.transactionId().equals(journal.ledgerTransactionId())
        || !value.impactRecordId.equals(journal.participantImpactRecordId())
        || !value.proposal.proposalId().equals(journal.proposalId())
        || !journal.fillQuantity().equals(value.quantity)
        || !journal.fillPrice().equals(value.price)
        || !journal.impactTransitionPolicyHash().equals(value.impactPolicy.policyHash())
        || !journal.snapshotBeforeHash().equals(value.beforeMarketState.snapshot().snapshotHash())
        || !journal.snapshotAfterHash().equals(value.afterMarketState.snapshot().snapshotHash())
        || !journal
            .dayStateBeforeHash()
            .equals(value.beforeMarketState.dayState().liquidityDayStateHash())
        || !journal
            .dayStateAfterHash()
            .equals(value.afterMarketState.dayState().liquidityDayStateHash())
        || !journal
            .impactStateBeforeHash()
            .equals(value.beforeMarketState.impactState().impactStateHash())
        || !journal
            .impactStateAfterHash()
            .equals(value.afterMarketState.impactState().impactStateHash())
        || !remainderId(value).equals(journal.remainderInstructionId().orElse(""))
        || !attribution.snapshotBeforeHash().equals(journal.snapshotBeforeHash())
        || !attribution.snapshotAfterHash().equals(journal.snapshotAfterHash())
        || !attribution.dayStateBeforeHash().equals(journal.dayStateBeforeHash())
        || !attribution.dayStateAfterHash().equals(journal.dayStateAfterHash())
        || !attribution.impactStateBeforeHash().equals(journal.impactStateBeforeHash())
        || !attribution.impactStateAfterHash().equals(journal.impactStateAfterHash())
        || !attribution
            .permanentImpactBefore()
            .equals(value.beforeMarketState.impactState().permanentImpact())
        || !attribution
            .permanentImpactAfter()
            .equals(value.afterMarketState.impactState().permanentImpact())
        || !attribution
            .inventoryPressureBefore()
            .equals(value.beforeMarketState.impactState().inventoryPressureBps())
        || !attribution
            .inventoryPressureAfter()
            .equals(value.afterMarketState.impactState().inventoryPressureBps())) {
      throw new IllegalArgumentException("journal or attribution closure is inconsistent");
    }
  }

  private static String remainderId(Closure value) {
    return value.remainder == null ? "" : value.remainder.remainderInstructionId();
  }

  /** 通过显式 Rust 端口校验成交前后的冲击状态推导关系。 */
  private static void validateImpactTransition(
      Closure value, FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition) {
    Objects.requireNonNull(priceTransition, "priceTransition");
    ImpactState expected;
    try {
      expected =
          priceTransition.transitionImpact(
              value.impactPolicy,
              value.beforeMarketState.impactState(),
              value.intent.side(),
              value.quantity,
              value.beforeMarketState.snapshot().baseVolumeAtOpen(),
              value.participantLiquidityInputHash,
              value.fillId,
              value.beforeBudget.tick(),
              value.afterBudget.fillSequence(),
              value.proposal.realizedPermanentImpactBps(),
              value.afterImpact.stateVersion());
    } catch (RuntimeException exception) {
      throw new IllegalArgumentException("impact transition proof is invalid", exception);
    }
    if (!expected.equals(value.afterImpact)) {
      throw new IllegalArgumentException("impact transition proof does not match the after state");
    }
  }

  private static void requireHash(
      MarketObjectHashVerifier.MarketObjectHashVerificationResultV1 result) {
    if (result.status() != OfflineMarketVerificationStatusV1.MATCH) {
      throw new IllegalArgumentException("market object hash does not re-derive");
    }
  }

  /** 上下文与记录闭包检查所共享的值。 */
  private static final class Closure {
    private final String fillId;
    private final String accountId;
    private final GenerationId generationId;
    private final String participantLiquidityInputHash;
    private final String marketBaseSnapshotHash;
    private final FillStagedCommitBudgetStateV1 beforeBudget;
    private final FillStagedCommitBudgetStateV1 afterBudget;
    private final FillStagedCommitMarketStateV1 beforeMarketState;
    private final FillStagedCommitMarketStateV1 afterMarketState;
    private final ImpactState afterImpact;
    private final FillImpactTransitionPolicyV1 impactPolicy;
    private final Quantity quantity;
    private final Price price;
    private final Money fee;
    private final ExecutionIntentV1 intent;
    private final FillProposalV1 proposal;
    private final RemainderInstructionV1 remainder;
    private final LedgerTransaction ledgerTransaction;
    private final String impactRecordId;
    private final String journalIdempotencyKey;
    private final String ledgerStagingTokenId;
    private final FillParticipantImpactRecordV1 attribution;
    private final FillJournalEntryV1 journal;

    private Closure(
        String fillId,
        String accountId,
        GenerationId generationId,
        String participantLiquidityInputHash,
        String marketBaseSnapshotHash,
        FillStagedCommitBudgetStateV1 beforeBudget,
        FillStagedCommitBudgetStateV1 afterBudget,
        FillStagedCommitMarketStateV1 beforeMarketState,
        FillStagedCommitMarketStateV1 afterMarketState,
        ImpactState afterImpact,
        FillImpactTransitionPolicyV1 impactPolicy,
        Quantity quantity,
        Price price,
        Money fee,
        ExecutionIntentV1 intent,
        FillProposalV1 proposal,
        RemainderInstructionV1 remainder,
        LedgerTransaction ledgerTransaction,
        String impactRecordId,
        String journalIdempotencyKey,
        String ledgerStagingTokenId,
        FillParticipantImpactRecordV1 attribution,
        FillJournalEntryV1 journal) {
      this.fillId = Objects.requireNonNull(fillId, "fillId");
      this.accountId = Objects.requireNonNull(accountId, "accountId");
      this.generationId = Objects.requireNonNull(generationId, "generationId");
      this.participantLiquidityInputHash =
          Objects.requireNonNull(participantLiquidityInputHash, "participantLiquidityInputHash");
      this.marketBaseSnapshotHash =
          Objects.requireNonNull(marketBaseSnapshotHash, "marketBaseSnapshotHash");
      this.beforeBudget = Objects.requireNonNull(beforeBudget, "beforeBudget");
      this.afterBudget = Objects.requireNonNull(afterBudget, "afterBudget");
      this.beforeMarketState = Objects.requireNonNull(beforeMarketState, "beforeMarketState");
      this.afterMarketState = afterMarketState;
      this.afterImpact = Objects.requireNonNull(afterImpact, "afterImpact");
      this.impactPolicy = Objects.requireNonNull(impactPolicy, "impactPolicy");
      this.quantity = Objects.requireNonNull(quantity, "quantity");
      this.price = Objects.requireNonNull(price, "price");
      this.fee = Objects.requireNonNull(fee, "fee");
      this.intent = Objects.requireNonNull(intent, "intent");
      this.proposal = Objects.requireNonNull(proposal, "proposal");
      this.remainder = remainder;
      this.ledgerTransaction = Objects.requireNonNull(ledgerTransaction, "ledgerTransaction");
      this.impactRecordId = Objects.requireNonNull(impactRecordId, "impactRecordId");
      this.journalIdempotencyKey =
          Objects.requireNonNull(journalIdempotencyKey, "journalIdempotencyKey");
      this.ledgerStagingTokenId = ledgerStagingTokenId;
      this.attribution = attribution;
      this.journal = journal;
    }
  }
}
