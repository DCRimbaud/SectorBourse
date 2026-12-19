/*
 * 职责：将公司目录股票主键迁移应用到账本、持仓、订单证据和多市场成交 owner。
 * 边界：只生成新的不可变对象，不发布 runtime、不修改旧快照；未命中映射的对象保持原实例。
 * 失败语义：历史状态引用、持仓载荷哈希或成交闭包不闭合时拒绝返回半成品。
 */
package org.sectorbourse.application.company;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.sectorbourse.application.execution.fill.FillStagedCommitRecordFactoryV1;
import org.sectorbourse.contracts.account.PositionLotPayloadHashVerifier;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.company.CompanyCatalogInstrumentMigrationMapV1;
import org.sectorbourse.contracts.execution.ExecutionIntentV1;
import org.sectorbourse.contracts.execution.RemainderInstructionV1;
import org.sectorbourse.contracts.execution.fill.FillJournalEntryV1;
import org.sectorbourse.contracts.execution.fill.FillParticipantImpactRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3EvidenceV1;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.ReservationV1;
import org.sectorbourse.contracts.participant.ConflictAdaptationStateV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.runtime.RuntimeCashOrderSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeCashOrderSnapshotV1.OrderEventBucketV1;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeLedgerSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeOrderFillEvidenceV1;
import org.sectorbourse.contracts.runtime.RuntimeOrderSubmissionEvidenceV1;
import org.sectorbourse.contracts.runtime.RuntimePositionSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimePositionSnapshotV1.AccountPositionSnapshotV1;

/** 公司目录股票主键迁移的账本、持仓、订单和成交深拷贝重写器。 */
final class CompanyCatalogRuntimeInstrumentMigrationV1 {
  private final CompanyCatalogInstrumentMigrationMapV1 mapping;
  private final Map<String, LedgerTransaction> mappedLedgerTransactions =
      new TreeMap<String, LedgerTransaction>();
  private final Map<String, String> mappedPositionPayloadHashes = new TreeMap<String, String>();
  private final Map<String, String> mappedImpactStateHashes = new TreeMap<String, String>();
  private final Map<String, String> mappedParticipantOpenInputHashes =
      new TreeMap<String, String>();
  private final Map<String, String> mappedTerminationBatchIdentities =
      new TreeMap<String, String>();

  CompanyCatalogRuntimeInstrumentMigrationV1(CompanyCatalogInstrumentMigrationMapV1 mapping) {
    this.mapping = Objects.requireNonNull(mapping, "mapping");
  }

  String mapInstrumentId(String legacyInstrumentId) {
    Objects.requireNonNull(legacyInstrumentId, "legacyInstrumentId");
    Optional<String> target = mapping.resolve(legacyInstrumentId);
    return target.isPresent() ? target.get() : legacyInstrumentId;
  }

  Optional<String> migratedPositionPayloadHash(String legacyPayloadHash) {
    return Optional.ofNullable(mappedPositionPayloadHashes.get(legacyPayloadHash));
  }

  Map<String, String> impactStateHashRemap() {
    return Collections.unmodifiableMap(new TreeMap<String, String>(mappedImpactStateHashes));
  }

  Map<String, String> participantOpenInputHashRemap() {
    return Collections.unmodifiableMap(
        new TreeMap<String, String>(mappedParticipantOpenInputHashes));
  }

  Map<String, String> positionPayloadHashRemap() {
    return Collections.unmodifiableMap(new TreeMap<String, String>(mappedPositionPayloadHashes));
  }

  void bindTerminationBatchIdentityRemap(Map<String, String> remap) {
    Objects.requireNonNull(remap, "remap");
    mappedTerminationBatchIdentities.clear();
    mappedTerminationBatchIdentities.putAll(remap);
    mappedLedgerTransactions.clear();
  }

