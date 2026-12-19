/*
 * 测试职责：覆盖终止存储快照 canonical 往返和 fail-closed 校验。
 * 边界：只验证文本、身份和哈希，不执行 NPC 终止结算。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.sectorbourse.bootstrap.runtime.RuntimeTerminationEvidenceStore;
import org.sectorbourse.bootstrap.runtime.RuntimeTerminationLiquidityQuoteStore;
import org.sectorbourse.contracts.account.CommittedMarkPricePort;
import org.sectorbourse.contracts.account.CommittedMarketClockV1;
import org.sectorbourse.contracts.account.MarkPriceQuoteV1;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyMarketOwnership;
import org.sectorbourse.contracts.company.CompanyMarketVisibility;
import org.sectorbourse.contracts.company.HistoryMaturity;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.company.MarketExistence;
import org.sectorbourse.contracts.company.ObservationQuality;
import org.sectorbourse.contracts.company.OwnershipReview;
import org.sectorbourse.contracts.ledger.AccountCode;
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
import org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceHistoryPort;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceHistoryStatusV1;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceHistoryV1;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceSnapshotV1;
import org.sectorbourse.contracts.settlement.CompanyTerminationEventV1;
import org.sectorbourse.contracts.settlement.SettlementCashflowV1;
import org.sectorbourse.contracts.settlement.SettlementHashV1;
import org.sectorbourse.contracts.settlement.TerminationCompanyLifecyclePort;
import org.sectorbourse.contracts.settlement.TerminationEventSnapshotV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionBatchV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanOutcomeV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanRequestV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanResultV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionQueueV1;
import org.sectorbourse.contracts.settlement.TerminationFeePolicyV1;
import org.sectorbourse.contracts.settlement.TerminationGlobalPositionEvidencePort;
import org.sectorbourse.contracts.settlement.TerminationKindV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteV1;
import org.sectorbourse.contracts.settlement.TerminationOrderGuardPort;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordOutcomeV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordResultV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordV1;
import org.sectorbourse.contracts.settlement.TerminationQueueStatusV1;
import org.sectorbourse.contracts.settlement.TerminationReferencePricePolicyV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementCommandV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementStatusV1;
import org.sectorbourse.contracts.settlement.TerminationStoreSnapshotV1;
import org.sectorbourse.modules.accounting.InMemoryCashAccountReadModel;
import org.sectorbourse.modules.accounting.InMemoryLedgerService;
import org.sectorbourse.modules.accounting.InMemoryLedgerStaging;
import org.sectorbourse.modules.accounting.InMemoryPositionLotStore;
import org.sectorbourse.modules.settlement.NpcCompanyTerminationService;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;

/** 完整终止存储 codec 的 canonical 往返与 fail-closed 测试。 */
class TerminationStoreSnapshotCodecTest {
  @Test
  void roundTripsCompleteStoreWithQuotePlanQueueBatchCashflowAndSettlementResult() {
    Fixture fixture = new Fixture();
    TerminationStoreSnapshotV1 snapshot = fixture.settledSnapshot();

    String encoded = TerminationStoreSnapshotCodec.encode(snapshot);
    TerminationStoreSnapshotV1 decoded = TerminationStoreSnapshotCodec.decode(encoded);

    assertEquals(snapshot, decoded);
    assertEquals(encoded, TerminationStoreSnapshotCodec.encode(decoded));
    assertEquals(1, decoded.quotes().size());
    assertEquals(1, decoded.priceRecords().size());
    assertEquals(1, decoded.plans().size());
    assertEquals(1, decoded.queues().size());
    assertEquals(1, decoded.batches().size());
    assertEquals(1, decoded.cashflows().size());
    assertEquals(1, decoded.settlementEntries().size());
    assertEquals(
        TerminationSettlementStatusV1.APPLIED,
        decoded.settlementEntries().get(0).result().status());
  }

  @Test
  void roundTripsEmptyStoreAfterEmptyHashRegression() {
    TerminationStoreSnapshotV1 empty = TerminationStoreSnapshotV1.empty();
    assertFalse(empty.stateHash().isEmpty());
    assertEquals(
        empty, TerminationStoreSnapshotCodec.decode(TerminationStoreSnapshotCodec.encode(empty)));
  }

