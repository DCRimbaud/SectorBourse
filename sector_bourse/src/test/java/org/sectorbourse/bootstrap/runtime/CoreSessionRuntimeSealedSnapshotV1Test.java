/*
 * 测试职责：覆盖 sealed runtime 的真实 committed fill 恢复、归档保留、后续交易和跨 owner 拒绝。
 * 边界：只使用丢弃式内存夹具，不读取正式存档、不启动游戏；同时验证生产默认 v5 编解码路径。
 */
package org.sectorbourse.bootstrap.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.CoreSessionRuntimeStateStoreMapper;
import org.sectorbourse.adapters.persistence.memory.StateStoreTestFixtures;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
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
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSealedSnapshotV1;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeAccountsPersistenceSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeOrderFillEvidenceV1;
import org.sectorbourse.contracts.runtime.RuntimePositionSnapshotV1;
import org.sectorbourse.contracts.settlement.CompanyTerminationEventV1;
import org.sectorbourse.contracts.settlement.SettlementHashV1;
import org.sectorbourse.contracts.settlement.TerminationKindV1;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;
import org.sectorbourse.testfixtures.TestMarketPriceTransitionPortV1;
import org.sectorbourse.testfixtures.TestRuntimeCompositionIdentityPortV1;

/** sealed 运行时跨 owner 快照恢复与 fail-closed 约束。 */
class CoreSessionRuntimeSealedSnapshotV1Test {
  private static final GenerationId GENERATION = GenerationId.of(1L);
  private static final String ACCOUNT_ID = "sealed-runtime-account";
  private static final String INSTRUMENT_ID = "equity:sealed-runtime";
  private static final int FILL_COUNT = 6;
  private static final int RETAINED_STATES = 4;

  @Test
  void restoresArchivedRuntimeContinuesTradingAndRejectsTruncatedCapture() {
    CoreSessionRuntimeSealedSnapshotV1 sealed;
    CoreSessionRuntimeSnapshotV1 full;
    CoreSessionRuntime source = newRuntime("sealed-source");
    try {
      for (int index = 0; index < FILL_COUNT; index++) {
        fillBuy(source, "sealed-source-fill-" + index);
      }
      CompanyTerminationEventV1 event = terminationEvent(source);
      source.commitTerminationEvent(event);
      full = source.captureStateSnapshot();
      sealed = CoreSessionRuntimeSealedSnapshotV1.fromFull(full, RETAINED_STATES);
      assertEquals(
          FILL_COUNT,
          sealed.fillPortfolio().primary().retainedRecords().size()
              + sealed.fillPortfolio().primary().archivedRecords().size());
      assertTrue(sealed.fillPortfolio().primary().isCompacted());
      assertFalse(sealed.fillPortfolio().primary().archivedRecords().isEmpty());
    } finally {
      source.close();
    }

    CoreSessionRuntime restored =
        CoreSessionRuntime.builder()
            .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
            .withSealedStateSnapshot(sealed)
            .withPriceTransitionPort(TestMarketPriceTransitionPortV1.INSTANCE)
            .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
            .build();
    try {
      assertEquals(sealed, restored.captureSealedStateSnapshot());
      assertEquals(
          sealed.fillPortfolio().primary().currentMarketState(),
          restored.currentMarketState().orElseThrow(AssertionError::new));
      assertEquals(
          sealed.fillPortfolio().primary().displayHistory(),
          restored.readPriceHistory(
              INSTRUMENT_ID, CoreSessionRuntimeReadSnapshotV1.MAX_RECENT_PRICE_SAMPLES));
      assertEquals(
          FILL_COUNT,
          restored.accountReads().positions(ACCOUNT_ID).stream()
              .mapToLong(lot -> lot.signedQuantity())
              .sum());
      assertTrue(restored.terminationEvidence().terminationEvent("sealed-termination").isPresent());
      assertFalse(
          restored
              .findFillRecordByFillId(
                  sealed.fillPortfolio().primary().archivedRecords().seals().get(0).fillId())
              .isPresent());
      for (FillStagedCommitRecordV1 retained : sealed.fillPortfolio().primary().retainedRecords()) {
        assertTrue(restored.findFillRecordByFillId(retained.fillId()).isPresent());
      }
      assertThrows(IllegalStateException.class, restored::captureStateSnapshot);

      fillBuy(restored, "sealed-after-restore-fill");
      CoreSessionRuntimeSealedSnapshotV1 advanced = restored.captureSealedStateSnapshot();
      assertEquals(
          FILL_COUNT + 1L, advanced.accounts().positions().accounts().get(ACCOUNT_ID).version());
      assertEquals(
          sealed.fillPortfolio().primary().archivedRecords(),
          advanced.fillPortfolio().primary().archivedRecords());
      assertEquals(
          sealed.fillPortfolio().primary().removedPrefixDigest(),
          advanced.fillPortfolio().primary().removedPrefixDigest());
      assertTrue(
          advanced.fillPortfolio().primary().displayHistory().size()
              > advanced.fillPortfolio().primary().retainedHistory().size());
      assertEquals(
          advanced.fillPortfolio().primary().displayHistory(),
          restored.readPriceHistory(
              INSTRUMENT_ID, CoreSessionRuntimeReadSnapshotV1.MAX_RECENT_PRICE_SAMPLES));
      CoreSessionRuntimeSealedSnapshotV1 rolled = advanced.recompact(RETAINED_STATES);
      assertEquals(RETAINED_STATES, rolled.fillPortfolio().primary().retainedHistory().size());
      assertEquals(
          advanced.fillPortfolio().primary().displayHistory(),
          rolled.fillPortfolio().primary().displayHistory());
      assertTrue(
          rolled.fillPortfolio().primary().archivedRecords().size()
              >= advanced.fillPortfolio().primary().archivedRecords().size());
      assertTrue(
          advanced.fillPortfolio().primary().retainedRecords().stream()
              .anyMatch(record -> record.fillId().equals("fill-sealed-after-restore-fill")));
      assertThrows(IllegalStateException.class, restored::captureStateSnapshot);

      String archivedFillId =
          sealed.fillPortfolio().primary().archivedRecords().seals().get(0).fillId();
      RuntimeOrderFillEvidenceV1 archivedEvidence =
          sealed.accounts().orders().fills().stream()
              .filter(evidence -> evidence.command().fillId().equals(archivedFillId))
              .findFirst()
              .orElseThrow(AssertionError::new);
      OrderResultV1 archivedReplay =
          restored.processTick(archivedEvidence.tickCommand().orElseThrow(AssertionError::new));
      assertEquals(OrderCommandStatusV1.RECOVERY_REQUIRED, archivedReplay.status());
      assertEquals(
          java.util.Optional.of(OrderReasonCode.RECOVERY_REQUIRED), archivedReplay.reasonCode());
      assertTrue(
          archivedReplay.recoveryEvidence().orElse("").contains("fill=journal-record-missing"));
    } finally {
      restored.close();
    }
  }