  RuntimeLedgerSnapshotV1 migrateLedger(RuntimeLedgerSnapshotV1 source) {
    Objects.requireNonNull(source, "source");
    Map<String, List<LedgerTransaction>> migrated = new TreeMap<String, List<LedgerTransaction>>();
    boolean changed = false;
    for (Map.Entry<String, List<LedgerTransaction>> entry :
        source.transactionsByAccount().entrySet()) {
      List<LedgerTransaction> transactions = new ArrayList<LedgerTransaction>();
      for (LedgerTransaction transaction : entry.getValue()) {
        LedgerTransaction mapped = migrateLedgerTransaction(transaction);
        changed |= mapped != transaction;
        transactions.add(mapped);
      }
      migrated.put(entry.getKey(), transactions);
    }
    return changed ? new RuntimeLedgerSnapshotV1(migrated) : source;
  }

  LedgerTransaction migrateLedgerTransaction(LedgerTransaction source) {
    Objects.requireNonNull(source, "source");
    String key = source.accountId() + "\u0000" + source.transactionId();
    LedgerTransaction cached = mappedLedgerTransactions.get(key);
    if (cached != null) {
      return cached;
    }
    List<LedgerPosting> postings = new ArrayList<LedgerPosting>(source.postings().size());
    boolean changed = false;
    for (LedgerPosting posting : source.postings()) {
      LedgerPosting mapped = migratePosting(posting);
      changed |= mapped != posting;
      postings.add(mapped);
    }
    String mappedTerminationHash =
        mapTerminationBatchIdentity(source.terminationBatchIdentityHash().orElse(null));
    String legacyTerminationHash = source.terminationBatchIdentityHash().orElse(null);
    boolean terminationIdentityChanged =
        !Objects.equals(mappedTerminationHash, legacyTerminationHash);
    changed |= terminationIdentityChanged;
    String transactionId = source.transactionId();
    String sourceEventId = source.sourceEventId().orElse(null);
    if (terminationIdentityChanged && legacyTerminationHash != null) {
      if (transactionId.equals("term-tx-" + legacyTerminationHash)) {
        transactionId = "term-tx-" + mappedTerminationHash;
      }
      if (("term-receipt-" + legacyTerminationHash).equals(sourceEventId)) {
        sourceEventId = "term-receipt-" + mappedTerminationHash;
      }
    }
    String sourceBusinessKey = source.sourceBusinessKey().orElse(null);
    if (changed
        && mappedTerminationHash != null
        && source.settlementCashflowVersion().isPresent()) {
      sourceBusinessKey =
          "sector_bourse.termination-batch/"
              + mappedTerminationHash
              + "/v"
              + source.settlementCashflowVersion().getAsInt();
    }
    LedgerTransaction result =
        changed
            ? new LedgerTransaction(
                transactionId,
                source.accountId(),
                source.idempotencyKey(),
                source.tick(),
                source.kind(),
                source.status(),
                sourceEventId,
                sourceBusinessKey,
                mappedTerminationHash,
                source.settlementCashflowVersion().orElse(0),
                postings)
            : source;
    mappedLedgerTransactions.put(key, result);
    return result;
  }

  RuntimePositionSnapshotV1 migratePositions(RuntimePositionSnapshotV1 source) {
    Objects.requireNonNull(source, "source");
    Map<String, AccountPositionSnapshotV1> accounts =
        new TreeMap<String, AccountPositionSnapshotV1>();
    boolean changed = false;
    for (Map.Entry<String, AccountPositionSnapshotV1> entry : source.accounts().entrySet()) {
      AccountPositionSnapshotV1 account = entry.getValue();
      List<PositionLotV1> lots = migrateLots(account.lots());
      boolean lotsChanged = !lots.equals(account.lots());
      String payloadHash =
          lotsChanged
              ? PositionLotPayloadHashVerifier.recompute(
                  account.accountId(), account.version(), lots)
              : account.payloadHash();
      recordHashMapping(
          mappedPositionPayloadHashes, account.payloadHash(), payloadHash, "position payload hash");
      AccountPositionSnapshotV1 migrated =
          lotsChanged
              ? new AccountPositionSnapshotV1(
                  account.accountId(), account.version(), payloadHash, lots)
              : account;
      changed |= migrated != account;
      accounts.put(entry.getKey(), migrated);
    }
    return changed ? new RuntimePositionSnapshotV1(accounts) : source;
  }

