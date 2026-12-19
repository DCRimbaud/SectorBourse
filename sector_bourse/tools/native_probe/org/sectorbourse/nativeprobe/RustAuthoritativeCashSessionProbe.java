/*
 * 职责：用显式 bootstrap fixture 驱动 authoritative cash-session native 探针。
 * 边界：校验 `owner thread`、`generation`、`sequence` 和 snapshot/order 响应；失败不得返回半对象。
 * 风险：真实 `Save`/resume、JNI 异常和跨版本 `DLL` 兼容仍未验证。
 */

package org.sectorbourse.nativeprobe;

import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientException;
import org.sectorbourse.adapters.starsector.nativebridge.RustAuthoritativeCashSessionV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.ReservationState;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.risk.StockRiskStatusV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingMaterializationV1;
import org.sectorbourse.contracts.runtime.CashTradingObservationV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderScopeV1;
import org.sectorbourse.contracts.runtime.CashTradingSessionSnapshotV1;

/**
 * Real-DLL 探针，用于隔离的权威现金会话包装器。
 */
public final class RustAuthoritativeCashSessionProbe {
  private static final String ACCOUNT_ID = "acct-beta";
  private static final String INSTRUMENT_ID = "equity:bbb";
  private static final GenerationId GENERATION = GenerationId.of(1L);

  private RustAuthoritativeCashSessionProbe() {}