  @Test
  void mapperEncodesAndDecodesOnlyExplicitSealedRuntimeParts() {
    CoreSessionRuntime source = newRuntime("sealed-mapper-source");
    try {
      for (int index = 0; index < FILL_COUNT; index++) {
        fillBuy(source, "sealed-mapper-fill-" + index);
      }
      CoreSessionRuntimeSealedSnapshotV1 sealed =
          CoreSessionRuntimeSealedSnapshotV1.fromFull(
              source.captureStateSnapshot(), RETAINED_STATES);
      Map<GenerationDomain, String> parts =
          CoreSessionRuntimeStateStoreMapper.encodeSealed(
              sealed, StateStoreTestFixtures.emptyJournalText());

      assertEquals(sealed, CoreSessionRuntimeStateStoreMapper.decodeSealed(parts));
      assertThrows(
          IllegalArgumentException.class, () -> CoreSessionRuntimeStateStoreMapper.decode(parts));
      Map<GenerationDomain, String> carried =
          CoreSessionRuntimeStateStoreMapper.encodeSealed(
              sealed,
              StateStoreTestFixtures.emptyJournalText(),
              "{\"schema_version\":1,\"state_hash\":\"rust-live\"}",
              "{\"schemaVersion\":1,\"stateHash\":\"product-catalog\"}",
              "{\"schemaVersion\":1,\"stateHash\":\"product-quotes\"}",
              null,
              null,
              null);
      CoreSessionRuntimeStateStoreMapper.DecodedStoredRuntimeParts stored =
          CoreSessionRuntimeStateStoreMapper.decodeStoredWithHistory(carried);
      assertEquals(5, stored.marketEncodingVersion());
      assertEquals(sealed, stored.snapshot());
      assertEquals(
          "{\"schema_version\":1,\"state_hash\":\"rust-live\"}", stored.rustLiveSnapshotText());
      assertEquals(
          "{\"schemaVersion\":1,\"stateHash\":\"product-catalog\"}",
          stored.rustProductCatalogText());
      assertThrows(
          IllegalArgumentException.class,
          () ->
              CoreSessionRuntimeStateStoreMapper.encodeSealed(
                  sealed,
                  StateStoreTestFixtures.emptyJournalText(),
                  null,
                  null,
                  "{\"schemaVersion\":1}",
                  null,
                  null,
                  null));
    } finally {
      source.close();
    }
  }