  RuntimeCashOrderSnapshotV1 migrateOrders(RuntimeCashOrderSnapshotV1 source) {
    Objects.requireNonNull(source, "source");
    boolean[] changed = {false};
    List<OrderV2> orders = new ArrayList<OrderV2>(source.orders().size());
    for (OrderV2 order : source.orders()) {
      OrderV2 mapped = migrateOrder(order);
      changed[0] |= mapped != order;
      orders.add(mapped);
    }
    List<ReservationV1> reservations = new ArrayList<ReservationV1>(source.reservations().size());
    for (ReservationV1 reservation : source.reservations()) {
      ReservationV1 mapped = migrateReservation(reservation);
      changed[0] |= mapped != reservation;
      reservations.add(mapped);
    }
    List<OrderEventBucketV1> buckets = new ArrayList<OrderEventBucketV1>(source.eventBuckets());
    List<RuntimeOrderSubmissionEvidenceV1> submissions =
        new ArrayList<RuntimeOrderSubmissionEvidenceV1>(source.submissions().size());
    for (RuntimeOrderSubmissionEvidenceV1 submission : source.submissions()) {
      RuntimeOrderSubmissionEvidenceV1 mapped = migrateSubmission(submission);
      changed[0] |= mapped != submission;
      submissions.add(mapped);
    }
    List<RuntimeOrderFillEvidenceV1> fills =
        new ArrayList<RuntimeOrderFillEvidenceV1>(source.fills().size());
    for (RuntimeOrderFillEvidenceV1 fill : source.fills()) {
      RuntimeOrderFillEvidenceV1 mapped = migrateOrderFillEvidence(fill);
      changed[0] |= mapped != fill;
      fills.add(mapped);
    }
    return changed[0]
        ? new RuntimeCashOrderSnapshotV1(
            orders,
            reservations,
            buckets,
            submissions,
            fills,
            source.observationKeys(),
            source.nextOrderNumbers(),
            source.nextSequences(),
            source.nextGlobalSequence())
        : source;
  }

  RuntimeFillPortfolioSnapshotV1 migrateFillPortfolio(RuntimeFillPortfolioSnapshotV1 source) {
    Objects.requireNonNull(source, "source");
    Map<String, RuntimeFillSnapshotV1> markets = new TreeMap<String, RuntimeFillSnapshotV1>();
    boolean changed = false;
    for (Map.Entry<String, RuntimeFillSnapshotV1> entry : source.markets().entrySet()) {
      String targetInstrumentId = mapInstrumentId(entry.getKey());
      RuntimeFillSnapshotV1 fills = entry.getValue();
      RuntimeFillSnapshotV1 mapped = migrateFillSnapshot(targetInstrumentId, fills);
      changed |= !mapped.equals(fills) || !targetInstrumentId.equals(entry.getKey());
      if (markets.put(targetInstrumentId, mapped) != null) {
        throw new IllegalArgumentException(
            "multiple fill lanes migrate to one target instrument: " + targetInstrumentId);
      }
    }
    String primary = mapInstrumentId(source.primaryInstrumentId());
    changed |= !primary.equals(source.primaryInstrumentId());
    return changed ? new RuntimeFillPortfolioSnapshotV1(primary, markets) : source;
  }

