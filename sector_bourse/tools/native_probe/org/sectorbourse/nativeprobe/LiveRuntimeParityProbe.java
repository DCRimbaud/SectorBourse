/*
 * 职责：在同一 fixture 和命令序列上比较 Java runtime 与 ABI12 typed client。
 * 边界：任一字段、状态、金额或事件不一致即失败；双方会话必须在返回前关闭。
 * 风险：该 parity 工具不证明真实游戏线程、正式存档或进程重启行为。
 * 最近修改：2026-12-19 15:26:51 +08:00
 */

package org.sectorbourse.nativeprobe;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.adapters.starsector.market.StarsectorRuntimeCompositionIdentityPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorLedgerDigestPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1;
import org.sectorbourse.bootstrap.runtime.CoreSessionBootstrapSpecV1;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimeBootstrapFactory;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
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
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderEventV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.ReservationV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.CashTradingKernelCommandPortV1;

/**
 * 用于统一现金交易命令端口的交叉实现平价工具。
 */
public final class LiveRuntimeParityProbe {
  private static final String ACCOUNT_ID = "acct-beta";
  private static final String INSTRUMENT_ID = "equity:bbb";
  private static final GenerationId GENERATION = GenerationId.of(1L);
  private static final long REFERENCE_PRICE = 200_000L;
  private static final long BID_PRICE = 199_000L;
  private static final long ASK_PRICE = 201_000L;

  private LiveRuntimeParityProbe() {}

    /**
    * 运行一次性跨语言一致性校验场景。
   * @param liveConfigJson 精确 ABI10 实时运行时配置
   * @return 稳定通证总结
   */
  public static String run(String liveConfigJson) {
    Objects.requireNonNull(liveConfigJson, "liveConfigJson");
    CoreSessionRuntime javaRuntime = createJavaRuntime();
    try {
      LiveRuntimeClientV1 rustRuntime = LiveRuntimeClientV1.initialize(liveConfigJson);
      try {
        CashTradingKernelCommandPortV1 javaPort = javaRuntime;
        CashTradingKernelCommandPortV1 rustPort = rustRuntime;
        requireSame(
            "initial generation",
            javaRuntime.identity().generationId(),
            rustRuntime.observation().generation());
        requireSame(
            "initial day",
            javaRuntime.currentMarketState().get().snapshot().dayId(),
            rustRuntime.observation().dayId());
        requireSame(
            "initial tick",
            javaRuntime.currentMarketState().get().snapshot().tick(),
            rustRuntime.observation().tick());

        OrderSubmissionCommandV1 marketBuy =
            submission(
                OrderType.MARKET, null, Quantity.ofUnits(1L), "core-runtime-parity-market-buy");
        OrderPreviewV1 javaMarketPreview = javaPort.preview(marketBuy);
        OrderPreviewV1 rustMarketPreview = rustPort.preview(marketBuy);
        comparePreview("market preview", javaMarketPreview, rustMarketPreview);
        requireKnownPreviewIdentityDifference(
            "market preview", javaMarketPreview, rustMarketPreview, "ord-acct-beta-1");

        OrderResultV1 javaMarketResult = javaPort.submit(marketBuy);
        OrderResultV1 rustMarketResult = rustPort.submit(marketBuy);
        compareResult("market submit", javaMarketResult, rustMarketResult);
        assertEquals(
            "market submit order identity",
            "ord-acct-beta-1",
            requiredView(javaMarketResult).order().orderId());

        OrderSubmissionCommandV1 limitBuy =
            submission(
                OrderType.LIMIT,
                Price.ofRaw(205_000L),
                Quantity.ofUnits(1L),
                "core-runtime-parity-limit-buy");
        OrderPreviewV1 javaLimitPreview = javaPort.preview(limitBuy);
        OrderPreviewV1 rustLimitPreview = rustPort.preview(limitBuy);
        comparePreview("limit preview", javaLimitPreview, rustLimitPreview);
        requireKnownPreviewIdentityDifference(
            "limit preview", javaLimitPreview, rustLimitPreview, "ord-acct-beta-2");

        OrderResultV1 javaLimitResult = javaPort.submit(limitBuy);
        OrderResultV1 rustLimitResult = rustPort.submit(limitBuy);
        compareResult("limit submit", javaLimitResult, rustLimitResult);
        assertEquals(
            "limit submit order identity",
            "ord-acct-beta-2",
            requiredView(javaLimitResult).order().orderId());

        OrderReadViewV1 javaMarketView = requiredView(javaMarketResult);
        OrderCancelCommandV1 cancel =
            new OrderCancelCommandV1(
                ACCOUNT_ID,
                javaMarketView.order().orderId(),
                javaMarketView.order().version(),
                OrderStatus.CANCELLED,
                OrderReasonCode.USER_CANCELLED,
                0L,
                GENERATION,
                "core-runtime-parity-cancel",
                0L);
        OrderResultV1 javaCancelResult = javaPort.cancel(cancel);
        OrderResultV1 rustCancelResult = rustPort.cancel(cancel);
        compareResult("cancel", javaCancelResult, rustCancelResult);

        OrderSubmissionCommandV1 insufficientCash =
            submission(
                OrderType.MARKET,
                null,
                Quantity.ofUnits(1_000L),
                "core-runtime-parity-insufficient-cash");
        OrderResultV1 javaRejected = javaPort.submit(insufficientCash);
        OrderResultV1 rustRejected = rustPort.submit(insufficientCash);
        compareResult("reject", javaRejected, rustRejected);
        assertEquals("reject status", OrderCommandStatusV1.REJECTED, javaRejected.status());
        assertEquals(
            "reject reason",
            OrderReasonCode.INSUFFICIENT_CASH,
            javaRejected.reasonCode().orElse(null));

        return "CORE_RUNTIME_PARITY=PASS scenarios=market-buy,limit-gtc,cancel,reject"
            + " compared=preview,reservation,order,events,reason"
            + " excluded=preview-order-identity,runtime-id,state-hash,market-volume";
      } finally {
        rustRuntime.close();
      }
    } finally {
      javaRuntime.close();
    }
  }

