/*
 * 职责：用纯 Java 检查 authoritative cash-session DTO、生命周期和缺失字段语义。
 * 边界：只使用伪传输与内存 fixture；不加载 `DLL`、不访问游戏、正式存档或生产写权威。
 * 风险：真实 `DLL`、`owner thread`、close 重入和 JNI 错误未覆盖。
 */

package org.sectorbourse.adapters.starsector.nativebridge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.risk.StockRiskStatusV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadPortV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingKernelCommandPortV1;
import org.sectorbourse.contracts.runtime.CashTradingMaterializationV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderReadPortV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderScopeV1;
import org.sectorbourse.contracts.runtime.CashTradingRiskReadPortV1;

/**
 * 仅确定性 Java 检查隔离的 Rust 权威现金会话。
 */
public final class RustAuthoritativeCashSessionV1ContractSelfTest {
  private static final long HANDLE_ID = 7L;
  private static final String HASH_A = repeat('a');
  private static final String HASH_B = repeat('b');
  private static final String RISK_POLICY_HASH =
      "3d1e92f5e496039760a8d26bb31419151ba595e4ae1dc076c23dc205b2c09b7e";
  private static final GenerationId GENERATION = GenerationId.of(1L);

  private RustAuthoritativeCashSessionV1ContractSelfTest() {}

    /**
   * 将每个仅 Java 检查作为独立命令运行。
   * @param arguments 被忽略
   */
  public static void main(String[] arguments) {
    run();
  }