  private RuntimeFillSnapshotV1 migrateFillSnapshot(
      String targetInstrumentId, RuntimeFillSnapshotV1 source) {
    IdentityHashMap<FillStagedCommitMarketStateV1, FillStagedCommitMarketStateV1> stateMap =
        new IdentityHashMap<FillStagedCommitMarketStateV1, FillStagedCommitMarketStateV1>();
    List<FillStagedCommitMarketStateV1> history =
        new ArrayList<FillStagedCommitMarketStateV1>(source.marketHistory().size());
    for (FillStagedCommitMarketStateV1 state : source.marketHistory()) {
      FillStagedCommitMarketStateV1 mapped = migrateMarketState(targetInstrumentId, state);
      stateMap.put(state, mapped);
      history.add(mapped);
    }
    List<FillStagedCommitRecordV1> records =
        new ArrayList<FillStagedCommitRecordV1>(source.records().size());
    for (FillStagedCommitRecordV1 record : source.records()) {
      FillStagedCommitMarketStateV1 before = stateMap.get(record.beforeMarketState());
      FillStagedCommitMarketStateV1 after = stateMap.get(record.afterMarketState());
      if (before == null || after == null) {
        throw new IllegalArgumentException("fill record references an unmigrated market state");
      }
      records.add(migrateFillRecord(record, before, after, targetInstrumentId));
    }
    return new RuntimeFillSnapshotV1(history, records, source.impactTransitionPolicy());
  }

  private FillStagedCommitMarketStateV1 migrateMarketState(
      String targetInstrumentId, FillStagedCommitMarketStateV1 source) {
    Optional<ParticipantMarketContextV1> context =
        source.participantContext().isPresent()
            ? Optional.of(
                migrateParticipantContext(targetInstrumentId, source.participantContext().get()))
            : Optional.<ParticipantMarketContextV1>empty();
    String participantOpenHash =
        context.isPresent()
            ? context.get().openInput().inputHash()
            : source.snapshot().participantOpenInputHash();
    ImpactState impact = migrateImpactState(targetInstrumentId, source.impactState());
    LiquidityDayState day =
        migrateDayState(targetInstrumentId, participantOpenHash, source.dayState());
    LiquiditySnapshot snapshot =
        migrateSnapshot(
            targetInstrumentId, participantOpenHash, impact.impactStateHash(), source.snapshot());
    recordHashMapping(
        mappedImpactStateHashes,
        source.impactState().impactStateHash(),
        impact.impactStateHash(),
        "impact-state hash");
    recordHashMapping(
        mappedParticipantOpenInputHashes,
        source.snapshot().participantOpenInputHash(),
        snapshot.participantOpenInputHash(),
        "participant open-input hash");
    return new FillStagedCommitMarketStateV1(
        snapshot,
        day,
        impact,
        source.instrumentStatus(),
        source.availability(),
        source.executablePrice(),
        context);
  }

  private ParticipantMarketContextV1 migrateParticipantContext(
      String targetInstrumentId, ParticipantMarketContextV1 source) {
    ParticipantFlowStateV1 flow = migrateFlowState(targetInstrumentId, source.flowState());
    ConflictAdaptationStateV1 conflict =
        migrateConflictState(targetInstrumentId, source.conflictState());
    ParticipantOpenInput open =
        migrateOpenInput(targetInstrumentId, flow.stateHash(), source.openInput());
    return ParticipantMarketContextV1.create(
        open, flow, source.flowPolicy(), conflict, source.sourceSignals());
  }

  private ParticipantFlowStateV1 migrateFlowState(
      String targetInstrumentId, ParticipantFlowStateV1 source) {
    return ParticipantFlowStateV1.create(
        source.schemaVersion(),
        source.canonicalEncodingVersion(),
        targetInstrumentId,
        source.dayId(),
        source.stateVersion(),
        source.participantModelVersion(),
        source.sourceGeneration(),
        source.retailAttentionPpm(),
        source.retailSentimentPpm(),
        source.institutionValuationGapPpm(),
        source.institutionTargetExposurePpm(),
        source.institutionRebalanceRatePpm(),
        source.factionBudgetUnits(),
        source.factionStrategicTargetPpm(),
        source.factionStrategicPressureBps(),
        source.externalSavingsRatePpm(),
        source.externalWithdrawalRatePpm(),
        source.lastPolicyHash());
  }