  private static void comparePreview(
      String label, OrderPreviewV1 javaPreview, OrderPreviewV1 rustPreview) {
    requireSame(label + " availability", javaPreview.available(), rustPreview.available());
    requireSame(
        label + " reason",
        javaPreview.reasonCode().orElse(null),
        rustPreview.reasonCode().orElse(null));
    requireSame(
        label + " reservation presence",
        javaPreview.reservation().isPresent(),
        rustPreview.reservation().isPresent());
    if (javaPreview.reservation().isPresent()) {
      compareReservation(
          label + " reservation",
          javaPreview.reservation().get(),
          rustPreview.reservation().get(),
          false);
    }
  }

  private static void compareResult(
      String label, OrderResultV1 javaResult, OrderResultV1 rustResult) {
    requireSame(label + " status", javaResult.status(), rustResult.status());
    requireSame(
        label + " result reason",
        javaResult.reasonCode().orElse(null),
        rustResult.reasonCode().orElse(null));
    requireSame(
        label + " recovery evidence",
        javaResult.recoveryEvidence().orElse(null),
        rustResult.recoveryEvidence().orElse(null));
    requireSame(
        label + " order view presence",
        javaResult.orderView().isPresent(),
        rustResult.orderView().isPresent());
    if (!javaResult.orderView().isPresent()) {
      return;
    }
    OrderReadViewV1 javaView = javaResult.orderView().get();
    OrderReadViewV1 rustView = rustResult.orderView().get();
    compareOrder(label + " order", javaView.order(), rustView.order());
    requireSame(
        label + " reservation presence",
        javaView.reservation().isPresent(),
        rustView.reservation().isPresent());
    if (javaView.reservation().isPresent()) {
      compareReservation(
          label + " reservation", javaView.reservation().get(), rustView.reservation().get(), true);
    }
    compareEvents(label + " events", javaView.events(), rustView.events());
  }

  private static void compareOrder(String label, OrderV2 javaOrder, OrderV2 rustOrder) {
    requireSame(label + " account", javaOrder.accountId(), rustOrder.accountId());
    requireSame(label + " generation", javaOrder.generationId(), rustOrder.generationId());
    requireSame(label + " id", javaOrder.orderId(), rustOrder.orderId());
    requireSame(label + " instrument", javaOrder.instrumentId(), rustOrder.instrumentId());
    requireSame(label + " type", javaOrder.orderType(), rustOrder.orderType());
    requireSame(label + " side", javaOrder.side(), rustOrder.side());
    requireSame(
        label + " requested quantity",
        javaOrder.requestedQuantity(),
        rustOrder.requestedQuantity());
    requireSame(
        label + " remaining quantity",
        javaOrder.remainingQuantity(),
        rustOrder.remainingQuantity());
    requireSame(
        label + " limit price",
        javaOrder.limitPrice().orElse(null),
        rustOrder.limitPrice().orElse(null));
    requireSame(
        label + " trigger price",
        javaOrder.triggerPrice().orElse(null),
        rustOrder.triggerPrice().orElse(null));
    requireSame(
        label + " protection",
        javaOrder.protectionBps().orElse(null),
        rustOrder.protectionBps().orElse(null));
    requireSame(label + " tif", javaOrder.timeInForce(), rustOrder.timeInForce());
    requireSame(label + " status", javaOrder.status(), rustOrder.status());
    requireSame(
        label + " reservation id",
        javaOrder.reservationId().orElse(null),
        rustOrder.reservationId().orElse(null));
    requireSame(label + " fill policy", javaOrder.fillPolicy(), rustOrder.fillPolicy());
    requireSame(label + " version", javaOrder.version(), rustOrder.version());
    requireSame(label + " idempotency key", javaOrder.idempotencyKey(), rustOrder.idempotencyKey());
    requireSame(label + " created moment", javaOrder.createdMoment(), rustOrder.createdMoment());
    requireSame(label + " sequence", javaOrder.sequenceNo(), rustOrder.sequenceNo());
    requireSame(
        label + " global sequence", javaOrder.globalSequenceNo(), rustOrder.globalSequenceNo());
    requireSame(
        label + " reason",
        javaOrder.reasonCode().orElse(null),
        rustOrder.reasonCode().orElse(null));
  }