  @Test
  void rejectsCrossOwnerTamperingAndMixedBuilderInputs() {
    CoreSessionRuntime source = newRuntime("sealed-tamper-source");
    try {
      fillBuy(source, "sealed-tamper-fill");
      CoreSessionRuntimeSealedSnapshotV1 sealed =
          CoreSessionRuntimeSealedSnapshotV1.fromFull(
              source.captureStateSnapshot(), RETAINED_STATES);
      RuntimeAccountsPersistenceSnapshotV1 accounts = sealed.accounts();
      RuntimeAccountsPersistenceSnapshotV1 emptyPositions =
          new RuntimeAccountsPersistenceSnapshotV1(
              accounts.runtimeId(),
              accounts.generationId(),
              accounts.componentIds(),
              accounts.compositionHash(),
              accounts.reservationPolicy(),
              new RuntimePositionSnapshotV1(Collections.emptyMap()),
              accounts.orders(),
              accounts.ledger());
      assertThrows(
          IllegalArgumentException.class,
          () ->
              new CoreSessionRuntimeSealedSnapshotV1(
                  emptyPositions,
                  sealed.fillPortfolio(),
                  sealed.companyLifecycle(),
                  sealed.terminationEvents(),
                  sealed.terminationStore()));
      assertThrows(
          IllegalArgumentException.class,
          () ->
              CoreSessionRuntime.builder()
                  .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
                  .withSealedStateSnapshot(sealed)
                  .withRuntimeId("mixed")
                  .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
                  .build());
    } finally {
      source.close();
    }
  }

  private static CoreSessionRuntime newRuntime(String runtimeId) {
    CoreSessionBootstrapSpecV1 spec =
        new CoreSessionBootstrapSpecV1(
            runtimeId,
            GENERATION,
            INSTRUMENT_ID,
            1L,
            8,
            Price.ofRaw(100_000L),
            Price.ofRaw(99_990L),
            Price.ofRaw(100_010L),
            800L,
            100L,
            400L,
            impactPolicy(),
            reservationPolicy(),
            Collections.singletonList(openingTransaction(runtimeId)));
    return CoreSessionRuntimeBootstrapFactory.create(
        spec,
        TestMarketPriceTransitionPortV1.INSTANCE,
        TestLedgerSnapshotDigestPortV1.INSTANCE,
        TestRuntimeCompositionIdentityPortV1.INSTANCE);
  }

  private static void fillBuy(CoreSessionRuntime runtime, String suffix) {
    FillStagedCommitMarketStateV1 before =
        runtime.currentMarketState().orElseThrow(AssertionError::new);
    while (before.snapshot().tick() < before.dayState().tickCursor()) {
      assertTrue(runtime.advanceToNextExecutionTick());
      before = runtime.currentMarketState().orElseThrow(AssertionError::new);
    }
    long tick = before.snapshot().tick();
    OrderSubmissionCommandV1 command =
        new OrderSubmissionCommandV1(
            ACCOUNT_ID,
            INSTRUMENT_ID,
            OrderType.MARKET,
            OrderSide.BUY,
            Quantity.ofUnits(1L),
            null,
            null,
            null,
            TimeInForce.GTC,
            GENERATION,
            "order-" + suffix,
            tick);
    org.sectorbourse.contracts.order.OrderPreviewV1 preview = runtime.preview(command);
    assertTrue(
        preview.available(),
        preview.reasonCode().map(Enum::name).orElse("preview rejected without reason"));
    OrderResultV1 submitted = runtime.submit(command);
    assertEquals(OrderCommandStatusV1.ACCEPTED, submitted.status());
    OrderResultV1 filled =
        runtime.executeCurrentTick(
            ACCOUNT_ID,
            submitted.orderView().orElseThrow(AssertionError::new).order().orderId(),
            suffix);
    assertEquals(
        OrderCommandStatusV1.UPDATED,
        filled.status(),
        suffix + ": " + filled.reasonCode().map(Enum::name).orElse("no fill reason"));
    assertEquals(
        OrderStatus.COMPLETED,
        filled.orderView().orElseThrow(AssertionError::new).order().status());
  }

  private static CompanyTerminationEventV1 terminationEvent(CoreSessionRuntime runtime) {
    CompanyTerminationEventV1 unsigned =
        new CompanyTerminationEventV1(
            "sealed-termination",
            "sealed-termination-idem",
            "company-sealed",
            runtime.currentMarketState().orElseThrow(AssertionError::new).snapshot().instrumentId(),
            TerminationKindV1.STOCK_DELIST,
            1L,
            repeat('a'),
            repeat('b'),
            repeat('c'),
            Money.zero(),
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

  private static FillImpactTransitionPolicyV1 impactPolicy() {
    return FillImpactTransitionPolicyV1.create(
        RatePpm.ofUnitInterval(0L),
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        "sealed-runtime-math-v1");
  }

  private static OrderReservationPolicyV1 reservationPolicy() {
    return new OrderReservationPolicyV1(
        "sealed-runtime-reservation",
        RateBps.ofMinorUnits(2_000L),
        RateBps.ofMinorUnits(2_000L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }

  private static LedgerTransaction openingTransaction(String runtimeId) {
    Money amount = Money.ofCredits(10_000_000L);
    return new LedgerTransaction(
        "opening-" + runtimeId,
        ACCOUNT_ID,
        "opening-idem-" + runtimeId,
        0L,
        LedgerTransactionKind.OPENING_BALANCE,
        LedgerStatus.COMMITTED,
        null,
        "sealed-runtime/opening",
        Arrays.asList(
            LedgerPosting.debit(AccountCode.CASH_FREE, amount),
            LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, amount)));
  }

  private static String repeat(char value) {
    char[] result = new char[64];
    Arrays.fill(result, value);
    return new String(result);
  }
}