  private ConflictAdaptationStateV1 migrateConflictState(
      String targetInstrumentId, ConflictAdaptationStateV1 source) {
    return ConflictAdaptationStateV1.create(
        source.schemaVersion(),
        source.canonicalEncodingVersion(),
        targetInstrumentId,
        source.dayId(),
        source.stateVersion(),
        source.policyHash(),
        source.warIntensityPpm(),
        source.expectedWarRiskBps(),
        source.warAdaptationPpm(),
        source.warFatiguePpm(),
        source.materialDamageSurpriseBps(),
        source.appliedDamageSourceHashes());
  }

  private ParticipantOpenInput migrateOpenInput(
      String targetInstrumentId, String participantStateHash, ParticipantOpenInput source) {
    return ParticipantOpenInput.create(
        source.schemaVersion(),
        source.inputId(),
        targetInstrumentId,
        source.instrumentSpecHash(),
        source.dayId(),
        source.generationId(),
        source.seed(),
        source.configHash(),
        source.participantPolicyVersion(),
        source.instrumentStateVersion(),
        participantStateHash,
        source.previousDaySummaryHash(),
        source.marketOpenBaseSnapshotHash(),
        source.canonicalEncodingVersion(),
        source.retailActivityDeltaPpm(),
        source.institutionActivityDeltaPpm(),
        source.factionActivityDeltaPpm(),
        source.retailParticipationPpm(),
        source.institutionParticipationPpm(),
        source.factionParticipationPpm(),
        source.externalFlowPressureBps(),
        source.attentionPpm(),
        source.liquidityStressPpm(),
        source.borrowSupplyHintUnits(),
        source.dataQuality());
  }

  private ImpactState migrateImpactState(String targetInstrumentId, ImpactState source) {
    return ImpactState.create(
        source.schemaVersion(),
        source.canonicalEncodingVersion(),
        targetInstrumentId,
        source.permanentImpact(),
        source.permanentImpactCapBps(),
        source.inventoryPressureBps(),
        source.inventoryPressureCapBps(),
        source.lastPressureInputHash(),
        source.lastPressureFillId(),
        source.lastDecayTick(),
        source.lastFillSeq(),
        source.mathAlgorithmVersion(),
        source.stateVersion());
  }

  private LiquidityDayState migrateDayState(
      String targetInstrumentId, String participantOpenHash, LiquidityDayState source) {
    return LiquidityDayState.create(
        source.schemaVersion(),
        source.canonicalEncodingVersion(),
        targetInstrumentId,
        source.dayId(),
        source.generationId(),
        source.liquidityPolicyVersion(),
        source.liquidityPolicyHash(),
        source.participantOpenInputId(),
        participantOpenHash,
        source.baseVolumeAtOpen(),
        source.ticksPerDay(),
        source.tickAllocationPolicyVersion(),
        source.tickAllocationPolicyHash(),
        source.tickCumulativeBudget(),
        source.tickBudget(),
        source.tickAllocationCurveHash(),
        source.effectivePlayerParticipationPpm(),
        source.dailyPlayerBudget(),
        source.dailyPlayerConsumed(),
        source.tickConsumed(),
        source.tickCursor(),
        source.lastCommittedFillSeq(),
        source.stateVersion());
  }