  private static void compareReservation(
      String label,
      ReservationV1 javaReservation,
      ReservationV1 rustReservation,
      boolean compareIdentity) {
    if (compareIdentity) {
      requireSame(
          label + " reservation id",
          javaReservation.reservationId(),
          rustReservation.reservationId());
      requireSame(label + " order id", javaReservation.orderId(), rustReservation.orderId());
    }
    requireSame(label + " account", javaReservation.accountId(), rustReservation.accountId());
    requireSame(
        label + " generation", javaReservation.generationId(), rustReservation.generationId());
    requireSame(
        label + " instrument", javaReservation.instrumentId(), rustReservation.instrumentId());
    requireSame(label + " kind", javaReservation.kind(), rustReservation.kind());
    requireSame(
        label + " reserved quantity",
        javaReservation.reservedQuantity(),
        rustReservation.reservedQuantity());
    requireSame(
        label + " reference price",
        javaReservation.referencePrice(),
        rustReservation.referencePrice());
    requireSame(label + " margin", javaReservation.marginAmount(), rustReservation.marginAmount());
    requireSame(label + " fee", javaReservation.feeBuffer(), rustReservation.feeBuffer());
    requireSame(label + " impact", javaReservation.impactBuffer(), rustReservation.impactBuffer());
    requireSame(label + " cash buffer", javaReservation.cashBuffer(), rustReservation.cashBuffer());
    requireSame(
        label + " total cash",
        javaReservation.totalCashReservation(),
        rustReservation.totalCashReservation());
    requireSame(
        label + " risk policy id", javaReservation.riskPolicyId(), rustReservation.riskPolicyId());
    requireSame(
        label + " risk policy hash",
        javaReservation.riskPolicyHash(),
        rustReservation.riskPolicyHash());
    requireSame(
        label + " reservation version",
        javaReservation.reservationVersion(),
        rustReservation.reservationVersion());
    requireSame(
        label + " created moment",
        javaReservation.createdMoment(),
        rustReservation.createdMoment());
    requireSame(label + " state", javaReservation.state(), rustReservation.state());
  }

  private static void compareEvents(
      String label, List<OrderEventV1> javaEvents, List<OrderEventV1> rustEvents) {
    requireSame(label + " count", javaEvents.size(), rustEvents.size());
    for (int index = 0; index < javaEvents.size(); index++) {
      OrderEventV1 javaEvent = javaEvents.get(index);
      OrderEventV1 rustEvent = rustEvents.get(index);
      String eventLabel = label + "[" + index + "]";
      requireSame(eventLabel + " id", javaEvent.eventId(), rustEvent.eventId());
      requireSame(eventLabel + " order id", javaEvent.orderId(), rustEvent.orderId());
      requireSame(eventLabel + " sequence", javaEvent.eventSequence(), rustEvent.eventSequence());
      requireSame(
          eventLabel + " from",
          javaEvent.fromStatus().orElse(null),
          rustEvent.fromStatus().orElse(null));
      requireSame(eventLabel + " to", javaEvent.toStatus(), rustEvent.toStatus());
      requireSame(eventLabel + " tick", javaEvent.tick(), rustEvent.tick());
      requireSame(
          eventLabel + " attempt",
          javaEvent.attemptId().orElse(null),
          rustEvent.attemptId().orElse(null));
      requireSame(
          eventLabel + " reservation delta",
          javaEvent.reservationDelta(),
          rustEvent.reservationDelta());
      requireSame(
          eventLabel + " trade",
          javaEvent.tradeId().orElse(null),
          rustEvent.tradeId().orElse(null));
      requireSame(
          eventLabel + " reason",
          javaEvent.reasonCode().orElse(null),
          rustEvent.reasonCode().orElse(null));
      requireSame(
          eventLabel + " correlation", javaEvent.correlationId(), rustEvent.correlationId());
      requireSame(
          eventLabel + " snapshot hash",
          javaEvent.snapshotHash().orElse(null),
          rustEvent.snapshotHash().orElse(null));
    }
  }