    /**
   * 运行每个仅 Java 的权威会话合约检查。
   */
  public static void run() {
    FakeTransport transport = new FakeTransport();
    transport.initialize = envelope("INITIALIZED", 0L, HASH_A, null, null);
    RustAuthoritativeCashSessionV1 session =
        RustAuthoritativeCashSessionV1.initialize("{}", transport);
    CashTradingKernelCommandPortV1 commandPort = session;
    CashTradingAccountReadPortV1 accountPort = session;
    CashTradingOrderReadPortV1 orderPort = session;
    CashTradingRiskReadPortV1 riskPort = session;
    check(session.observation().sequence() == 0L, "initial observation");

    transport.accountSnapshot = accountSnapshotResponse(0L, HASH_A);
    CashTradingAccountReadViewV1 account = accountPort.readAccount("acct-alpha");
    check(account.cash().minorUnits() == 1_000_000L, "account total cash");
    check(account.cashFree().minorUnits() == 800_000L, "account free cash");
    check(account.ledgerVersion().getAsLong() == 7L, "account ledger version");
    check(
        account.ledgerHash().get().equals(HASH_A),
        "account ledger hash");
    check(account.orderReserved().minorUnits() == 200_000L, "account reserved cash");
    check(account.positions().size() == 1, "account position count");
    check(account.positions().get(0).quantity().units() == 3L, "account quantity");
    check(account.positions().get(0).lotCount() == 2L, "account aggregate lot count");
    check(account.positions().get(0).lots().size() == 2, "account materialized lot count");
    check(account.openReservations().size() == 1, "open reservation count");
    check(account.recentFills().size() == 1, "recent fill count");
    check(account.recentLedgerEvents().size() == 1, "recent ledger event count");
    check(account.recentLedgerEvents().get(0).gameDay() == 1L, "recent ledger game day");
    check(
        account.recentLedgerEvents().get(0).cashFreeMinorDelta() == 125_000L,
        "recent ledger free-cash delta");
    check(account.evidence().isPresent(), "account canonical evidence");
    check(account.realizedPnl().available(), "account PnL availability");
    check(
        account.ledgerVersionStatus() == CashTradingMaterializationV1.MATERIALIZED,
        "ledger version is materialized");
    check(
        account.ledgerHashStatus() == CashTradingMaterializationV1.MATERIALIZED,
        "ledger hash is materialized");
    check(
        account.positionLotsStatus() == CashTradingMaterializationV1.MATERIALIZED,
        "position lots are materialized");
    check(
        account.openReservationsStatus() == CashTradingMaterializationV1.MATERIALIZED,
        "open reservations are materialized");
    check(
        account.recentFillsStatus() == CashTradingMaterializationV1.MATERIALIZED,
        "recent fills are materialized");
    check(
        account.evidenceStatus() == CashTradingMaterializationV1.MATERIALIZED,
        "canonical evidence is materialized");
    check(
        account.availableToWithdrawStatus() == CashTradingMaterializationV1.UNSUPPORTED,
        "withdrawable cash is explicitly unsupported");

    transport.orderSnapshot = orderSnapshotResponse(0L, HASH_A);
    CashTradingOrderReadViewV1 orders =
        orderPort.readOrders("acct-alpha", null, null, CashTradingOrderScopeV1.ALL);
    check(orders.activeOrders().size() == 1, "active order count");
    check(orders.terminalOrders().isEmpty(), "terminal order count");
    CashTradingOrderReadViewV1.SummaryV1 order = orders.activeOrders().get(0);
    check(order.orderId().equals("ord-session-1"), "order identity");
    check(order.instrumentId().equals("equity:aaa"), "order instrument");
    check(order.side() == OrderSide.BUY, "order side");
    check(order.orderType() == OrderType.LIMIT, "order type");
    check(order.limitPrice().get().raw() == 50_000L, "order limit price");
    check(order.version() == 1L, "order version");
    check(
        orders.fullOrderStatus() == CashTradingMaterializationV1.MATERIALIZED,
        "full order is materialized");
    check(
        orders.reservationStatus() == CashTradingMaterializationV1.MATERIALIZED,
        "reservation is materialized");
    check(
        orders.eventHistoryStatus() == CashTradingMaterializationV1.MATERIALIZED,
        "events are materialized");
    check(orders.orderViews().size() == 1, "complete order view count");
    check(orders.orderViews().get(0).events().size() == 1, "complete order event count");

    transport.readRisk = riskResponse(0L, HASH_A);
    StockRiskResultV1 risk = riskPort.readRisk("acct-alpha", "stock-risk-retail-2x-v1");
    check(risk.status() == StockRiskResultV1.Status.AVAILABLE, "risk availability");
    check(
        risk.snapshot().get().status() == StockRiskStatusV1.NO_EXPOSURE, "risk no-exposure status");

    OrderSubmissionCommandV1 command =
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
            GENERATION,
            "abi-buy",
            0L,
            0L);
    String accepted = readFixture("live-order-submit-result-v1.json");
    transport.submit = orderEnvelope("APPLIED", 1L, HASH_B, accepted);
    check(
        commandPort.submit(command).status() == OrderCommandStatusV1.ACCEPTED,
        "accepted command");
    transport.submit =
        orderEnvelope(
            "REPLAYED",
            1L,
            HASH_B,
            accepted.replaceFirst("\"orderStatus\":\"ACCEPTED\"", "\"orderStatus\":\"REPLAYED\""));
    check(
        commandPort.submit(command).status() == OrderCommandStatusV1.REPLAYED,
        "replayed command");
    check(session.observation().sequence() == 1L, "replay keeps sequence");

    transport.accountSnapshot = accountSnapshotResponse(2L, HASH_A);
    expectFailure(
        () -> session.readAccount("acct-alpha"),
        LiveRuntimeClientV1.STATE_FENCE_DIAGNOSTIC,
        "read view fence");
    check(session.observation().sequence() == 1L, "failed read does not advance observation");

    transport.accountSnapshot =
        accountSnapshotResponse(1L, HASH_B)
            .replace(
                "\"cash\":{\"freeMinorUnits\":800000", "\"cashRemoved\":{\"freeMinorUnits\":800000");
    expectFailure(
        () -> session.readAccount("acct-alpha"),
        LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
        "missing cash fails closed");

    transport.accountSnapshot =
        accountSnapshotResponse(1L, HASH_B)
            .replace("\"totalMinorUnits\":1000000", "\"totalMinorUnits\":1000001");
    expectFailure(
        () -> session.readAccount("acct-alpha"),
        LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
        "cash bucket closure fails closed");

    transport.accountSnapshot =
        accountSnapshotResponse(1L, HASH_B)
            .replace("\"totalMinorUnits\":1000000", "\"totalMinorUnits\":9223372036854775808");
    expectFailure(
        () -> session.readAccount("acct-alpha"),
        LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
        "overflowing Java long fails closed");

