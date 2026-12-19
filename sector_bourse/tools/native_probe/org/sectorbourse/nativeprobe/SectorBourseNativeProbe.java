/*
 * 职责：独立 `Java 17` native 探针，验证真实 `DLL` 的 ABI40、handle、live runtime 和 snapshots。
 * 协议：检查请求/响应长度、`owner thread`、`generation`、`sequence`、tombstone 和稳定错误码。
 * 风险：当前探针不能替代真实游戏 `Save`、进程崩溃、生产线程时序或跨版本 `DLL` 验证。
 * 最近修改：2026-12-12。
 */

package org.sectorbourse.nativeprobe;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.persistence.memory.CompanyCatalogRustHistoryRekeyCodecV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRiskProjectionAdapterV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientContractSelfTest;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientException;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustAuthoritativeCashSessionV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustAuthoritativeCashSessionV1ContractSelfTest;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.bootstrap.runtime.SessionRuntimeRiskProjectionV1;
import org.sectorbourse.contracts.company.CompanyCatalogRustHistoryRekeyRequestV1;
import org.sectorbourse.contracts.company.CompanyCatalogRustRekeyMappingV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.ReservationKind;
import org.sectorbourse.contracts.order.ReservationState;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.MarginCapacityReserveCommandV1;
import org.sectorbourse.contracts.risk.MarginCapacitySettleCommandV1;
import org.sectorbourse.contracts.risk.StockBorrowPoolViewV1;
import org.sectorbourse.contracts.risk.StockShortPreviewV1;
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;
import org.sectorbourse.contracts.risk.StockRiskStatusV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingKernelCommandPortV1;
import org.sectorbourse.contracts.ledger.Money;

/**
 * 独立的 Java 17 本机库握手探针。
 */
public final class SectorBourseNativeProbe {
  private static final Logger LOG = Logger.getLogger(SectorBourseNativeProbe.class);
  private static final String EXPECTED_ATTEMPT_ID = "sxb-save-session-a-00000000000000000001";
  private static final String EXPECTED_RECORD_HASH =
      "b870ffa2ce75a8aae5267c7f63a4ae0805b61133a6637d5daa977c39d7f6ee9b";
  private static final String EXPECTED_ROOT_COMMIT_ID =
      "sha256:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

  private SectorBourseNativeProbe() {}

    /**
   * 运行一次本机桥握手。
   * @param arguments DLL 路径、规范根固定装置、规范下一条记录固定装置和可选
   * 装配请求/预期特性固定装置
   */
  public static void main(String[] arguments) {
    if (arguments.length != 3 && arguments.length != 5) {
      LOG.error(
          "usage: SectorBourseNativeProbe <sector_bourse_core.dll> <root-json> <next-record-json>"
              + " [assembly-request-json assembly-expected-properties]");
      System.exit(2);
      return;
    }
    SectorBourseNativeBridge.ProbeResult result =
        SectorBourseNativeBridge.probe(Paths.get(arguments[0]).toString());
    if (!result.available()) {
      LOG.error("FAIL " + result.diagnosticCode());
      System.exit(1);
      return;
    }
    String request;
    try {
      String rootJson =
          new String(Files.readAllBytes(Paths.get(arguments[1])), StandardCharsets.UTF_8);
      String nextRecordJson =
          new String(Files.readAllBytes(Paths.get(arguments[2])), StandardCharsets.UTF_8);
      request =
          "{"
              + "\"current_sidecar\":null,"
              + "\"root_json\":"
              + jsonString(rootJson)
              + ","
              + "\"expected_attempt_id\":\""
              + EXPECTED_ATTEMPT_ID
              + "\","
              + "\"expected_record_version\":1,"
              + "\"expected_record_hash\":\""
              + EXPECTED_RECORD_HASH
              + "\","
              + "\"expected_root_commit_id\":\""
              + EXPECTED_ROOT_COMMIT_ID
              + "\","
              + "\"next_record_json\":"
              + jsonString(nextRecordJson)
              + "}";
    } catch (IOException failure) {
      LOG.error("FAIL fixture read", failure);
      System.exit(1);
      return;
    }
    String shadow = SectorBourseNativeBridge.shadowSettlement(request);
    if (!shadow.contains("\"status\":\"NO_RECORD\"")) {
      LOG.error("FAIL shadow settlement: " + shadow);
      System.exit(1);
      return;
    }
    try {
      Path assemblyRequest =
          arguments.length == 5
              ? Paths.get(arguments[3])
              : Paths.get("rust", "fixtures", "abi", "generation-assembly-shadow-request-v1.json");
      Path assemblyExpected =
          arguments.length == 5
              ? Paths.get(arguments[4])
              : Paths.get(
                  "rust", "fixtures", "abi", "generation-assembly-shadow-expected-v1.properties");
      String assemblyRequestJson = readUtf8(assemblyRequest);
      Properties expected = readProperties(assemblyExpected);
      requireUtf8BudgetRejected();
      String assembled = SectorBourseNativeBridge.shadowGenerationAssembly(assemblyRequestJson);
      validateGenerationAssembly(assembled, expected);

      String invalidGeneration =
          assemblyRequestJson.replaceFirst(
              "\"generation\"\\s*:\\s*\"0000000001\"", "\"generation\":\"00000000X\"");
      if (invalidGeneration.equals(assemblyRequestJson)) {
        throw new IllegalStateException("generation token was not found in assembly fixture");
      }
      String rejected = SectorBourseNativeBridge.shadowGenerationAssembly(invalidGeneration);
      requireContains(rejected, "\"diagnostic_code\":\"SXB-ABI-GENERATION\"");
      validateStatefulHandleLifecycle();
      validateLiveCashStockRuntime();
      validateCompanyCatalogHistoryRekey();

      LOG.info(
          "PASS abiVersion="
              + result.abiVersion()
              + " settlement=NO_RECORD assembly=ASSEMBLED writes="
              + expected.getProperty("write_count")
              + " bufferHandleLifecycle=PASS"
              + " liveRuntime=TYPED_INITIALIZE_RESTORE_PREVIEW_LIMIT_GTC_BUY_CANCEL"
              + "_FULL_DOMAIN_MAPPING_READ_VIEW_READ_RISK_MARGIN_CAPACITY_RESERVE_SETTLE_REPLAY"
              + "_MARGIN_LONG_PREVIEW_SUBMIT_CANCEL_FILL_LOAN"
              + "_READ_BORROW_POOLS"
              + "_PREVIEW_OPEN_SHORT"
              + "_SUBMIT_OPEN_SHORT"
              + "_PREVIEW_CLOSE_SHORT_FAIL_CLOSED"
              + "_RECALL_BUY_IN_FAIL_CLOSED"
              + "_ACCRUE_BORROW_FEE_FAIL_CLOSED"
              + "_REPAY_DEBT_FAIL_CLOSED"
              + "_PRODUCT_CATALOG_INSTALL_OBSERVE_READ_REPLAY_RESTORE"
              + "_PRODUCT_INDICES_REPLACE"
              + "_CURRENT_COMMODITY_CONTRACTS_READ"
              + "_OFFICIAL_CLOSE_HISTORY_EMPTY_AND_POPULATED_READ"
              + "_DAY_CONSUMED_READ"
              + "_SET_EXTERNAL_QUOTES"
              + "_COMMITTED_TRANSACTION_READ"
              + "_ATOMIC_MARKET_ADVANCE"
              + "_COMPANY_HISTORY_REKEY"
              + " coreRuntimeParity=FULL_DOMAIN"
              + " stockOnlyAuthority=PASS"
              + " authoritativeCashSession=PASS"
              + " walletSaga=PASS"
              + " terminationSettlement=PASS"
              + " terminationReceiptLookup=PASS"
              + " stateStoreReload=PASS"
              + " library="
              + result.library().get());
    } catch (IOException | InterruptedException | RuntimeException failure) {
      LOG.error("FAIL value-only shadows", failure);
      System.exit(1);
    }
  }