  @Test
  void snapshotConstructorSortsQueuesAndRejectsOrphanBatches() {
    Fixture fixture = new Fixture();
    TerminationStoreSnapshotV1 snapshot = fixture.settledSnapshot();
    TerminationExecutionPlanV1 plan = snapshot.plans().get(0);
    TerminationPriceRecordV1 record = snapshot.priceRecords().get(0);
    TerminationExecutionQueueV1 queueY =
        new TerminationExecutionQueueV1(
            "queue-y",
            plan.reference(),
            "account-y",
            record,
            0L,
            0L,
            Quantity.ofUnits(1L),
            Quantity.ofUnits(0L),
            Quantity.ofUnits(1L),
            1,
            0,
            null,
            TerminationQueueStatusV1.QUEUED);
    TerminationExecutionQueueV1 queueX =
        new TerminationExecutionQueueV1(
            "queue-x",
            plan.reference(),
            "account-x",
            record,
            0L,
            0L,
            Quantity.ofUnits(1L),
            Quantity.ofUnits(0L),
            Quantity.ofUnits(1L),
            1,
            0,
            null,
            TerminationQueueStatusV1.QUEUED);
    List<TerminationExecutionQueueV1> reversedQueues =
        new ArrayList<TerminationExecutionQueueV1>(snapshot.queues());
    reversedQueues.add(queueY);
    reversedQueues.add(queueX);
    TerminationStoreSnapshotV1 sorted =
        new TerminationStoreSnapshotV1(
            snapshot.priceRecords(),
            snapshot.plans(),
            snapshot.settlementEntries(),
            reversedQueues,
            snapshot.batches(),
            snapshot.cashflows(),
            snapshot.quotes());
    assertEquals("account-a", sorted.queues().get(0).accountId());
    assertEquals("account-x", sorted.queues().get(1).accountId());
    assertEquals("account-y", sorted.queues().get(2).accountId());
    String canonical = TerminationStoreSnapshotCodec.encode(sorted);
    String first = queueJson(canonical, 0);
    String second = queueJson(canonical, 1);
    String unsorted =
        canonical.replace(
            escapeJsonString(first) + "," + escapeJsonString(second),
            escapeJsonString(second) + "," + escapeJsonString(first));
    assertThrows(
        IllegalArgumentException.class, () -> TerminationStoreSnapshotCodec.decode(unsorted));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TerminationStoreSnapshotV1(
                snapshot.priceRecords(),
                snapshot.plans(),
                Collections.<TerminationStoreSnapshotV1.SettlementEntryV1>emptyList(),
                snapshot.queues(),
                snapshot.batches(),
                snapshot.cashflows(),
                snapshot.quotes()));
  }

  @Test
  void batchConstructorRecomputesCompleteIdentity() {
    Fixture fixture = new Fixture();
    TerminationStoreSnapshotV1 snapshot = fixture.settledSnapshot();
    TerminationExecutionBatchV1 source = snapshot.batches().get(0);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TerminationExecutionBatchV1(
                source.batchId(),
                source.plan(),
                snapshot.quotes().get(0),
                source.accountId(),
                source.batchSequence(),
                source.settlementGameDay(),
                source.stateGeneration(),
                source.marketEvidenceHash(),
                repeat('0'),
                source.batchQuantity(),
                source.batchNotional(),
                source.referencePrice(),
                source.cashflowVersion(),
                source.cashflowPayloadHash(),
                source.settlementCashflowId(),
                source.ledgerTransactionId(),
                source.idempotencyKey(),
                source.status()));
  }

  @Test
  void rootHashBindsCompleteSettlementResultPayload() {
    Fixture fixture = new Fixture();
    TerminationStoreSnapshotV1 source = fixture.settledSnapshot();
    TerminationSettlementCommandV1 command = source.settlementEntries().get(0).command();
    TerminationSettlementResultV1 recoveryA =
        TerminationSettlementResultV1.recoveryRequired("owner evidence a");
    TerminationSettlementResultV1 recoveryB =
        TerminationSettlementResultV1.recoveryRequired("owner evidence b");
    TerminationSettlementCommandV1 recoveryCommand =
        new TerminationSettlementCommandV1(
            "recovery-key",
            command.accountId(),
            command.companyId(),
            command.instrumentId(),
            command.planId(),
            command.quoteId(),
            command.quoteHash(),
            command.expectedCompanyStateHash(),
            command.expectedMarketEvidenceHash(),
            command.expectedGenerationId(),
            command.settlementGameDay(),
            command.stateGeneration());
    TerminationStoreSnapshotV1 snapshotA =
        new TerminationStoreSnapshotV1(
            source.priceRecords(),
            source.plans(),
            Collections.singletonList(
                new TerminationStoreSnapshotV1.SettlementEntryV1(recoveryCommand, recoveryA)),
            Collections.<TerminationExecutionQueueV1>emptyList(),
            Collections.<TerminationExecutionBatchV1>emptyList(),
            Collections.<SettlementCashflowV1>emptyList(),
            source.quotes());
    TerminationStoreSnapshotV1 snapshotB =
        new TerminationStoreSnapshotV1(
            source.priceRecords(),
            source.plans(),
            Collections.singletonList(
                new TerminationStoreSnapshotV1.SettlementEntryV1(recoveryCommand, recoveryB)),
            Collections.<TerminationExecutionQueueV1>emptyList(),
            Collections.<TerminationExecutionBatchV1>emptyList(),
            Collections.<SettlementCashflowV1>emptyList(),
            source.quotes());

    assertNotEquals(
        SettlementHashV1.recomputeSettlementResultHash(recoveryA),
        SettlementHashV1.recomputeSettlementResultHash(recoveryB));
    assertNotEquals(snapshotA.stateHash(), snapshotB.stateHash());
    String encoded = TerminationStoreSnapshotCodec.encode(snapshotA);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            TerminationStoreSnapshotCodec.decode(
                encoded.replace("owner evidence a", "owner evidence b")));
  }

  @Test
  void cashflowRejectsUncommittedOrWrongKindLedgerTransaction() {
    Fixture fixture = new Fixture();
    TerminationStoreSnapshotV1 snapshot = fixture.settledSnapshot();
    SettlementCashflowV1 cashflow = snapshot.cashflows().get(0);
    TerminationExecutionPlanV1 plan = snapshot.plans().get(0);
    TerminationPriceRecordV1 record = snapshot.priceRecords().get(0);
    TerminationLiquidityQuoteV1 quote = snapshot.quotes().get(0);
    LedgerTransaction source = cashflow.ledgerTransaction();

    assertThrows(
        IllegalArgumentException.class,
        () ->
            copyCashflowWithLedger(
                cashflow,
                plan,
                record,
                quote,
                copyLedger(source, source.kind(), LedgerStatus.PREPARED)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            copyCashflowWithLedger(
                cashflow,
                plan,
                record,
                quote,
                copyLedger(source, LedgerTransactionKind.TRADE_SETTLEMENT, source.status())));
  }

  @Test
  void storeDecodeRejectsBatchCashflowPayloadMismatch() {
    Fixture fixture = new Fixture();
    TerminationStoreSnapshotV1 snapshot = fixture.settledSnapshot();
    TerminationExecutionBatchV1 source = snapshot.batches().get(0);
    TerminationExecutionPlanV1 plan = snapshot.plans().get(0);
    TerminationLiquidityQuoteV1 quote = snapshot.quotes().get(0);
    TerminationExecutionBatchV1 mismatched =
        new TerminationExecutionBatchV1(
            source.batchId(),
            plan.reference(),
            quote,
            source.accountId(),
            source.batchSequence(),
            source.settlementGameDay(),
            source.stateGeneration(),
            source.marketEvidenceHash(),
            source.terminationBatchIdentityHash(),
            source.batchQuantity(),
            source.batchNotional(),
            source.referencePrice(),
            source.cashflowVersion(),
            repeat('0'),
            source.settlementCashflowId(),
            source.ledgerTransactionId(),
            source.idempotencyKey(),
            source.status());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TerminationStoreSnapshotV1(
                snapshot.priceRecords(),
                snapshot.plans(),
                snapshot.settlementEntries(),
                snapshot.queues(),
                Collections.singletonList(mismatched),
                snapshot.cashflows(),
                snapshot.quotes()));
  }

  @Test
  void rejectsUnknownMissingDuplicateAndNonCanonicalFields() {
    String canonical = TerminationStoreSnapshotCodec.encode(TerminationStoreSnapshotV1.empty());

    assertThrows(
        IllegalArgumentException.class,
        () ->
            TerminationStoreSnapshotCodec.decode(
                canonical.replace("\"quotes\":[]", "\"quotes\":[],\"unexpected\":0")));
    assertThrows(
        IllegalArgumentException.class,
        () -> TerminationStoreSnapshotCodec.decode(canonical.replace("\"quotes\":[],", "")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            TerminationStoreSnapshotCodec.decode(
                canonical.replace("\"quotes\":[]", "\"quotes\":[],\"quotes\":[]")));
    assertThrows(
        IllegalArgumentException.class,
        () -> TerminationStoreSnapshotCodec.decode(canonical.replace("{\"schema", "{ \"schema")));
  }

  @Test
  void rejectsNestedUnknownFieldAndUnavailableReferences() {
    Fixture fixture = new Fixture();
    TerminationStoreSnapshotV1 snapshot = fixture.settledSnapshot();
    String canonical = TerminationStoreSnapshotCodec.encode(snapshot);
    TerminationLiquidityQuoteV1 quote = snapshot.quotes().get(0);

    String unknownField =
        quoteJson(canonical)
            .replace(
                "\"quote_hash\":\"" + quote.quoteHash() + "\"",
                "\"quote_hash\":\"" + quote.quoteHash() + "\",\"unexpected\":0");
    assertThrows(
        IllegalArgumentException.class,
        () -> TerminationStoreSnapshotCodec.decode(replaceFirstQuote(canonical, unknownField)));

    String missingPlan =
        quoteJson(canonical)
            .replace("\"plan_id\":\"" + quote.planId() + "\"", "\"plan_id\":\"missing-plan\"");
    assertThrows(
        IllegalArgumentException.class,
        () -> TerminationStoreSnapshotCodec.decode(replaceFirstQuote(canonical, missingPlan)));
  }

  @Test
  void rejectsRootAndNestedHashTampering() {
    Fixture fixture = new Fixture();
    TerminationStoreSnapshotV1 snapshot = fixture.settledSnapshot();
    String canonical = TerminationStoreSnapshotCodec.encode(snapshot);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            TerminationStoreSnapshotCodec.decode(
                canonical.replace(snapshot.stateHash(), repeat('0'))));

    String quote = snapshot.quotes().get(0).quoteHash();
    String tamperedQuote =
        quoteJson(canonical)
            .replace("\"quote_hash\":\"" + quote + "\"", "\"quote_hash\":\"" + repeat('1') + "\"");
    assertThrows(
        IllegalArgumentException.class,
        () -> TerminationStoreSnapshotCodec.decode(replaceFirstQuote(canonical, tamperedQuote)));
  }

  @Test
  void decodedStoreRestoresIdempotentSettlementWithoutReplayingSideEffects() {
    Fixture fixture = new Fixture();
    TerminationStoreSnapshotV1 decoded =
        TerminationStoreSnapshotCodec.decode(
            TerminationStoreSnapshotCodec.encode(fixture.settledSnapshot()));
    NpcCompanyTerminationService restored = fixture.restore(decoded);
    int transactionCount = fixture.transactionCount();
    String lotHash = fixture.lotHash();

    TerminationSettlementResultV1 replay = restored.settle(fixture.settlementCommand());

    assertEquals(TerminationSettlementStatusV1.REPLAYED, replay.status());
    assertEquals(transactionCount, fixture.transactionCount());
    assertEquals(lotHash, fixture.lotHash());
    assertEquals(decoded, restored.captureSnapshot(Collections.singletonList(fixture.quote())));
  }

  @Test
  void corporatePartRoundTripsEventsAndStoreAtomically() {
    Fixture fixture = new Fixture();
    TerminationEventSnapshotV1 events =
        new TerminationEventSnapshotV1(Collections.singletonList(fixture.event()));
    TerminationStoreSnapshotV1 store = fixture.settledSnapshot();

    String encoded = TerminationCorporatePartCodec.encode(events, store);
    TerminationCorporatePartCodec.Snapshot decoded = TerminationCorporatePartCodec.decode(encoded);

    assertEquals(events, decoded.events());
    assertEquals(store, decoded.store());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            TerminationCorporatePartCodec.decode(
                encoded.replace(
                    CanonicalSnapshotJson.requireString(
                        StrictJson.parseObject(encoded).get("state_hash"), "state_hash"),
                    repeat('0'))));
  }

  private static String quoteJson(String canonical) {
    Map<String, Object> root = StrictJson.parseObject(canonical);
    List<Object> quotes = CanonicalSnapshotJson.requireArray(root.get("quotes"), "quotes");
    return CanonicalSnapshotJson.requireString(quotes.get(0), "quote");
  }

  private static String queueJson(String canonical, int index) {
    Map<String, Object> root = StrictJson.parseObject(canonical);
    List<Object> queues = CanonicalSnapshotJson.requireArray(root.get("queues"), "queues");
    return CanonicalSnapshotJson.requireString(queues.get(index), "queue");
  }

  private static LedgerTransaction copyLedger(
      LedgerTransaction source, LedgerTransactionKind kind, LedgerStatus status) {
    return new LedgerTransaction(
        source.transactionId(),
        source.accountId(),
        source.idempotencyKey(),
        source.tick(),
        kind,
        status,
        source.sourceEventId().orElse(null),
        source.sourceBusinessKey().orElse(null),
        source.terminationBatchIdentityHash().orElse(null),
        source.settlementCashflowVersion().orElse(0),
        source.postings());
  }

  private static SettlementCashflowV1 copyCashflowWithLedger(
      SettlementCashflowV1 source,
      TerminationExecutionPlanV1 plan,
      TerminationPriceRecordV1 record,
      TerminationLiquidityQuoteV1 quote,
      LedgerTransaction ledgerTransaction) {
    return new SettlementCashflowV1(
        source.cashflowId(),
        source.idempotencyKey(),
        source.terminationBatchIdentityHash(),
        plan.reference(),
        record,
        quote,
        source.accountId(),
        source.batchSequence(),
        source.cashflowVersion(),
        source.settlementGameDay(),
        source.stateGeneration(),
        source.settledQuantity(),
        source.referencePrice(),
        source.grossNotional(),
        source.explicitHaircut(),
        source.grossCashflow(),
        source.carryingAmount(),
        source.terminationFee(),
        source.cashDecrease(),
        source.debtIncrease(),
        source.beforePositionVersion(),
        source.beforePositionHash(),
        source.afterPositionVersion(),
        source.afterPositionHash(),
        ledgerTransaction);
  }

  private static String replaceFirstQuote(String canonical, String replacement) {
    String original = quoteJson(canonical);
    return canonical.replace(escapeJsonString(original), escapeJsonString(replacement));
  }

  private static String escapeJsonString(String value) {
    StringBuilder result = new StringBuilder(value.length() + 16);
    CanonicalSnapshotJson.appendStringValue(result, value);
    return result.toString();
  }

  private static String repeat(char value) {
    char[] characters = new char[64];
    java.util.Arrays.fill(characters, value);
    return new String(characters);
  }

  private static final class Fixture {
    private static final String ACCOUNT = "account-a";
    private static final String INSTRUMENT = "equity:a";
    private static final String EVENT = "termination-a";
    private static final long STATE_GENERATION = 7L;

    private final ReentrantMutationBarrierV1 barrier = new ReentrantMutationBarrierV1();
    private final InMemoryLedgerService ledgerOwner =
        new InMemoryLedgerService(barrier, TestLedgerSnapshotDigestPortV1.INSTANCE);
    private final InMemoryLedgerStaging ledger =
        new InMemoryLedgerStaging(ledgerOwner, GenerationId.of(1L), barrier);
    private final InMemoryPositionLotStore positions = new InMemoryPositionLotStore(barrier);
    private final RuntimeTerminationEvidenceStore evidence =
        new RuntimeTerminationEvidenceStore(barrier);
    private final RuntimeTerminationLiquidityQuoteStore quotes =
        new RuntimeTerminationLiquidityQuoteStore(barrier);
    private final FakePriceHistory priceHistory = new FakePriceHistory(barrier);
    private final FakeMarks marks = new FakeMarks(barrier);
    private final FakeCompanyLifecycle companies = new FakeCompanyLifecycle(barrier);
    private final InMemoryCashAccountReadModel cashAccounts;
    private final FakeGlobalPositions globalPositions;
    private final FakeOrders orders = new FakeOrders(barrier);
    private final TerminationFeePolicyV1 feePolicy =
        new TerminationFeePolicyV1(
            "fee-default",
            1,
            RatePpm.ofUnitInterval(0L),
            Money.ofCredits(10L),
            RateBps.ofMinorUnits(0L));
    private final CompanyTerminationEventV1 event;
    private final NpcCompanyTerminationService service;
    private TerminationLiquidityQuoteV1 publishedQuote;
    private TerminationSettlementCommandV1 settlementCommand;

    Fixture() {
      positions.commitLots(
          ACCOUNT,
          1L,
          java.util.Arrays.asList(
              new PositionLotV1("lot-a", INSTRUMENT, 4L, 1L, Money.ofCredits(80L), "fill-a"),
              new PositionLotV1("lot-b", INSTRUMENT, 3L, 2L, Money.ofCredits(100L), "fill-b"),
              new PositionLotV1("lot-c", INSTRUMENT, 3L, 3L, Money.ofCredits(120L), "fill-c")));
      ledgerOwner.commit(
          new LedgerTransaction(
              "opening-" + ACCOUNT,
              ACCOUNT,
              "opening-" + ACCOUNT,
              0L,
              LedgerTransactionKind.OPENING_BALANCE,
              LedgerStatus.COMMITTED,
              null,
              null,
              java.util.Arrays.asList(
                  LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofCredits(1000L)),
                  LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, Money.ofCredits(1000L)))));
      event = terminationEvent(companies.state(), feePolicy);
      evidence.commit(event);
      priceHistory.setCloses(closes());
      marks.setValue();
      cashAccounts = new InMemoryCashAccountReadModel(ledgerOwner, positions);
      globalPositions = new FakeGlobalPositions(barrier);
      service =
          new NpcCompanyTerminationService(
              barrier,
              GenerationId.of(1L),
              companies,
              evidence,
              priceHistory,
              marks,
              positions,
              cashAccounts,
              globalPositions,
              orders,
              ledger,
              quotes);
    }

    TerminationStoreSnapshotV1 settledSnapshot() {
      TerminationReferencePricePolicyV1 pricePolicy =
          TerminationReferencePricePolicyV1.stockDefaultV1("stock-default", 1, Price.ofRaw(1L));
      TerminationPriceRecordResultV1 recordResult =
          service.evaluatePrice(
              new org.sectorbourse.contracts.settlement.TerminationPriceRequestV1(
                  EVENT, INSTRUMENT, 10L, 10L, 2L, 10L),
              pricePolicy);
      assertEquals(TerminationPriceRecordOutcomeV1.CREATED, recordResult.outcome());
      TerminationPriceRecordV1 record = recordResult.record().get();
      TerminationExecutionPlanResultV1 planResult =
          service.issuePlan(
              new TerminationExecutionPlanRequestV1(
                  EVENT,
                  record.recordId(),
                  1,
                  feePolicy,
                  "termination-budget",
                  1,
                  repeat('9'),
                  10L,
                  STATE_GENERATION));
      assertEquals(TerminationExecutionPlanOutcomeV1.CREATED, planResult.outcome());
      TerminationExecutionPlanV1 plan = planResult.plan().get();
      TerminationLiquidityQuoteV1 quote =
          quotes.publish(
              ACCOUNT,
              plan,
              record,
              event,
              marks.clockValue(),
              STATE_GENERATION,
              Money.ofCredits(2000L),
              Money.ofCredits(2000L),
              1,
              repeat('9'),
              1,
              repeat('7'),
              1010L,
              10L);
      publishedQuote = quote;
      TerminationSettlementCommandV1 command =
          new TerminationSettlementCommandV1(
              "snapshot-key",
              ACCOUNT,
              companies.state().identity().companyId(),
              INSTRUMENT,
              plan.planId(),
              quote.quoteId(),
              quote.quoteHash(),
              companies.state().stateHash(),
              marks.clockValue().marketEvidenceHash(),
              GenerationId.of(1L),
              10L,
              STATE_GENERATION);
      settlementCommand = command;
      TerminationSettlementResultV1 result = service.settle(command);
      assertEquals(TerminationSettlementStatusV1.APPLIED, result.status());
      return service.captureSnapshot(Collections.singletonList(quote));
    }

    NpcCompanyTerminationService restore(TerminationStoreSnapshotV1 snapshot) {
      return NpcCompanyTerminationService.restore(
          barrier,
          GenerationId.of(1L),
          companies,
          evidence,
          priceHistory,
          marks,
          positions,
          cashAccounts,
          globalPositions,
          orders,
          ledger,
          quotes,
          snapshot);
    }

    int transactionCount() {
      return ledgerOwner.snapshot(ACCOUNT).transactionCount();
    }

    String lotHash() {
      return positions.committedPayloadHash(ACCOUNT);
    }

    TerminationSettlementCommandV1 settlementCommand() {
      return settlementCommand;
    }

    TerminationLiquidityQuoteV1 quote() {
      return publishedQuote;
    }

    CompanyTerminationEventV1 event() {
      return event;
    }

    private static CompanyTerminationEventV1 terminationEvent(
        CompanyLifecycleStateV1 company, TerminationFeePolicyV1 feePolicy) {
      CompanyTerminationEventV1 unsigned =
          new CompanyTerminationEventV1(
              EVENT,
              EVENT + "-key",
              company.identity().companyId(),
              INSTRUMENT,
              TerminationKindV1.STOCK_DELIST,
              10L,
              company.stateHash(),
              repeat('1'),
              feePolicy.feePolicyHash(),
              feePolicy.fixedFee(),
              repeat('0'));
      return new CompanyTerminationEventV1(
          unsigned.eventId(),
          unsigned.idempotencyKey(),
          unsigned.companyId(),
          unsigned.instrumentId(),
          unsigned.kind(),
          unsigned.gameDay(),
          unsigned.companyStateHash(),
          unsigned.sourceEvidenceHash(),
          unsigned.feePolicyHash(),
          unsigned.terminationFee(),
          SettlementHashV1.recomputeEventHash(unsigned));
    }

    private static List<CommittedClosingPriceSnapshotV1> closes() {
      List<CommittedClosingPriceSnapshotV1> result =
          new ArrayList<CommittedClosingPriceSnapshotV1>();
      for (long day = 1L; day <= 10L; day++) {
        result.add(
            new CommittedClosingPriceSnapshotV1(
                "close-" + day,
                INSTRUMENT,
                day,
                Price.ofRaw(Math.multiplyExact(99L + day, Price.SCALE)),
                day * 10L,
                day,
                shaHex(day),
                true));
      }
      return result;
    }
  }

  private static final class FakeCompanyLifecycle implements TerminationCompanyLifecyclePort {
    private final MutationBarrierV1 barrier;
    private CompanyLifecycleStateV1 state;

    FakeCompanyLifecycle(MutationBarrierV1 barrier) {
      this.barrier = barrier;
      this.state = companyState(InstrumentLifecycle.DELIST_PENDING);
    }

    CompanyLifecycleStateV1 state() {
      return state;
    }

    @Override
    public Optional<CompanyLifecycleStateV1> find(String companyId) {
      return state.identity().companyId().equals(companyId)
          ? Optional.of(state)
          : Optional.<CompanyLifecycleStateV1>empty();
    }

    @Override
    public TerminationCompanySettlementCandidate prepareSettled(
        String companyId,
        String expectedStateHash,
        String settlementId,
        String settlementEvidenceHash,
        long gameDay) {
      if (!state.identity().companyId().equals(companyId)
          || !state.stateHash().equals(expectedStateHash)
          || state.instrumentLifecycle() != InstrumentLifecycle.DELIST_PENDING) {
        throw new IllegalArgumentException("company settlement fence mismatch");
      }
      return new Candidate(state, settledState(state));
    }

    @Override
    public void publishPrepared(TerminationCompanySettlementCandidate candidate) {
      Candidate value = require(candidate);
      state = value.after;
      value.published = true;
    }

    @Override
    public void rollbackPrepared(TerminationCompanySettlementCandidate candidate) {
      Candidate value = require(candidate);
      if (value.published) {
        state = value.before;
        value.published = false;
      }
    }

    @Override
    public MutationBarrierV1 mutationBarrier() {
      return barrier;
    }

    private static Candidate require(TerminationCompanySettlementCandidate candidate) {
      if (!(candidate instanceof Candidate)) {
        throw new IllegalArgumentException("foreign company candidate");
      }
      return (Candidate) candidate;
    }
  }

  private static final class Candidate
      implements TerminationCompanyLifecyclePort.TerminationCompanySettlementCandidate {
    private final CompanyLifecycleStateV1 before;
    private final CompanyLifecycleStateV1 after;
    private boolean published;

    Candidate(CompanyLifecycleStateV1 before, CompanyLifecycleStateV1 after) {
      this.before = before;
      this.after = after;
    }
  }

  private static final class FakePriceHistory implements CommittedClosingPriceHistoryPort {
    private final MutationBarrierV1 barrier;
    private List<CommittedClosingPriceSnapshotV1> values = Collections.emptyList();

    FakePriceHistory(MutationBarrierV1 barrier) {
      this.barrier = barrier;
    }

    void setCloses(List<CommittedClosingPriceSnapshotV1> values) {
      this.values = new ArrayList<CommittedClosingPriceSnapshotV1>(values);
    }

    @Override
    public CommittedClosingPriceHistoryV1 history(
        String instrumentId, long throughGameDay, int targetWindowDays) {
      List<CommittedClosingPriceSnapshotV1> selected =
          new ArrayList<CommittedClosingPriceSnapshotV1>();
      for (CommittedClosingPriceSnapshotV1 value : values) {
        if (value.gameDay() <= throughGameDay) {
          selected.add(value);
        }
      }
      int start = Math.max(0, selected.size() - targetWindowDays);
      List<CommittedClosingPriceSnapshotV1> window =
          new ArrayList<CommittedClosingPriceSnapshotV1>(selected.subList(start, selected.size()));
      return new CommittedClosingPriceHistoryV1(
          instrumentId,
          throughGameDay,
          window.size() == targetWindowDays
              ? CommittedClosingPriceHistoryStatusV1.COMPLETE
              : CommittedClosingPriceHistoryStatusV1.PARTIAL,
          window);
    }

    @Override
    public MutationBarrierV1 mutationBarrier() {
      return barrier;
    }
  }

  private static final class FakeMarks implements CommittedMarkPricePort {
    private final MutationBarrierV1 barrier;
    private CommittedMarketClockV1 clock;
    private MarkPriceQuoteV1 quote;

    FakeMarks(MutationBarrierV1 barrier) {
      this.barrier = barrier;
    }

    void setValue() {
      quote =
          new MarkPriceQuoteV1(
              1,
              1,
              "equity:a",
              Price.ofRaw(Math.multiplyExact(999L, Price.SCALE)),
              10L,
              10L,
              7L,
              repeat('f'),
              repeat('f'),
              repeat('f'));
      clock = new CommittedMarketClockV1(Collections.singletonList(quote));
    }

    CommittedMarketClockV1 clockValue() {
      return clock;
    }

    @Override
    public boolean supportsInstrument(String instrumentId) {
      return "equity:a".equals(instrumentId);
    }

    @Override
    public Optional<MarkPriceQuoteV1> mark(String instrumentId) {
      return supportsInstrument(instrumentId)
          ? Optional.of(quote)
          : Optional.<MarkPriceQuoteV1>empty();
    }

    @Override
    public Optional<CommittedMarketClockV1> clock() {
      return Optional.ofNullable(clock);
    }

    @Override
    public MutationBarrierV1 mutationBarrier() {
      return barrier;
    }
  }

  private static final class FakeGlobalPositions implements TerminationGlobalPositionEvidencePort {
    private final MutationBarrierV1 barrier;

    FakeGlobalPositions(MutationBarrierV1 barrier) {
      this.barrier = barrier;
    }

    @Override
    public boolean hasOutstandingLongPosition(
        String companyId,
        String instrumentId,
        String expectedCompanyStateHash,
        String excludedAccountId) {
      return false;
    }

    @Override
    public MutationBarrierV1 mutationBarrier() {
      return barrier;
    }
  }

  private static final class FakeOrders implements TerminationOrderGuardPort {
    private final MutationBarrierV1 barrier;

    FakeOrders(MutationBarrierV1 barrier) {
      this.barrier = barrier;
    }

    @Override
    public boolean hasActiveOrder(String accountId, String instrumentId) {
      return false;
    }

    @Override
    public MutationBarrierV1 mutationBarrier() {
      return barrier;
    }
  }

  private static CompanyLifecycleStateV1 companyState(InstrumentLifecycle lifecycle) {
    CompanyIdentityV1 identity =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "faction-dynamic",
            "sector-dynamic",
            Optional.<String>empty(),
            0L,
            "company.dynamic");
    CompanyMarketObservationV1 observation =
        new CompanyMarketObservationV1(
            "market-dynamic",
            "market-instance-dynamic",
            repeat('a'),
            Optional.of("faction-dynamic"),
            CompanyMarketOwnership.NPC,
            CompanyMarketVisibility.VISIBLE,
            "sector-dynamic",
            true,
            RatePpm.ofUnitInterval(1000000L),
            100L,
            100L,
            true,
            true,
            0L,
            false);
    return new CompanyLifecycleStateV1(
        identity,
        MarketExistence.PRESENT,
        ObservationQuality.VALID,
        HistoryMaturity.MATURE,
        OwnershipReview.NONE,
        lifecycle,
        false,
        2L,
        2,
        2,
        0,
        0,
        0,
        0,
        10L,
        Optional.of(repeat('b')),
        repeat('c'),
        repeat('d'),
        RatePpm.ofUnitInterval(1000000L),
        100L,
        100L,
        Collections.singletonList("market-dynamic"),
        Collections.singletonList(observation),
        Collections.<String>emptySet(),
        lifecycle == InstrumentLifecycle.SETTLED
            ? Collections.singleton(CompanyLifecycleBlockerV1.SETTLED)
            : Collections.<CompanyLifecycleBlockerV1>emptySet(),
        repeat('e'));
  }

  private static CompanyLifecycleStateV1 settledState(CompanyLifecycleStateV1 before) {
    Set<CompanyLifecycleBlockerV1> blockers =
        new TreeSet<CompanyLifecycleBlockerV1>(before.blockers());
    blockers.add(CompanyLifecycleBlockerV1.SETTLED);
    return new CompanyLifecycleStateV1(
        before.identity(),
        before.marketExistence(),
        before.observationQuality(),
        before.historyMaturity(),
        before.ownershipReview(),
        InstrumentLifecycle.SETTLED,
        false,
        before.lifecycleVersion() + 1L,
        before.validObservationWindows(),
        before.consecutiveCompletePresentScans(),
        before.consecutiveCompleteMissingScans(),
        before.consecutiveRebirthScans(),
        before.consecutiveOwnershipStableScans(),
        before.consecutiveBelowDelistScans(),
        before.lastValidObservationGameDay(),
        before.lastSourceObservationHash(),
        before.marketFingerprintSetHash(),
        before.ownershipEvidenceHash(),
        before.coverage(),
        before.economicFlowProxy(),
        before.assetProxy(),
        before.coveredMarketIds(),
        before.marketObservations(),
        before.missingMarketIds(),
        blockers,
        before.policyHash());
  }

  private static String shaHex(long value) {
    String hex = Long.toHexString(value);
    StringBuilder result = new StringBuilder(64);
    for (int index = hex.length(); index < 64; index++) {
      result.append('0');
    }
    result.append(hex);
    return result.toString();
  }
}