    transport.accountSnapshot =
        accountSnapshotResponse(1L, HASH_B)
            .replace("\"accountId\":\"acct-alpha\"", "\"accountId\":\"acct-alpha\",\"unknown\":1");
    expectFailure(
        () -> session.readAccount("acct-alpha"),
        LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
        "unknown account field fails closed");

    transport.accountSnapshot =
        accountSnapshotResponse(1L, HASH_B)
            .replace(
                "\"accountId\":\"acct-alpha\"",
                "\"accountId\":\"acct-alpha\",\"accountId\":\"acct-alpha\"");
    expectFailure(
        () -> session.readAccount("acct-alpha"),
        LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
        "duplicate account field fails closed");

    transport.accountSnapshot =
        accountSnapshotResponse(1L, HASH_B)
            .replace("\"freeMinorUnits\":800000", "\"freeMinorUnits\":\"800000\"");
    expectFailure(
        () -> session.readAccount("acct-alpha"),
        LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
        "wrong cash bucket type fails closed");

    transport.accountSnapshot =
        accountSnapshotResponse(1L, HASH_B)
            .replace(
                "\"snapshotStateHash\":\"" + HASH_B + "\"",
                "\"snapshotStateHash\":\"" + HASH_A + "\"");
    expectFailure(
        () -> session.readAccount("acct-alpha"),
        LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
        "tampered evidence fails closed");

    transport.accountSnapshot =
        accountSnapshotResponse(1L, HASH_B)
            .replace(
                "\"reservationId\":\"res-ord-session-1\",\"accountId\":\"acct-alpha\","
                    + "\"generationId\":\"0000000001\"",
                "\"reservationId\":\"res-ord-session-1\",\"accountId\":\"acct-alpha\","
                    + "\"generationId\":\"0000000002\"");
    expectFailure(
        () -> session.readAccount("acct-alpha"),
        LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
        "cross-generation reservation fails closed");

    transport.orderSnapshot =
        orderSnapshotResponse(1L, HASH_B)
            .replace("\"scope\":\"ALL\"", "\"scope\":\"ALL\",\"unknown\":1");
    expectFailure(
        () -> session.readOrders("acct-alpha", null, null, CashTradingOrderScopeV1.ALL),
        LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
        "unknown order field fails closed");

    transport.orderSnapshot =
        orderSnapshotResponse(1L, HASH_B)
            .replace("\"scope\":\"ALL\"", "\"scope\":\"ALL\",\"scope\":\"ALL\"");
    expectFailure(
        () -> session.readOrders("acct-alpha", null, null, CashTradingOrderScopeV1.ALL),
        LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
        "duplicate order field fails closed");

    transport.orderSnapshot =
        orderSnapshotResponse(1L, HASH_B)
            .replace("\"events\":[" + eventJson() + "]", "\"events\":[1]");
    expectFailure(
        () -> session.readOrders("acct-alpha", null, null, CashTradingOrderScopeV1.ALL),
        LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
        "non-object event element fails closed");

    transport.orderSnapshot =
        orderSnapshotResponse(1L, HASH_B)
            .replace(
                "\"reservationId\":\"res-ord-session-1\",\"accountId\":\"acct-alpha\","
                    + "\"generationId\":\"0000000001\"",
                "\"reservationId\":\"res-ord-session-1\",\"accountId\":\"acct-alpha\","
                    + "\"generationId\":\"0000000002\"");
    expectFailure(
        () -> session.readOrders("acct-alpha", null, null, CashTradingOrderScopeV1.ALL),
        LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
        "cross-generation order reservation fails closed");

    transport.orderSnapshot =
        orderSnapshotResponse(1L, HASH_B)
            .replace(
                "\"accountId\":\"acct-alpha\",\"generationId\":\"0000000001\",\"orderId\"",
                "\"accountId\":\"acct-alpha\",\"generationId\":\"0000000002\",\"orderId\"");
    expectFailure(
        () -> session.readOrders("acct-alpha", null, null, CashTradingOrderScopeV1.ALL),
        LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
        "cross-generation order fails closed");

