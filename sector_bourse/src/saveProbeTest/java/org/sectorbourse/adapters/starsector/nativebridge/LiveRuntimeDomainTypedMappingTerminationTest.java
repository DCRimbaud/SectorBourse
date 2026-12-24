/*
 * 测试职责：验证 ABI123 终止结算回执从生成式 typed 快照严格重建领域 DTO。
 * 边界：只使用内存领域夹具与 FlatBuffers 往返，不加载原生库、不启动游戏、不访问存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.google.flatbuffers.FlatBufferBuilder;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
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
import org.sectorbourse.contracts.settlement.SettlementCashflowV1;
import org.sectorbourse.contracts.settlement.SettlementHashV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionBatchStatusV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionBatchV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionQueueV1;
import org.sectorbourse.contracts.settlement.TerminationFeePolicyV1;
import org.sectorbourse.contracts.settlement.TerminationKindV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteStatusV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteV1;
import org.sectorbourse.contracts.settlement.TerminationMedianRuleV1;
import org.sectorbourse.contracts.settlement.TerminationPriceReasonCodeV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordV1;
import org.sectorbourse.contracts.settlement.TerminationPriceSampleStatusV1;
import org.sectorbourse.contracts.settlement.TerminationPriceSampleV1;
import org.sectorbourse.contracts.settlement.TerminationPriceStatusV1;
import org.sectorbourse.contracts.settlement.TerminationQueueStatusV1;
import org.sectorbourse.contracts.settlement.TerminationReferenceBasisV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementModeV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementStatusV1;
import org.sectorbourse.contracts.settlement.TerminationValueKindV1;
import sxb.protocol.LiveStatus;
import sxb.protocol.SxbLedgerWireLedgerPostingWireV1T;
import sxb.protocol.SxbLedgerWireLedgerTransactionWireV1T;
import sxb.protocol.SxbOp123ExecuteNpcTerminationResultV1;
import sxb.protocol.SxbOp123ExecuteNpcTerminationResultV1T;
import sxb.protocol.SxbTerminationExecutionBatchSnapshotV1T;
import sxb.protocol.SxbTerminationExecutionPlanSnapshotV1T;
import sxb.protocol.SxbTerminationExecutionQueueSnapshotV1T;
import sxb.protocol.SxbTerminationFeePolicySnapshotV1T;
import sxb.protocol.SxbTerminationLiquidityQuoteSnapshotV1T;
import sxb.protocol.SxbTerminationPriceRecordSnapshotV1T;
import sxb.protocol.SxbTerminationPriceSampleSnapshotV1T;
import sxb.protocol.SxbTerminationSettlementCashflowSnapshotV1T;
import sxb.protocol.SxbTerminationTerminationCompanySettlementViewV1T;

class LiveRuntimeDomainTypedMappingTerminationTest {
  private static final String ACCOUNT = "acct-alpha";
  private static final String INSTRUMENT = "equity:aaa";
  private static final String REQUEST_KEY = "auto-termination-key";

  @Test
  void reconstructsTerminationReceiptFromTypedSnapshotsAndRoundTripsFlatBuffers() {
    Fixture fixture = fixture();
    TerminationSettlementResultV1 mapped =
        LiveRuntimeDomainTypedMappingV1.typedNpcTerminationReceipt(
            fixture.payload, LiveStatus.APPLIED, ACCOUNT, INSTRUMENT, REQUEST_KEY);

    assertEquals(TerminationSettlementStatusV1.APPLIED, mapped.status());
    assertEquals(fixture.batch, mapped.batch().get());
    assertEquals(fixture.cashflow, mapped.cashflow().get());
    assertEquals(fixture.queue, mapped.queue().get());

    FlatBufferBuilder builder = new FlatBufferBuilder(2048);
    int offset = SxbOp123ExecuteNpcTerminationResultV1.pack(builder, fixture.payload);
    builder.finish(offset);
    SxbOp123ExecuteNpcTerminationResultV1T unpacked =
        SxbOp123ExecuteNpcTerminationResultV1.getRootAsSxbOp123ExecuteNpcTerminationResultV1(
                ByteBuffer.wrap(builder.sizedByteArray()))
            .unpack();
    TerminationSettlementResultV1 roundTripped =
        LiveRuntimeDomainTypedMappingV1.typedNpcTerminationReceipt(
            unpacked, LiveStatus.APPLIED, ACCOUNT, INSTRUMENT, REQUEST_KEY);

    assertEquals(fixture.batch, roundTripped.batch().get());
    assertEquals(fixture.cashflow, roundTripped.cashflow().get());
    assertEquals(fixture.queue, roundTripped.queue().get());
  }

  @Test
  void rejectsTamperedTypedTerminationSnapshotsAndMapsFailureResponses() {
    Fixture hashTampered = fixture();
    hashTampered.payload.getPriceRecordSnapshot().setRecordHash(repeat('f'));
    assertThrows(
        LiveRuntimeClientException.class,
        () ->
            LiveRuntimeDomainTypedMappingV1.typedNpcTerminationReceipt(
                hashTampered.payload, LiveStatus.APPLIED, ACCOUNT, INSTRUMENT, REQUEST_KEY));

    Fixture unsortedSamples = fixture();
    SxbTerminationPriceSampleSnapshotV1T[] samples =
        unsortedSamples.payload.getPriceRecordSnapshot().getSamples();
    SxbTerminationPriceSampleSnapshotV1T first = samples[0];
    samples[0] = samples[1];
    samples[1] = first;
    assertThrows(
        LiveRuntimeClientException.class,
        () ->
            LiveRuntimeDomainTypedMappingV1.typedNpcTerminationReceipt(
                unsortedSamples.payload, LiveStatus.APPLIED, ACCOUNT, INSTRUMENT, REQUEST_KEY));

    Fixture optionTampered = fixture();
    optionTampered.payload.getPriceRecordSnapshot().setHasCertifiedTick(false);
    optionTampered.payload.getPriceRecordSnapshot().setCertifiedTick(1L);
    assertThrows(
        LiveRuntimeClientException.class,
        () ->
            LiveRuntimeDomainTypedMappingV1.typedNpcTerminationReceipt(
                optionTampered.payload, LiveStatus.APPLIED, ACCOUNT, INSTRUMENT, REQUEST_KEY));

    Fixture postingOrderTampered = fixture();
    SxbLedgerWireLedgerPostingWireV1T[] postings =
        postingOrderTampered.payload.getLedgerTransactionSnapshot().getPostings();
    SxbLedgerWireLedgerPostingWireV1T firstPosting = postings[0];
    postings[0] = postings[1];
    postings[1] = firstPosting;
    assertThrows(
        LiveRuntimeClientException.class,
        () ->
            LiveRuntimeDomainTypedMappingV1.typedNpcTerminationReceipt(
                postingOrderTampered.payload,
                LiveStatus.APPLIED,
                ACCOUNT,
                INSTRUMENT,
                REQUEST_KEY));

    Fixture incomplete = fixture();
    incomplete.payload.setQueueSnapshot(null);
    assertThrows(
        LiveRuntimeClientException.class,
        () ->
            LiveRuntimeDomainTypedMappingV1.typedNpcTerminationReceipt(
                incomplete.payload, LiveStatus.APPLIED, ACCOUNT, INSTRUMENT, REQUEST_KEY));

    Fixture unexpectedSnapshots = fixture();
    assertThrows(
        LiveRuntimeClientException.class,
        () ->
            LiveRuntimeDomainTypedMappingV1.typedNpcTerminationReceipt(
                unexpectedSnapshots.payload,
                LiveStatus.DEFERRED,
                ACCOUNT,
                INSTRUMENT,
                REQUEST_KEY));

    Fixture deferred = fixture();
    clearSuccessSnapshots(deferred.payload);
    deferred.payload.setReasonCode("NO_LIQUIDITY");
    TerminationSettlementResultV1 mapped =
        LiveRuntimeDomainTypedMappingV1.typedNpcTerminationReceipt(
            deferred.payload, LiveStatus.DEFERRED, ACCOUNT, INSTRUMENT, REQUEST_KEY);
    assertEquals(TerminationSettlementStatusV1.DEFERRED, mapped.status());
  }

  private static Fixture fixture() {
    TerminationPriceSampleV1 sampleOne =
        new TerminationPriceSampleV1(
            "snapshot-1",
            1L,
            Price.ofRaw(100_000L),
            Price.ofRaw(100_000L),
            RatePpm.ofUnitInterval(1_000_000L),
            repeat('c'),
            TerminationPriceSampleStatusV1.CERTIFIED);
    TerminationPriceSampleV1 sampleTwo =
        new TerminationPriceSampleV1(
            "snapshot-2",
            2L,
            Price.ofRaw(101_000L),
            Price.ofRaw(101_000L),
            RatePpm.ofUnitInterval(500_000L),
            repeat('d'),
            TerminationPriceSampleStatusV1.CERTIFIED);
    TerminationPriceRecordV1 record =
        new TerminationPriceRecordV1(
            "series-1",
            1,
            "record-1",
            "record-key-1",
            INSTRUMENT,
            "event-1",
            TerminationKindV1.STOCK_DELIST,
            TerminationValueKindV1.OFFICIAL_CLOSE,
            1L,
            2L,
            2,
            1,
            3,
            10,
            Price.ofRaw(1L),
            "policy-1",
            1,
            repeat('a'),
            "official-close-median-v1",
            TerminationMedianRuleV1.AVERAGE_CENTER,
            Arrays.asList(sampleOne, sampleTwo),
            repeat('b'),
            Price.ofRaw(100_000L),
            TerminationReferenceBasisV1.OBSERVED_WINDOW,
            1L,
            TerminationPriceStatusV1.CERTIFIED,
            TerminationPriceReasonCodeV1.CERTIFIED,
            null,
            1L,
            1L);
    TerminationFeePolicyV1 feePolicy =
        new TerminationFeePolicyV1(
            "fee-policy-1",
            1,
            RatePpm.ofUnitInterval(0L),
            Money.ofMinorUnits(1_000L),
            RateBps.ofMinorUnits(0L));
    TerminationExecutionPlanV1 plan =
        new TerminationExecutionPlanV1(
            "plan-1",
            "plan-key-1",
            1,
            record,
            feePolicy,
            "budget-policy-1",
            1,
            repeat('e'),
            1L,
            1L);
    TerminationLiquidityQuoteV1 quote =
        new TerminationLiquidityQuoteV1(
            "quote-1",
            "quote-key-1",
            plan.planId(),
            plan.planHash(),
            ACCOUNT,
            INSTRUMENT,
            record.terminationEventId(),
            repeat('1'),
            record.recordId(),
            record.recordSeriesId(),
            record.recordVersion(),
            record.recordHash(),
            record.gameDay(),
            record.collectionEndGameDay(),
            record.sampleWindowHash(),
            record.stateGeneration(),
            1L,
            1L,
            repeat('2'),
            Money.ofMinorUnits(1_000_000L),
            Money.ofMinorUnits(1_000_000L),
            feePolicy.feePolicyHash(),
            feePolicy.feePolicyVersion(),
            feePolicy.settlementFeeRate(),
            feePolicy.fixedFee(),
            feePolicy.explicitTerminationHaircut(),
            TerminationSettlementModeV1.CASH_ONLY,
            plan.settlementQueuePolicyVersion(),
            plan.settlementBudgetPolicyHash(),
            1,
            repeat('3'),
            100L,
            TerminationLiquidityQuoteStatusV1.CERTIFIED,
            "NONE");
    String batchIdentityHash =
        SettlementHashV1.terminationBatchIdentityHash(
            plan.reference(), record, ACCOUNT, 1, repeat('2'), 1L);
    Quantity settledQuantity = Quantity.ofUnits(2L);
    Money grossNotional = Money.ofMinorUnits(200_000L);
    Money carryingAmount = Money.ofMinorUnits(150_000L);
    Money terminationFee = Money.ofMinorUnits(1_000L);
    Money cashIncrease = Money.ofMinorUnits(199_000L);
    List<LedgerPosting> postings =
        new ArrayList<LedgerPosting>(
            Arrays.asList(
                new LedgerPosting(
                    AccountCode.CASH_FREE,
                    cashIncrease,
                    Money.zero(),
                    INSTRUMENT,
                    0L,
                    batchIdentityHash,
                    1,
                    "termination-cash"),
                new LedgerPosting(
                    AccountCode.LONG_POSITION,
                    Money.zero(),
                    carryingAmount,
                    INSTRUMENT,
                    2L,
                    batchIdentityHash,
                    1,
                    "termination-position"),
                new LedgerPosting(
                    AccountCode.FEE_EXPENSE,
                    terminationFee,
                    Money.zero(),
                    INSTRUMENT,
                    0L,
                    batchIdentityHash,
                    1,
                    "termination-fee"),
                new LedgerPosting(
                    AccountCode.REALIZED_PNL,
                    Money.zero(),
                    Money.ofMinorUnits(50_000L),
                    INSTRUMENT,
                    0L,
                    batchIdentityHash,
                    1,
                    "termination-pnl")));
    LedgerTransaction ledger =
        new LedgerTransaction(
            "term-tx-" + batchIdentityHash,
            ACCOUNT,
            "ledger-key-1",
            1L,
            LedgerTransactionKind.TERMINATION_SETTLEMENT,
            LedgerStatus.COMMITTED,
            "event-1",
            "sector_bourse.termination-batch/" + batchIdentityHash + "/v1",
            batchIdentityHash,
            1,
            postings);
    SettlementCashflowV1 cashflow =
        new SettlementCashflowV1(
            "cashflow-1",
            "cashflow-key-1",
            batchIdentityHash,
            plan.reference(),
            record,
            quote,
            ACCOUNT,
            1,
            1,
            1L,
            1L,
            settledQuantity,
            Price.ofRaw(100_000L),
            grossNotional,
            Money.zero(),
            grossNotional,
            carryingAmount,
            terminationFee,
            Money.zero(),
            Money.zero(),
            0L,
            repeat('4'),
            1L,
            repeat('5'),
            ledger);
    TerminationExecutionBatchV1 batch =
        new TerminationExecutionBatchV1(
            "batch-1",
            plan.reference(),
            quote,
            ACCOUNT,
            1,
            1L,
            1L,
            repeat('2'),
            batchIdentityHash,
            settledQuantity,
            grossNotional,
            Price.ofRaw(100_000L),
            1,
            cashflow.cashflowPayloadHash(),
            cashflow.cashflowId(),
            ledger.transactionId(),
            "batch-key-1",
            TerminationExecutionBatchStatusV1.COMMITTED);
    TerminationExecutionQueueV1 queue =
        new TerminationExecutionQueueV1(
            "queue-1",
            plan.reference(),
            ACCOUNT,
            record,
            1L,
            1L,
            settledQuantity,
            settledQuantity,
            Quantity.ofUnits(0L),
            2,
            1,
            quote.quoteId(),
            TerminationQueueStatusV1.SETTLED);
    SxbOp123ExecuteNpcTerminationResultV1T payload = new SxbOp123ExecuteNpcTerminationResultV1T();
    payload.setAccountId(ACCOUNT);
    payload.setInstrumentId(INSTRUMENT);
    payload.setIdempotencyKey(REQUEST_KEY);
    payload.setSettlementResultSnapshot(new int[] {1, 2, 3});
    payload.setPriceRecordSnapshot(priceRecordView(record));
    payload.setPlanSnapshot(planView(plan));
    payload.setQuoteSnapshot(quoteView(quote));
    payload.setBatchSnapshot(batchView(batch));
    payload.setCashflowSnapshot(cashflowView(cashflow));
    payload.setLedgerTransactionSnapshot(ledgerView(ledger));
    payload.setQueueSnapshot(queueView(queue));
    SxbTerminationTerminationCompanySettlementViewV1T companySettlement =
        new SxbTerminationTerminationCompanySettlementViewV1T();
    companySettlement.setCompanyId("company-1");
    companySettlement.setExpectedCompanyStateHash(repeat('6'));
    companySettlement.setCashflowId(cashflow.cashflowId());
    companySettlement.setCashflowPayloadHash(cashflow.cashflowPayloadHash());
    companySettlement.setSettlementGameDay(cashflow.settlementGameDay());
    payload.setCompanySettlement(companySettlement);
    payload.setTerminationEventsStateHash(repeat('7'));
    payload.setTerminationStoreStateHash(repeat('8'));
    payload.setCompanyDayStateHash(repeat('9'));
    return new Fixture(record, plan, quote, batch, cashflow, queue, payload);
  }

  private static SxbTerminationPriceRecordSnapshotV1T priceRecordView(
      TerminationPriceRecordV1 record) {
    SxbTerminationPriceRecordSnapshotV1T view = new SxbTerminationPriceRecordSnapshotV1T();
    view.setRecordSeriesId(record.recordSeriesId());
    view.setRecordVersion(record.recordVersion());
    view.setRecordId(record.recordId());
    view.setIdempotencyKey(record.idempotencyKey());
    view.setInstrumentId(record.instrumentId());
    view.setTerminationEventId(record.terminationEventId());
    view.setTerminationKind(record.terminationKind().name());
    view.setValueKind(record.valueKind().name());
    view.setGameDay(record.gameDay());
    view.setCollectionEndGameDay(record.collectionEndGameDay());
    view.setTargetWindowDays(record.targetWindowDays());
    view.setMinimumCertifiedDays(record.minimumCertifiedDays());
    view.setMaxLatestSnapshotAgeDays(record.maxLatestSnapshotAgeDays());
    view.setMaxDeferredCollectionDays(record.maxDeferredCollectionDays());
    view.setPriceQuantumRaw(record.priceQuantum().raw());
    view.setPolicyId(record.policyId());
    view.setPolicyVersion(record.policyVersion());
    view.setPolicyHash(record.policyHash());
    view.setAlgorithmVersion(record.algorithmVersion());
    view.setMedianRule(record.medianRule().name());
    List<TerminationPriceSampleV1> samples = record.selectedSamples();
    SxbTerminationPriceSampleSnapshotV1T[] sampleViews =
        new SxbTerminationPriceSampleSnapshotV1T[samples.size()];
    for (int index = 0; index < samples.size(); index++) {
      TerminationPriceSampleV1 sample = samples.get(index);
      SxbTerminationPriceSampleSnapshotV1T sampleView = new SxbTerminationPriceSampleSnapshotV1T();
      sampleView.setSnapshotId(sample.snapshotId());
      sampleView.setGameDay(sample.gameDay());
      sampleView.setRawValueRaw(sample.rawValue().raw());
      sampleView.setAdjustedValueRaw(sample.adjustedValue().raw());
      sampleView.setEffectiveWeightPpm(sample.effectiveWeight().ppm());
      sampleView.setSourceHash(sample.sourceHash());
      sampleView.setCertificationStatus(sample.certificationStatus().name());
      sampleViews[index] = sampleView;
    }
    view.setSamples(sampleViews);
    view.setSampleWindowHash(record.sampleWindowHash());
    view.setHasCertifiedMedianRaw(record.certifiedMedian().isPresent());
    view.setCertifiedMedianRaw(record.certifiedMedian().map(Price::raw).orElse(0L));
    view.setReferenceBasis(record.referenceBasis().map(Enum::name).orElse(null));
    view.setStateGeneration(record.stateGeneration());
    view.setStatus(record.status().name());
    view.setReasonCode(record.reasonCode().name());
    view.setSupersedesRecordId(record.supersedesRecordId().orElse(null));
    view.setCreatedTick(record.createdTick());
    view.setHasCertifiedTick(record.certifiedTick().isPresent());
    view.setCertifiedTick(record.certifiedTick().orElse(0L));
    view.setRecordHash(record.recordHash());
    return view;
  }

  private static SxbTerminationExecutionPlanSnapshotV1T planView(TerminationExecutionPlanV1 plan) {
    SxbTerminationExecutionPlanSnapshotV1T view = new SxbTerminationExecutionPlanSnapshotV1T();
    view.setPlanId(plan.planId());
    view.setIdempotencyKey(plan.idempotencyKey());
    view.setPlanPolicyVersion(plan.planPolicyVersion());
    view.setTerminationPriceRecordId(plan.terminationPriceRecordId());
    SxbTerminationFeePolicySnapshotV1T fee = new SxbTerminationFeePolicySnapshotV1T();
    fee.setFeePolicyId(plan.feePolicyId());
    fee.setFeePolicyVersion(plan.feePolicyVersion());
    fee.setSettlementFeeRatePpm(plan.settlementFeeRate().ppm());
    fee.setFixedFeeMinorUnits(plan.fixedFee().minorUnits());
    fee.setExplicitHaircutMinorUnits(plan.explicitTerminationHaircut().minorUnits());
    fee.setFeePolicyHash(plan.feePolicyHash());
    view.setFeePolicy(fee);
    view.setSettlementBudgetPolicyId(plan.settlementBudgetPolicyId());
    view.setSettlementQueuePolicyVersion(plan.settlementQueuePolicyVersion());
    view.setSettlementBudgetPolicyHash(plan.settlementBudgetPolicyHash());
    view.setIssuedTick(plan.issuedTick());
    view.setStateGeneration(plan.stateGeneration());
    view.setPlanHash(plan.planHash());
    return view;
  }

  private static SxbTerminationLiquidityQuoteSnapshotV1T quoteView(
      TerminationLiquidityQuoteV1 quote) {
    SxbTerminationLiquidityQuoteSnapshotV1T view = new SxbTerminationLiquidityQuoteSnapshotV1T();
    view.setQuoteId(quote.quoteId());
    view.setIdempotencyKey(quote.idempotencyKey());
    view.setPlanId(quote.planId());
    view.setPlanHash(quote.planHash());
    view.setAccountId(quote.accountId());
    view.setInstrumentId(quote.instrumentId());
    view.setTerminationEventId(quote.terminationEventId());
    view.setTerminationEventHash(quote.terminationEventHash());
    view.setTerminationPriceRecordId(quote.terminationPriceRecordId());
    view.setRecordSeriesId(quote.recordSeriesId());
    view.setRecordVersion(quote.recordVersion());
    view.setRecordHash(quote.recordHash());
    view.setGameDay(quote.gameDay());
    view.setCollectionEndGameDay(quote.collectionEndGameDay());
    view.setSampleWindowHash(quote.sampleWindowHash());
    view.setRecordStateGeneration(quote.recordStateGeneration());
    view.setSettlementGameDay(quote.settlementGameDay());
    view.setStateGeneration(quote.stateGeneration());
    view.setMarketEvidenceHash(quote.marketEvidenceHash());
    view.setNotionalBudgetMinorUnits(quote.notionalBudget().minorUnits());
    view.setRemainingDailyNotionalMinorUnits(quote.remainingDailyNotional().minorUnits());
    view.setFeePolicyHash(quote.feePolicyHash());
    view.setFeePolicyVersion(quote.feePolicyVersion());
    view.setSettlementFeeRatePpm(quote.settlementFeeRate().ppm());
    view.setFixedFeeMinorUnits(quote.fixedFee().minorUnits());
    view.setExplicitHaircutMinorUnits(quote.explicitTerminationHaircut().minorUnits());
    view.setSettlementMode(quote.settlementMode().name());
    view.setBudgetPolicyVersion(quote.budgetPolicyVersion());
    view.setBudgetPolicyHash(quote.budgetPolicyHash());
    view.setLiquidityPolicyVersion(quote.liquidityPolicyVersion());
    view.setLiquidityPolicyHash(quote.liquidityPolicyHash());
    view.setExpiresAtTick(quote.expiresAtTick());
    view.setStatus(quote.status().name());
    view.setReasonCode(quote.reasonCode());
    view.setQuoteHash(quote.quoteHash());
    return view;
  }

  private static SxbTerminationExecutionBatchSnapshotV1T batchView(
      TerminationExecutionBatchV1 batch) {
    SxbTerminationExecutionBatchSnapshotV1T view = new SxbTerminationExecutionBatchSnapshotV1T();
    view.setBatchId(batch.batchId());
    view.setPlanId(batch.plan().planId());
    view.setQuoteId(batch.quoteId());
    view.setQuoteHash(batch.quoteHash());
    view.setAccountId(batch.accountId());
    view.setBatchSequence(batch.batchSequence());
    view.setSettlementGameDay(batch.settlementGameDay());
    view.setStateGeneration(batch.stateGeneration());
    view.setMarketEvidenceHash(batch.marketEvidenceHash());
    view.setTerminationBatchIdentityHash(batch.terminationBatchIdentityHash());
    view.setBatchQuantityUnits(batch.batchQuantity().units());
    view.setBatchNotionalMinorUnits(batch.batchNotional().minorUnits());
    view.setReferencePriceRaw(batch.referencePrice().raw());
    view.setCashflowVersion(batch.cashflowVersion());
    view.setCashflowPayloadHash(batch.cashflowPayloadHash());
    view.setSettlementCashflowId(batch.settlementCashflowId());
    view.setLedgerTransactionId(batch.ledgerTransactionId());
    view.setIdempotencyKey(batch.idempotencyKey());
    view.setStatus(batch.status().name());
    view.setBatchHash(batch.batchHash());
    return view;
  }

  private static SxbTerminationSettlementCashflowSnapshotV1T cashflowView(
      SettlementCashflowV1 cashflow) {
    SxbTerminationSettlementCashflowSnapshotV1T view =
        new SxbTerminationSettlementCashflowSnapshotV1T();
    view.setCashflowId(cashflow.cashflowId());
    view.setIdempotencyKey(cashflow.idempotencyKey());
    view.setPlanId(cashflow.planId());
    view.setQuoteId(cashflow.quoteId());
    view.setAccountId(cashflow.accountId());
    view.setTerminationPriceRecordId(cashflow.terminationPriceRecordId());
    view.setPlanHash(cashflow.planHash());
    view.setQuoteHash(cashflow.quoteHash());
    view.setTerminationBatchIdentityHash(cashflow.terminationBatchIdentityHash());
    view.setBatchSequence(cashflow.batchSequence());
    view.setCashflowVersion(cashflow.cashflowVersion());
    view.setSettlementGameDay(cashflow.settlementGameDay());
    view.setStateGeneration(cashflow.stateGeneration());
    view.setSettledQuantityUnits(cashflow.settledQuantity().units());
    view.setReferencePriceRaw(cashflow.referencePrice().raw());
    view.setGrossNotionalMinorUnits(cashflow.grossNotional().minorUnits());
    view.setExplicitHaircutMinorUnits(cashflow.explicitHaircut().minorUnits());
    view.setGrossCashflowMinorUnits(cashflow.grossCashflow().minorUnits());
    view.setCarryingAmountMinorUnits(cashflow.carryingAmount().minorUnits());
    view.setTerminationFeeMinorUnits(cashflow.terminationFee().minorUnits());
    view.setCashDecreaseMinorUnits(cashflow.cashDecrease().minorUnits());
    view.setDebtIncreaseMinorUnits(cashflow.debtIncrease().minorUnits());
    view.setBeforePositionVersion(cashflow.beforePositionVersion());
    view.setBeforePositionHash(cashflow.beforePositionHash());
    view.setAfterPositionVersion(cashflow.afterPositionVersion());
    view.setAfterPositionHash(cashflow.afterPositionHash());
    view.setLedgerTransaction(ledgerView(cashflow.ledgerTransaction()));
    view.setCashflowPayloadHash(cashflow.cashflowPayloadHash());
    return view;
  }

  private static SxbTerminationExecutionQueueSnapshotV1T queueView(
      TerminationExecutionQueueV1 queue) {
    SxbTerminationExecutionQueueSnapshotV1T view = new SxbTerminationExecutionQueueSnapshotV1T();
    view.setQueueId(queue.queueId());
    view.setPlanId(queue.plan().planId());
    view.setAccountId(queue.accountId());
    view.setPriceRecordId(queue.priceRecordId());
    view.setLastQuoteStateGeneration(queue.lastQuoteStateGeneration());
    view.setLastCommittedStateGeneration(queue.lastCommittedStateGeneration());
    view.setPreSettlementRemainingUnits(queue.preSettlementRemaining().units());
    view.setSettledQuantityUnits(queue.settledQuantity().units());
    view.setRemainingQuantityUnits(queue.remainingQuantity().units());
    view.setNextBatchSequence(queue.nextBatchSequence());
    view.setLastCommittedBatchSequence(queue.lastCommittedBatchSequence());
    view.setLastQuoteId(queue.lastQuoteId().orElse(null));
    view.setStatus(queue.status().name());
    view.setQueueHash(queue.queueHash());
    return view;
  }

  private static SxbLedgerWireLedgerTransactionWireV1T ledgerView(LedgerTransaction transaction) {
    SxbLedgerWireLedgerTransactionWireV1T view = new SxbLedgerWireLedgerTransactionWireV1T();
    view.setTransactionId(transaction.transactionId());
    view.setAccountId(transaction.accountId());
    view.setIdempotencyKey(transaction.idempotencyKey());
    view.setTick(transaction.tick());
    view.setKind(transaction.kind().name());
    view.setStatus(transaction.status().name());
    view.setSourceEventId(transaction.sourceEventId().orElse(null));
    view.setSourceBusinessKey(transaction.sourceBusinessKey().orElse(null));
    view.setTerminationBatchIdentityHash(transaction.terminationBatchIdentityHash().orElse(null));
    view.setHasSettlementCashflowVersion(transaction.settlementCashflowVersion().isPresent());
    view.setSettlementCashflowVersion(transaction.settlementCashflowVersion().orElse(0));
    List<LedgerPosting> postings = transaction.postings();
    SxbLedgerWireLedgerPostingWireV1T[] postingViews =
        new SxbLedgerWireLedgerPostingWireV1T[postings.size()];
    for (int index = 0; index < postings.size(); index++) {
      LedgerPosting posting = postings.get(index);
      SxbLedgerWireLedgerPostingWireV1T postingView = new SxbLedgerWireLedgerPostingWireV1T();
      postingView.setAccountCode(posting.accountCode().name());
      postingView.setDebitMinorUnits(posting.debit().minorUnits());
      postingView.setCreditMinorUnits(posting.credit().minorUnits());
      postingView.setInstrumentId(posting.instrumentId().orElse(null));
      postingView.setHasQuantityUnits(posting.quantity().isPresent());
      postingView.setQuantityUnits(posting.quantity().orElse(0L));
      postingView.setTerminationBatchIdentityHash(
          posting.terminationBatchIdentityHash().orElse(null));
      postingView.setHasSettlementCashflowVersion(posting.settlementCashflowVersion().isPresent());
      postingView.setSettlementCashflowVersion(posting.settlementCashflowVersion().orElse(0));
      postingView.setMemoKey(posting.memoKey().orElse(null));
      postingViews[index] = postingView;
    }
    view.setPostings(postingViews);
    return view;
  }

  private static void clearSuccessSnapshots(SxbOp123ExecuteNpcTerminationResultV1T payload) {
    payload.setPriceRecordSnapshot(null);
    payload.setPlanSnapshot(null);
    payload.setQuoteSnapshot(null);
    payload.setBatchSnapshot(null);
    payload.setCashflowSnapshot(null);
    payload.setLedgerTransactionSnapshot(null);
    payload.setQueueSnapshot(null);
    payload.setCompanySettlement(null);
    payload.setTerminationEventsStateHash(null);
    payload.setTerminationStoreStateHash(null);
    payload.setCompanyDayStateHash(null);
  }

  private static String repeat(char value) {
    char[] characters = new char[64];
    Arrays.fill(characters, value);
    return new String(characters);
  }

  private static final class Fixture {
    final TerminationPriceRecordV1 record;
    final TerminationExecutionPlanV1 plan;
    final TerminationLiquidityQuoteV1 quote;
    final TerminationExecutionBatchV1 batch;
    final SettlementCashflowV1 cashflow;
    final TerminationExecutionQueueV1 queue;
    final SxbOp123ExecuteNpcTerminationResultV1T payload;

    Fixture(
        TerminationPriceRecordV1 record,
        TerminationExecutionPlanV1 plan,
        TerminationLiquidityQuoteV1 quote,
        TerminationExecutionBatchV1 batch,
        SettlementCashflowV1 cashflow,
        TerminationExecutionQueueV1 queue,
        SxbOp123ExecuteNpcTerminationResultV1T payload) {
      this.record = record;
      this.plan = plan;
      this.quote = quote;
      this.batch = batch;
      this.cashflow = cashflow;
      this.queue = queue;
      this.payload = payload;
    }
  }
}
