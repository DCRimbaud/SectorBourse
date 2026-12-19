/*
 * 测试职责：验证 runtime 子快照 codec 的 canonical 往返和失败闭合。
 * 边界：覆盖文本/schema/哈希，不执行 runtime 命令或恢复正式存档。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.projection.PersistentTextCompressionV1;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.journal.SectorBourseJournalSnapshotV1;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.opening.OpeningBalanceIntentJournalSnapshotV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.LoadOutcome;
import org.sectorbourse.contracts.persistence.SaveAttemptResult;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeAccountsPersistenceSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeCashOrderSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeLedgerSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimePositionSnapshotV1;
import org.sectorbourse.modules.accounting.InMemoryLedgerService;
import org.sectorbourse.modules.accounting.InMemoryPositionLotStore;
import org.sectorbourse.modules.order.CashOrderTestFixture;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;

/** runtime 子快照 canonical codec 往返与篡改测试。 */
class RuntimeSnapshotCodecTest {
  @Test
  void ledgerSnapshotCodecRoundTripsAndRejectsHashTamper() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(
            new org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1(),
            TestLedgerSnapshotDigestPortV1.INSTANCE);
    ledger.commit(
        new LedgerTransaction(
            "tx-1",
            "account-a",
            "idem-1",
            1L,
            LedgerTransactionKind.OPENING_BALANCE,
            LedgerStatus.COMMITTED,
            null,
            "test/opening",
            Arrays.asList(
                LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofCredits(10L)),
                LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, Money.ofCredits(10L)))));
    RuntimeLedgerSnapshotV1 snapshot = ledger.captureSnapshot();
    String encoded = RuntimeLedgerSnapshotCodec.encode(snapshot);

    assertEquals(snapshot, RuntimeLedgerSnapshotCodec.decode(encoded));
    String tampered = encoded.replace(snapshot.stateHash(), repeat('0'));
    assertThrows(IllegalArgumentException.class, () -> RuntimeLedgerSnapshotCodec.decode(tampered));
  }

  @Test
  void positionSnapshotCodecRoundTripsOrderedLots() {
    InMemoryPositionLotStore store =
        new InMemoryPositionLotStore(
            new org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1());
    store.commitLots(
        "account-a",
        1L,
        Arrays.asList(
            new PositionLotV1("lot-1", "equity:test", 5L, 1L, Money.ofCredits(10L), "fill-1"),
            new PositionLotV1("lot-2", "equity:test", 3L, 2L, Money.ofCredits(11L), "fill-2")));
    RuntimePositionSnapshotV1 snapshot = store.captureSnapshot();
    String encoded = RuntimePositionSnapshotCodec.encode(snapshot);

    assertEquals(snapshot, RuntimePositionSnapshotCodec.decode(encoded));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimePositionSnapshotCodec.decode(
                encoded.replace(snapshot.stateHash(), repeat('0'))));
  }

  @Test
  void snapshotCodecRejectsVersionDuplicateUnknownAndNonCanonicalInput() {
    InMemoryPositionLotStore store =
        new InMemoryPositionLotStore(
            new org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1());
    store.commitLots(
        "account-a",
        1L,
        Arrays.asList(
            new PositionLotV1("lot-1", "equity:test", 5L, 1L, Money.ofCredits(10L), "fill-1")));
    String encoded = RuntimePositionSnapshotCodec.encode(store.captureSnapshot());

    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimePositionSnapshotCodec.decode(
                encoded.replace("\"schema_version\":1", "\"schema_version\":2")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimePositionSnapshotCodec.decode(
                encoded.replace(
                    "{\"schema_version\":1", "{\"schema_version\":1,\"schema_version\":1")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimePositionSnapshotCodec.decode(
                encoded.replace("\"accounts\":[", "\"unknown\":null,\"accounts\":[")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimePositionSnapshotCodec.decode(
                encoded.substring(0, 1) + "\n" + encoded.substring(1)));
  }

  @Test
  void orderAndFillSnapshotCodecRoundTripsRealCommittedFill() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10_000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "codec-order", 0L))
            .orderView()
            .get()
            .order();
    OrderResultV1 result =
        fixture.application.processTick(
            fixture.tick(
                order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "codec-fill"));
    assertEquals(org.sectorbourse.contracts.order.OrderCommandStatusV1.UPDATED, result.status());

    String orderId = order.orderId();
    OrderV2 current = fixture.order(orderId);
    OrderResultV1 cancelled =
        fixture.application.cancel(
            fixture.cancel(
                current,
                OrderStatus.CANCELLED,
                OrderReasonCode.USER_CANCELLED,
                3L,
                "codec-cancel"));
    assertTrue(cancelled.orderView().isPresent());
    assertTrue(fixture.order(orderId).status().isTerminal());

    OrderV2 cancellable =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 1L, "codec-historical-cancel", 4L))
            .orderView()
            .get()
            .order();
    OrderResultV1 historicalCancel =
        fixture.application.cancel(
            fixture.cancel(
                fixture.order(cancellable.orderId()),
                OrderStatus.CANCELLED,
                OrderReasonCode.USER_CANCELLED,
                5L,
                "codec-historical-cancel-command"));
    assertTrue(historicalCancel.orderView().isPresent());
    assertEquals(OrderStatus.CANCELLED, fixture.order(cancellable.orderId()).status());

    RuntimeCashOrderSnapshotV1 orderSnapshot = fixture.orders.captureSnapshot();
    RuntimeCashOrderSnapshotV1 decodedOrders =
        RuntimeOrderSnapshotCodec.decode(RuntimeOrderSnapshotCodec.encode(orderSnapshot));
    assertEquals(orderSnapshot.orders(), decodedOrders.orders(), "orders");
    assertEquals(orderSnapshot.reservations(), decodedOrders.reservations(), "reservations");
    assertEquals(orderSnapshot.eventBuckets(), decodedOrders.eventBuckets(), "events");
    assertEquals(orderSnapshot.submissions(), decodedOrders.submissions(), "submissions");
    assertEquals(orderSnapshot.fills(), decodedOrders.fills(), "fills");
    assertEquals(orderSnapshot.observationKeys(), decodedOrders.observationKeys(), "observations");
    assertEquals(
        orderSnapshot.nextOrderNumbers(), decodedOrders.nextOrderNumbers(), "order counters");
    assertEquals(orderSnapshot.nextSequences(), decodedOrders.nextSequences(), "sequences");
    assertEquals(
        orderSnapshot.nextGlobalSequence(), decodedOrders.nextGlobalSequence(), "global sequence");
    assertEquals(orderSnapshot, decodedOrders);
    assertEquals(
        OrderStatus.CANCELLED,
        decodedOrders.orders().stream()
            .filter(value -> value.orderId().equals(cancellable.orderId()))
            .findFirst()
            .get()
            .status());
    String encodedOrders = RuntimeOrderSnapshotCodec.encode(orderSnapshot);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeOrderSnapshotCodec.decode(
                encodedOrders.replace(orderSnapshot.stateHash(), repeat('0'))));

    FillStagedCommitRecordV1 fillRecord =
        fixture.fillRuntime.findRecordByFillId("fill-codec-fill").get();
    assertEquals(
        fillRecord.impactTransitionPolicy(), fixture.fillRuntime.impactTransitionPolicy().get());
    RuntimeFillSnapshotV1 fillSnapshot =
        new RuntimeFillSnapshotV1(
            Arrays.asList(fillRecord.beforeMarketState(), fillRecord.afterMarketState()),
            java.util.Collections.singletonList(fillRecord),
            fixture.fillRuntime.impactTransitionPolicy().get());
    String instrumentId = fillSnapshot.marketHistory().get(0).snapshot().instrumentId();
    org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1 portfolio =
        new org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1(
            instrumentId, java.util.Collections.singletonMap(instrumentId, fillSnapshot));
    String encodedFill = RuntimeFillSnapshotCodec.encode(fillSnapshot);
    assertEquals(fillSnapshot, RuntimeFillSnapshotCodec.decode(encodedFill));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillSnapshotCodec.decode(
                encodedFill.replace(fillSnapshot.stateHash(), repeat('0'))));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillSnapshotCodec.decode(
                encodedFill.replace(
                    fillRecord.impactTransitionPolicy().policyHash(), repeat('0'))));

    RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex =
        RuntimeLedgerSnapshotCodec.indexTransactions(fixture.ledger.captureSnapshot());
    String referencedOrders =
        RuntimeOrderSnapshotCodec.encodeReferenced(orderSnapshot, transactionIndex);
    assertTrue(referencedOrders.contains("\"transaction_hash\":\"sha256:"));
    assertFalse(referencedOrders.contains("\"transaction\":{"));
    assertTrue(referencedOrders.length() < encodedOrders.length());
    assertEquals(
        orderSnapshot,
        RuntimeOrderSnapshotCodec.decodeObject(
            StrictJson.parseObject(referencedOrders), transactionIndex));
    String referencedFill =
        RuntimeFillSnapshotCodec.encodeReferenced(fillSnapshot, transactionIndex);
    assertTrue(referencedFill.contains("\"transaction_hash\":\"sha256:"));
    assertFalse(referencedFill.contains("\"transaction\":{"));
    assertTrue(referencedFill.length() < encodedFill.length());
    assertEquals(
        fillSnapshot,
        RuntimeFillSnapshotCodec.decodeObject(
            StrictJson.parseObject(referencedFill), transactionIndex));
    String referencedPortfolio =
        RuntimeFillPortfolioSnapshotCodec.encodeReferenced(portfolio, transactionIndex);
    assertEquals(
        portfolio,
        RuntimeFillPortfolioSnapshotCodec.decodeWithLedger(referencedPortfolio, transactionIndex));
    String compactPortfolio =
        RuntimeFillPortfolioSnapshotCodec.encodeCompactReferenced(portfolio, transactionIndex);
    assertTrue(compactPortfolio.contains("\"canonical_encoding_version\":3"));
    assertTrue(
        compactPortfolio.contains(
            "\"payload_codec\":\"" + PersistentTextCompressionV1.CODEC_ID + "\""));
    assertTrue(compactPortfolio.length() < referencedPortfolio.length());
    assertEquals(
        portfolio,
        RuntimeFillPortfolioSnapshotCodec.decodeCompactWithLedger(
            compactPortfolio, transactionIndex));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillPortfolioSnapshotCodec.decodeCompactWithLedger(
                compactPortfolio.replace(
                    "\"payload_sha256\":\"sha256:", "\"payload_sha256\":\"sha256:0"),
                transactionIndex));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillPortfolioSnapshotCodec.decodeCompactWithLedger(
                compactPortfolio.replace(
                    "\"expanded_sha256\":\"sha256:", "\"expanded_sha256\":\"sha256:0"),
                transactionIndex));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillPortfolioSnapshotCodec.decodeCompactWithLedger(
                compactPortfolio.replace(
                    "\"payload\":\"" + PersistentTextCompressionV1.PREFIX,
                    "\"payload\":\"" + PersistentTextCompressionV1.PREFIX + "!"),
                transactionIndex));
    String deltaPortfolio =
        RuntimeFillPortfolioSnapshotCodec.encodeDeltaReferenced(portfolio, transactionIndex);
    String compactDeltaPortfolio =
        RuntimeFillPortfolioSnapshotCodec.encodeCompactDeltaReferenced(portfolio, transactionIndex);
    assertTrue(deltaPortfolio.contains("\"canonical_encoding_version\":4"));
    assertTrue(compactDeltaPortfolio.contains("\"canonical_encoding_version\":4"));
    assertTrue(compactDeltaPortfolio.length() < compactPortfolio.length());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillPortfolioSnapshotCodec.decodeCompactWithLedger(
                compactDeltaPortfolio.replace(
                    "\"canonical_encoding_version\":4", "\"canonical_encoding_version\":3"),
                transactionIndex));
    assertEquals(
        portfolio,
        RuntimeFillPortfolioSnapshotCodec.decodeCompactWithLedger(
            deltaPortfolio, transactionIndex));
    assertEquals(
        portfolio,
        RuntimeFillPortfolioSnapshotCodec.decodeCompactWithLedger(
            compactDeltaPortfolio, transactionIndex));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillPortfolioSnapshotCodec.decodeCompactWithLedger(
                compactDeltaPortfolio.replace(
                    "\"payload_sha256\":\"sha256:", "\"payload_sha256\":\"sha256:0"),
                transactionIndex));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillPortfolioSnapshotCodec.decodeCompactWithLedger(
                compactDeltaPortfolio.replace(
                    "\"expanded_sha256\":\"sha256:", "\"expanded_sha256\":\"sha256:0"),
                transactionIndex));
    Map<String, Object> expandedDeltaRoot = StrictJson.parseObject(deltaPortfolio);
    assertThrows(
        IllegalArgumentException.class,
        () -> RuntimeFillPortfolioSnapshotCodec.decodeObject(expandedDeltaRoot, null));
    String transactionHash =
        CanonicalPersistenceCodec.hashText(
            RuntimeLedgerSnapshotCodec.encodeTransaction(fillRecord.ledgerTransaction()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeOrderSnapshotCodec.decodeObject(
                StrictJson.parseObject(
                    referencedOrders.replace(transactionHash, "sha256:" + repeat('0'))),
                transactionIndex));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillSnapshotCodec.decodeObject(
                StrictJson.parseObject(
                    referencedFill.replace(
                        fillRecord.ledgerTransaction().transactionId(),
                        "missing-ledger-transaction")),
                transactionIndex));

    CoreSessionRuntimeSnapshotV1 coreSnapshot =
        new CoreSessionRuntimeSnapshotV1(
            "codec-runtime",
            CashOrderTestFixture.GENERATION_ID,
            Arrays.asList("ledger", "positions", "orders", "fills"),
            repeat('a'),
            fixture.fillRuntime.impactTransitionPolicy().get(),
            CashOrderTestFixture.defaultPolicy(),
            fixture.ledger.captureSnapshot(),
            fixture.lotStore.captureSnapshot(),
            orderSnapshot,
            fillSnapshot);
    String referencedAccounts = RuntimeAccountsPartCodec.encode(coreSnapshot, transactionIndex);
    String compactAccounts = RuntimeAccountsPartCodec.encodeCompact(coreSnapshot, transactionIndex);
    assertTrue(compactAccounts.contains("\"canonical_encoding_version\":3"));
    assertTrue(compactAccounts.length() < referencedAccounts.length());
    RuntimeAccountsPartCodec.DecodedAccountsPart decodedAccounts =
        RuntimeAccountsPartCodec.decode(compactAccounts);
    assertEquals(coreSnapshot.ledger(), decodedAccounts.ledger());
    assertEquals(coreSnapshot.orders(), decodedAccounts.orders());
    assertEquals(coreSnapshot.positions(), decodedAccounts.positions());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeAccountsPartCodec.decode(
                compactAccounts.replace(
                    "\"expanded_sha256\":\"sha256:", "\"expanded_sha256\":\"sha256:0")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeAccountsPartCodec.decode(
                compactAccounts.replace("\"state_hash\":\"", "\"state_hash\":\"0")));
    String encodedCore = CoreSessionRuntimeSnapshotCodec.encode(coreSnapshot);
    CoreSessionRuntimeSnapshotV1 decodedCore = CoreSessionRuntimeSnapshotCodec.decode(encodedCore);
    assertEquals(coreSnapshot, decodedCore);
    assertEquals(encodedCore, CoreSessionRuntimeSnapshotCodec.encode(decodedCore));
    String journalText =
        SectorBourseJournalCodec.encode(
            new SectorBourseJournalSnapshotV1(
                new OpeningBalanceIntentJournalSnapshotV1(
                    "opening-basis-stage1b", java.util.Collections.emptyList())));
    Map<GenerationDomain, String> parts =
        CoreSessionRuntimeStateStoreMapper.encode(coreSnapshot, journalText);
    assertEquals(GenerationDomain.values().length, parts.size());
    assertTrue(parts.get(GenerationDomain.ACCOUNTS).contains("\"canonical_encoding_version\":3"));
    assertTrue(parts.get(GenerationDomain.MARKET).contains("\"canonical_encoding_version\":4"));
    assertFalse(parts.get(GenerationDomain.ACCOUNTS).contains(transactionHash));
    assertFalse(parts.get(GenerationDomain.MARKET).contains(transactionHash));
    assertEquals(coreSnapshot, CoreSessionRuntimeStateStoreMapper.decode(parts));
    RuntimeAccountsPersistenceSnapshotV1 walletSnapshot =
        new RuntimeAccountsPersistenceSnapshotV1(
            coreSnapshot.runtimeId(),
            coreSnapshot.generationId(),
            coreSnapshot.componentIds(),
            coreSnapshot.compositionHash(),
            coreSnapshot.reservationPolicy(),
            coreSnapshot.positions(),
            coreSnapshot.orders(),
            coreSnapshot.ledger());
    Map<GenerationDomain, String> walletCheckpoint =
        CoreSessionRuntimeStateStoreMapper.encodeWalletJournalCheckpoint(
            walletSnapshot, parts, journalText);
    assertEquals(parts.get(GenerationDomain.MARKET), walletCheckpoint.get(GenerationDomain.MARKET));
    assertEquals(coreSnapshot, CoreSessionRuntimeStateStoreMapper.decode(walletCheckpoint));
    Map<GenerationDomain, String> legacyParts = new TreeMap<GenerationDomain, String>(parts);
    legacyParts.put(
        GenerationDomain.ACCOUNTS,
        RuntimeAccountsPartCodec.encodeSelfContainedForCompatibility(coreSnapshot));
    legacyParts.put(GenerationDomain.MARKET, RuntimeFillPortfolioSnapshotCodec.encode(portfolio));
    assertEquals(coreSnapshot, CoreSessionRuntimeStateStoreMapper.decode(legacyParts));
    Map<GenerationDomain, String> legacyCompactParts = new TreeMap<GenerationDomain, String>(parts);
    legacyCompactParts.put(GenerationDomain.MARKET, compactPortfolio);
    assertEquals(coreSnapshot, CoreSessionRuntimeStateStoreMapper.decode(legacyCompactParts));
    Map<GenerationDomain, String> missingTransactionParts =
        new TreeMap<GenerationDomain, String>(parts);
    missingTransactionParts.put(
        GenerationDomain.MARKET,
        parts
            .get(GenerationDomain.MARKET)
            .replace("\"payload_sha256\":\"sha256:", "\"payload_sha256\":\"sha256:0"));
    assertThrows(
        IllegalArgumentException.class,
        () -> CoreSessionRuntimeStateStoreMapper.decode(missingTransactionParts));
    Map<GenerationDomain, String> missingHistory = new TreeMap<GenerationDomain, String>(parts);
    missingHistory.remove(GenerationDomain.HISTORY);
    assertThrows(
        IllegalArgumentException.class,
        () -> CoreSessionRuntimeStateStoreMapper.decode(missingHistory));
    assertThrows(
        IllegalArgumentException.class,
        () -> CoreSessionRuntimeStateStoreMapper.encode(coreSnapshot, "{}"));
    Map<String, String> storage = new TreeMap<String, String>();
    InMemoryStateStore stateStore = new InMemoryStateStore(storage);
    SaveAttemptResult saveResult =
        stateStore.save(StateStoreTestFixtures.request("runtime-state-store", parts, null));
    assertTrue(saveResult.confirmed(), saveResult.diagnosticCode().orElse("save failed"));
    LoadOutcome loaded = stateStore.load();
    assertTrue(loaded.writeAllowed());
    assertEquals(
        coreSnapshot, CoreSessionRuntimeStateStoreMapper.decode(loaded.selectedPartTexts()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CoreSessionRuntimeSnapshotCodec.decode(
                encodedCore.replace(coreSnapshot.stateHash(), repeat('0'))));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CoreSessionRuntimeSnapshotCodec.decode(
                encodedCore.replace(fixture.ledger.captureSnapshot().stateHash(), repeat('0'))));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new CoreSessionRuntimeSnapshotV1(
                "duplicate-components",
                CashOrderTestFixture.GENERATION_ID,
                Arrays.asList("ledger", "ledger"),
                repeat('a'),
                fixture.fillRuntime.impactTransitionPolicy().get(),
                CashOrderTestFixture.defaultPolicy(),
                fixture.ledger.captureSnapshot(),
                fixture.lotStore.captureSnapshot(),
                orderSnapshot,
                fillSnapshot));
  }

  @Test
  void deltaPortfolioRejectsUnsortedMissingAndOutOfRangePatches() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10_000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "delta-order", 0L))
            .orderView()
            .get()
            .order();
    OrderResultV1 result =
        fixture.application.processTick(
            fixture.tick(
                order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "delta-fill"));
    assertEquals(org.sectorbourse.contracts.order.OrderCommandStatusV1.UPDATED, result.status());
    FillStagedCommitRecordV1 record =
        fixture.fillRuntime.findRecordByFillId("fill-delta-fill").get();
    RuntimeFillSnapshotV1 fills =
        new RuntimeFillSnapshotV1(
            Arrays.asList(record.beforeMarketState(), record.afterMarketState()),
            Collections.singletonList(record),
            fixture.fillRuntime.impactTransitionPolicy().get());
    String instrumentId = fills.marketHistory().get(0).snapshot().instrumentId();
    org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1 portfolio =
        new org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1(
            instrumentId, Collections.singletonMap(instrumentId, fills));
    RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex =
        RuntimeLedgerSnapshotCodec.indexTransactions(fixture.ledger.captureSnapshot());
    String expanded =
        RuntimeFillPortfolioSnapshotCodec.encodeDeltaReferenced(portfolio, transactionIndex);

    Map<String, Object> root = StrictJson.parseObject(expanded);
    Map<String, Object> market = StrictJson.asObject(((List<?>) root.get("markets")).get(0));
    Map<String, Object> encodedFills = StrictJson.asObject(market.get("fills"));
    List<Object> history = StrictJson.asArray(encodedFills.get("market_history"));
    Map<String, Object> delta = StrictJson.asObject(history.get(1));
    List<Object> changes = StrictJson.asArray(delta.get("changes"));
    assertTrue(changes.size() >= 2);

    List<Object> reversed = new ArrayList<Object>(changes);
    Collections.reverse(reversed);
    Map<String, Object> unsortedDelta = new LinkedHashMap<String, Object>();
    unsortedDelta.put("changes", reversed);
    List<Object> unsortedHistory = new ArrayList<Object>();
    unsortedHistory.add(history.get(0));
    unsortedHistory.add(unsortedDelta);
    assertThrows(
        IllegalArgumentException.class,
        () -> RuntimeFillMarketDeltaV1.decodeHistory(unsortedHistory));

    String firstPath = (String) StrictJson.asObject(changes.get(0)).get("path");
    char replacement = firstPath.charAt(firstPath.length() - 1) == 'x' ? 'y' : 'x';
    String missingLeafPath = firstPath.substring(0, firstPath.length() - 1) + replacement;
    String missingLeaf =
        expanded.replace("\"path\":\"" + firstPath + "\"", "\"path\":\"" + missingLeafPath + "\"");
    assertFalse(missingLeaf.equals(expanded));
    assertThrows(
        IllegalArgumentException.class,
        () -> RuntimeFillPortfolioSnapshotCodec.decodeWithLedger(missingLeaf, transactionIndex));

    String numericPath = null;
    for (Object encodedChange : changes) {
      String path = (String) StrictJson.asObject(encodedChange).get("path");
      int slash = path.lastIndexOf('/');
      if (slash >= 0 && isDigits(path.substring(slash + 1))) {
        numericPath = path;
        break;
      }
    }
    assertTrue(numericPath != null, "one-fill delta must contain an indexed day-state path");
    int indexSlash = numericPath.lastIndexOf('/');
    String digits = numericPath.substring(indexSlash + 1);
    char[] wrongDigits = new char[digits.length()];
    Arrays.fill(wrongDigits, digits.charAt(0) == '9' ? '8' : '9');
    String wrongIndexPath = numericPath.substring(0, indexSlash + 1) + new String(wrongDigits);
    String wrongIndex =
        expanded.replace("\"path\":\"" + numericPath + "\"", "\"path\":\"" + wrongIndexPath + "\"");
    assertFalse(wrongIndex.equals(expanded));
    assertThrows(
        IllegalArgumentException.class,
        () -> RuntimeFillPortfolioSnapshotCodec.decodeWithLedger(wrongIndex, transactionIndex));
  }

  private static String repeat(char value) {
    char[] characters = new char[64];
    Arrays.fill(characters, value);
    return new String(characters);
  }

  private static boolean isDigits(String value) {
    if (value.isEmpty()) {
      return false;
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < '0' || character > '9') {
        return false;
      }
    }
    return true;
  }
}