    AtomicReference<Throwable> ownerFailure = new AtomicReference<Throwable>();
    Thread otherThread =
        new Thread(
            () -> {
              try {
                session.snapshot();
              } catch (Throwable failure) {
                ownerFailure.set(failure);
              }
            },
            "authoritative-session-non-owner");
    otherThread.start();
    join(otherThread);
    check(
        ownerFailure.get() instanceof LiveRuntimeClientException
            && ((LiveRuntimeClientException) ownerFailure.get())
                .diagnosticCode()
                .equals(LiveRuntimeClientV1.THREAD_DIAGNOSTIC),
        "owner-thread rejection");
    AtomicReference<Throwable> closeFailure = new AtomicReference<Throwable>();
    Thread closeThread =
        new Thread(
            () -> {
              try {
                session.close();
              } catch (Throwable failure) {
                closeFailure.set(failure);
              }
            },
            "authoritative-session-non-owner-close");
    closeThread.start();
    join(closeThread);
    check(
        closeFailure.get() instanceof LiveRuntimeClientException
            && ((LiveRuntimeClientException) closeFailure.get())
                .diagnosticCode()
                .equals(LiveRuntimeClientV1.THREAD_DIAGNOSTIC),
        "non-owner close rejection");
    check(!session.isClosed(), "non-owner close must not latch");

