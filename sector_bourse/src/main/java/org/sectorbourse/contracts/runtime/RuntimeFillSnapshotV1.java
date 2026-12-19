// 已提交成交运行时的不可变快照，保留完整市场状态父历史与所有者发布的成交记录；归属索引不存储，恢复时重建。
// 构造时校验历史无重复状态、记录按日志幂等键排序且身份唯一、策略与代际一致，并逐条验证记录的前后市场状态引用。
// 逐边验证市场转换：同日版本必须递增一，跨日开盘状态必须清空 tick 与消耗，成交记录不得跨日，日收盘字段保持不变。
// stateHash 用固定域字符串对历史与记录计算 SHA-256，作为成交所有者状态的规范摘要。

package org.sectorbourse.contracts.runtime;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.execution.ExecutionIntentV1;
import org.sectorbourse.contracts.execution.FillProposalV1;
import org.sectorbourse.contracts.execution.RemainderInstructionV1;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillJournalEntryV1;
import org.sectorbourse.contracts.execution.fill.FillParticipantImpactRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitClosureValidatorV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3EvidenceV1;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerTransaction;

/**
 * 已提交成交运行时的不可变直接快照。
 *
 * <p>该快照保留完整的市场状态父历史以及每个所有者发布的日志 记录。归属索引有意不存储：它们在恢复期间从记录重建。 所有嵌套市场对象均不可变并保留其规范哈希。
 */
public final class RuntimeFillSnapshotV1 {
  private static final String HASH_DOMAIN = "SECTOR_BOURSE_RUNTIME_FILL_SNAPSHOT_V1";
  private static final Comparator<FillStagedCommitRecordV1> RECORD_COMPARATOR =
      new Comparator<FillStagedCommitRecordV1>() {
        @Override
        public int compare(FillStagedCommitRecordV1 left, FillStagedCommitRecordV1 right) {
          return left.journalEntry()
              .journalIdempotencyKey()
              .compareTo(right.journalEntry().journalIdempotencyKey());
        }
      };

  private final List<FillStagedCommitMarketStateV1> marketHistory;
  private final List<FillStagedCommitRecordV1> records;
  private final FillImpactTransitionPolicyV1 impactTransitionPolicy;
  private final String stateHash;

  /**
   * 创建一个完整的成交所有者快照。
   *
   * @param marketHistory 从初始到当前的市场状态
   * @param records 按规范日志键顺序排列的已提交成交记录
   * @param impactTransitionPolicy 捕获的运行时所使用的精确影响策略
   * @throws NullPointerException 如果必需的参数或元素为 {@code null}
   * @throws IllegalArgumentException 如果历史、记录、策略或引用不一致
   */
  public RuntimeFillSnapshotV1(
      List<FillStagedCommitMarketStateV1> marketHistory,
      List<FillStagedCommitRecordV1> records,
      FillImpactTransitionPolicyV1 impactTransitionPolicy) {
    Objects.requireNonNull(marketHistory, "marketHistory");
    Objects.requireNonNull(records, "records");
    this.impactTransitionPolicy =
        Objects.requireNonNull(impactTransitionPolicy, "impactTransitionPolicy");
    if (marketHistory.isEmpty()) {
      throw new IllegalArgumentException("marketHistory must not be empty");
    }
    List<FillStagedCommitMarketStateV1> copiedHistory =
        new ArrayList<FillStagedCommitMarketStateV1>(marketHistory.size());
    for (FillStagedCommitMarketStateV1 state : marketHistory) {
      copiedHistory.add(Objects.requireNonNull(state, "marketState"));
    }
    List<FillStagedCommitRecordV1> copiedRecords =
        new ArrayList<FillStagedCommitRecordV1>(records.size());
    for (FillStagedCommitRecordV1 record : records) {
      copiedRecords.add(Objects.requireNonNull(record, "record"));
    }
    Collections.sort(copiedRecords, RECORD_COMPARATOR);
    validateRecords(copiedHistory, copiedRecords, this.impactTransitionPolicy);
    this.marketHistory = Collections.unmodifiableList(copiedHistory);
    this.records = Collections.unmodifiableList(copiedRecords);
    this.stateHash = computeHash(this);
  }