  private LiquiditySnapshot migrateSnapshot(
      String targetInstrumentId,
      String participantOpenHash,
      String impactStateHash,
      LiquiditySnapshot source) {
    return LiquiditySnapshot.create(
        source.schemaVersion(),
        source.canonicalEncodingVersion(),
        targetInstrumentId,
        source.tick(),
        source.dayId(),
        source.generationId(),
        source.cleanMark(),
        source.bid(),
        source.ask(),
        source.spreadBps(),
        source.effectiveSpreadBps(),
        source.lotSizeUnits(),
        source.baseVolumeAtOpen(),
        source.tickBudget(),
        source.dailyPlayerBudget(),
        source.dailyPlayerConsumed(),
        source.permanentImpact(),
        source.temporaryImpactCapBps(),
        source.permanentImpactCapBps(),
        source.inventoryPressureBps(),
        source.inventoryPressureCapBps(),
        source.impactStateVersion(),
        impactStateHash,
        source.liquidityPolicyVersion(),
        source.liquidityPolicyHash(),
        source.marketBaseSnapshotHash(),
        source.participantOpenInputId(),
        participantOpenHash,
        source.participantLiquidityInputId(),
        source.participantLiquidityInputHash(),
        source.stateVersion());
  }

  private FillStagedCommitRecordV1 migrateFillRecord(
      FillStagedCommitRecordV1 source,
      FillStagedCommitMarketStateV1 before,
      FillStagedCommitMarketStateV1 after,
      String targetInstrumentId) {
    ExecutionIntentV1 intent = migrateIntent(targetInstrumentId, source.intent());
    FillStagedCommitStage3EvidenceV1 stage3 =
        source.stage3Evidence().isPresent()
            ? migrateStage3Evidence(source.stage3Evidence().get(), targetInstrumentId)
            : null;
    FillParticipantImpactRecordV1 attribution =
        migrateAttribution(source.attributionRecord(), before, after, targetInstrumentId);
    FillJournalEntryV1 journal = migrateJournalEntry(source.journalEntry(), before, after, stage3);
    LedgerTransaction ledgerTransaction = migrateLedgerTransaction(source.ledgerTransaction());
    RemainderInstructionV1 remainder =
        source.remainderInstruction().isPresent() ? source.remainderInstruction().get() : null;
    return FillStagedCommitRecordFactoryV1.restore(
        source.fillId(),
        source.accountId(),
        source.generationId(),
        before,
        after,
        intent,
        source.proposal(),
        remainder,
        ledgerTransaction,
        source.fee(),
        source.ledgerStagingTokenId(),
        attribution,
        journal,
        source.impactTransitionPolicy(),
        stage3);
  }

  private ExecutionIntentV1 migrateIntent(String targetInstrumentId, ExecutionIntentV1 source) {
    return new ExecutionIntentV1(
        source.intentId(),
        source.clientRequestId(),
        source.generationId(),
        targetInstrumentId,
        source.side(),
        source.quantity(),
        source.orderType(),
        source.fillPolicy(),
        source.limitPrice().orElse(null),
        source.triggerPrice().orElse(null),
        source.protectionBps().orElse(null),
        source.sortKey());
  }

  private FillStagedCommitStage3EvidenceV1 migrateStage3Evidence(
      FillStagedCommitStage3EvidenceV1 source, String targetInstrumentId) {
    List<PositionLotV1> committedLots = migrateLots(source.committedLots());
    List<PositionLotV1> consumedLots = migrateLots(source.consumedLots());
    String payloadHash =
        PositionLotPayloadHashVerifier.recompute(
            source.accountId(), source.committedLotVersion(), committedLots);
    recordHashMapping(
        mappedPositionPayloadHashes,
        source.committedLotPayloadHash(),
        payloadHash,
        "committed position payload hash");
    return new FillStagedCommitStage3EvidenceV1(
        source.accountId(),
        source.committedLotVersion(),
        payloadHash,
        committedLots,
        consumedLots,
        source.carryingAmount(),
        targetInstrumentId);
  }

