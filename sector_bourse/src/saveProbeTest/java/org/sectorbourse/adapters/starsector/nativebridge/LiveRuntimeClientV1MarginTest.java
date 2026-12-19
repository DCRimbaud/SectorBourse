/*
 * 测试职责：验证 Java 17 live 客户端把保证金多头预览路由到独立 ABI opcode，接受 v5
 * 快照中的股票借券池和合同闭包，并严格绑定统一 committed snapshot 元数据。
 * 边界：只使用注入传输和值型 JSON，不加载 DLL、不访问游戏或生产存档。
 * 最近修改：2026-12-19
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.ReservationKind;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.StockShortPreviewV1;

class LiveRuntimeClientV1MarginTest {
  private static final String HASH =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
  private static final String BORROW_CONTRACT =
      "{\"schemaVersion\":1,\"contract\":{\"schemaVersion\":1,\"borrowId\":\"borrow-a\","
          + "\"accountId\":\"acct-a\",\"instrumentId\":\"equity:aaa\",\"lenderPoolId\":\"pool-a\","
          + "\"originalQuantityUnits\":10,\"remainingQuantityUnits\":10,\"dailyFeeRateBps\":50,"
          + "\"openedTick\":1,\"recallEligibleTick\":3,\"recallTick\":null,"
          + "\"buyInDeadlineTick\":null,\"buyInTick\":null,\"buyInEvidenceHash\":null,"
          + "\"status\":\"ACTIVE\",\"closedTick\":null,\"accruals\":[],"
          + "\"totalAccruedFeeMinorUnits\":0,\"lastAccrualDay\":null,\"lastCloseTick\":null,"
          + "\"closeRecords\":[]},\"stateHash\":"
          + "\"1f428a8249c89723c276b7d587e9eea83453781a5a9c5e010b831fd592af75c8\"}";
  private static final String BORROW_POOL =
      "{\"schemaVersion\":1,\"pool\":{\"schemaVersion\":1,\"poolId\":\"pool-a\","
          + "\"instrumentId\":\"equity:aaa\",\"dailyFeeRateBps\":50,\"totalSupplyUnits\":100,"
          + "\"unencumberedQuantityUnits\":90,\"reservedQuantityUnits\":0,"
          + "\"borrowedQuantityUnits\":10,\"reservations\":[],\"releasedRequests\":[],"
          + "\"committedRequests\":[{\"requestId\":\"request-a\",\"borrowId\":\"borrow-a\","
          + "\"quantityUnits\":10,\"accountId\":\"acct-a\",\"openedTick\":1,"
          + "\"recallEligibleTick\":3}],\"releaseRecords\":[],\"contractSnapshots\":[\""
          + BORROW_CONTRACT.replace("\"", "\\\"")
          + "\"]},\"stateHash\":"
          + "\"df9edd6a1917da2dc7e510f2e34598f3260695dda4850d0cf3717fe8f176a48b\"}";
  private static final String SNAPSHOT_V5 =
      "{\"schema_version\":1,\"canonical_encoding_version\":5,"
          + "\"generation_id\":\"0000000001\",\"day_id\":1,\"tick\":0,"
          + "\"ticks_per_day\":1,\"max_active_orders\":16,\"reservation_policy\":{},"
          + "\"quotes\":[{\"instrument_id\":\"equity:aaa\"}],\"account_ids\":[\"acct-a\"],"
          + "\"ledger\":{},\"positions\":{},\"orders\":{},\"stock_borrow_pools\":["
          + BORROW_POOL
          + "],\"tick_consumed\":[],\"day_consumed\":[],\"tick_receipts\":[],"
          + "\"state_hash\":\""
          + HASH
          + "\"}";
  private static final String BORROW_CONTRACT_VIEW =
      "{\"borrowId\":\"borrow-a\",\"accountId\":\"acct-a\","
          + "\"instrumentId\":\"equity:aaa\",\"lenderPoolId\":\"pool-a\","
          + "\"originalQuantityUnits\":10,\"remainingQuantityUnits\":10,"
          + "\"dailyFeeRateBps\":50,\"openedTick\":1,\"recallEligibleTick\":3,"
          + "\"status\":\"ACTIVE\",\"recallTick\":null,\"buyInDeadlineTick\":null,"
          + "\"buyInTick\":null,\"buyInEvidenceHash\":null,"
          + "\"totalAccruedFeeMinorUnits\":0,\"lastAccrualDay\":null,"
          + "\"lastCloseTick\":null,\"accrualCount\":0,\"closeRecordCount\":0}";
  private static final String BORROW_POOL_VIEW =
      "{\"poolId\":\"pool-a\",\"instrumentId\":\"equity:aaa\","
          + "\"dailyFeeRateBps\":50,\"totalSupplyUnits\":100,"
          + "\"unencumberedQuantityUnits\":90,\"reservedQuantityUnits\":0,"
          + "\"borrowedQuantityUnits\":10,\"reservationCount\":0,"
          + "\"releasedRequestCount\":0,\"committedRequestCount\":1,"
          + "\"visibleContractCount\":1,\"releaseRecordCount\":0,"
          + "\"poolStateHash\":\""
          + "df9edd6a1917da2dc7e510f2e34598f3260695dda4850d0cf3717fe8f176a48b"
          + "\",\"contracts\":["
          + BORROW_CONTRACT_VIEW
          + "]}";

  @Test
  void marginPreviewUsesDedicatedTransportAndAcceptsMarginReservation() {
    MarginTransport transport = new MarginTransport();
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize(initializedResponse(), transport);

    OrderPreviewV1 preview = client.previewMarginLong(marginBuy());

    assertTrue(transport.marginPreviewCalled);
    assertFalse(transport.cashPreviewCalled);
    assertEquals(
        ReservationKind.OPEN_MARGIN_LONG,
        preview.reservation().orElseThrow(AssertionError::new).kind());
    assertEquals(
        50_500L,
        preview.reservation().orElseThrow(AssertionError::new).marginAmount().minorUnits());
    assertEquals(
        50_500L,
        preview
            .marginLong()
            .orElseThrow(AssertionError::new)
            .estimatedInitialMargin()
            .minorUnits());
  }

  @Test
  void insufficientMarginPreviewIsRecoverableAndKeepsClientUsable() {
    MarginTransport transport = new MarginTransport();
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize(initializedResponse(), transport);
    transport.rejectNextMarginPreview = true;

    LiveRuntimeClientException failure =
        assertThrows(LiveRuntimeClientException.class, () -> client.previewMarginLong(marginBuy()));

    assertEquals("SXB-LIVE-INSUFFICIENT-MARGIN", failure.diagnosticCode());
    assertTrue(failure.isRecoverableCommandFailure());
    assertTrue(client.previewMarginLong(marginBuy()).available());
  }

  @Test
  void acceptsV5SnapshotWithValidatedStockBorrowPool() {
    LiveRuntimeClientV1 client =
        LiveRuntimeClientV1.initialize(initializedResponse(), new MarginTransport(SNAPSHOT_V5));

    LiveRuntimeClientV1.SnapshotResultV1 result = client.snapshot();

    assertTrue(result.snapshotJson().contains("\"canonical_encoding_version\":5"));
    assertTrue(result.snapshotJson().contains("\"stock_borrow_pools\":["));
  }

  @Test
  void acceptsUnifiedCommittedSnapshotMetadataWithoutConflatingCoreHash() {
    String committedHash = "1111111111111111111111111111111111111111111111111111111111111111";
    String metadata =
        "{\"runtimeStateHash\":\""
            + HASH
            + "\",\"committedStateHash\":\""
            + committedHash
            + "\",\"productCatalogJson\":\"{}\",\"productQuoteJson\":null,"
            + "\"fundRuntimeJson\":null,\"dividendRuntimeJson\":null,"
            + "\"companyLifecycleJson\":null}";
    MarginTransport transport =
        new MarginTransport(SNAPSHOT_V5, BORROW_POOL_VIEW, metadata, committedHash);
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize(initializedResponse(), transport);

    LiveRuntimeClientV1.SnapshotResultV1 result = client.snapshot();

    assertEquals(committedHash, result.observation().stateHash());
    assertEquals(HASH, result.runtimeStateHash());
    assertEquals("{}", result.productCatalogJson().orElseThrow(AssertionError::new));
    assertFalse(result.productQuoteJson().isPresent());
  }

  @Test
  void rejectsUnifiedSnapshotMetadataThatDisagreesWithObservation() {
    String committedHash = "1111111111111111111111111111111111111111111111111111111111111111";
    String differentObservationHash =
        "2222222222222222222222222222222222222222222222222222222222222222";
    String metadata =
        "{\"runtimeStateHash\":\""
            + HASH
            + "\",\"committedStateHash\":\""
            + committedHash
            + "\",\"productCatalogJson\":null,\"productQuoteJson\":null,"
            + "\"fundRuntimeJson\":null,\"dividendRuntimeJson\":null,"
            + "\"companyLifecycleJson\":null}";
    MarginTransport transport =
        new MarginTransport(SNAPSHOT_V5, BORROW_POOL_VIEW, metadata, differentObservationHash);
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize(initializedResponse(), transport);

    assertThrows(LiveRuntimeClientException.class, client::snapshot);
  }

  @Test
  void committedRestoreEmbedsAllCanonicalPayloadsInOneRequest() {
    MarginTransport transport = new MarginTransport();
    String restoredHash = "3333333333333333333333333333333333333333333333333333333333333333";
    transport.enableRestore(restoredHash);
    String core = "{\"schema_version\":1,\"state_hash\":\"" + HASH + "\"}";
    String catalog = "{\"catalog\":true}";
    String quotes = "{\"quotes\":[]}";
    String fund = "{\"runtime\":\"fund\"}";
    String dividend = "{\"runtime\":\"dividend\"}";

    LiveRuntimeClientV1 client =
        LiveRuntimeClientV1.restoreCommitted(core, catalog, quotes, fund, dividend, transport);

    assertEquals(restoredHash, client.observation().stateHash());
    assertEquals(
        "{\"committedSnapshotVersion\":1,\"runtimeSnapshotJson\":"
            + core
            + ",\"productCatalogJson\":"
            + catalog
            + ",\"productQuoteJson\":"
            + quotes
            + ",\"fundRuntimeJson\":"
            + fund
            + ",\"dividendRuntimeJson\":"
            + dividend
            + "}",
        transport.capturedRestoreRequest);
  }

  @Test
  void committedRestoreRejectsSideDomainWithoutCatalogBeforeNativeCall() {
    String core = "{\"schema_version\":1,\"state_hash\":\"" + HASH + "\"}";

    assertThrows(
        IllegalArgumentException.class,
        () ->
            LiveRuntimeClientV1.restoreCommitted(
                core, null, "{\"quotes\":[]}", null, null, new MarginTransport()));
  }

  @Test
  void rejectsV5SnapshotWithTamperedBorrowContract() {
    String tampered =
        SNAPSHOT_V5.replace(
            "1f428a8249c89723c276b7d587e9eea83453781a5a9c5e010b831fd592af75c8",
            "0f428a8249c89723c276b7d587e9eea83453781a5a9c5e010b831fd592af75c8");
    LiveRuntimeClientV1 client =
        LiveRuntimeClientV1.initialize(initializedResponse(), new MarginTransport(tampered));

    assertThrows(LiveRuntimeClientException.class, client::snapshot);
  }

  @Test
  void rejectsV5SnapshotWithBorrowAccountOutsideRuntime() {
    String tampered =
        SNAPSHOT_V5.replace("\"account_ids\":[\"acct-a\"]", "\"account_ids\":[\"acct-b\"]");
    LiveRuntimeClientV1 client =
        LiveRuntimeClientV1.initialize(initializedResponse(), new MarginTransport(tampered));

    assertThrows(LiveRuntimeClientException.class, client::snapshot);
  }

  @Test
  void readsTypedBorrowPoolAndContractView() {
    LiveRuntimeClientV1 client =
        LiveRuntimeClientV1.initialize(initializedResponse(), new MarginTransport(SNAPSHOT_V5));

    java.util.List<org.sectorbourse.contracts.risk.StockBorrowPoolViewV1> pools =
        client.readBorrowPools("acct-a", "equity:aaa");

    assertEquals(1, pools.size());
    assertEquals(100L, pools.get(0).totalSupplyUnits());
    assertEquals(1, pools.get(0).contracts().size());
    assertEquals("borrow-a", pools.get(0).contracts().get(0).borrowId());
  }

  @Test
  void rejectsBorrowPoolWithBrokenSupplyInvariant() {
    String invalidPool =
        BORROW_POOL_VIEW.replace("\"totalSupplyUnits\":100", "\"totalSupplyUnits\":99");
    LiveRuntimeClientV1 client =
        LiveRuntimeClientV1.initialize(
            initializedResponse(), new MarginTransport(SNAPSHOT_V5, invalidPool));

    assertThrows(
        LiveRuntimeClientException.class, () -> client.readBorrowPools("acct-a", "equity:aaa"));
  }

  @Test
  void previewsTypedShortOpeningEconomicsWithoutMutation() {
    LiveRuntimeClientV1 client =
        LiveRuntimeClientV1.initialize(initializedResponse(), new MarginTransport());
    OrderSubmissionCommandV1 command =
        new OrderSubmissionCommandV1(
            "acct-a",
            "equity:aaa",
            OrderType.MARKET,
            OrderSide.SELL,
            Quantity.ofUnits(10L),
            null,
            null,
            null,
            TimeInForce.GTC,
            GenerationId.of(1L),
            "short-preview",
            0L,
            0L);

    StockShortPreviewV1 preview = client.previewOpenShort(command);

    assertTrue(preview.canOpen());
    assertEquals(100L, preview.availableBorrowUnits());
    assertEquals(990_000L, preview.grossProceedsMinorUnits());
    assertEquals(495_000L, preview.estimatedInitialMarginMinorUnits());
    assertEquals(297_000L, preview.estimatedMaintenanceMarginMinorUnits());
  }

  private static OrderSubmissionCommandV1 marginBuy() {
    return new OrderSubmissionCommandV1(
        "acct-alpha",
        "equity:aaa",
        OrderType.MARKET,
        OrderSide.BUY,
        Quantity.ofUnits(1L),
        null,
        null,
        null,
        TimeInForce.GTC,
        GenerationId.of(1L),
        "margin-preview",
        0L);
  }

  private static String initializedResponse() {
    return "{\"status\":\"INITIALIZED\",\"diagnosticCode\":null,\"diagnostic\":null,"
        + "\"handleId\":7,\"sequence\":0,\"generation\":\"0000000001\","
        + "\"dayId\":1,\"tick\":0,\"ledgerTick\":0,\"stateHash\":\""
        + HASH
        + "\",\"result\":null,\"snapshotJson\":null}";
  }

  private static String marginPreviewResponse() {
    return "{\"status\":\"PREVIEWED\",\"diagnosticCode\":null,\"diagnostic\":null,"
        + "\"handleId\":7,\"sequence\":0,\"generation\":\"0000000001\","
        + "\"dayId\":1,\"tick\":0,\"ledgerTick\":0,\"stateHash\":\""
        + HASH
        + "\",\"result\":{"
        + "\"orderId\":\"ord-acct-alpha-1\","
        + "\"accountId\":\"acct-alpha\","
        + "\"instrumentId\":\"equity:aaa\","
        + "\"side\":\"BUY\","
        + "\"orderType\":\"MARKET\","
        + "\"requestedQuantityUnits\":1,"
        + "\"limitPriceRaw\":null,"
        + "\"referencePriceRaw\":101000,"
        + "\"expectedFillPriceRaw\":101000,"
        + "\"estimatedNotionalMinorUnits\":101000,"
        + "\"estimatedFeeMinorUnits\":0,"
        + "\"reservedCashMinorUnits\":0,"
        + "\"limitSatisfied\":true,"
        + "\"marginLong\":{"
        + "\"leverageHalfUnits\":4,"
        + "\"estimatedInitialMarginMinorUnits\":50500,"
        + "\"estimatedMaintenanceMarginMinorUnits\":30300,"
        + "\"maxBuyQuantityUnits\":10,"
        + "\"estimatedLiquidationPriceRaw\":72000"
        + "},"
        + "\"reservation\":{"
        + "\"reservationId\":\"res-ord-acct-alpha-1\","
        + "\"accountId\":\"acct-alpha\","
        + "\"generationId\":\"0000000001\","
        + "\"orderId\":\"ord-acct-alpha-1\","
        + "\"instrumentId\":\"equity:aaa\","
        + "\"kind\":\"OPEN_MARGIN_LONG\","
        + "\"reservedQuantityUnits\":1,"
        + "\"referencePriceRaw\":101000,"
        + "\"marginAmountMinorUnits\":50500,"
        + "\"feeBufferMinorUnits\":0,"
        + "\"impactBufferMinorUnits\":0,"
        + "\"cashBufferMinorUnits\":0,"
        + "\"marginLeverageHalfUnits\":4,"
        + "\"riskPolicyId\":\"stock-risk-retail-2x-v1\","
        + "\"riskPolicyHash\":\""
        + HASH
        + "\","
        + "\"reservationVersion\":1,"
        + "\"createdMoment\":0,"
        + "\"state\":\"HELD\""
        + "}},\"snapshotJson\":null}";
  }

  private static final class MarginTransport implements LiveRuntimeClientV1.Transport {
    private final String snapshotDocument;
    private final String borrowPoolView;
    private final String snapshotResultJson;
    private final String snapshotObservationHash;
    private String restoreObservationHash;
    private String capturedRestoreRequest;
    private boolean marginPreviewCalled;
    private boolean cashPreviewCalled;
    private boolean rejectNextMarginPreview;

    private MarginTransport() {
      this(SNAPSHOT_V5, BORROW_POOL_VIEW);
    }

    private MarginTransport(String snapshotDocument) {
      this(snapshotDocument, BORROW_POOL_VIEW);
    }

    private MarginTransport(String snapshotDocument, String borrowPoolView) {
      this(snapshotDocument, borrowPoolView, null, HASH);
    }

    private MarginTransport(
        String snapshotDocument,
        String borrowPoolView,
        String snapshotResultJson,
        String snapshotObservationHash) {
      this.snapshotDocument = snapshotDocument;
      this.borrowPoolView = borrowPoolView;
      this.snapshotResultJson = snapshotResultJson;
      this.snapshotObservationHash = snapshotObservationHash;
    }

    private void enableRestore(String observationHash) {
      restoreObservationHash = observationHash;
    }

    @Override
    public String initialize(String requestJson) {
      return initializedResponse()
          .replace(
              "\"stateHash\":\"" + HASH + "\"",
              "\"stateHash\":\"" + snapshotObservationHash + "\"");
    }

    @Override
    public String restore(String requestJson) {
      if (restoreObservationHash == null) {
        throw new UnsupportedOperationException("restore is not enabled");
      }
      capturedRestoreRequest = requestJson;
      return "{\"status\":\"RESTORED\",\"diagnosticCode\":null,\"diagnostic\":null,"
          + "\"handleId\":7,\"sequence\":0,\"generation\":\"0000000001\","
          + "\"dayId\":1,\"tick\":0,\"ledgerTick\":0,\"stateHash\":\""
          + restoreObservationHash
          + "\",\"result\":null,\"snapshotJson\":null}";
    }

    @Override
    public String preview(long handleId, String requestJson) {
      cashPreviewCalled = true;
      throw new AssertionError("cash preview must not be used");
    }

    @Override
    public String previewMarginLong(long handleId, String requestJson) {
      marginPreviewCalled = true;
      if (rejectNextMarginPreview) {
        rejectNextMarginPreview = false;
        return "{\"status\":\"ERROR\",\"diagnosticCode\":\"SXB-LIVE-INSUFFICIENT-MARGIN\","
            + "\"diagnostic\":\"margin capacity reserve failed\",\"handleId\":null,"
            + "\"sequence\":null,\"generation\":null,\"dayId\":null,\"tick\":null,"
            + "\"ledgerTick\":null,\"stateHash\":null,\"result\":null,\"snapshotJson\":null,"
            + "\"severity\":\"ERROR\",\"recoverability\":\"RECOVERABLE\","
            + "\"retryable\":false,\"playerMessageKey\":\"sxb.error.ui.read_failed\","
            + "\"operationId\":\"sxb-op-test-margin\","
            + "\"domainReasonCode\":\"INSUFFICIENT_MARGIN\"}";
      }
      assertTrue(requestJson.contains("\"expectedSequence\":0"));
      assertTrue(requestJson.contains("\"side\":\"BUY\""));
      assertTrue(requestJson.contains("\"marginLeverageHalfUnits\":4"));
      return marginPreviewResponse();
    }

    @Override
    public String submit(long handleId, String requestJson) {
      throw new UnsupportedOperationException("cash submit is not used");
    }

    @Override
    public String cancel(long handleId, String requestJson) {
      throw new UnsupportedOperationException("cancel is not used");
    }

    @Override
    public String setQuotes(long handleId, String requestJson) {
      throw new UnsupportedOperationException("quotes are not used");
    }

    @Override
    public String advanceTick(long handleId, String requestJson) {
      throw new UnsupportedOperationException("tick is not used");
    }

    @Override
    public String readView(long handleId, String requestJson) {
      throw new UnsupportedOperationException("read view is not used");
    }

    @Override
    public String readRisk(long handleId, String requestJson) {
      throw new UnsupportedOperationException("risk is not used");
    }

    @Override
    public String readBorrowPools(long handleId, String requestJson) {
      return "{\"status\":\"BORROW_POOLS\",\"diagnosticCode\":null,\"diagnostic\":null,"
          + "\"handleId\":7,\"sequence\":0,\"generation\":\"0000000001\","
          + "\"dayId\":1,\"tick\":0,\"ledgerTick\":0,\"stateHash\":\""
          + HASH
          + "\",\"result\":{\"pools\":["
          + borrowPoolView
          + "]},\"snapshotJson\":null}";
    }

    @Override
    public String previewOpenShort(long handleId, String requestJson) {
      return "{\"status\":\"SHORT_PREVIEWED\",\"diagnosticCode\":null,\"diagnostic\":null,"
          + "\"handleId\":7,\"sequence\":0,\"generation\":\"0000000001\","
          + "\"dayId\":1,\"tick\":0,\"ledgerTick\":0,\"stateHash\":\""
          + HASH
          + "\",\"result\":{\"orderId\":\"ord-acct-a-1\",\"accountId\":\"acct-a\","
          + "\"instrumentId\":\"equity:aaa\",\"generationId\":\"0000000001\","
          + "\"dayId\":1,\"tick\":0,\"orderType\":\"MARKET\","
          + "\"requestedQuantityUnits\":10,\"limitPriceRaw\":null,"
          + "\"referencePriceRaw\":99000,\"expectedFillPriceRaw\":99000,"
          + "\"limitSatisfied\":true,\"grossProceedsMinorUnits\":990000,"
          + "\"estimatedOrderFeeMinorUnits\":0,\"borrowPoolId\":\"pool-a\","
          + "\"borrowPoolStateHash\":\""
          + "df9edd6a1917da2dc7e510f2e34598f3260695dda4850d0cf3717fe8f176a48b"
          + "\",\"borrowDailyFeeRateBps\":50,"
          + "\"estimatedDailyBorrowFeeMinorUnits\":4950,"
          + "\"availableBorrowUnits\":100,\"cashFreeMinorUnits\":20000000,"
          + "\"estimatedInitialMarginMinorUnits\":495000,"
          + "\"estimatedMaintenanceMarginMinorUnits\":297000,"
          + "\"riskPolicyId\":\"stock-risk-retail-2x-v1\","
          + "\"riskPolicyHash\":\""
          + HASH
          + "\",\"riskStatus\":\"HEALTHY\",\"riskReasonCode\":null,"
          + "\"canOpen\":true,\"reasonCode\":null},\"snapshotJson\":null}";
    }

    @Override
    public String accountSnapshot(long handleId, String requestJson) {
      throw new UnsupportedOperationException("account snapshot is not used");
    }

    @Override
    public String orderSnapshot(long handleId, String requestJson) {
      throw new UnsupportedOperationException("order snapshot is not used");
    }

    @Override
    public String snapshot(long handleId) {
      return "{\"status\":\"SNAPSHOT\",\"diagnosticCode\":null,\"diagnostic\":null,"
          + "\"handleId\":7,\"sequence\":0,\"generation\":\"0000000001\","
          + "\"dayId\":1,\"tick\":0,\"ledgerTick\":0,\"stateHash\":\""
          + snapshotObservationHash
          + "\",\"result\":"
          + (snapshotResultJson == null ? "null" : snapshotResultJson)
          + ",\"snapshotJson\":\""
          + escapeJsonText(snapshotDocument)
          + "\"}";
    }

    @Override
    public String close(long handleId) {
      throw new UnsupportedOperationException("close is not used");
    }
  }

  private static String escapeJsonText(String value) {
    return value.replace("\\", "\\\\").replace("\"", "\\\"");
  }
}