  private static void requireKnownPreviewIdentityDifference(
      String label, OrderPreviewV1 javaPreview, OrderPreviewV1 rustPreview, String rustOrderId) {
    ReservationV1 javaReservation =
        javaPreview
            .reservation()
            .orElseThrow(() -> new IllegalStateException(label + " Java reservation is missing"));
    ReservationV1 rustReservation =
        rustPreview
            .reservation()
            .orElseThrow(() -> new IllegalStateException(label + " Rust reservation is missing"));
    if (!javaReservation.orderId().startsWith("preview-")
        || !javaReservation.reservationId().equals("res-" + javaReservation.orderId())
        || !rustReservation.orderId().equals(rustOrderId)
        || !rustReservation.reservationId().equals("res-" + rustOrderId)
        || javaReservation.orderId().equals(rustReservation.orderId())) {
      throw new IllegalStateException(
          label
              + " preview identity does not match the documented Java/Rust difference: Java="
              + javaReservation.orderId()
              + " Rust="
              + rustReservation.orderId());
    }
  }

  /** 创建一个与 Rust parity fixture 对齐的 Java 交易运行时。 */
  static CoreSessionRuntime createJavaRuntime() {
    CoreSessionBootstrapSpecV1 spec =
        new CoreSessionBootstrapSpecV1(
            "java-runtime-parity",
            GENERATION,
            INSTRUMENT_ID,
            1L,
            2,
            Price.ofRaw(REFERENCE_PRICE),
            Price.ofRaw(BID_PRICE),
            Price.ofRaw(ASK_PRICE),
            1000L,
            500L,
            1000L,
            impactPolicy(),
            reservationPolicy(),
            Arrays.asList(openingTransaction()));
    return CoreSessionRuntimeBootstrapFactory.create(
        spec,
        StarsectorLedgerDigestPortV1.INSTANCE,
        StarsectorRuntimeCompositionIdentityPortV1.INSTANCE);
  }

  private static OrderSubmissionCommandV1 submission(
      OrderType orderType, Price limitPrice, Quantity quantity, String idempotencyKey) {
    return new OrderSubmissionCommandV1(
        ACCOUNT_ID,
        INSTRUMENT_ID,
        orderType,
        OrderSide.BUY,
        quantity,
        limitPrice,
        null,
        null,
        TimeInForce.GTC,
        GENERATION,
        idempotencyKey,
        0L,
        0L);
  }

  private static LedgerTransaction openingTransaction() {
    Money amount = Money.ofCredits(500L);
    return new LedgerTransaction(
        "java-runtime-parity-opening",
        ACCOUNT_ID,
        "java-runtime-parity-opening-idem",
        0L,
        LedgerTransactionKind.OPENING_BALANCE,
        LedgerStatus.COMMITTED,
        null,
        "java-runtime-parity/opening",
        Arrays.asList(
            LedgerPosting.debit(AccountCode.CASH_FREE, amount),
            LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, amount)));
  }

  private static FillImpactTransitionPolicyV1 impactPolicy() {
    return FillImpactTransitionPolicyV1.create(
        RatePpm.ofUnitInterval(1_000_000L),
        RateBps.ofBps(400L),
        RateBps.ofMinorUnits(100L),
        RateBps.ofMinorUnits(0L),
        FillImpactTransitionPolicyV1.LIQUIDITY_MATH_VERSION);
  }

  private static OrderReservationPolicyV1 reservationPolicy() {
    return new OrderReservationPolicyV1(
        "cash-standard",
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }

  private static OrderReadViewV1 requiredView(OrderResultV1 result) {
    return result
        .orderView()
        .orElseThrow(() -> new IllegalStateException("parity order view is missing"));
  }

  private static void requireSame(String label, Object expected, Object actual) {
    if (!Objects.equals(expected, actual)) {
      throw new IllegalStateException(
          label + " differs: Java/Rust expected=" + expected + " actual=" + actual);
    }
  }

  private static void assertEquals(String label, Object expected, Object actual) {
    requireSame(label, expected, actual);
  }
}