  private FillParticipantImpactRecordV1 migrateAttribution(
      FillParticipantImpactRecordV1 source,
      FillStagedCommitMarketStateV1 before,
      FillStagedCommitMarketStateV1 after,
      String targetInstrumentId) {
    return new FillParticipantImpactRecordV1(
        source.participantImpactRecordId(),
        source.fillId(),
        source.generationId(),
        targetInstrumentId,
        source.tick(),
        source.dayId(),
        source.participantLiquidityInputHash(),
        source.marketBaseSnapshotHash(),
        source.fillQuantity(),
        source.fillPrice(),
        source.tickConsumedBefore(),
        source.tickConsumedAfter(),
        source.dayConsumedBefore(),
        source.dayConsumedAfter(),
        source.permanentImpactBefore(),
        source.permanentImpactAfter(),
        source.inventoryPressureBefore(),
        source.inventoryPressureAfter(),
        before.snapshot().snapshotHash(),
        after.snapshot().snapshotHash(),
        before.dayState().liquidityDayStateHash(),
        after.dayState().liquidityDayStateHash(),
        before.impactState().impactStateHash(),
        after.impactState().impactStateHash(),
        source.ledgerTransactionId());
  }

  private FillJournalEntryV1 migrateJournalEntry(
      FillJournalEntryV1 source,
      FillStagedCommitMarketStateV1 before,
      FillStagedCommitMarketStateV1 after,
      FillStagedCommitStage3EvidenceV1 stage3) {
    return new FillJournalEntryV1(
        source.journalIdempotencyKey(),
        source.fillId(),
        source.generationId(),
        source.participantLiquidityInputHash(),
        source.marketBaseSnapshotHash(),
        source.ledgerTransactionId(),
        source.expectedLedgerVersion(),
        source.participantImpactRecordId(),
        source.proposalId(),
        source.remainderInstructionId().orElse(null),
        source.fillQuantity(),
        source.fillPrice(),
        before.snapshot().snapshotHash(),
        after.snapshot().snapshotHash(),
        before.dayState().liquidityDayStateHash(),
        after.dayState().liquidityDayStateHash(),
        before.impactState().impactStateHash(),
        after.impactState().impactStateHash(),
        source.impactTransitionPolicyHash(),
        stage3 == null ? null : stage3.evidenceHash());
  }

  private OrderV2 migrateOrder(OrderV2 source) {
    String targetInstrumentId = mapInstrumentId(source.instrumentId());
    if (targetInstrumentId.equals(source.instrumentId())) {
      return source;
    }
    return new OrderV2(
        source.accountId(),
        source.generationId(),
        source.orderId(),
        targetInstrumentId,
        source.orderType(),
        source.side(),
        source.requestedQuantity(),
        source.remainingQuantity(),
        source.limitPrice().orElse(null),
        source.triggerPrice().orElse(null),
        source.protectionBps().orElse(null),
        source.timeInForce(),
        source.status(),
        source.reservationId().orElse(null),
        source.fillPolicy(),
        source.version(),
        source.idempotencyKey(),
        source.createdMoment(),
        source.sequenceNo(),
        source.globalSequenceNo(),
        source.reasonCode().orElse(null));
  }

  private ReservationV1 migrateReservation(ReservationV1 source) {
    String targetInstrumentId = mapInstrumentId(source.instrumentId());
    if (targetInstrumentId.equals(source.instrumentId())) {
      return source;
    }
    return new ReservationV1(
        source.reservationId(),
        source.accountId(),
        source.generationId(),
        source.orderId(),
        targetInstrumentId,
        source.kind(),
        source.reservedQuantity(),
        source.referencePrice(),
        source.marginAmount(),
        source.feeBuffer(),
        source.impactBuffer(),
        source.cashBuffer(),
        source.marginLeverage(),
        source.riskPolicyId(),
        source.riskPolicyHash(),
        source.reservationVersion(),
        source.createdMoment(),
        source.state());
  }

  private RuntimeOrderSubmissionEvidenceV1 migrateSubmission(
      RuntimeOrderSubmissionEvidenceV1 source) {
    OrderSubmissionCommandV1 command = migrateSubmissionCommand(source.command());
    return command == source.command()
        ? source
        : new RuntimeOrderSubmissionEvidenceV1(command, source.accountId(), source.orderId());
  }