  private static void validateStatefulHandleLifecycle() throws InterruptedException {
    SectorBourseNativeBridge.StatefulShadowHandle handle =
        SectorBourseNativeBridge.createStatefulShadowHandleBuffered(
            "{\"generation\":\"0000000009\",\"initial_value\":10}");
    try {
      requireContains(handle.openShadow(), "\"status\":\"OPENED\"");
      String applied =
          handle.commandShadow(
              "{\"expected_generation\":\"0000000009\","
                  + "\"expected_sequence\":0,\"operation\":\"add\",\"amount\":5}");
      requireContains(applied, "\"status\":\"COMMAND_APPLIED\"");
      requireContains(applied, "\"sequence\":1");
      requireContains(applied, "\"value\":15");
      String saved =
          handle.saveShadow("{\"expected_generation\":\"0000000009\",\"expected_sequence\":1}");
      requireContains(saved, "\"status\":\"SAVED\"");
      requireContains(saved, "\"save_sequence\":1");
      requireContains(handle.snapshotShadow(), "\"status\":\"SNAPSHOT\"");

      requireContains(
          handle.commandShadow(
              "{\"expected_generation\":\"0000000010\","
                  + "\"expected_sequence\":1,\"operation\":\"set\",\"amount\":1}"),
          "\"diagnostic_code\":\"SXB-HANDLE-GENERATION\"");
      requireContains(
          handle.commandShadow(
              "{\"expected_generation\":\"0000000009\","
                  + "\"expected_sequence\":0,\"operation\":\"set\",\"amount\":1}"),
          "\"diagnostic_code\":\"SXB-HANDLE-SEQUENCE\"");
      requireContains(
          SectorBourseNativeBridge.snapshotStatefulShadow(Long.MAX_VALUE),
          "\"diagnostic_code\":\"SXB-HANDLE-NOT-FOUND\"");

      AtomicReference<String> otherThreadResult = new AtomicReference<>();
      Thread otherThread =
          new Thread(
              () ->
                  otherThreadResult.set(
                      SectorBourseNativeBridge.snapshotStatefulShadow(handle.handleId())),
              "abi4-non-owner");
      otherThread.start();
      otherThread.join(5000L);
      if (otherThread.isAlive()) {
        throw new IllegalStateException("ABI10 non-owner probe did not terminate");
      }
      requireContains(otherThreadResult.get(), "\"diagnostic_code\":\"SXB-HANDLE-THREAD\"");
    } finally {
      handle.close();
      if (!handle.isClosed()) {
        throw new IllegalStateException("Java stateful handle did not latch closed");
      }
      String repeated = SectorBourseNativeBridge.closeStatefulShadow(handle.handleId());
      requireContains(repeated, "\"diagnostic_code\":\"SXB-HANDLE-CLOSED\"");
      String closedSnapshot = SectorBourseNativeBridge.snapshotStatefulShadow(handle.handleId());
      requireContains(closedSnapshot, "\"diagnostic_code\":\"SXB-HANDLE-CLOSED\"");
    }
  }