  /**
   * 返回完整的市场状态父历史。
   *
   * @return 从初始到当前排序的不可变历史
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The list and every nested market-state composite are immutable.")
  public List<FillStagedCommitMarketStateV1> marketHistory() {
    return marketHistory;
  }

  /**
   * 返回所有已提交的成交记录。
   *
   * @return 按日志键排序的不可变记录
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The list and owner-issued records are immutable.")
  public List<FillStagedCommitRecordV1> records() {
    return records;
  }

  /**
   * 返回精确的影响转换策略。
   *
   * @return 不可变策略
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "The policy is immutable.")
  public FillImpactTransitionPolicyV1 impactTransitionPolicy() {
    return impactTransitionPolicy;
  }

  /**
   * 返回对所有持久化字段的规范摘要。
   *
   * @return 小写 SHA-256 摘要
   */
  public String stateHash() {
    return stateHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof RuntimeFillSnapshotV1)) {
      return false;
    }
    RuntimeFillSnapshotV1 that = (RuntimeFillSnapshotV1) other;
    return marketHistory.equals(that.marketHistory)
        && records.equals(that.records)
        && impactTransitionPolicy.equals(that.impactTransitionPolicy)
        && stateHash.equals(that.stateHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(marketHistory, records, impactTransitionPolicy, stateHash);
  }

  private static void validateRecords(
      List<FillStagedCommitMarketStateV1> history,
      List<FillStagedCommitRecordV1> records,
      FillImpactTransitionPolicyV1 policy) {
    boolean[] coveredEdges = new boolean[Math.max(0, history.size() - 1)];
    Map<FillStagedCommitMarketStateV1, Integer> historyIndexes = new HashMap<>();
    for (int index = 0; index < history.size(); index++) {
      if (historyIndexes.put(history.get(index), Integer.valueOf(index)) != null) {
        throw new IllegalArgumentException("marketHistory contains a duplicate state");
      }
    }
    Map<Integer, FillStagedCommitRecordV1> recordsByEdge =
        new java.util.TreeMap<Integer, FillStagedCommitRecordV1>();
    Set<String> journalKeys = new TreeSet<String>();
    Set<String> fillIds = new TreeSet<String>();
    for (FillStagedCommitRecordV1 record : records) {
      String journalKey = record.journalEntry().journalIdempotencyKey();
      if (!journalKeys.add(journalKey) || !fillIds.add(record.fillId())) {
        throw new IllegalArgumentException("fill snapshot contains duplicate record identity");
      }
      if (!policy.equals(record.impactTransitionPolicy())
          || !policy.policyHash().equals(record.impactTransitionPolicyHash())) {
        throw new IllegalArgumentException("fill snapshot policy differs from record policy");
      }
      if (!record.generationId().value().equals(history.get(0).snapshot().generationId())) {
        throw new IllegalArgumentException("fill snapshot generation differs from market history");
      }
      Integer before = historyIndexes.get(record.beforeMarketState());
      Integer after = historyIndexes.get(record.afterMarketState());
      if (before == null
          || after == null
          || after.intValue() != before.intValue() + 1
          || before.intValue() >= coveredEdges.length
          || coveredEdges[before.intValue()]) {
        throw new IllegalArgumentException("fill record market history reference is invalid");
      }
      coveredEdges[before.intValue()] = true;
      recordsByEdge.put(before, record);
      FillStagedCommitClosureValidatorV1.validateRecord(record);
    }
    for (int edge = 0; edge < history.size() - 1; edge++) {
      validateMarketTransition(history.get(edge), history.get(edge + 1), recordsByEdge.get(edge));
    }
  }

  /** 在已提交的父链中验证一个基于成交或仅市场的转换。 */
  private static void validateMarketTransition(
      FillStagedCommitMarketStateV1 before,
      FillStagedCommitMarketStateV1 after,
      FillStagedCommitRecordV1 fillRecord) {
    if (!before.snapshot().instrumentId().equals(after.snapshot().instrumentId())
        || !before.snapshot().generationId().equals(after.snapshot().generationId())) {
      throw new IllegalArgumentException("market history transition identity is invalid");
    }
    boolean sameDay = before.snapshot().dayId() == after.snapshot().dayId();
    boolean nextDay = after.snapshot().dayId() == Math.addExact(before.snapshot().dayId(), 1L);
    if (!sameDay && !nextDay) {
      throw new IllegalArgumentException("market history transition day is invalid");
    }
    if (sameDay
        && (after.dayState().stateVersion() != Math.addExact(before.dayState().stateVersion(), 1L)
            || after.snapshot().stateVersion()
                != Math.addExact(before.snapshot().stateVersion(), 1L))) {
      throw new IllegalArgumentException("same-day market version transition is invalid");
    }
    if (fillRecord != null) {
      if (!sameDay) {
        throw new IllegalArgumentException("fill record cannot cross a market day");
      }
      if (!fillRecord.beforeMarketState().equals(before)
          || !fillRecord.afterMarketState().equals(after)
          || !before.participantContext().equals(after.participantContext())) {
        throw new IllegalArgumentException("fill record transition does not match history");
      }
      return;
    }
    if (nextDay) {
      if (after.snapshot().tick() != 0L
          || after.dayState().tickCursor() != 0L
          || after.dayState().dailyPlayerConsumed().units() != 0L
          || after.snapshot().dailyPlayerConsumed().units() != 0L) {
        throw new IllegalArgumentException("next-day opening state is not empty");
      }
      for (org.sectorbourse.contracts.market.Quantity consumed : after.dayState().tickConsumed()) {
        if (consumed.units() != 0L) {
          throw new IllegalArgumentException("next-day opening consumption is not empty");
        }
      }
      return;
    }

    boolean dayClose =
        after.dayState().tickCursor() == after.dayState().ticksPerDay()
            && before.dayState().tickCursor() == before.dayState().ticksPerDay() - 1L
            && after.snapshot().tick() == before.snapshot().tick()
            && after.snapshot().tick() == after.dayState().ticksPerDay() - 1L;
    if (dayClose) {
      if (after.dayState().ticksPerDay() != before.dayState().ticksPerDay()
          || !after.dayState().tickBudget().equals(before.dayState().tickBudget())
          || !after.dayState().tickConsumed().equals(before.dayState().tickConsumed())
          || !after.dayState().dailyPlayerConsumed().equals(before.dayState().dailyPlayerConsumed())
          || after.dayState().lastCommittedFillSeq() != before.dayState().lastCommittedFillSeq()
          || !after.snapshot().tickBudget().equals(before.snapshot().tickBudget())
          || !after.snapshot().dailyPlayerBudget().equals(before.snapshot().dailyPlayerBudget())
          || !after.snapshot().dailyPlayerConsumed().equals(before.snapshot().dailyPlayerConsumed())
          || !after.snapshot().cleanMark().equals(before.snapshot().cleanMark())
          || !after.snapshot().bid().equals(before.snapshot().bid())
          || !after.snapshot().ask().equals(before.snapshot().ask())
          || !after.snapshot().spreadBps().equals(before.snapshot().spreadBps())
          || !after.snapshot().effectiveSpreadBps().equals(before.snapshot().effectiveSpreadBps())
          || !after.snapshot().lotSizeUnits().equals(before.snapshot().lotSizeUnits())
          || !after.snapshot().baseVolumeAtOpen().equals(before.snapshot().baseVolumeAtOpen())
          || !after.snapshot().impactStateHash().equals(before.snapshot().impactStateHash())
          || after.snapshot().impactStateVersion() != before.snapshot().impactStateVersion()
          || !after.snapshot().liquidityPolicyHash().equals(before.snapshot().liquidityPolicyHash())
          || !after
              .snapshot()
              .marketBaseSnapshotHash()
              .equals(before.snapshot().marketBaseSnapshotHash())
          || !after
              .snapshot()
              .participantLiquidityInputHash()
              .equals(before.snapshot().participantLiquidityInputHash())
          || !after.impactState().equals(before.impactState())
          || after.instrumentStatus() != before.instrumentStatus()
          || after.availability() != before.availability()
          || !after.executablePrice().equals(before.executablePrice())
          || !after.participantContext().equals(before.participantContext())) {
        throw new IllegalArgumentException("market-only day-close transition is inconsistent");
      }
      return;
    }

    long nextTick = Math.addExact(before.snapshot().tick(), 1L);
    long expectedCursor = Math.max(before.dayState().tickCursor(), nextTick);
    if (after.snapshot().tick() != nextTick
        || after.dayState().tickCursor() != expectedCursor
        || !after.dayState().tickBudget().equals(before.dayState().tickBudget())
        || !after.dayState().tickConsumed().equals(before.dayState().tickConsumed())
        || !after.dayState().dailyPlayerConsumed().equals(before.dayState().dailyPlayerConsumed())
        || after.dayState().lastCommittedFillSeq() != before.dayState().lastCommittedFillSeq()
        || !after.snapshot().dailyPlayerConsumed().equals(before.snapshot().dailyPlayerConsumed())
        || !after.snapshot().spreadBps().equals(before.snapshot().spreadBps())
        || !after.snapshot().effectiveSpreadBps().equals(before.snapshot().effectiveSpreadBps())
        || !after.snapshot().lotSizeUnits().equals(before.snapshot().lotSizeUnits())
        || !after.snapshot().baseVolumeAtOpen().equals(before.snapshot().baseVolumeAtOpen())
        || !after.snapshot().dailyPlayerBudget().equals(before.snapshot().dailyPlayerBudget())
        || !after
            .snapshot()
            .marketBaseSnapshotHash()
            .equals(before.snapshot().marketBaseSnapshotHash())
        || !after
            .snapshot()
            .participantLiquidityInputHash()
            .equals(before.snapshot().participantLiquidityInputHash())
        || !after.impactState().equals(before.impactState())
        || after.instrumentStatus() != before.instrumentStatus()
        || after.availability() != before.availability()
        || !after.participantContext().equals(before.participantContext())
        || after.snapshot().bid().compareTo(after.snapshot().cleanMark()) > 0
        || after.snapshot().ask().compareTo(after.snapshot().cleanMark()) < 0
        || !after.executablePrice().equals(after.snapshot().cleanMark())
        || after.executablePrice().compareTo(after.snapshot().bid()) < 0
        || after.executablePrice().compareTo(after.snapshot().ask()) > 0) {
      throw new IllegalArgumentException("market-only history transition is inconsistent");
    }
  }

  private static String computeHash(RuntimeFillSnapshotV1 snapshot) {
    List<String> fields = new ArrayList<String>();
    appendPolicy(fields, snapshot.impactTransitionPolicy);
    fields.add(Integer.toString(snapshot.marketHistory.size()));
    for (FillStagedCommitMarketStateV1 state : snapshot.marketHistory) {
      appendMarketState(fields, state);
    }
    fields.add(Integer.toString(snapshot.records.size()));
    for (FillStagedCommitRecordV1 record : snapshot.records) {
      appendRecord(fields, record);
    }
    return RuntimeSnapshotDigest.sha256(HASH_DOMAIN, fields.toArray(new String[fields.size()]));
  }

  static void appendMarketState(List<String> fields, FillStagedCommitMarketStateV1 state) {
    Objects.requireNonNull(state, "state");
    fields.add(state.snapshot().snapshotHash());
    fields.add(state.dayState().liquidityDayStateHash());
    fields.add(state.impactState().impactStateHash());
    fields.add(state.instrumentStatus().name());
    fields.add(state.availability().name());
    fields.add(Long.toString(state.executablePrice().raw()));
    if (state.participantContext().isPresent()) {
      fields.add(state.participantContext().get().contextHash());
    }
  }

  static void appendPolicy(List<String> fields, FillImpactTransitionPolicyV1 policy) {
    fields.add(Integer.toString(policy.schemaVersion()));
    fields.add(Integer.toString(policy.canonicalEncodingVersion()));
    fields.add(Long.toString(policy.pressureRetentionPpm().ppm()));
    fields.add(Long.toString(policy.pressurePerTurnoverBps().minorUnits()));
    fields.add(Long.toString(policy.playerPressureCapBps().minorUnits()));
    fields.add(Long.toString(policy.regimePressureTargetBps().minorUnits()));
    fields.add(policy.mathAlgorithmVersion());
    fields.add(policy.policyHash());
  }

  static void appendRecord(List<String> fields, FillStagedCommitRecordV1 record) {
    Objects.requireNonNull(record, "record");
    fields.add(record.fillId());
    fields.add(record.accountId());
    fields.add(record.generationId().value());
    fields.add(record.impactTransitionPolicyHash());
    fields.add(record.ledgerStagingTokenId());
    fields.add(Long.toString(record.fee().minorUnits()));
    fields.add(record.beforeMarketState().snapshot().snapshotHash());
    fields.add(record.afterMarketState().snapshot().snapshotHash());
    appendIntent(fields, record.intent());
    appendProposal(fields, record.proposal());
    appendOptionalRemainder(fields, record.remainderInstruction().orElse(null));
    appendJournal(fields, record.journalEntry());
    appendAttribution(fields, record.attributionRecord());
    appendTransaction(fields, record.ledgerTransaction());
    appendOptionalStage3(fields, record.stage3Evidence().orElse(null));
  }

  private static void appendIntent(List<String> fields, ExecutionIntentV1 intent) {
    fields.add(intent.intentId());
    fields.add(intent.clientRequestId());
    fields.add(intent.generationId().value());
    fields.add(intent.instrumentId());
    fields.add(intent.side().name());
    fields.add(Long.toString(intent.quantity().units()));
    fields.add(intent.orderType().name());
    fields.add(intent.fillPolicy().name());
    appendOptionalLong(fields, optionalPrice(intent.limitPrice().orElse(null)));
    appendOptionalLong(fields, optionalPrice(intent.triggerPrice().orElse(null)));
    appendOptionalLong(
        fields,
        intent.protectionBps().isPresent()
            ? Long.valueOf(intent.protectionBps().get().minorUnits())
            : null);
    fields.add(intent.sortKey().riskPriority().name());
    fields.add(Long.toString(intent.sortKey().pricePriority().raw()));
    fields.add(Long.toString(intent.sortKey().createdMoment()));
    fields.add(Long.toString(intent.sortKey().sequenceNo()));
    fields.add(intent.sortKey().orderId());
  }

  private static void appendProposal(List<String> fields, FillProposalV1 proposal) {
    fields.add(proposal.proposalId());
    fields.add(proposal.intentId());
    fields.add(proposal.generationId().value());
    fields.add(Long.toString(proposal.tick()));
    fields.add(Long.toString(proposal.executableQuantity().units()));
    fields.add(Long.toString(proposal.referencePrice().raw()));
    fields.add(Long.toString(proposal.fillPrice().raw()));
    fields.add(Long.toString(proposal.temporaryImpactBps().minorUnits()));
    fields.add(Long.toString(proposal.requestedPermanentImpactBps().minorUnits()));
    fields.add(Long.toString(proposal.realizedPermanentImpactBps().minorUnits()));
    appendOptionalString(fields, proposal.remainderInstructionId().orElse(null));
    fields.add(proposal.participantLiquidityInputHash());
    fields.add(proposal.marketBaseSnapshotHash());
  }

  private static void appendJournal(List<String> fields, FillJournalEntryV1 journal) {
    fields.add(journal.journalIdempotencyKey());
    fields.add(journal.fillId());
    fields.add(journal.generationId().value());
    fields.add(journal.participantLiquidityInputHash());
    fields.add(journal.marketBaseSnapshotHash());
    fields.add(journal.ledgerTransactionId());
    fields.add(Long.toString(journal.expectedLedgerVersion()));
    fields.add(journal.participantImpactRecordId());
    fields.add(journal.proposalId());
    appendOptionalString(fields, journal.remainderInstructionId().orElse(null));
    fields.add(Long.toString(journal.fillQuantity().units()));
    fields.add(Long.toString(journal.fillPrice().raw()));
    fields.add(journal.snapshotBeforeHash());
    fields.add(journal.snapshotAfterHash());
    fields.add(journal.dayStateBeforeHash());
    fields.add(journal.dayStateAfterHash());
    fields.add(journal.impactStateBeforeHash());
    fields.add(journal.impactStateAfterHash());
    fields.add(journal.impactTransitionPolicyHash());
    appendOptionalString(fields, journal.stage3EvidenceHash().orElse(null));
  }

  private static void appendAttribution(
      List<String> fields, FillParticipantImpactRecordV1 attribution) {
    fields.add(attribution.participantImpactRecordId());
    fields.add(attribution.fillId());
    fields.add(attribution.generationId().value());
    fields.add(attribution.instrumentId());
    fields.add(Long.toString(attribution.tick()));
    fields.add(Long.toString(attribution.dayId()));
    fields.add(attribution.participantLiquidityInputHash());
    fields.add(attribution.marketBaseSnapshotHash());
    fields.add(Long.toString(attribution.fillQuantity().units()));
    fields.add(Long.toString(attribution.fillPrice().raw()));
    fields.add(Long.toString(attribution.tickConsumedBefore().units()));
    fields.add(Long.toString(attribution.tickConsumedAfter().units()));
    fields.add(Long.toString(attribution.dayConsumedBefore().units()));
    fields.add(Long.toString(attribution.dayConsumedAfter().units()));
    fields.add(Long.toString(attribution.permanentImpactBefore().minorUnits()));
    fields.add(Long.toString(attribution.permanentImpactAfter().minorUnits()));
    fields.add(Long.toString(attribution.inventoryPressureBefore().minorUnits()));
    fields.add(Long.toString(attribution.inventoryPressureAfter().minorUnits()));
    fields.add(attribution.snapshotBeforeHash());
    fields.add(attribution.snapshotAfterHash());
    fields.add(attribution.dayStateBeforeHash());
    fields.add(attribution.dayStateAfterHash());
    fields.add(attribution.impactStateBeforeHash());
    fields.add(attribution.impactStateAfterHash());
    fields.add(attribution.ledgerTransactionId());
  }

  private static void appendTransaction(List<String> fields, LedgerTransaction transaction) {
    fields.add(transaction.transactionId());
    fields.add(transaction.accountId());
    fields.add(transaction.idempotencyKey());
    fields.add(Long.toString(transaction.tick()));
    fields.add(transaction.kind().name());
    fields.add(transaction.status().name());
    appendOptionalString(fields, transaction.sourceEventId().orElse(null));
    appendOptionalString(fields, transaction.sourceBusinessKey().orElse(null));
    appendOptionalString(fields, transaction.terminationBatchIdentityHash().orElse(null));
    fields.add(
        transaction.settlementCashflowVersion().isPresent()
            ? Integer.toString(transaction.settlementCashflowVersion().getAsInt())
            : "0");
    fields.add(Integer.toString(transaction.postings().size()));
    for (LedgerPosting posting : transaction.postings()) {
      fields.add(posting.accountCode().name());
      fields.add(Long.toString(posting.debit().minorUnits()));
      fields.add(Long.toString(posting.credit().minorUnits()));
      appendOptionalString(fields, posting.instrumentId().orElse(null));
      appendOptionalLong(
          fields,
          posting.quantity().isPresent() ? Long.valueOf(posting.quantity().getAsLong()) : null);
      appendOptionalString(fields, posting.terminationBatchIdentityHash().orElse(null));
      fields.add(
          posting.settlementCashflowVersion().isPresent()
              ? Integer.toString(posting.settlementCashflowVersion().getAsInt())
              : "0");
      appendOptionalString(fields, posting.memoKey().orElse(null));
    }
  }

  private static void appendOptionalRemainder(
      List<String> fields, RemainderInstructionV1 remainder) {
    if (remainder == null) {
      fields.add("0");
      return;
    }
    fields.add("1");
    fields.add(remainder.remainderInstructionId());
    fields.add(remainder.intentId());
    fields.add(Long.toString(remainder.remainingQuantity().units()));
    fields.add(remainder.action().name());
    fields.add(remainder.reasonCode().name());
  }

  private static void appendOptionalStage3(
      List<String> fields, FillStagedCommitStage3EvidenceV1 evidence) {
    if (evidence == null) {
      fields.add("0");
      return;
    }
    fields.add("1");
    fields.add(evidence.accountId());
    fields.add(Long.toString(evidence.committedLotVersion()));
    fields.add(evidence.committedLotPayloadHash());
    fields.add(evidence.instrumentId());
    fields.add(Long.toString(evidence.carryingAmount().minorUnits()));
    fields.add(evidence.evidenceHash());
    appendLots(fields, evidence.committedLots());
    appendLots(fields, evidence.consumedLots());
  }

  private static void appendLots(List<String> fields, List<PositionLotV1> lots) {
    fields.add(Integer.toString(lots.size()));
    for (PositionLotV1 lot : lots) {
      fields.add(lot.lotId());
      fields.add(lot.instrumentId());
      fields.add(Long.toString(lot.signedQuantity()));
      fields.add(Long.toString(lot.openedTick()));
      fields.add(Long.toString(lot.costPerUnit().minorUnits()));
      fields.add(lot.sourceFillId());
    }
  }

  private static Long optionalPrice(org.sectorbourse.contracts.market.Price price) {
    return price == null ? null : Long.valueOf(price.raw());
  }

  private static void appendOptionalString(List<String> fields, String value) {
    fields.add(value == null ? "0" : "1");
    if (value != null) {
      fields.add(value);
    }
  }

  private static void appendOptionalLong(List<String> fields, Long value) {
    fields.add(value == null ? "0" : "1");
    if (value != null) {
      fields.add(Long.toString(value.longValue()));
    }
  }
}