  private OrderSubmissionCommandV1 migrateSubmissionCommand(OrderSubmissionCommandV1 source) {
    String targetInstrumentId = mapInstrumentId(source.instrumentId());
    if (targetInstrumentId.equals(source.instrumentId())) {
      return source;
    }
    return new OrderSubmissionCommandV1(
        source.accountId(),
        targetInstrumentId,
        source.orderType(),
        source.side(),
        source.requestedQuantity(),
        source.limitPrice().orElse(null),
        source.triggerPrice().orElse(null),
        source.protectionBps().orElse(null),
        source.timeInForce(),
        source.generationId(),
        source.idempotencyKey(),
        source.createdMoment(),
        source.globalSequenceNo(),
        source.advancedSpec().orElse(null),
        source.marginLeverage(),
        source.fillPolicy());
  }

  private RuntimeOrderFillEvidenceV1 migrateOrderFillEvidence(RuntimeOrderFillEvidenceV1 source) {
    LedgerTransaction transaction = migrateLedgerTransaction(source.transaction());
    List<PositionLotV1> lots = migrateLots(source.resultingLots());
    if (transaction == source.transaction() && lots.equals(source.resultingLots())) {
      return source;
    }
    return new RuntimeOrderFillEvidenceV1(
        source.command(),
        source.tickCommand().orElse(null),
        transaction,
        source.resultingOrderVersion(),
        source.resultingOrderStatus(),
        source.resultingLotVersion(),
        lots);
  }

  private List<PositionLotV1> migrateLots(List<PositionLotV1> source) {
    List<PositionLotV1> copied = new ArrayList<PositionLotV1>(source.size());
    boolean changed = false;
    for (PositionLotV1 lot : source) {
      String targetInstrumentId = mapInstrumentId(lot.instrumentId());
      PositionLotV1 mapped =
          targetInstrumentId.equals(lot.instrumentId())
              ? lot
              : new PositionLotV1(
                  lot.lotId(),
                  targetInstrumentId,
                  lot.signedQuantity(),
                  lot.openedTick(),
                  lot.costPerUnit(),
                  lot.sourceFillId());
      changed |= mapped != lot;
      copied.add(mapped);
    }
    return changed ? Collections.unmodifiableList(copied) : source;
  }

  private LedgerPosting migratePosting(LedgerPosting source) {
    if (!source.instrumentId().isPresent()) {
      return source;
    }
    String targetInstrumentId = mapInstrumentId(source.instrumentId().get());
    String targetTerminationHash =
        mapTerminationBatchIdentity(source.terminationBatchIdentityHash().orElse(null));
    if (targetInstrumentId.equals(source.instrumentId().get())
        && Objects.equals(
            targetTerminationHash, source.terminationBatchIdentityHash().orElse(null))) {
      return source;
    }
    return new LedgerPosting(
        source.accountCode(),
        source.debit(),
        source.credit(),
        targetInstrumentId,
        source.quantity().orElse(0L),
        targetTerminationHash,
        source.settlementCashflowVersion().orElse(0),
        source.memoKey().orElse(null));
  }

  private String mapTerminationBatchIdentity(String legacyIdentity) {
    if (legacyIdentity == null) {
      return null;
    }
    String mapped = mappedTerminationBatchIdentities.get(legacyIdentity);
    return mapped == null ? legacyIdentity : mapped;
  }

  private static void recordHashMapping(
      Map<String, String> mappings, String legacy, String target, String field) {
    String existing =
        mappings.putIfAbsent(
            Objects.requireNonNull(legacy, "legacy " + field),
            Objects.requireNonNull(target, "target " + field));
    if (existing != null && !existing.equals(target)) {
      throw new IllegalArgumentException(field + " maps one legacy hash to multiple targets");
    }
  }
}