    /**
   * 运行一个真实的 DLL 会话生命周期。
   * @param configJson 规范的实时运行时配置
   * @param canonicalSnapshot 规范多阶夹具快照
   * @return 稳定通行证总结
   */
  public static String run(String configJson, String canonicalSnapshot) {
    RustAuthoritativeCashSessionV1 initialized =
        RustAuthoritativeCashSessionV1.initialize(configJson);
    CashTradingSessionSnapshotV1 snapshot;
    try {
      requireObservation(initialized, 0L, 1L, 0L);
      CashTradingAccountReadViewV1 initialAccount = initialized.readAccount(ACCOUNT_ID);
      requireAccount(initialAccount, 5_000_000L, 0L);
      check(
          initialAccount.ledgerVersionStatus() == CashTradingMaterializationV1.MATERIALIZED,
          "initial ledger version must be materialized");
      check(
          initialAccount.ledgerHashStatus() == CashTradingMaterializationV1.MATERIALIZED,
          "initial ledger hash must be materialized");
      check(
          initialAccount.positionLotsStatus() == CashTradingMaterializationV1.MATERIALIZED,
          "initial position lots must be materialized");
      check(
          initialAccount.openReservationsStatus() == CashTradingMaterializationV1.MATERIALIZED,
          "initial open reservations must be materialized");
      check(
          initialAccount.recentFillsStatus() == CashTradingMaterializationV1.MATERIALIZED,
          "initial recent fills must be materialized");
      check(
          initialAccount.evidenceStatus() == CashTradingMaterializationV1.MATERIALIZED,
          "initial canonical evidence must be materialized");
      check(
          initialAccount.availableToWithdrawStatus() == CashTradingMaterializationV1.UNSUPPORTED,
          "initial withdrawable cash must be explicitly unsupported");
      check(initialAccount.positions().isEmpty(), "initial positions must be empty");
      check(initialAccount.openReservations().isEmpty(), "initial reservations must be empty");
      check(initialAccount.recentFills().isEmpty(), "initial fills must be empty");

      CashTradingOrderReadViewV1 initialOrders =
          initialized.readOrders(ACCOUNT_ID, INSTRUMENT_ID, null, CashTradingOrderScopeV1.ALL);
      check(initialOrders.activeOrders().isEmpty(), "initial active orders must be empty");
      check(initialOrders.terminalOrders().isEmpty(), "initial terminal orders must be empty");
      check(initialOrders.orderViews().isEmpty(), "initial complete orders must be empty");

      StockRiskResultV1 initialRisk = initialized.readRisk(ACCOUNT_ID, "stock-risk-retail-2x-v1");
      requireNoExposureRisk(initialRisk);

      OrderSubmissionCommandV1 buy =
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
              "authoritative-session-buy",
              0L,
              0L);
      OrderPreviewV1 preview = initialized.preview(buy);
      check(preview.available(), "market-buy preview must be available");
      check(preview.reservation().isPresent(), "market-buy preview reservation");
      check(
          preview.reservation().get().referencePrice().raw() == 201_000L,
          "market-buy preview price");

      OrderResultV1 accepted = initialized.submit(buy);
      check(accepted.status() == OrderCommandStatusV1.ACCEPTED, "market buy accepted");
      OrderReadViewV1 acceptedView = requiredView(accepted);
      check(
          acceptedView.order().orderId().equals("ord-acct-beta-1"), "authoritative order identity");
      requireObservation(initialized, 1L, 1L, 0L);

      CashTradingAccountReadViewV1 reservedAccount = initialized.readAccount(ACCOUNT_ID);
      requireAccount(reservedAccount, 4_799_000L, 201_000L);
      CashTradingOrderReadViewV1 activeOrders =
          initialized.readOrders(
              ACCOUNT_ID,
              INSTRUMENT_ID,
              acceptedView.order().orderId(),
              CashTradingOrderScopeV1.ACTIVE);
      check(activeOrders.activeOrders().size() == 1, "active order read count");
      check(
          activeOrders.activeOrders().get(0).status() == OrderStatus.ACTIVE, "active order status");
      check(
          activeOrders.reservationStatus() == CashTradingMaterializationV1.MATERIALIZED,
          "active order reservation is materialized");
      check(
          activeOrders.eventHistoryStatus() == CashTradingMaterializationV1.MATERIALIZED,
          "active order events are materialized");
      check(activeOrders.orderViews().size() == 1, "active complete order count");
      check(
          activeOrders.orderViews().get(0).events().size() == 1,
          "active complete order event count");
      requireNoExposureRisk(initialized.readRisk(ACCOUNT_ID, "stock-risk-retail-2x-v1"));

      OrderCancelCommandV1 cancel =
          new OrderCancelCommandV1(
              ACCOUNT_ID,
              acceptedView.order().orderId(),
              acceptedView.order().version(),
              OrderStatus.CANCELLED,
              OrderReasonCode.USER_CANCELLED,
              0L,
              GENERATION,
              "authoritative-session-cancel",
              0L);
      OrderResultV1 cancelled = initialized.cancel(cancel);
      check(cancelled.status() == OrderCommandStatusV1.CANCELLED, "market buy cancelled");
      requireObservation(initialized, 2L, 1L, 0L);
      requireAccount(initialized.readAccount(ACCOUNT_ID), 5_000_000L, 0L);
      CashTradingOrderReadViewV1 terminalOrders =
          initialized.readOrders(
              ACCOUNT_ID,
              INSTRUMENT_ID,
              acceptedView.order().orderId(),
              CashTradingOrderScopeV1.TERMINAL);
      check(terminalOrders.activeOrders().isEmpty(), "cancelled order left active bucket");
      check(terminalOrders.terminalOrders().size() == 1, "cancelled order terminal count");
      check(
          terminalOrders.terminalOrders().get(0).status() == OrderStatus.CANCELLED,
          "cancelled order terminal status");

      snapshot = initialized.snapshot();
      check(snapshot.observation().sequence() == 2L, "snapshot observation sequence");
      check(!snapshot.snapshotJson().isEmpty(), "snapshot JSON must not be empty");
    } finally {
      initialized.close();
    }
    check(initialized.isClosed(), "initialized session closed");