    transport.close = envelope("CLOSED", 1L, HASH_B, null, null);
    session.close();
    session.close();
    check(session.isClosed(), "session closed");
    check(transport.closeCalls.get() == 1, "duplicate close is local no-op");
    expectFailure(
        session::snapshot,
        LiveRuntimeClientV1.CLOSED_DIAGNOSTIC,
        "closed session rejects snapshot");
  }

  private static String accountSnapshotResponse(long sequence, String hash) {
    String result =
        "{\"accountId\":\"acct-alpha\","
            + "\"cash\":{\"freeMinorUnits\":800000,\"reservedOrderMinorUnits\":200000,"
            + "\"restrictedShortMinorUnits\":0,\"settlementHoldbackMinorUnits\":0,"
            + "\"payableReserveMinorUnits\":0,\"totalMinorUnits\":1000000,"
            + "\"ledgerVersion\":7,\"ledgerHash\":\""
            + HASH_A
            + "\"},"
            + "\"positions\":[{\"instrumentId\":\"equity:aaa\",\"quantityUnits\":3,"
            + "\"costMinorUnits\":297000,\"lots\":["
            + lotJson("lot-b", 1L, 95000L)
            + ","
            + lotJson("lot-c", 2L, 101000L)
            + "]}],"
            + "\"openReservations\":["
            + reservationJson()
            + "],"
            + "\"recentFills\":[{\"fillId\":\"fill-1\",\"orderId\":\"ord-session-1\","
            + "\"instrumentId\":\"equity:aaa\",\"side\":\"BUY\",\"gameDay\":1,"
            + "\"transactionTick\":0,"
            + "\"quantityUnits\":1,\"fillPriceRaw\":50000,"
            + "\"feeMinorUnits\":0,\"realizedPnlMinorUnits\":0,"
            + "\"positionEffect\":\"OPEN_LONG\"}],"
            + "\"recentLedgerEvents\":[{\"eventId\":\"ledger-event-1\","
            + "\"kind\":\"TRADE_SETTLEMENT\",\"gameDay\":1,\"transactionTick\":0,"
            + "\"instrumentId\":\"equity:aaa\",\"quantityUnits\":1,"
            + "\"cashMinorDelta\":125000,\"cashFreeMinorDelta\":125000,"
            + "\"marginLoanMinorDelta\":0,\"debtMinorDelta\":0,"
            + "\"realizedPnlMinorDelta\":44000,\"dividendIncomeMinorDelta\":0,"
            + "\"expenseMinorDelta\":0}],"
            + "\"realizedPnl\":{\"available\":true,\"valueMinorUnits\":44000,"
            + "\"source\":\"LEDGER_REALIZED_PNL_POSTINGS\",\"unavailableReason\":null},"
            + "\"evidence\":{\"source\":\"COMMITTED_LIVE_RUNTIME_STATE_HASH\","
            + "\"snapshotStateHash\":\""
            + hash
            + "\"}}";
    return envelope("ACCOUNT_SNAPSHOT", sequence, hash, result, null);
  }

  private static String orderSnapshotResponse(long sequence, String hash) {
    String result =
        "{\"accountId\":\"acct-alpha\",\"instrumentId\":null,\"orderId\":null,"
            + "\"scope\":\"ALL\",\"orders\":[{\"order\":"
            + orderJson()
            + ",\"reservation\":"
            + reservationJson()
            + ",\"events\":["
            + eventJson()
            + "]}]}";
    return envelope("ORDER_SNAPSHOT", sequence, hash, result, null);
  }

  private static String orderJson() {
    return "{\"accountId\":\"acct-alpha\",\"generationId\":\"0000000001\","
        + "\"orderId\":\"ord-session-1\",\"instrumentId\":\"equity:aaa\","
        + "\"orderType\":\"LIMIT\",\"side\":\"BUY\",\"requestedQuantityUnits\":1,"
        + "\"remainingQuantityUnits\":1,\"limitPriceRaw\":50000,"
        + "\"triggerPriceRaw\":null,\"protectionBps\":null,\"timeInForce\":\"GTC\","
        + "\"status\":\"ACTIVE\",\"reservationId\":\"res-ord-session-1\","
        + "\"fillPolicy\":\"PARTIAL_CANCEL\",\"version\":1,"
        + "\"idempotencyKey\":\"abi-buy\",\"createdMoment\":0,\"sequenceNo\":1,"
        + "\"globalSequenceNo\":1,\"reasonCode\":\"ACCEPTED\"}";
  }

  private static String reservationJson() {
    return "{\"reservationId\":\"res-ord-session-1\",\"accountId\":\"acct-alpha\","
        + "\"generationId\":\"0000000001\",\"orderId\":\"ord-session-1\","
        + "\"instrumentId\":\"equity:aaa\",\"kind\":\"OPEN_CASH_BUY\","
        + "\"reservedQuantityUnits\":1,\"referencePriceRaw\":50000,"
        + "\"marginAmountMinorUnits\":50000,\"feeBufferMinorUnits\":0,"
        + "\"impactBufferMinorUnits\":0,\"cashBufferMinorUnits\":0,"
        + "\"marginLeverageHalfUnits\":2,"
        + "\"riskPolicyId\":\"cash-standard\",\"riskPolicyHash\":\""
        + repeat('c')
        + "\",\"reservationVersion\":1,\"createdMoment\":0,\"state\":\"HELD\"}";
  }

  private static String eventJson() {
    return "{\"eventId\":\"ord-session-1-event-1\",\"orderSequence\":1,"
        + "\"fromStatus\":null,\"toStatus\":\"ACTIVE\",\"tick\":0,\"attemptId\":null,"
        + "\"reservationDeltaMinorUnits\":50000,\"tradeId\":null,"
        + "\"reasonCode\":\"ACCEPTED\",\"correlationId\":\"create-ord-session-1\","
        + "\"snapshotHash\":null}";
  }

  private static String lotJson(String lotId, long quantity, long costPerUnit) {
    return "{\"lotId\":\""
        + lotId
        + "\",\"instrumentId\":\"equity:aaa\",\"signedQuantityUnits\":"
        + quantity
        + ",\"openedTick\":0,\"costPerUnitMinorUnits\":"
        + costPerUnit
        + ",\"sourceFillId\":\"fill-"
        + lotId
        + "\"}";
  }

  private static String riskResponse(long sequence, String hash) {
    String result =
        "{\"evaluationStatus\":\"AVAILABLE\",\"riskStatus\":\"NO_EXPOSURE\","
            + "\"reasonCode\":null,\"riskPolicyId\":\"stock-risk-retail-2x-v1\","
            + "\"riskPolicyHash\":\""
            + RISK_POLICY_HASH
            + "\","
            + "\"snapshot\":{\"cashMinorUnits\":1000000,\"cashFreeMinorUnits\":1000000,"
            + "\"cashReservedOrderMinorUnits\":0,\"cashRestrictedShortMinorUnits\":0,"
            + "\"cashSettlementHoldbackMinorUnits\":0,\"cashPayableReserveMinorUnits\":0,"
            + "\"loanMinorUnits\":0,\"debtMinorUnits\":0,\"payableMinorUnits\":0,"
            + "\"longRiskValueMinorUnits\":0,\"shortRiskValueMinorUnits\":0,"
            + "\"grossExposureMinorUnits\":0,\"netExposureMinorUnits\":0,"
            + "\"marginEquityMinorUnits\":1000000,\"initialMarginMinorUnits\":0,"
            + "\"maintenanceMarginMinorUnits\":0,\"warningMarginMinorUnits\":0,"
            + "\"liquidationMarginMinorUnits\":0,\"explicitMarginAmounts\":false,"
            + "\"reservedMarginCapacityMinorUnits\":0,"
            + "\"availableMarginMinorUnits\":1000000,\"riskBufferMinorUnits\":1000000,"
            + "\"marginRatioPpm\":null,\"canOpenRisk\":true,"
            + "\"requiresLiquidation\":false,\"positions\":[]},\"circuitBreakers\":[]}";
    return envelope("RISK_AVAILABLE", sequence, hash, result, null);
  }

  private static String orderEnvelope(String status, long sequence, String hash, String result) {
    return envelope(status, sequence, hash, result, null);
  }

  private static String envelope(
      String status, long sequence, String hash, String result, String snapshot) {
    return "{\"status\":\""
        + status
        + "\",\"diagnosticCode\":null,\"diagnostic\":null,\"handleId\":"
        + HANDLE_ID
        + ",\"sequence\":"
        + sequence
        + ",\"generation\":\""
        + GENERATION.value()
        + "\",\"dayId\":1,\"tick\":0,\"ledgerTick\":0,\"stateHash\":\""
        + hash
        + "\",\"result\":"
        + (result == null ? "null" : result)
        + ",\"snapshotJson\":"
        + (snapshot == null ? "null" : jsonString(snapshot))
        + "}";
  }

  private static String readFixture(String name) {
    try {
      return new String(
          Files.readAllBytes(Paths.get("rust", "fixtures", "live-runtime", name)),
          StandardCharsets.UTF_8);
    } catch (IOException exception) {
      throw new IllegalStateException("fixture read failed: " + name, exception);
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

  private static void join(Thread thread) {
    try {
      thread.join(5000L);
    } catch (InterruptedException interruption) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("thread join interrupted", interruption);
    }
    if (thread.isAlive()) {
      throw new IllegalStateException("authoritative-session thread did not terminate");
    }
  }

  private static void check(boolean condition, String message) {
    if (!condition) {
      throw new IllegalStateException(message);
    }
  }

  private static String repeat(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }

    /**
   * 最少的全方法假传输。
   */
  private static final class FakeTransport implements LiveRuntimeClientV1.Transport {
    private String initialize;
    private String submit;
    private String accountSnapshot;
    private String orderSnapshot;
    private String readRisk;
    private String close;
    private final AtomicInteger closeCalls = new AtomicInteger();

    @Override
    public String initialize(String requestJson) {
      return initialize;
    }

    @Override
    public String restore(String requestJson) {
      throw new IllegalStateException("restore is not used by this fake");
    }

    @Override
    public String preview(long handleId, String requestJson) {
      throw new IllegalStateException("preview is not used by this fake");
    }

    @Override
    public String submit(long handleId, String requestJson) {
      return submit;
    }

    @Override
    public String cancel(long handleId, String requestJson) {
      throw new IllegalStateException("cancel is not used by this fake");
    }

    @Override
    public String setQuotes(long handleId, String requestJson) {
      throw new IllegalStateException("setQuotes is not used by this fake");
    }

    @Override
    public String advanceTick(long handleId, String requestJson) {
      throw new IllegalStateException("advanceTick is not used by this fake");
    }

    @Override
    public String readView(long handleId, String requestJson) {
      throw new IllegalStateException("readView is not used by this fake");
    }

    @Override
    public String accountSnapshot(long handleId, String requestJson) {
      return accountSnapshot;
    }

    @Override
    public String orderSnapshot(long handleId, String requestJson) {
      return orderSnapshot;
    }

    @Override
    public String readRisk(long handleId, String requestJson) {
      return readRisk;
    }

    @Override
    public String snapshot(long handleId) {
      throw new IllegalStateException("snapshot is not used by this fake");
    }

    @Override
    public String close(long handleId) {
      closeCalls.incrementAndGet();
      return close;
    }
  }
}