  private static void validateLiveCashStockRuntime() throws IOException, InterruptedException {
    LiveRuntimeClientContractSelfTest.run();
    RustAuthoritativeCashSessionV1ContractSelfTest.run();
    Path fixtureRoot = Paths.get("rust", "fixtures", "live-runtime");
    String config = readUtf8(fixtureRoot.resolve("live-cash-stock-config-v1.json"));
    String snapshot = readUtf8(fixtureRoot.resolve("live-cash-stock-snapshot-v1.json"));
    String quotes = readUtf8(fixtureRoot.resolve("live-cash-stock-quotes-v1.json"));
    String emptyProductCatalog =
        readUtf8(Paths.get("rust", "fixtures", "abi", "empty-product-catalog-v2.json")).trim();
    String multiReasonProductCatalog =
        readUtf8(Paths.get("rust", "fixtures", "abi", "multi-reason-product-catalog-v2.json"))
            .trim();
    String legacyProductCatalog =
        readUtf8(Paths.get("rust", "fixtures", "abi", "legacy-empty-product-catalog-v1.json"))
            .trim();
    String canonicalSnapshot = snapshot.trim();
    LiveRuntimeParityProbe.run(config);
    RustAuthoritativeCashSessionProbe.run(config, canonicalSnapshot);
    RustTradingAuthorityProbe.run();
    RustStateStoreSaveReloadProbe.run();
    validateLegacyProductCatalogMigration(config, legacyProductCatalog);
    validateNativeProductCatalogObservation(config);
    validateNativeProductCatalog(
        config, canonicalSnapshot, emptyProductCatalog, multiReasonProductCatalog);

    LiveRuntimeClientV1 initialized = LiveRuntimeClientV1.initialize(config);
    try {
      LiveRuntimeClientV1.SnapshotResultV1 initializedSnapshot = initialized.snapshot();
      requireObservation(initializedSnapshot.observation(), 0L, 1L, 0L);
      if (initializedSnapshot.snapshotJson().length() <= 4096) {
        throw new IllegalStateException("live snapshot did not exercise small-buffer retry");
      }
      Map<String, Long> initialDayConsumed = initialized.dayConsumedByInstrument();
      if (initialDayConsumed.size() != 2
          || !Long.valueOf(0L).equals(initialDayConsumed.get("equity:aaa"))
          || !Long.valueOf(0L).equals(initialDayConsumed.get("equity:bbb"))) {
        throw new IllegalStateException("native day-consumed projection differs");
      }
      LiveRiskProjectionAdapterV1 noExposureAdapter = new LiveRiskProjectionAdapterV1(initialized);
      StockRiskResultV1 noExposure =
          SessionRuntimeRiskProjectionV1.readRisk(
              noExposureAdapter, "acct-beta", "stock-risk-retail-2x-v1");
      StockRiskSnapshotV1 noExposureSnapshot =
          noExposure
              .snapshot()
              .orElseThrow(
                  () -> new IllegalStateException("mapped live no-exposure snapshot is absent"));
      if (noExposureSnapshot.status() != StockRiskStatusV1.NO_EXPOSURE
          || !noExposureSnapshot.positions().isEmpty()
          || noExposureSnapshot.marginRatioPpm().isPresent()
          || !noExposureSnapshot.canOpenRisk()
          || noExposureSnapshot.requiresLiquidation()
          || !noExposureSnapshot.accountId().equals("acct-beta")) {
        throw new IllegalStateException("mapped live no-exposure risk differs");
      }

      MarginCapacityReserveCommandV1 reserveCommand =
          new MarginCapacityReserveCommandV1(
              "reservation-native-margin",
              "order-native-margin",
              "equity:aaa",
              Money.ofMinorUnits(1_000L),
              0L,
              0L,
              "reserve-command-native-margin");
      LiveRuntimeClientV1.MarginCapacityMutationResultV1 reserved =
          initialized.reserveMarginCapacity("acct-alpha", reserveCommand);
      if (reserved.status() != LiveRuntimeClientV1.MutationStatusV1.APPLIED
          || reserved.resultStatus()
              != LiveRuntimeClientV1.MarginCapacityMutationStatusV1.RESERVED
          || !reserved.accountId().equals("acct-alpha")
          || reserved.totalHeld().minorUnits() != 1_000L
          || reserved.observation().sequence() != 1L) {
        throw new IllegalStateException("native margin reserve result differs");
      }
      LiveRuntimeClientV1.RiskReadResultV1 reservedRisk =
          initialized.readRisk("acct-alpha", "stock-risk-retail-2x-v1");
      if (reservedRisk.evaluationStatus()
              != LiveRuntimeClientV1.RiskEvaluationStatusV1.AVAILABLE
          || reservedRisk.snapshot().reservedMarginCapacityMinorUnits() != 1_000L) {
        throw new IllegalStateException("native READ_RISK omitted margin reservation");
      }
      LiveRuntimeClientV1.MarginCapacityMutationResultV1 reserveReplay =
          initialized.reserveMarginCapacity("acct-alpha", reserveCommand);
      if (reserveReplay.status() != LiveRuntimeClientV1.MutationStatusV1.REPLAYED
          || reserveReplay.observation().sequence() != 1L) {
        throw new IllegalStateException("native margin reserve replay differs");
      }
      LiveRuntimeClientV1.MarginCapacityMutationResultV1 settled =
          initialized.settleMarginCapacity(
              "acct-alpha",
              new MarginCapacitySettleCommandV1(
                  "reservation-native-margin",
                  Money.zero(),
                  0L,
                  "settle-command-native-margin"));
      if (settled.status() != LiveRuntimeClientV1.MutationStatusV1.APPLIED
          || settled.resultStatus()
              != LiveRuntimeClientV1.MarginCapacityMutationStatusV1.RELEASED
          || !settled.totalHeld().isZero()
          || settled.observation().sequence() != 2L) {
        throw new IllegalStateException("native margin settlement result differs");
      }
      LiveRuntimeClientV1.MarginCapacityMutationResultV1 settleReplay =
          initialized.settleMarginCapacity(
              "acct-alpha",
              new MarginCapacitySettleCommandV1(
                  "reservation-native-margin",
                  Money.zero(),
                  0L,
                  "settle-command-native-margin"));
      if (settleReplay.status() != LiveRuntimeClientV1.MutationStatusV1.REPLAYED
          || settleReplay.observation().sequence() != 2L) {
        throw new IllegalStateException("native margin settlement replay differs");
      }
      LiveRuntimeClientV1.MarginCapacityMutationResultV1 terminalReserveReplay =
          initialized.reserveMarginCapacity("acct-alpha", reserveCommand, 0L);
      if (terminalReserveReplay.status() != LiveRuntimeClientV1.MutationStatusV1.REPLAYED
          || !terminalReserveReplay.totalHeld().isZero()
          || terminalReserveReplay.observation().sequence() != 2L) {
        throw new IllegalStateException("native terminal reserve replay differs");
      }

      OrderSubmissionCommandV1 marginLongOrder =
          new OrderSubmissionCommandV1(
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
              "native-margin-long-order",
              0L,
              0L);
      OrderPreviewV1 marginLongPreview = initialized.previewMarginLong(marginLongOrder);
      if (!marginLongPreview.available()
          || marginLongPreview.reservation().orElseThrow(AssertionError::new).kind()
              != ReservationKind.OPEN_MARGIN_LONG) {
        throw new IllegalStateException("native margin-long preview differs");
      }
      OrderResultV1 marginLongSubmit = initialized.submitMarginLong(marginLongOrder);
      if (marginLongSubmit.status() != OrderCommandStatusV1.ACCEPTED) {
        throw new IllegalStateException("native margin-long submit was rejected");
      }
      OrderReadViewV1 marginLongView =
          marginLongSubmit
              .orderView()
              .orElseThrow(() -> new IllegalStateException("native margin-long order view is absent"));
      if (marginLongView.reservation().orElseThrow(AssertionError::new).kind()
          != ReservationKind.OPEN_MARGIN_LONG) {
        throw new IllegalStateException("native margin-long submit lost its reservation kind");
      }
      OrderCancelCommandV1 marginLongCancel =
          new OrderCancelCommandV1(
              "acct-alpha",
              marginLongView.order().orderId(),
              marginLongView.order().version(),
              OrderStatus.CANCELLED,
              OrderReasonCode.USER_CANCELLED,
              0L,
              GenerationId.of(1L),
              "native-margin-long-cancel",
              0L);
      if (initialized.cancel(marginLongCancel).status()
          != OrderCommandStatusV1.CANCELLED) {
        throw new IllegalStateException("native margin-long cancel differs");
      }

      OrderSubmissionCommandV1 shortOrder =
          new OrderSubmissionCommandV1(
              "acct-alpha",
              "equity:aaa",
              OrderType.MARKET,
              OrderSide.SELL,
              Quantity.ofUnits(10L),
              null,
              null,
              null,
              TimeInForce.GTC,
              GenerationId.of(1L),
              "native-open-short-order",
              0L,
              0L);
      StockShortPreviewV1 shortPreview = initialized.previewOpenShort(shortOrder);
      if (!shortPreview.canOpen() || shortPreview.availableBorrowUnits() != 100L) {
        throw new IllegalStateException("native open-short preview differs");
      }
      OrderResultV1 shortSubmit = initialized.submitOpenShort(shortOrder);
      OrderReadViewV1 shortView =
          shortSubmit
              .orderView()
              .orElseThrow(() -> new IllegalStateException("native open-short view is absent"));
      if (shortSubmit.status() != OrderCommandStatusV1.ACCEPTED
          || shortView.reservation().orElseThrow(AssertionError::new).kind()
              != ReservationKind.OPEN_SHORT) {
        throw new IllegalStateException("native open-short submit differs");
      }
      OrderCancelCommandV1 shortCancel =
          new OrderCancelCommandV1(
              "acct-alpha",
              shortView.order().orderId(),
              shortView.order().version(),
              OrderStatus.CANCELLED,
              OrderReasonCode.USER_CANCELLED,
              0L,
              GenerationId.of(1L),
              "native-open-short-cancel",
              0L);
      if (initialized.cancel(shortCancel).status() != OrderCommandStatusV1.CANCELLED) {
        throw new IllegalStateException("native open-short cancel differs");
      }
      OrderSubmissionCommandV1 uncoveredClose =
          new OrderSubmissionCommandV1(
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
              "native-close-short-without-position",
              0L,
              0L);
      expectLiveFailure(
          () -> initialized.previewCloseShort(uncoveredClose),
          "SXB-LIVE-INSUFFICIENT-POSITION");
      expectLiveFailure(
          () -> initialized.recallBorrow("acct-alpha", "missing-borrow", 0L, 1L),
          "SXB-LIVE-COMMAND");
      expectLiveFailure(
          () ->
              initialized.executeBuyIn(
                  "acct-alpha",
                  "missing-borrow",
                  "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                  0L),
          "SXB-LIVE-COMMAND");
      expectLiveFailure(
          () -> initialized.accrueBorrowFee("acct-alpha", "missing-borrow", 0L),
          "SXB-LIVE-COMMAND");
      expectLiveFailure(
          () -> initialized.repayDebt("acct-alpha", Money.ofMinorUnits(1L), "probe-repay-debt"),
          "SXB-LIVE-COMMAND");
    } finally {
      initialized.close();
    }

    String dayOneTickOneQuotes =
        readUtf8(fixtureRoot.resolve("live-cash-stock-quotes-day1-tick1-v1.json"));
    LiveRuntimeClientV1 officialCloseProbe = LiveRuntimeClientV1.initialize(config);
    try {
      officialCloseProbe.advanceTick("probe-official-close-tick-0");
      officialCloseProbe.updateQuotes(dayOneTickOneQuotes, 1L);
      officialCloseProbe.advanceTick("probe-official-close-rollover");
      LiveRuntimeClientV1.OfficialCloseHistoryViewV1 populated =
          officialCloseProbe.readOfficialCloseHistory("equity:aaa", 1L, 1);
      if (populated.snapshots().size() != 1
          || populated.snapshots().get(0).gameDay() != 1L
          || populated.snapshots().get(0).officialClose().raw() != 100_000L
          || populated.snapshots().get(0).observationCount() != 2
          || populated.snapshots().get(0).capturedTick() != 1L
          || populated.snapshots().get(0).sourceStateVersion() != 1L
          || populated.snapshots().get(0).sourceHash().length() != 64
          || officialCloseProbe.observation().sequence() != 3L) {
        throw new IllegalStateException(
            "populated official close history differs: size="
                + populated.snapshots().size()
                + (populated.snapshots().isEmpty()
                    ? " snapshot=none"
                    : " day="
                        + populated.snapshots().get(0).gameDay()
                        + " close="
                        + populated.snapshots().get(0).officialClose().raw()
                        + " observations="
                        + populated.snapshots().get(0).observationCount()
                        + " capturedTick="
                        + populated.snapshots().get(0).capturedTick()
                        + " sourceStateVersion="
                        + populated.snapshots().get(0).sourceStateVersion()
                        + " sourceHashLength="
                        + populated.snapshots().get(0).sourceHash().length())
                + " sequence="
                + officialCloseProbe.observation().sequence());
      }
      requireObservation(officialCloseProbe.observation(), 3L, 2L, 0L);
      officialCloseProbe.readOfficialCloseHistory("equity:aaa", 1L, 1);
      if (officialCloseProbe.observation().sequence() != 3L) {
        throw new IllegalStateException("populated official close read advanced sequence");
      }
    } finally {
      officialCloseProbe.close();
    }

    String tamperedConfig =
        config.replaceFirst(
            "\"generation\":\"0000000001\"", "\"generation\":\"0000000001\",\"unknown\":1");
    expectLiveFailure(() -> LiveRuntimeClientV1.initialize(tamperedConfig), "SXB-LIVE-CANONICAL");

    LiveRuntimeClientV1 restored = LiveRuntimeClientV1.restore(canonicalSnapshot);
    LiveRuntimeClientV1 parityRestore = LiveRuntimeClientV1.restore(canonicalSnapshot);
    try {
      LiveRuntimeClientV1.SnapshotResultV1 restoredSnapshot = restored.snapshot();
      requireObservation(restoredSnapshot.observation(), 0L, 2L, 1L);
      if (!restoredSnapshot.snapshotJson().contains("\"instrument_id\":\"equity:aaa\",\"tick\":0")
          || !restoredSnapshot.snapshotJson().contains("\"instrument_id\":\"equity:bbb\",\"tick\":0")) {
        throw new IllegalStateException("legacy live restore did not migrate quote ticks");
      }
      if (!restoredSnapshot.snapshotJson().equals(parityRestore.snapshot().snapshotJson())) {
        throw new IllegalStateException("live restore parity differs");
      }

      AtomicReference<Throwable> otherThreadResult = new AtomicReference<>();
      Thread otherThread =
          new Thread(
              () -> {
                try {
                  restored.snapshot();
                } catch (Throwable failure) {
                  otherThreadResult.set(failure);
                }
              },
              "abi5-live-non-owner");
      otherThread.start();
      joinProbeThread(otherThread, "ABI10 typed live non-owner");
      if (!(otherThreadResult.get() instanceof LiveRuntimeClientException)
          || !((LiveRuntimeClientException) otherThreadResult.get())
              .diagnosticCode()
              .equals(LiveRuntimeClientV1.THREAD_DIAGNOSTIC)) {
        throw new IllegalStateException("typed live owner-thread rejection differs");
      }

      GenerationId generation = GenerationId.of(1L);
      long commandTick = restored.observation().tick();
      OrderSubmissionCommandV1 marketBuy =
          submission(
              "acct-beta",
              "equity:bbb",
              OrderType.MARKET,
              null,
              TimeInForce.GTC,
              generation,
              commandTick,
              "probe-typed-live-buy");
      LiveRuntimeClientV1.ObservationV1 beforeFailure = restored.observation();
      expectLiveFailure(() -> restored.preview(marketBuy, 99L), "SXB-LIVE-HANDLE-SEQUENCE");
      requireSameObservation(restored.observation(), beforeFailure, "sequence failure");
      OrderSubmissionCommandV1 wrongGeneration =
          submission(
              "acct-beta",
              "equity:bbb",
              OrderType.MARKET,
              null,
              TimeInForce.GTC,
              GenerationId.of(2L),
               commandTick,
              "probe-typed-wrong-generation");
      expectLiveFailure(() -> restored.preview(wrongGeneration, 0L), "SXB-LIVE-HANDLE-GENERATION");
      requireSameObservation(restored.observation(), beforeFailure, "generation failure");

      LiveRuntimeClientV1.SetQuotesResultV1 setQuotes = restored.updateQuotes(quotes, 0L);
      requireMutation(setQuotes, LiveRuntimeClientV1.MutationStatusV1.APPLIED, 1L, 2L, 1L);
      CashTradingKernelCommandPortV1 port = restored;
      LiveRuntimeClientV1.ObservationV1 beforePreview = restored.observation();
      OrderPreviewV1 preview = port.preview(marketBuy);
      requireObservation(restored.observation(), 1L, 2L, 1L);
      requireSameObservation(restored.observation(), beforePreview, "preview");
      if (!preview.available()
          || !preview.reservation().isPresent()
          || preview.reservation().get().referencePrice().raw() != 201_000L) {
        throw new IllegalStateException("typed live preview price differs");
      }

      OrderResultV1 bought = port.submit(marketBuy);
      requireCommandResult(
          bought, OrderCommandStatusV1.ACCEPTED, restored.observation(), 2L, 2L, 1L);
      OrderReadViewV1 boughtView =
          bought.orderView().orElseThrow(() -> new IllegalStateException("missing bought view"));
      String boughtOrderId = boughtView.order().orderId();
      long boughtOrderVersion = boughtView.order().version();
      if (!boughtView.reservation().isPresent() || boughtView.events().isEmpty()) {
        throw new IllegalStateException("typed live market-buy read view is incomplete");
      }

      OrderSubmissionCommandV1 limitGtcBuy =
          submission(
              "acct-alpha",
              "equity:aaa",
              OrderType.LIMIT,
              Price.ofRaw(50_000L),
              TimeInForce.GTC,
              generation,
              commandTick,
              "probe-typed-limit-gtc");
      OrderResultV1 limitOrder = port.submit(limitGtcBuy);
      requireCommandResult(
          limitOrder, OrderCommandStatusV1.ACCEPTED, restored.observation(), 3L, 2L, 1L);
      OrderReadViewV1 limitView =
          limitOrder.orderView().orElseThrow(() -> new IllegalStateException("missing limit view"));
      if (limitView.order().status() != OrderStatus.ACTIVE
          || !limitView.reservation().isPresent()
          || limitView.reservation().get().state() != ReservationState.HELD
          || limitView.events().size() != 1
          || limitView.events().get(0).eventSequence() != limitView.order().version()) {
        throw new IllegalStateException("limit GTC order is not active");
      }
      OrderResultV1 replayed = port.submit(limitGtcBuy);
      requireCommandResult(
          replayed, OrderCommandStatusV1.REPLAYED, restored.observation(), 3L, 2L, 1L);
      if (!replayed
          .orderView()
          .orElseThrow(() -> new IllegalStateException("missing replay view"))
          .order()
          .orderId()
          .equals(limitView.order().orderId())) {
        throw new IllegalStateException("typed live replay order differs");
      }

      LiveRuntimeClientV1.ObservationV1 beforeReads = restored.observation();
      LiveRuntimeClientV1.ReadViewResultV1 view =
          restored.readView("acct-alpha", "equity:aaa", null, 3L);
      requireSameObservation(view.observation(), beforeReads, "read view");
      boolean sawLimitOrder = false;
      for (LiveRuntimeClientV1.OrderSummaryV1 order : view.orders().active()) {
        if (order.orderId().equals(limitView.order().orderId())) {
          sawLimitOrder = true;
          break;
        }
      }
      if (view.cash().totalMinorUnits()
              != Math.addExact(view.cash().freeMinorUnits(), view.cash().reservedMinorUnits())
          || view.positions().isEmpty()
          || !sawLimitOrder
          || view.recentFills().isEmpty()
          || !view.realizedPnl().available()
          || view.realizedPnl().valueMinorUnits() == null) {
        throw new IllegalStateException("typed live read view differs");
      }

      java.util.List<StockBorrowPoolViewV1> borrowPools =
          restored.readBorrowPools(
              "acct-alpha", "equity:aaa", beforeReads.sequence());
      requireSameObservation(restored.observation(), beforeReads, "read borrow pools");
      if (borrowPools.size() != 1
          || !borrowPools.get(0).instrumentId().equals("equity:aaa")
          || borrowPools.get(0).totalSupplyUnits() != 100L
          || borrowPools.get(0).unencumberedQuantityUnits() != 100L
          || borrowPools.get(0).visibleContractCount() != 0L
          || borrowPools.get(0).poolStateHash().length() != 64) {
        throw new IllegalStateException("typed live borrow pool differs");
      }
      StockShortPreviewV1 shortPreview =
          restored.previewOpenShort(
              new OrderSubmissionCommandV1(
                  "acct-alpha",
                  "equity:aaa",
                  OrderType.MARKET,
                  OrderSide.SELL,
                  Quantity.ofUnits(10L),
                  null,
                  null,
                  null,
                  TimeInForce.GTC,
                  generation,
                  "short-preview-native",
                  commandTick,
                  0L),
              beforeReads.sequence());
      requireSameObservation(restored.observation(), beforeReads, "preview open short");
      if (!shortPreview.canOpen()
          || shortPreview.availableBorrowUnits() != 100L
          || shortPreview.grossProceedsMinorUnits() <= 0L
          || shortPreview.expectedFillPriceRaw() != 99_000L) {
        throw new IllegalStateException("typed live short preview differs");
      }

      LiveRiskProjectionAdapterV1 riskAdapter = new LiveRiskProjectionAdapterV1(restored);
      StockRiskResultV1 risk =
          SessionRuntimeRiskProjectionV1.readRisk(
              riskAdapter, "acct-alpha", "stock-risk-retail-2x-v1");
      StockRiskSnapshotV1 riskSnapshot =
          risk.snapshot()
              .orElseThrow(() -> new IllegalStateException("mapped live risk snapshot is absent"));
      requireSameObservation(restored.observation(), beforeReads, "mapped read risk");
      if (risk.status() != StockRiskResultV1.Status.AVAILABLE
          || riskSnapshot.status() != StockRiskStatusV1.HEALTHY
          || riskSnapshot.positions().isEmpty()
          || !riskSnapshot.canOpenRisk()
          || riskSnapshot.requiresLiquidation()
          || !riskSnapshot.accountId().equals("acct-alpha")
          || !riskSnapshot.policy().policyId().equals("stock-risk-retail-2x-v1")
          || riskSnapshot.asOfTick() != beforeReads.tick()
          || riskSnapshot.grossExposure().isZero()
          || !riskSnapshot
              .cash()
              .equals(
                  riskSnapshot
                      .cashFree()
                      .plus(riskSnapshot.cashReservedOrder())
                      .plus(riskSnapshot.cashRestrictedShort())
                      .plus(riskSnapshot.cashSettlementHoldback())
                      .plus(riskSnapshot.cashPayableReserve()))) {
        throw new IllegalStateException("mapped live risk view differs");
      }

      expectLiveFailure(
          () -> restored.readView(GenerationId.of(2L), 3L, "acct-alpha", null, null),
          "SXB-LIVE-HANDLE-GENERATION");
      expectLiveFailure(
          () -> restored.readView("missing-account", null, null, 3L), "SXB-LIVE-READ-ACCOUNT");
      expectLiveFailure(
          () -> restored.readRisk(GenerationId.of(2L), 3L, "acct-alpha", "stock-risk-retail-2x-v1"),
          "SXB-LIVE-HANDLE-GENERATION");
      expectLiveFailure(
          () ->
              SessionRuntimeRiskProjectionV1.readRisk(riskAdapter, "acct-alpha", "unknown-policy"),
          "SXB-LIVE-RISK-POLICY");
      expectLiveFailure(
          () ->
              SessionRuntimeRiskProjectionV1.readRisk(
                  riskAdapter, "missing-account", "stock-risk-retail-2x-v1"),
          "SXB-LIVE-RISK-ACCOUNT");
      requireSameObservation(restored.observation(), beforeReads, "read failures");

      OrderCancelCommandV1 cancel =
          new OrderCancelCommandV1(
              "acct-beta",
              boughtOrderId,
              boughtOrderVersion,
              OrderStatus.CANCELLED,
              OrderReasonCode.USER_CANCELLED,
               commandTick,
              generation,
              "probe-typed-live-cancel",
              0L);
      OrderResultV1 cancelled = port.cancel(cancel);
      requireCommandResult(
          cancelled, OrderCommandStatusV1.CANCELLED, restored.observation(), 4L, 2L, 1L);
      OrderReadViewV1 cancelledView =
          cancelled.orderView().orElseThrow(() -> new IllegalStateException("missing cancel view"));
      if (!boughtOrderId.equals(cancelledView.order().orderId())
          || !cancelledView.reservation().isPresent()
          || cancelledView.reservation().get().state() != ReservationState.RELEASED
          || cancelledView.events().size() < 2) {
        throw new IllegalStateException("typed live cancel order id differs");
      }

      OrderSubmissionCommandV1 insufficientCash =
          new OrderSubmissionCommandV1(
              "acct-beta",
              "equity:bbb",
              OrderType.MARKET,
              OrderSide.BUY,
              Quantity.ofUnits(1_000L),
              null,
              null,
              null,
              TimeInForce.GTC,
              generation,
              "probe-typed-live-rejected",
               commandTick,
              0L);
      LiveRuntimeClientV1.ObservationV1 beforeRejected = restored.observation();
      OrderResultV1 rejected = port.submit(insufficientCash);
      if (rejected.status() != OrderCommandStatusV1.REJECTED
          || rejected.reasonCode().orElse(null) != OrderReasonCode.INSUFFICIENT_CASH
          || rejected.orderView().isPresent()
          || restored.observation().sequence() != 4L) {
        throw new IllegalStateException("typed live rejected result differs");
      }
      requireSameObservation(restored.observation(), beforeRejected, "rejected result");

      OrderSubmissionCommandV1 marginLongOrder =
          new OrderSubmissionCommandV1(
              "acct-alpha",
              "equity:aaa",
              OrderType.MARKET,
              OrderSide.BUY,
              Quantity.ofUnits(1L),
              null,
              null,
              null,
              TimeInForce.GTC,
              generation,
              "probe-typed-margin-long",
               commandTick,
              0L);
      OrderPreviewV1 marginLongPreview = restored.previewMarginLong(marginLongOrder);
      if (!marginLongPreview.available()
          || marginLongPreview.reservation().orElseThrow(AssertionError::new).kind()
              != ReservationKind.OPEN_MARGIN_LONG) {
        throw new IllegalStateException("typed live margin-long preview differs");
      }
      OrderResultV1 marginLongSubmit;
      try {
        marginLongSubmit = restored.submitMarginLong(marginLongOrder);
      } catch (LiveRuntimeClientException failure) {
        throw new IllegalStateException(
            "native margin-long submit failed: code="
                + failure.diagnosticCode()
                + " diagnostic="
                + failure.diagnostic().orElse("")
                + " observation="
                + failure.observation().orElse(null),
            failure);
      }
      requireCommandResult(
          marginLongSubmit, OrderCommandStatusV1.ACCEPTED, restored.observation(), 5L, 2L, 1L);

      LiveRuntimeClientV1.AdvanceTickResultV1 advanced =
          restored.advanceTick("probe-typed-live-cross-day");
      if (advanced.observation().sequence() != 6L
          || advanced.observation().dayId() != 3L
          || advanced.observation().tick() != 0L
          || advanced.status() != LiveRuntimeClientV1.MutationStatusV1.APPLIED
          || advanced.replayed()) {
        throw new IllegalStateException("typed live advance result differs");
      }

      LiveRuntimeClientV1.OfficialCloseHistoryViewV1 officialClose =
          restored.readOfficialCloseHistory("equity:aaa", 2L, 1);
      if (!officialClose.snapshots().isEmpty()
          || restored.observation().sequence() != 6L) {
        throw new IllegalStateException("native official close read advanced or invented history");
      }

      CashTradingAccountReadViewV1 marginAccount = restored.accountSnapshot("acct-alpha");
      if (!marginAccount.evidence().isPresent()) {
        throw new IllegalStateException("margin account evidence is absent");
      }
      String marginEvidence = restored.snapshot().snapshotJson();
      if (!marginEvidence.contains("\"MARGIN_LOAN\"")) {
        throw new IllegalStateException("margin fill did not publish a loan posting");
      }

      String tamperedSnapshot =
          canonicalSnapshot.replaceFirst(
              "\"schema_version\":1,\"canonical_encoding_version\":1",
              "\"schema_version\":2,\"canonical_encoding_version\":1");
      expectLiveFailure(() -> LiveRuntimeClientV1.restore(tamperedSnapshot), "SXB-LIVE-CANONICAL");
    } finally {
      restored.close();
      parityRestore.close();
    }

    long closedHandle = restored.handleId();
    requireContains(
        SectorBourseNativeBridge.closeLiveCashStock(closedHandle),
        "\"diagnosticCode\":\"SXB-LIVE-HANDLE-CLOSED\"");
    requireContains(
        SectorBourseNativeBridge.snapshotLiveCashStock(closedHandle),
        "\"diagnosticCode\":\"SXB-LIVE-HANDLE-CLOSED\"");
    requireContains(
        SectorBourseNativeBridge.snapshotLiveCashStock(Long.MAX_VALUE),
        "\"diagnosticCode\":\"SXB-LIVE-HANDLE-NOT-FOUND\"");
  }

  private static void validateCompanyCatalogHistoryRekey() throws IOException {
    String snapshot =
        readUtf8(
                Paths.get(
                    "rust", "fixtures", "live-runtime", "live-cash-stock-snapshot-v1.json"))
            .trim();
    Map<String, String> instrumentIds = new TreeMap<String, String>();
    instrumentIds.put("equity:aaa", "eq.portable.aaa");
    instrumentIds.put("equity:bbb", "equity:bbb");
    Map<String, String> impactHashes = new TreeMap<String, String>();
    impactHashes.put(repeat('b'), repeat('1'));
    Map<String, String> participantOpenHashes = new TreeMap<String, String>();
    participantOpenHashes.put(repeat('e'), repeat('2'));
    CompanyCatalogRustRekeyMappingV1 mapping =
        new CompanyCatalogRustRekeyMappingV1(
            instrumentIds,
            new TreeMap<String, String>(),
            impactHashes,
            participantOpenHashes,
            new TreeMap<String, String>(),
            new TreeMap<String, String>(),
            new TreeMap<String, String>(),
            new TreeMap<String, String>(),
            new TreeMap<String, String>(),
            new TreeMap<String, String>(),
            new TreeMap<String, String>());
    String request =
        CompanyCatalogRustHistoryRekeyCodecV1.encodeRequest(
            new CompanyCatalogRustHistoryRekeyRequestV1(
                snapshot, null, null, null, null, null, mapping));
    String response =
        CompanyCatalogRustHistoryRekeyCodecV1.decodeResponse(
                SectorBourseNativeBridge.rekeyCompanyCatalogHistory(request))
            .liveRuntimeJson();
    if (!response.contains("\"eq.portable.aaa\"")
        || response.contains("\"equity:aaa\"")) {
      throw new IllegalStateException("company catalog Rust HISTORY rekey did not rewrite ids");
    }
  }

  private static String repeat(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }

  private static OrderSubmissionCommandV1 submission(
      String accountId,
      String instrumentId,
      OrderType orderType,
      Price limitPrice,
      TimeInForce timeInForce,
      GenerationId generation,
      long tick,
      String idempotencyKey) {
    return new OrderSubmissionCommandV1(
        accountId,
        instrumentId,
        orderType,
        OrderSide.BUY,
        Quantity.ofUnits(1L),
        limitPrice,
        null,
        null,
        timeInForce,
        generation,
        idempotencyKey,
        tick,
        0L);
  }

  private static void requireObservation(
      LiveRuntimeClientV1.ObservationV1 observation, long sequence, long dayId, long tick) {
    if (observation.sequence() != sequence
        || observation.dayId() != dayId
        || observation.tick() != tick
        || !observation.generation().equals(GenerationId.of(1L))) {
      throw new IllegalStateException("typed live observation differs");
    }
  }

  private static void requireSameObservation(
      LiveRuntimeClientV1.ObservationV1 actual,
      LiveRuntimeClientV1.ObservationV1 expected,
      String label) {
    if (!actual.equals(expected)) {
      throw new IllegalStateException(label + " changed authoritative observation");
    }
  }

  private static void requireMutation(
      LiveRuntimeClientV1.SetQuotesResultV1 result,
      LiveRuntimeClientV1.MutationStatusV1 status,
      long sequence,
      long dayId,
      long tick) {
    if (result.status() != status || !result.changed()) {
      throw new IllegalStateException("typed live quote mutation differs");
    }
    requireObservation(result.observation(), sequence, dayId, tick);
  }

  private static void validateNativeProductCatalog(
      String config,
      String canonicalSnapshot,
      String emptyProductCatalog,
      String multiReasonProductCatalog) {
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize(config);
    String catalogWithIndices = null;
    try {
      LiveRuntimeClientV1.ObservationV1 initial = client.observation();
      if (client.readProductCatalog(0L).isPresent()) {
        throw new IllegalStateException("new live handle unexpectedly has a product catalog");
      }
      requireSameObservation(client.observation(), initial, "product catalog absent read");

      LiveRuntimeClientV1.ProductCatalogMutationResultV1 installed =
          client.installProductCatalog(emptyProductCatalog, 0L);
      if (installed.status() != LiveRuntimeClientV1.MutationStatusV1.APPLIED
          || !installed.changed()
          || installed.observation().sequence() != 1L
          || !installed.observation().stateHash().equals(initial.stateHash())
          || !installed.catalogJson().equals(emptyProductCatalog)
          || !installed
              .catalogStateHash()
              .equals("08e06de58dc85d9eb3c4a674ccfe4427314415712c54e760fe3b39e92f4988f2")) {
        throw new IllegalStateException("native product catalog install differs");
      }

      LiveRuntimeClientV1.ProductCatalogMutationResultV1 repeated =
          client.installProductCatalog(emptyProductCatalog, 1L);
      if (repeated.status() != LiveRuntimeClientV1.MutationStatusV1.UNCHANGED
          || repeated.changed()
          || repeated.observation().sequence() != 1L
          || !repeated.observation().stateHash().equals(initial.stateHash())) {
        throw new IllegalStateException("native product catalog replay differs");
      }

      LiveRuntimeClientV1.ProductCatalogMutationResultV1 lostResponseRetry =
          client.installProductCatalog(emptyProductCatalog, 0L);
      if (lostResponseRetry.status() != LiveRuntimeClientV1.MutationStatusV1.UNCHANGED
          || lostResponseRetry.changed()
          || lostResponseRetry.observation().sequence() != 1L) {
        throw new IllegalStateException("native product catalog lost-response retry differs");
      }

      LiveRuntimeClientV1.ProductCatalogViewV1 view =
          client
              .readProductCatalog(1L)
              .orElseThrow(
                  () -> new IllegalStateException("native product catalog read is absent"));
      if (!view.catalogJson().equals(emptyProductCatalog)
          || !view.catalogStateHash().equals(installed.catalogStateHash())
          || view.observation().sequence() != 1L) {
        throw new IllegalStateException("native product catalog read differs");
      }

      LiveRuntimeClientV1.ProductCatalogMutationResultV1 replacedMultiReason =
          client.installProductCatalog(multiReasonProductCatalog, 1L);
      if (replacedMultiReason.status() != LiveRuntimeClientV1.MutationStatusV1.APPLIED
          || !replacedMultiReason.changed()
          || replacedMultiReason.observation().sequence() != 2L
          || !replacedMultiReason
              .catalogStateHash()
              .equals("c4b5b71b71921ba37aedb7070cf5db96677f3dc5be0ba970653857a23f3a439f")) {
        throw new IllegalStateException("native multi-reason product catalog replacement differs");
      }

      LiveRuntimeClientV1.ProductCatalogMutationResultV1 replacedIndices =
          client.replaceProductIndices(productIndexReplacementBody(), 2L);
      if (replacedIndices.status() != LiveRuntimeClientV1.MutationStatusV1.APPLIED
          || !replacedIndices.changed()
          || replacedIndices.observation().sequence() != 3L
          || !replacedIndices.catalogJson().contains("\"indexId\":\"sxb-composite\"")
          || !replacedIndices.catalogJson().contains("\"definitionHash\":\"")) {
        throw new IllegalStateException("native product index replacement differs");
      }
      LiveRuntimeClientV1.CurrentCommodityContractsViewV1 contractView =
          client
              .readCurrentCommodityContracts(commodityContractPolicyBody(), 3L)
              .orElseThrow(
                  () -> new IllegalStateException("native commodity contract view is absent"));
      if (!contractView.contracts().isEmpty()
          || !contractView
              .catalogStateHash()
              .equals(replacedIndices.catalogStateHash())
          || contractView.observation().sequence() != 3L) {
        throw new IllegalStateException("native current commodity contract view differs");
      }
      catalogWithIndices = replacedIndices.catalogJson();

      LiveRuntimeClientV1.ObservationV1 beforeFailure = client.observation();
      expectLiveFailure(
          () -> client.installProductCatalog(multiReasonProductCatalog + "\n", 3L),
          LiveRuntimeClientV1.FORMAT_DIAGNOSTIC);
      requireSameObservation(
          client.observation(), beforeFailure, "product catalog canonical failure");
    } finally {
      client.close();
    }

    if (catalogWithIndices == null) {
      throw new IllegalStateException("native product index replacement catalog is missing");
    }
    RustAuthoritativeCashSessionV1 restored =
        RustAuthoritativeCashSessionV1.restore(canonicalSnapshot, catalogWithIndices);
    try {
      LiveRuntimeClientV1.ProductCatalogViewV1 restoredCatalog =
          restored
              .productCatalog()
              .orElseThrow(
                  () ->
                      new IllegalStateException(
                          "restored authoritative session omitted product catalog"));
      if (restored.observation().sequence() != 1L
          || !restoredCatalog.catalogJson().equals(catalogWithIndices)
          || !restoredCatalog.catalogJson().contains("\"indexId\":\"sxb-composite\"")) {
        throw new IllegalStateException("authoritative product catalog restore differs");
      }
    } finally {
      restored.close();
    }
  }

  private static void validateLegacyProductCatalogMigration(
      String config, String legacyProductCatalog) {
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize(config);
    try {
      LiveRuntimeClientV1.ProductCatalogMutationResultV1 migrated =
          client.installProductCatalog(legacyProductCatalog, 0L);
      if (migrated.status() != LiveRuntimeClientV1.MutationStatusV1.APPLIED
          || migrated.observation().sequence() != 1L
          || !migrated.catalogJson().contains("\"schemaVersion\":2")
          || !migrated.catalogJson().contains("\"jsonSchemaVersion\":2")
          || !migrated
              .catalogStateHash()
              .equals("08e06de58dc85d9eb3c4a674ccfe4427314415712c54e760fe3b39e92f4988f2")) {
        throw new IllegalStateException("legacy product catalog migration differs");
      }
    } finally {
      client.close();
    }
  }

  private static void validateNativeProductCatalogObservation(String config) {
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize(config);
    try {
      String dayOne = productCatalogObservationBody(1L);
      LiveRuntimeClientV1.ProductCatalogMutationResultV1 first =
          client.observeProductCatalog(dayOne, 0L);
      if (first.status() != LiveRuntimeClientV1.MutationStatusV1.APPLIED
          || first.observation().sequence() != 1L
          || !first.catalogJson().contains("\"firstSeenGameDay\":1")
          || !first.catalogJson().contains("\"activeTradeGameDays\":1")) {
        throw new IllegalStateException("native product catalog first observation differs");
      }

      LiveRuntimeClientV1.ProductCatalogMutationResultV1 repeated =
          client.observeProductCatalog(dayOne, 1L);
      if (repeated.status() != LiveRuntimeClientV1.MutationStatusV1.UNCHANGED
          || repeated.observation().sequence() != 1L) {
        throw new IllegalStateException("native product catalog repeated observation differs");
      }

      LiveRuntimeClientV1.ProductCatalogMutationResultV1 second =
          client.observeProductCatalog(productCatalogObservationBody(2L), 1L);
      if (second.status() != LiveRuntimeClientV1.MutationStatusV1.APPLIED
          || second.observation().sequence() != 2L
          || !second.catalogJson().contains("\"lastEvaluatedGameDay\":2")
          || !second.catalogJson().contains("\"activeTradeGameDays\":2")) {
        throw new IllegalStateException("native product catalog second observation differs");
      }
    } finally {
      client.close();
    }
  }

  private static String productCatalogObservationBody(long gameDay) {
    return "{\"policy\":{\"policyId\":\"commodity-listing-v1\","
        + "\"minimumHistoryGameDays\":30,\"minimumActiveTradeDays\":20,"
        + "\"minimumProductionMarkets\":1,\"minimumDemandMarkets\":1,"
        + "\"minimumEconomicScale\":1},"
        + "\"venue\":{\"venueId\":\"sector-bourse\",\"jurisdictionId\":\"core\","
        + "\"prohibitedCommodities\":[]},"
        + "\"observations\":[{\"key\":{\"sourceModId\":\"vanilla\","
        + "\"commodityId\":\"ore\"},\"asOfGameDay\":"
        + gameDay
        + ",\"productionMarketCount\":1,\"demandMarketCount\":1,"
        + "\"economicScale\":100,\"hasEconomicSample\":true,"
        + "\"positiveReferencePrice\":true,\"stableIdentity\":true,"
        + "\"nonEconomic\":false,\"meta\":false,\"personnel\":false,"
        + "\"storyOnlyMarket\":false}],"
        + "\"sourceMissingCommodityKeys\":[],\"sourceMissingAsOfGameDay\":null}";
  }

  private static String productIndexReplacementBody() {
    return "{\"indices\":[{\"indexId\":\"sxb-composite\","
        + "\"displayNameKey\":\"sxb.index.composite\",\"kind\":\"COMPOSITE\","
        + "\"components\":[{\"instrumentId\":\"eq.alpha\",\"weightPpm\":600000},"
        + "{\"instrumentId\":\"eq.beta\",\"weightPpm\":400000}]}]}";
  }

  private static String commodityContractPolicyBody() {
    return "{\"policyId\":\"commodity-contract-v1\",\"cycleGameDays\":30,"
        + "\"settlementWindowGameDays\":2,\"multiplierUnits\":100,"
        + "\"marginPolicyId\":\"commodity-margin-v1\"}";
  }

  private static void requireCommandResult(
      OrderResultV1 result,
      OrderCommandStatusV1 status,
      LiveRuntimeClientV1.ObservationV1 observation,
      long sequence,
      long dayId,
      long tick) {
    if (result.status() != status || !result.orderView().isPresent()) {
      throw new IllegalStateException("typed live command result differs");
    }
    requireObservation(observation, sequence, dayId, tick);
  }

  private static void expectLiveFailure(Runnable operation, String diagnosticCode) {
    try {
      operation.run();
    } catch (LiveRuntimeClientException expected) {
      if (diagnosticCode.equals(expected.diagnosticCode())) {
        return;
      }
      throw new IllegalStateException(
          "expected " + diagnosticCode + " but received " + expected.diagnosticCode(), expected);
    }
    throw new IllegalStateException("expected live failure " + diagnosticCode);
  }

  private static void joinProbeThread(Thread thread, String label) throws InterruptedException {
    thread.join(5000L);
    if (thread.isAlive()) {
      throw new IllegalStateException(label + " did not terminate");
    }
  }

  private static void requireUtf8BudgetRejected() {
    int maximumBytes = SectorBourseNativeBridge.MAX_SHADOW_JSON_UTF8_BYTES;
    String multibyteBelowCharacterLimit = repeat("界", maximumBytes / 3 + 1);
    if (multibyteBelowCharacterLimit.length() >= maximumBytes) {
      throw new IllegalArgumentException("UTF-8 budget fixture unexpectedly exceeded chars");
    }
    try {
      SectorBourseNativeBridge.shadowGenerationAssembly(multibyteBelowCharacterLimit);
    } catch (IllegalArgumentException expected) {
      return;
    }
    throw new IllegalArgumentException("UTF-8 byte budget did not reject before JNI");
  }

  private static String repeat(String value, int count) {
    StringBuilder output = new StringBuilder(value.length() * count);
    for (int index = 0; index < count; index++) {
      output.append(value);
    }
    return output.toString();
  }

  private static void validateGenerationAssembly(String result, Properties expected) {
    requireContains(result, "\"status\":\"" + required(expected, "status") + "\"");
    requireContains(result, "\"generation_id\":\"" + required(expected, "generation_id") + "\"");
    requireContains(
        result, "\"save_attempt_id\":\"" + required(expected, "save_attempt_id") + "\"");
    requireContains(
        result, "\"manifest_sha256\":\"" + required(expected, "manifest_sha256") + "\"");
    requireContains(result, "\"root_commit_id\":\"" + required(expected, "root_commit_id") + "\"");
    requireContains(
        result, "\"write_count\":" + required(expected, "write_count") + ",\"write_keys\":[");
    String lastWriteKey = required(expected, "last_write_key");
    if (!result.endsWith("\"" + lastWriteKey + "\"]}")) {
      throw new IllegalArgumentException(
          "assembly result does not end with expected root-last key "
              + lastWriteKey
              + ": "
              + result);
    }
  }

  private static Properties readProperties(Path path) throws IOException {
    Properties properties = new Properties();
    try (InputStream input = Files.newInputStream(path)) {
      properties.load(input);
    }
    return properties;
  }

  private static String readUtf8(Path path) throws IOException {
    return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
  }

  private static String required(Properties properties, String key) {
    String value = properties.getProperty(key);
    if (value == null || value.isEmpty()) {
      throw new IllegalArgumentException("missing expected fixture property: " + key);
    }
    return value;
  }

  private static void requireContains(String source, String token) {
    if (!source.contains(token)) {
      throw new IllegalArgumentException(
          "assembly result does not contain expected token " + token + ": " + source);
    }
  }

  private static String jsonString(String value) {
    return "\""
        + value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\r", "\\r")
            .replace("\n", "\\n")
        + "\"";
  }
}