    RustAuthoritativeCashSessionV1 fixtureSession =
        RustAuthoritativeCashSessionV1.restore(canonicalSnapshot.trim());
    try {
      CashTradingObservationV1 beforeReads = fixtureSession.observation();
      CashTradingAccountReadViewV1 alpha = fixtureSession.readAccount("acct-alpha");
      requireAccount(alpha, 20_292_000L, 100_000L);
      check(alpha.cash().minorUnits() == 20_392_000L, "alpha total cash");
      check(alpha.cashRestrictedShort().isZero(), "alpha restricted-short cash");
      check(alpha.cashSettlementHoldback().isZero(), "alpha settlement holdback");
      check(alpha.cashPayableReserve().isZero(), "alpha payable reserve");
      check(alpha.positions().size() == 2, "alpha position count");
      check(alpha.positions().get(0).instrumentId().equals("equity:aaa"), "alpha first instrument");
      check(alpha.positions().get(0).signedQuantityUnits() == 3L, "alpha first quantity");
      check(alpha.positions().get(0).lots().size() == 2, "alpha multi-lot count");
      check(alpha.positions().get(0).lots().get(0).lotId().equals("lot-b"), "alpha lot order");
      check(
          alpha.positions().get(0).lots().get(1).lotId().startsWith("lot-"),
          "alpha second lot identity");
      check(alpha.positions().get(0).lots().get(1).openedTick() == 1L, "alpha second lot tick");
      check(
          alpha.positions().get(0).lots().get(1).costPerUnit().minorUnits() == 101_000L,
          "alpha second lot cost");
      check(alpha.openReservations().size() == 1, "alpha open reservation count");
      check(alpha.openReservations().get(0).state() == ReservationState.HELD, "alpha held");
      check(alpha.recentFills().size() == 2, "alpha recent fill count");
      check(alpha.realizedPnl().available(), "alpha PnL availability");
      check(alpha.evidence().isPresent(), "alpha canonical evidence");
      check(
          alpha
              .evidence()
              .get()
              .snapshotStateHash()
              .equals(fixtureSession.observation().stateHash()),
          "alpha evidence hash");

      CashTradingOrderReadViewV1 allOrders =
          fixtureSession.readOrders("acct-alpha", null, null, CashTradingOrderScopeV1.ALL);
      check(allOrders.orderViews().size() == 5, "alpha all order count");
      check(allOrders.activeOrders().size() == 1, "alpha all active count");
      check(allOrders.terminalOrders().size() == 4, "alpha all terminal count");
      check(
          allOrders.fullOrderStatus() == CashTradingMaterializationV1.MATERIALIZED,
          "alpha complete order materialization");
      check(
          allOrders.reservationStatus() == CashTradingMaterializationV1.MATERIALIZED,
          "alpha reservation materialization");
      check(
          allOrders.eventHistoryStatus() == CashTradingMaterializationV1.MATERIALIZED,
          "alpha event materialization");

      CashTradingOrderReadViewV1 active =
          fixtureSession.readOrders("acct-alpha", null, null, CashTradingOrderScopeV1.ACTIVE);
      check(active.orderViews().size() == 1, "alpha active scope");
      CashTradingOrderReadViewV1 terminal =
          fixtureSession.readOrders("acct-alpha", null, null, CashTradingOrderScopeV1.TERMINAL);
      check(terminal.orderViews().size() == 4, "alpha terminal scope");
      CashTradingOrderReadViewV1 exact =
          fixtureSession.readOrders(
              "acct-alpha", "equity:aaa", "ord-acct-alpha-3", CashTradingOrderScopeV1.ALL);
      check(exact.orderViews().size() == 1, "alpha exact order count");
      check(
          exact.orderViews().get(0).order().status() == OrderStatus.PARTIALLY_FILLED_CANCELLED,
          "alpha exact order status");
      check(
          exact.orderViews().get(0).reservation().get().state() == ReservationState.RELEASED,
          "alpha exact reservation state");
      check(exact.orderViews().get(0).events().size() == 2, "alpha exact event count");
      check(fixtureSession.observation().equals(beforeReads), "fixture reads do not advance");

      expectFailure(
          () -> fixtureSession.readAccount("acct-missing"),
          "SXB-LIVE-ACCOUNT-UNKNOWN",
          "unknown account");
      expectFailure(
          () ->
              fixtureSession.readOrders(
                  "acct-alpha", "equity:unknown", null, CashTradingOrderScopeV1.ALL),
          "SXB-LIVE-ORDER-INSTRUMENT",
          "unknown order instrument");
      String tampered =
          canonicalSnapshot
              .trim()
              .replaceFirst(
                  "\"schema_version\":1,\"canonical_encoding_version\":1",
                  "\"schema_version\":2,\"canonical_encoding_version\":1");
      expectFailure(
          () -> RustAuthoritativeCashSessionV1.restore(tampered),
          "SXB-LIVE-CANONICAL",
          "tampered canonical snapshot");
    } finally {
      fixtureSession.close();
    }

    RustAuthoritativeCashSessionV1 restored =
        RustAuthoritativeCashSessionV1.restore(snapshot.snapshotJson());
    try {
            // ABI10 恢复打开一个新的句柄命令序列，同时保留规范状态。
      requireObservation(restored, 0L, 1L, 0L);
      check(
          restored.observation().stateHash().equals(snapshot.observation().stateHash()),
          "restored state hash");
      requireAccount(restored.readAccount(ACCOUNT_ID), 5_000_000L, 0L);
      CashTradingOrderReadViewV1 restoredOrders =
          restored.readOrders(ACCOUNT_ID, INSTRUMENT_ID, "ord-acct-beta-1");
      check(restoredOrders.activeOrders().isEmpty(), "restored order is not active");
      check(restoredOrders.terminalOrders().size() == 1, "restored terminal order count");
      check(
          restoredOrders.terminalOrders().get(0).status() == OrderStatus.CANCELLED,
          "restored terminal order status");
    } finally {
      restored.close();
    }
    check(restored.isClosed(), "restored session closed");
    return "AUTHORITATIVE_CASH_SESSION=PASS"
        + " scenarios=initialize,market-buy,cancel,account-read,order-read,risk,snapshot,"
        + "restore,close"
        + " materialized=cash-five-buckets,positions,lots,open-reservations,recent-fills,"
        + "canonical-evidence,full-orders,risk"
        + " notMaterialized=ledger-partition-version,ledger-hash,withdrawable-cash";
  }

  private static void requireObservation(
      RustAuthoritativeCashSessionV1 session, long sequence, long dayId, long tick) {
    check(session.observation().sequence() == sequence, "observation sequence");
    check(session.observation().dayId() == dayId, "observation day");
    check(session.observation().tick() == tick, "observation tick");
    check(session.observation().generationId().equals(GENERATION), "observation generation");
  }

  private static void requireAccount(
      CashTradingAccountReadViewV1 account, long freeMinorUnits, long reservedMinorUnits) {
    check(account.cashFree().minorUnits() == freeMinorUnits, "account free cash");
    check(account.orderReserved().minorUnits() == reservedMinorUnits, "account reserved cash");
    check(
        account.cash().minorUnits() == Math.addExact(freeMinorUnits, reservedMinorUnits),
        "account total cash closure");
  }

  private static void requireNoExposureRisk(StockRiskResultV1 risk) {
    check(risk.status() == StockRiskResultV1.Status.AVAILABLE, "risk availability");
    check(risk.snapshot().isPresent(), "risk snapshot presence");
    check(
        risk.snapshot().get().status() == StockRiskStatusV1.NO_EXPOSURE, "risk no-exposure status");
    check(risk.snapshot().get().positions().isEmpty(), "risk no-exposure positions");
  }

  private static OrderReadViewV1 requiredView(OrderResultV1 result) {
    return result
        .orderView()
        .orElseThrow(() -> new IllegalStateException("authoritative order view is missing"));
  }

  private static void expectFailure(Runnable operation, String diagnosticCode, String label) {
    try {
      operation.run();
    } catch (LiveRuntimeClientException expected) {
      check(
          diagnosticCode.equals(expected.diagnosticCode()),
          label + " expected " + diagnosticCode + " but saw " + expected.diagnosticCode());
      return;
    }
    throw new IllegalStateException(label + " did not fail");
  }

  private static void check(boolean condition, String message) {
    if (!condition) {
      throw new IllegalStateException(message);
    }
  }
}
