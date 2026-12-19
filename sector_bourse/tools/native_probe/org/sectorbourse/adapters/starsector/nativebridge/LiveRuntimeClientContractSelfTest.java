/*
 * 职责：由真正的本机探针执行的确定性合约检查。
 * 边界：value fake transport 或内存 fixture only；不加载 DLL、不访问游戏、正式存档或生产写权威。
 * 协议：用 value fake transport 验证 typed command JSON、严格响应、错误码、fence、账户和策略绑定。
 * 失败语义：malformed、duplicate、unknown、overflow 或错误 fence 不得返回半结果。
 * 风险：本自测不加载 DLL，不证明 JNI 长度、线程或真实 native 生命周期。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.persistence.memory.RuntimeLedgerSnapshotCodec;
import org.sectorbourse.bootstrap.runtime.SessionRuntimeRiskProjectionV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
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
import org.sectorbourse.contracts.risk.StockRiskReasonCodeV1;
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;
import org.sectorbourse.contracts.risk.StockRiskStatusV1;
import org.sectorbourse.contracts.risk.MarginCapacityReserveCommandV1;
import org.sectorbourse.contracts.risk.MarginCapacitySettleCommandV1;
import org.sectorbourse.contracts.runtime.CashTradingKernelCommandPortV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementCommandV1;

/**
 * 由真正的本机探针执行的确定性合约检查。
 */
public final class LiveRuntimeClientContractSelfTest {
  private static final long HANDLE_ID = 7L;
  private static final GenerationId GENERATION = GenerationId.of(1L);
  private static final String HASH_A = repeat('a');
  private static final String HASH_B = repeat('b');
  private static final String HASH_C = repeat('c');
  private static final String RISK_POLICY_HASH =
      "3d1e92f5e496039760a8d26bb31419151ba595e4ae1dc076c23dc205b2c09b7e";
  private static final String TERMINATION_TX = "term-tx-" + HASH_C;
  private static final String TERMINATION_BATCH_IDENTITY = HASH_C;
  private static final String HASH_D = repeat('d');

  private LiveRuntimeClientContractSelfTest() {}

    /**
   * 将所有仅 Java 检查作为独立命令运行。
   * @param arguments 被忽略
   */
  public static void main(String[] arguments) {
    validateOrderSubmitFixture();
    run();
  }

    /**
   * 运行每个仅 Java 客户端合同检查。
   */
  public static void run() {
    validateSnapshotFieldSets();
    FakeTransport transport = new FakeTransport();
    transport.initialize = success("INITIALIZED", 0L, 1L, 0L, HASH_A, null, null);
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize("{}", transport);
    CashTradingKernelCommandPortV1 port = client;
    check(client.handleId() == HANDLE_ID, "initialized handle id");

    OrderSubmissionCommandV1 limitBuy = limitGtcBuy();
    transport.preview = previewResponse(0L, HASH_A, limitBuy);
    LiveRuntimeClientV1.OrderPreviewResultV1 preview = client.preview(limitBuy, 0L);
    validateSubmissionRequest(transport.lastPreviewRequest, 0L, limitBuy);
    check(preview.limitPrice().raw() == 50_000L, "preview limit raw");
    check(preview.expectedFillPrice().raw() == 101_000L, "preview fill raw");
    check(preview.requestedQuantity().units() == 1L, "preview quantity units");
    check(!preview.limitSatisfied(), "preview limit state");
    OrderPreviewV1 domainPreview = preview.toDomainPreviewOrThrow();
    check(domainPreview.available(), "domain preview availability");
    check(
        required(domainPreview.reservation()).state() == ReservationState.HELD,
        "domain preview reservation");

    OrderSubmissionCommandV1 autoBatch = limitBuy.withFillPolicy(OrderFillPolicy.REMAINING_ACTIVE);
    transport.preview = previewResponse(0L, HASH_A, autoBatch);
    client.preview(autoBatch, 0L);
    validateSubmissionRequest(transport.lastPreviewRequest, 0L, autoBatch);

    transport.submit = orderResponse("APPLIED", 1L, HASH_B, acceptedOrderResult());
    LiveRuntimeClientV1.OrderCommandResultV1 submitted = client.submit(limitBuy, 0L);
    validateSubmissionRequest(transport.lastSubmitRequest, 0L, limitBuy);
    check(submitted.commandStatus() == OrderCommandStatusV1.ACCEPTED, "submit status");
    OrderResultV1 submittedDomain = submitted.toDomainResultOrThrow();
    check(
        required(submittedDomain.orderView()).order().status() == OrderStatus.ACTIVE,
        "submitted domain order");
    check(
        required(required(submittedDomain.orderView()).reservation()).state()
            == ReservationState.HELD,
        "submitted domain reservation");
    check(required(submittedDomain.orderView()).events().size() == 1, "submitted domain events");
    check(client.observation().sequence() == 1L, "submit sequence");
    check(client.observation().stateHash().equals(HASH_B), "submit hash");

    transport.submit = orderResponse("REPLAYED", 1L, HASH_B, replayedOrderResult());
    OrderResultV1 replayed = port.submit(limitBuy);
    check(replayed.status() == OrderCommandStatusV1.REPLAYED, "replayed domain status");
    check(required(replayed.orderView()).order().version() == 1L, "replayed domain order version");
    check(client.observation().sequence() == 1L, "replay sequence");

    transport.preview =
        error(
            HANDLE_ID,
            1L,
            GENERATION.value(),
            1L,
            0L,
            HASH_B,
            "SXB-LIVE-HANDLE-SEQUENCE",
            "sequence mismatch");
    expectFailure(() -> client.preview(limitBuy, 0L), "SXB-LIVE-HANDLE-SEQUENCE", "wrong sequence");
    check(client.observation().sequence() == 1L, "sequence failure must not advance");
    check(client.observation().stateHash().equals(HASH_B), "hash failure must not advance");

    transport.preview =
        error(
            HANDLE_ID,
            1L,
            "0000000002",
            1L,
            0L,
            HASH_B,
            "SXB-LIVE-HANDLE-GENERATION",
            "generation mismatch");
    expectFailure(
        () -> client.preview(withGeneration(limitBuy, "0000000002"), 1L),
        "SXB-LIVE-HANDLE-GENERATION",
        "wrong generation");
    check(client.observation().generation().equals(GENERATION), "generation must not change");

    transport.submit =
        rejectedResponse(
            1L, HASH_B, "{\"orderStatus\":\"REJECTED\",\"reasonCode\":\"INSUFFICIENT_CASH\"}");
    OrderResultV1 rejected = port.submit(limitBuy);
    check(rejected.status() == OrderCommandStatusV1.REJECTED, "rejected command status");
    check(required(rejected.reasonCode()) == OrderReasonCode.INSUFFICIENT_CASH, "rejected reason");
    check(client.observation().sequence() == 1L, "rejected sequence");

    transport.submit =
        rejectedResponse(
            1L,
            HASH_B,
            "{\"orderStatus\":\"RECOVERY_REQUIRED\","
                + "\"reasonCode\":\"RECOVERY_REQUIRED\","
                + "\"recoveryEvidence\":\"native-recovery-evidence\"}");
    OrderResultV1 recovery = port.submit(limitBuy);
    check(recovery.status() == OrderCommandStatusV1.RECOVERY_REQUIRED, "recovery command status");
    check(
        required(recovery.recoveryEvidence()).equals("native-recovery-evidence"),
        "recovery evidence");
    check(client.observation().sequence() == 1L, "recovery sequence");

    OrderCancelCommandV1 cancel = cancelCommand();
    transport.cancel = orderResponse("APPLIED", 2L, HASH_C, cancelledOrderResult());
    OrderResultV1 cancelled = port.cancel(cancel);
    validateCancellationRequest(transport.lastCancelRequest, 1L, cancel);
    check(cancelled.status() == OrderCommandStatusV1.CANCELLED, "cancel command status");
    check(
        required(cancelled.orderView()).order().status() == OrderStatus.CANCELLED,
        "cancel lifecycle");
    check(
        required(required(cancelled.orderView()).reservation()).state()
            == ReservationState.RELEASED,
        "cancel reservation state");
    check(required(cancelled.orderView()).events().size() == 2, "cancel domain events");
    check(client.observation().sequence() == 2L, "cancel sequence");
    check(client.observation().stateHash().equals(HASH_C), "cancel hash");

    transport.cancel =
        orderResponse(
            "APPLIED",
            3L,
            HASH_A,
            cancelledOrderResult()
                .replaceFirst("\"orderId\":\"ord-limit-1\"", "\"orderId\":\"ord-wrong-identity\""));
    expectFailure(
        () -> client.cancel(cancel, 2L),
        LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
        "cancel order identity mismatch");
    check(client.observation().sequence() == 2L, "cancel identity failure must not advance");
    check(client.observation().stateHash().equals(HASH_C), "cancel identity hash must not change");

    transport.readView = readViewResponse(2L, HASH_C, "acct-alpha", "equity:aaa", "ord-limit-1");
    LiveRuntimeClientV1.ReadViewResultV1 view =
        client.readView("acct-alpha", "equity:aaa", "ord-limit-1", 2L);
    validateReadViewRequest(
        transport.lastReadViewRequest, 2L, "acct-alpha", "equity:aaa", "ord-limit-1");
    check(view.cash().freeMinorUnits() == 800_000L, "read-view free cash");
    check(view.cash().reservedMinorUnits() == 200_000L, "read-view reserved cash");
    check(view.cash().totalMinorUnits() == 1_000_000L, "read-view total cash");
    check(view.cash().ledgerVersion() == 7L, "read-view ledger version");
    check(view.cash().ledgerHash().equals(HASH_A), "read-view ledger hash");
    check(view.positions().size() == 1, "read-view positions");
    check(view.positions().get(0).quantity().units() == 3L, "read-view quantity");
    check(view.orders().active().size() == 1, "read-view active orders");
    check(view.orders().terminal().isEmpty(), "read-view terminal orders");
    check(view.recentFills().size() == 1, "read-view recent fills");
    check(view.realizedPnl().available(), "read-view realized PnL");
    check(view.realizedPnl().valueMinorUnits().longValue() == 44_000L, "read-view PnL");
    check(client.observation().sequence() == 2L, "read-view sequence must not advance");
    check(client.observation().stateHash().equals(HASH_C), "read-view hash must not advance");

    transport.readView =
        error(
            HANDLE_ID,
            2L,
            "0000000002",
            1L,
            0L,
            HASH_C,
            "SXB-LIVE-HANDLE-GENERATION",
            "read-view generation");
    expectFailure(
        () -> client.readView(GenerationId.of(2L), 2L, "acct-alpha", null, null),
        "SXB-LIVE-HANDLE-GENERATION",
        "read-view generation");
    transport.readView =
        error(
            HANDLE_ID,
            2L,
            GENERATION.value(),
            1L,
            0L,
            HASH_C,
            "SXB-LIVE-READ-ACCOUNT",
            "read-view account");
    expectFailure(
        () -> client.readView("missing-account", null, null, 2L),
        "SXB-LIVE-READ-ACCOUNT",
        "read-view account");

    transport.readRisk = riskResponse("RISK_AVAILABLE", 2L, HASH_C, "HEALTHY", false, true);
    LiveRuntimeClientV1.RiskReadResultV1 risk =
        client.readRisk("acct-alpha", "stock-risk-retail-2x-v1", 2L);
    check(risk.riskPolicyHash().equals(RISK_POLICY_HASH), "risk policy hash");
    validateReadRiskRequest(
        transport.lastReadRiskRequest, 2L, "acct-alpha", "stock-risk-retail-2x-v1");
    check(
        risk.evaluationStatus() == LiveRuntimeClientV1.RiskEvaluationStatusV1.AVAILABLE,
        "risk evaluation status");
    check(risk.riskStatus() == LiveRuntimeClientV1.RiskStatusV1.HEALTHY, "risk healthy status");
    check(risk.snapshot().positions().size() == 1, "risk positions");
    check(risk.snapshot().positions().get(0).signedUnits() == 3L, "risk signed units");
    check(risk.snapshot().positions().get(0).isLong(), "risk long position");
    check(risk.snapshot().positions().get(0).markPrice().raw() == 100_000L, "risk mark");
    check(client.observation().sequence() == 2L, "risk sequence must not advance");
    check(client.observation().stateHash().equals(HASH_C), "risk hash must not advance");

    LiveRiskProjectionAdapterV1 adapter = new LiveRiskProjectionAdapterV1(client);
    SessionRuntimeRiskProjectionV1.RuntimeRiskReadPortV1 riskPort = adapter;
    transport.readRisk = riskResponse("RISK_AVAILABLE", 2L, HASH_C, "HEALTHY", false, true);
    StockRiskResultV1 mappedHealthy =
        SessionRuntimeRiskProjectionV1.readRisk(riskPort, "acct-alpha", "stock-risk-retail-2x-v1");
    StockRiskSnapshotV1 healthy =
        mappedHealthy
            .snapshot()
            .orElseThrow(() -> new IllegalStateException("mapped healthy snapshot is absent"));
    check(mappedHealthy.status() == StockRiskResultV1.Status.AVAILABLE, "mapped healthy result");
    check(healthy.status() == StockRiskStatusV1.HEALTHY, "mapped healthy status");
    check(healthy.accountId().equals("acct-alpha"), "mapped account identity");
    check(healthy.policy().policyId().equals("stock-risk-retail-2x-v1"), "mapped policy identity");
    check(healthy.asOfTick() == 0L, "mapped observation tick");
    check(healthy.cash().minorUnits() == 100_000L, "mapped cash");
    check(healthy.cashFree().minorUnits() == 80_000L, "mapped free cash");
    check(healthy.cashReservedOrder().minorUnits() == 20_000L, "mapped reserved cash");
    check(healthy.cashRestrictedShort().isZero(), "mapped restricted-short cash");
    check(healthy.cashSettlementHoldback().isZero(), "mapped settlement holdback");
    check(healthy.cashPayableReserve().isZero(), "mapped payable reserve");
    check(healthy.loan().isZero(), "mapped loan");
    check(healthy.debt().isZero(), "mapped debt");
    check(healthy.payable().isZero(), "mapped payable");
    check(healthy.longRiskValue().minorUnits() == 300_000L, "mapped long exposure");
    check(healthy.shortRiskValue().isZero(), "mapped short exposure");
    check(healthy.grossExposure().minorUnits() == 300_000L, "mapped gross exposure");
    check(healthy.netExposure().minorUnits() == 300_000L, "mapped net exposure");
    check(healthy.marginEquity().minorUnits() == 400_000L, "mapped margin equity");
    check(healthy.initialMargin().minorUnits() == 150_000L, "mapped initial margin");
    check(healthy.maintenanceMargin().minorUnits() == 90_000L, "mapped maintenance margin");
    check(healthy.availableMargin().minorUnits() == 230_000L, "mapped available margin");
    check(healthy.riskBuffer().minorUnits() == 310_000L, "mapped risk buffer");
    check(healthy.marginRatioPpm().getAsLong() == 1_333_333L, "mapped margin ratio");
    check(healthy.positions().size() == 1, "mapped position count");
    check(
        healthy.positions().get(0).riskNotional().minorUnits() == 300_000L,
        "mapped position notional");
    check(
        healthy.positions().get(0).initialMargin().minorUnits() == 150_000L,
        "mapped position initial margin");
    check(
        healthy.positions().get(0).maintenanceMargin().minorUnits() == 90_000L,
        "mapped position maintenance margin");
    check(healthy.positions().get(0).mark().evidenceHash().isPresent(), "mapped mark evidence");
    check(healthy.canOpenRisk(), "mapped healthy open flag");
    check(!healthy.requiresLiquidation(), "mapped healthy liquidation flag");
    check(client.observation().sequence() == 2L, "risk adapter must not advance sequence");
    check(client.observation().stateHash().equals(HASH_C), "risk adapter must not change hash");

    transport.readRisk = riskResponse("RISK_AVAILABLE", 2L, HASH_C, "NO_EXPOSURE", false, false);
    StockRiskResultV1 mappedNoExposure =
        SessionRuntimeRiskProjectionV1.readRisk(riskPort, "acct-beta", "stock-risk-retail-2x-v1");
    StockRiskSnapshotV1 noExposureSnapshot =
        mappedNoExposure
            .snapshot()
            .orElseThrow(() -> new IllegalStateException("mapped no-exposure snapshot is absent"));
    check(noExposureSnapshot.status() == StockRiskStatusV1.NO_EXPOSURE, "mapped no exposure");
    check(noExposureSnapshot.positions().isEmpty(), "mapped no-exposure positions");
    check(!noExposureSnapshot.marginRatioPpm().isPresent(), "mapped no-exposure ratio");
    check(noExposureSnapshot.canOpenRisk(), "mapped no-exposure open flag");

    transport.readRisk = riskResponse("RISK_AVAILABLE", 2L, HASH_C, "WARNING", false, true);
    StockRiskResultV1 mappedWarning =
        SessionRuntimeRiskProjectionV1.readRisk(riskPort, "acct-alpha", "stock-risk-retail-2x-v1");
    check(
        required(mappedWarning.snapshot()).status() == StockRiskStatusV1.WARNING,
        "mapped warning status");
    check(
        required(mappedWarning.snapshot()).marginRatioPpm().getAsLong() == 333_333L,
        "mapped warning ratio");
    check(!required(mappedWarning.snapshot()).canOpenRisk(), "mapped warning open flag");

    transport.readRisk = riskResponse("RISK_AVAILABLE", 2L, HASH_C, "MARGIN_CALL", false, true);
    StockRiskResultV1 mappedMarginCall =
        SessionRuntimeRiskProjectionV1.readRisk(riskPort, "acct-alpha", "stock-risk-retail-2x-v1");
    check(
        required(mappedMarginCall.snapshot()).status() == StockRiskStatusV1.MARGIN_CALL,
        "mapped margin-call status");
    check(
        required(mappedMarginCall.snapshot()).marginRatioPpm().getAsLong() == 250_000L,
        "mapped margin-call ratio");

    transport.readRisk =
        riskResponse("RISK_AVAILABLE", 2L, HASH_C, "LIQUIDATION_REQUIRED", true, true);
    StockRiskResultV1 mappedLiquidation =
        SessionRuntimeRiskProjectionV1.readRisk(riskPort, "acct-alpha", "stock-risk-retail-2x-v1");
    check(
        required(mappedLiquidation.snapshot()).status() == StockRiskStatusV1.LIQUIDATION_REQUIRED,
        "mapped liquidation status");
    check(required(mappedLiquidation.snapshot()).requiresLiquidation(), "mapped liquidation flag");
    transport.readRisk =
        riskResponse("RISK_AVAILABLE", 2L, HASH_C, "LIQUIDATION_REQUIRED", true, true)
            .replace("\"loanMinorUnits\":350000", "\"loanMinorUnits\":410000")
            .replace("\"marginEquityMinorUnits\":50000", "\"marginEquityMinorUnits\":-10000")
            .replace(
                "\"availableMarginMinorUnits\":-120000", "\"availableMarginMinorUnits\":-180000")
            .replace("\"riskBufferMinorUnits\":-40000", "\"riskBufferMinorUnits\":-100000")
            .replace("\"marginRatioPpm\":166666", "\"marginRatioPpm\":-33334");
    StockRiskResultV1 mappedNegativeLiquidation =
        SessionRuntimeRiskProjectionV1.readRisk(riskPort, "acct-alpha", "stock-risk-retail-2x-v1");
    check(
        required(mappedNegativeLiquidation.snapshot()).status()
            == StockRiskStatusV1.LIQUIDATION_REQUIRED,
        "mapped negative liquidation status");
    check(
        required(mappedNegativeLiquidation.snapshot()).marginRatioPpm().getAsLong() == -33334L,
        "mapped negative liquidation ratio");

    transport.readRisk = riskResponse("RISK_AVAILABLE", 2L, HASH_C, "WARNING", false, true);
    check(
        client.readRisk("acct-alpha", "stock-risk-retail-2x-v1", 2L).riskStatus()
            == LiveRuntimeClientV1.RiskStatusV1.WARNING,
        "risk warning status");
    transport.readRisk =
        riskResponse("RISK_AVAILABLE", 2L, HASH_C, "LIQUIDATION_REQUIRED", true, true);
    check(
        client.readRisk("acct-alpha", "stock-risk-retail-2x-v1", 2L).riskStatus()
            == LiveRuntimeClientV1.RiskStatusV1.LIQUIDATION_REQUIRED,
        "risk liquidation status");
    transport.readRisk = riskResponse("RISK_AVAILABLE", 2L, HASH_C, "NO_EXPOSURE", false, false);
    LiveRuntimeClientV1.RiskReadResultV1 noExposure =
        client.readRisk("acct-beta", "stock-risk-retail-2x-v1", 2L);
    check(
        noExposure.riskStatus() == LiveRuntimeClientV1.RiskStatusV1.NO_EXPOSURE,
        "risk no-exposure status");
    check(noExposure.snapshot().positions().isEmpty(), "risk no-exposure positions");
    check(noExposure.snapshot().marginRatioPpm() == null, "risk no-exposure ratio");

    transport.readRisk = riskUnavailableResponse(2L, HASH_C, "MISSING_MARK");
    StockRiskResultV1 unavailable =
        SessionRuntimeRiskProjectionV1.readRisk(riskPort, "acct-alpha", "stock-risk-retail-2x-v1");
    check(
        unavailable.status() == StockRiskResultV1.Status.UNAVAILABLE,
        "mapped risk unavailable status");
    check(!unavailable.snapshot().isPresent(), "mapped unavailable snapshot must be empty");
    check(
        required(unavailable.reasonCode()) == StockRiskReasonCodeV1.MISSING_MARK,
        "mapped missing-mark reason");
    transport.readRisk = riskUnavailableResponse(2L, HASH_C, "STALE_MARK");
    check(
        required(
                SessionRuntimeRiskProjectionV1.readRisk(
                        riskPort, "acct-alpha", "stock-risk-retail-2x-v1")
                    .reasonCode())
            == StockRiskReasonCodeV1.STALE_MARK,
        "mapped stale-mark reason");
    transport.readRisk = riskUnavailableResponse(2L, HASH_C, "INCONSISTENT_MARK");
    check(
        required(
                SessionRuntimeRiskProjectionV1.readRisk(
                        riskPort, "acct-alpha", "stock-risk-retail-2x-v1")
                    .reasonCode())
            == StockRiskReasonCodeV1.INCONSISTENT_MARK,
        "mapped inconsistent-mark reason");
    transport.readRisk = riskUnavailableResponse(2L, HASH_C, "OVERFLOW");
    check(
        required(
                SessionRuntimeRiskProjectionV1.readRisk(
                        riskPort, "acct-alpha", "stock-risk-retail-2x-v1")
                    .reasonCode())
            == StockRiskReasonCodeV1.OVERFLOW,
        "mapped overflow reason");

    transport.readRisk =
        error(
            HANDLE_ID,
            2L,
            GENERATION.value(),
            1L,
            0L,
            HASH_C,
            "SXB-LIVE-RISK-ACCOUNT",
            "risk account");
    expectFailure(
        () ->
            SessionRuntimeRiskProjectionV1.readRisk(
                riskPort, "missing-account", "stock-risk-retail-2x-v1"),
        "SXB-LIVE-RISK-ACCOUNT",
        "mapped risk account");
    transport.readRisk =
        error(
            HANDLE_ID,
            2L,
            GENERATION.value(),
            1L,
            0L,
            HASH_C,
            "SXB-LIVE-RISK-POLICY",
            "risk policy");
    expectFailure(
        () -> SessionRuntimeRiskProjectionV1.readRisk(riskPort, "acct-alpha", "unknown-policy"),
        "SXB-LIVE-RISK-POLICY",
        "mapped risk policy");
    transport.readRisk =
        error(
            HANDLE_ID,
            2L,
            GENERATION.value(),
            1L,
            0L,
            HASH_C,
            "SXB-LIVE-HANDLE-SEQUENCE",
            "risk sequence");
    expectFailure(
        () ->
            SessionRuntimeRiskProjectionV1.readRisk(
                riskPort, "acct-alpha", "stock-risk-retail-2x-v1"),
        "SXB-LIVE-HANDLE-SEQUENCE",
        "mapped risk sequence");
    transport.readRisk =
        error(
            HANDLE_ID,
            2L,
            GenerationId.of(2L).value(),
            1L,
            0L,
            HASH_C,
            "SXB-LIVE-HANDLE-GENERATION",
            "risk generation");
    expectFailure(
        () ->
            SessionRuntimeRiskProjectionV1.readRisk(
                riskPort, "acct-alpha", "stock-risk-retail-2x-v1"),
        "SXB-LIVE-HANDLE-GENERATION",
        "mapped risk generation");
    transport.readRisk = riskResponse("RISK_AVAILABLE", 3L, HASH_C, "HEALTHY", false, true);
    expectFailure(
        () ->
            SessionRuntimeRiskProjectionV1.readRisk(
                riskPort, "acct-alpha", "stock-risk-retail-2x-v1"),
        LiveRuntimeClientV1.STATE_FENCE_DIAGNOSTIC,
        "mapped risk sequence advance");
    transport.readRisk = riskResponse("RISK_AVAILABLE", 2L, HASH_A, "HEALTHY", false, true);
    expectFailure(
        () ->
            SessionRuntimeRiskProjectionV1.readRisk(
                riskPort, "acct-alpha", "stock-risk-retail-2x-v1"),
        LiveRuntimeClientV1.STATE_FENCE_DIAGNOSTIC,
        "mapped risk state hash");
    transport.readRisk =
        riskResponse("RISK_AVAILABLE", 2L, HASH_C, "HEALTHY", false, true)
            .replace("\"dayId\":1", "\"dayId\":2");
    expectFailure(
        () ->
            SessionRuntimeRiskProjectionV1.readRisk(
                riskPort, "acct-alpha", "stock-risk-retail-2x-v1"),
        LiveRuntimeClientV1.STATE_FENCE_DIAGNOSTIC,
        "mapped risk day");
    transport.readRisk =
        riskResponse("RISK_AVAILABLE", 2L, HASH_C, "HEALTHY", false, true)
            .replace("\"markTick\":0", "\"markTick\":1");
    expectFailure(
        () ->
            SessionRuntimeRiskProjectionV1.readRisk(
                riskPort, "acct-alpha", "stock-risk-retail-2x-v1"),
        LiveRuntimeClientV1.DOMAIN_MAPPING_DIAGNOSTIC,
        "mapped future mark");
    transport.readRisk =
        riskResponse("RISK_AVAILABLE", 2L, HASH_C, "MARGIN_CALL", false, true)
            .replace("\"marginRatioPpm\":250000", "\"marginRatioPpm\":400000");
    expectFailure(
        () ->
            SessionRuntimeRiskProjectionV1.readRisk(
                riskPort, "acct-alpha", "stock-risk-retail-2x-v1"),
        LiveRuntimeClientV1.DOMAIN_MAPPING_DIAGNOSTIC,
        "mapped status closure");
    transport.readRisk =
        riskResponse("RISK_AVAILABLE", 2L, HASH_C, "HEALTHY", false, true)
            .replace("\"canOpenRisk\":true", "\"canOpenRisk\":false");
    expectFailure(
        () ->
            SessionRuntimeRiskProjectionV1.readRisk(
                riskPort, "acct-alpha", "stock-risk-retail-2x-v1"),
        LiveRuntimeClientV1.DOMAIN_MAPPING_DIAGNOSTIC,
        "mapped action flag closure");

    transport.readView = readViewResponse(2L, HASH_C, "acct-alpha", "equity:aaa", "ord-other");
    expectFailure(
        () -> client.readView("acct-alpha", "equity:aaa", "ord-limit-1", 2L),
        LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
        "read-view order mismatch");
    transport.readRisk =
        riskResponse("RISK_AVAILABLE", 2L, HASH_C, "HEALTHY", false, true)
            .replace(
                "\"riskPolicyId\":\"stock-risk-retail-2x-v1\"",
                "\"riskPolicyId\":\"different-policy\"");
    expectFailure(
        () -> client.readRisk("acct-alpha", "stock-risk-retail-2x-v1", 2L),
        LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
        "risk policy mismatch");
    transport.readRisk =
        riskResponse("RISK_AVAILABLE", 2L, HASH_C, "HEALTHY", false, true)
            .replace(RISK_POLICY_HASH, HASH_A);
    expectFailure(
        () ->
            SessionRuntimeRiskProjectionV1.readRisk(
                riskPort, "acct-alpha", "stock-risk-retail-2x-v1"),
        LiveRuntimeClientV1.DOMAIN_MAPPING_DIAGNOSTIC,
        "risk policy hash mismatch");
    transport.readRisk =
        riskResponse("RISK_AVAILABLE", 2L, HASH_C, "HEALTHY", false, true)
            .replace(RISK_POLICY_HASH, "not-a-sha256");
    expectFailure(
        () -> client.readRisk("acct-alpha", "stock-risk-retail-2x-v1", 2L),
        LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
        "risk policy hash format");
    transport.readView =
        readViewResponse(2L, HASH_C, "acct-alpha", null, null)
            .replace("\"freeMinorUnits\":800000", "\"freeMinorUnits\":\"800000\"");
    expectFailure(
        () -> client.readView("acct-alpha", null, null, 2L),
        LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
        "read-view string type");
    transport.readRisk =
        riskResponse("RISK_AVAILABLE", 2L, HASH_C, "HEALTHY", false, true)
            .replace(
                "\"evaluationStatus\":\"AVAILABLE\"",
                "\"evaluationStatus\":\"AVAILABLE\",\"evaluationStatus\":\"AVAILABLE\"");
    expectFailure(
        () -> client.readRisk("acct-alpha", "stock-risk-retail-2x-v1", 2L),
        LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
        "risk duplicate field");
    transport.readRisk =
        riskResponse("RISK_AVAILABLE", 2L, HASH_C, "HEALTHY", false, true)
            .replace("\"cashMinorUnits\":100000", "\"cashMinorUnits\":9223372036854775808");
    expectFailure(
        () -> client.readRisk("acct-alpha", "stock-risk-retail-2x-v1", 2L),
        LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
        "risk overflow");
    transport.readRisk =
        riskResponse("RISK_AVAILABLE", 2L, HASH_C, "HEALTHY", false, true)
            .replace(
                "\"evaluationStatus\":\"AVAILABLE\",",
                "\"evaluationStatus\":\"AVAILABLE\",\"unknown\":1,");
    expectFailure(
        () -> client.readRisk("acct-alpha", "stock-risk-retail-2x-v1", 2L),
        LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
        "risk unknown field");
    transport.readRisk =
        riskResponse("RISK_AVAILABLE", 2L, HASH_C, "HEALTHY", false, true)
            .replace("\"cashMinorUnits\":100000,", "");
    expectFailure(
        () -> client.readRisk("acct-alpha", "stock-risk-retail-2x-v1", 2L),
        LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
        "risk missing field");
    transport.readView = readViewResponse(3L, HASH_C, "acct-alpha", null, null);
    expectFailure(
        () -> client.readView("acct-alpha", null, null, 2L),
        LiveRuntimeClientV1.STATE_FENCE_DIAGNOSTIC,
        "read-view observation advance");
    check(client.observation().sequence() == 2L, "read errors must not advance observation");

    transport.preview = previewResponse(2L, HASH_C, limitBuy);
    OrderPreviewV1 portPreview = port.preview(limitBuy);
    check(portPreview.available(), "port preview availability");
    check(
        required(portPreview.reservation()).reservationId().equals("res-ord-limit-1"),
        "port preview reservation");

    transport.snapshot = snapshotResponse(2L, HASH_C);
    LiveRuntimeClientV1.SnapshotResultV1 snapshot = client.snapshot();
    check(snapshot.observation().sequence() == 2L, "snapshot sequence");

    transport.snapshot = malformedDuplicateResponse(2L, HASH_C);
    expectFailure(
        client::snapshot, LiveRuntimeClientV1.FORMAT_DIAGNOSTIC, "duplicate response field");
    transport.snapshot = unknownFieldResponse(2L, HASH_C);
    expectFailure(
        client::snapshot, LiveRuntimeClientV1.FORMAT_DIAGNOSTIC, "unknown response field");
    transport.snapshot = overflowHandleResponse(2L, HASH_C);
    expectFailure(client::snapshot, LiveRuntimeClientV1.FORMAT_DIAGNOSTIC, "overflow handle id");
    check(client.observation().sequence() == 2L, "format failures must not advance");

    AtomicReference<Throwable> ownerFailure = new AtomicReference<Throwable>();
    Thread otherThread =
        new Thread(
            () -> {
              try {
                client.snapshot();
              } catch (Throwable failure) {
                ownerFailure.set(failure);
              }
            },
            "live-client-non-owner");
    otherThread.start();
    join(otherThread);
    check(
        ownerFailure.get() instanceof LiveRuntimeClientException
            && ((LiveRuntimeClientException) ownerFailure.get())
                .diagnosticCode()
                .equals(LiveRuntimeClientV1.THREAD_DIAGNOSTIC),
        "owner-thread rejection");

    transport.close = success("CLOSED", 2L, 1L, 0L, HASH_C, null, null);
    client.close();
    client.close();
    check(client.isClosed(), "client closed");
    check(transport.closeCalls.get() == 1, "duplicate close is local no-op");
    expectFailure(
        client::snapshot, LiveRuntimeClientV1.CLOSED_DIAGNOSTIC, "closed client rejects use");
    validateBorrowFeeAccrualContract();
    validateDebtRepaymentContract();
    validateProductCatalogContract();
    validateProductCatalogObservationContract();
    validateProductCatalogObservationResyncContract();
    validateProductIndexReplacementContract();
    validateCurrentCommodityContractsContract();
    validateLedgerCommitContract();
    validateMarginCapacityContract();
    validateTerminationContract();
  }

  private static void validateSnapshotFieldSets() {
    Set<String> v6 =
        LiveRuntimeClientV1.snapshotFieldsV6(true, true);
    check(v6.contains("short_position_books"), "v6 short position books");
    check(v6.contains("stock_borrow_pools"), "v6 stock borrow pools");
    check(v6.contains("margin_capacity"), "v6 margin capacity");
    check(v6.contains("termination_receipts"), "v6 termination receipts");
    Set<String> v7 =
        LiveRuntimeClientV1.snapshotFieldsV7(false, false, false, false);
    check(v7.contains("risk_confirmation_states"), "v7 risk confirmation states");
    check(!v7.contains("stock_borrow_pools"), "v7 optional borrow pools");
    check(!v7.contains("short_position_books"), "v7 optional short books");
  }

  private static void validateBorrowFeeAccrualContract() {
    FakeTransport transport = new FakeTransport();
    transport.initialize = success("INITIALIZED", 0L, 1L, 0L, HASH_A, null, null);
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize("{}", transport);
    transport.accrueBorrowFee =
        success("APPLIED", 1L, 1L, 0L, HASH_B, borrowFeeAccrualResult(1L), null);
    LiveRuntimeClientV1.BorrowFeeAccrualResultV1 applied =
        client.accrueBorrowFee("acct-alpha", "borrow-1", 1L, 0L);
    Map<String, Object> request = StrictJson.parseObject(transport.lastAccrueBorrowFeeRequest);
    check(
        request
            .keySet()
            .equals(
                keys(
                    "expectedGeneration",
                    "expectedSequence",
                    "accountId",
                    "borrowId",
                    "gameDay")),
        "borrow-fee request fields");
    check(GENERATION.value().equals(request.get("expectedGeneration")), "borrow-fee generation");
    check(((Long) request.get("expectedSequence")).longValue() == 0L, "borrow-fee sequence");
    check("acct-alpha".equals(request.get("accountId")), "borrow-fee account");
    check("borrow-1".equals(request.get("borrowId")), "borrow-fee contract");
    check(((Long) request.get("gameDay")).longValue() == 1L, "borrow-fee day");
    check(
        applied.status() == LiveRuntimeClientV1.MutationStatusV1.APPLIED,
        "borrow-fee applied status");
    check(applied.quantityUnits() == 10L, "borrow-fee quantity");
    check(applied.riskMarkRaw() == 100_000L, "borrow-fee mark");
    check(applied.dailyFeeRateBps() == 50L, "borrow-fee daily rate");
    check(applied.feeMinorUnits() == 5_000L, "borrow-fee amount");
    check(applied.totalAccruedFeeMinorUnits() == 5_000L, "borrow-fee total");
    check(client.observation().sequence() == 1L, "borrow-fee applied sequence");

    transport.accrueBorrowFee =
        success("REPLAYED", 1L, 1L, 0L, HASH_B, borrowFeeAccrualResult(1L), null);
    LiveRuntimeClientV1.BorrowFeeAccrualResultV1 replayed =
        client.accrueBorrowFee("acct-alpha", "borrow-1", 1L, 1L);
    check(
        replayed.status() == LiveRuntimeClientV1.MutationStatusV1.REPLAYED,
        "borrow-fee replay status");
    check(client.observation().sequence() == 1L, "borrow-fee replay sequence");

    transport.accrueBorrowFee =
        success("REPLAYED", 1L, 1L, 0L, HASH_B, borrowFeeAccrualResult(2L), null);
    expectFailure(
        () -> client.accrueBorrowFee("acct-alpha", "borrow-1", 1L, 1L),
        LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
        "borrow-fee day mismatch");
    check(client.observation().sequence() == 1L, "borrow-fee failure must not advance");

    transport.close = success("CLOSED", 1L, 1L, 0L, HASH_B, null, null);
    client.close();
  }

  private static void validateDebtRepaymentContract() {
    FakeTransport transport = new FakeTransport();
    transport.initialize = success("INITIALIZED", 0L, 1L, 0L, HASH_A, null, null);
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize("{}", transport);
    transport.repayDebt =
        success(
            "APPLIED",
            1L,
            1L,
            0L,
            HASH_B,
            "{\"transactionId\":\"debt-tx-1\",\"amountMinorUnits\":5000,"
                + "\"outstandingDebtMinorUnits\":15000,\"cashFreeMinorUnits\":20000}",
            null);
    LiveRuntimeClientV1.DebtRepaymentResultV1 applied =
        client.repayDebt("acct-alpha", Money.ofMinorUnits(5_000L), "debt-key", 0L);
    Map<String, Object> request = StrictJson.parseObject(transport.lastRepayDebtRequest);
    check(
        request
            .keySet()
            .equals(
                keys(
                    "expectedGeneration",
                    "expectedSequence",
                    "accountId",
                    "amountMinorUnits",
                    "idempotencyKey")),
        "debt repayment request fields");
    check(((Long) request.get("amountMinorUnits")).longValue() == 5_000L, "debt amount");
    check(applied.status() == LiveRuntimeClientV1.MutationStatusV1.APPLIED, "debt applied");
    check(applied.transactionId().equals("debt-tx-1"), "debt transaction id");
    check(applied.outstandingDebt().minorUnits() == 15_000L, "debt outstanding");
    check(applied.cashFree().minorUnits() == 20_000L, "debt cash");
    transport.repayDebt =
        success(
            "REPLAYED",
            1L,
            1L,
            0L,
            HASH_B,
            "{\"transactionId\":\"debt-tx-1\",\"amountMinorUnits\":5000,"
                + "\"outstandingDebtMinorUnits\":15000,\"cashFreeMinorUnits\":20000}",
            null);
    LiveRuntimeClientV1.DebtRepaymentResultV1 replayed =
        client.repayDebt("acct-alpha", Money.ofMinorUnits(5_000L), "debt-key", 1L);
    check(replayed.status() == LiveRuntimeClientV1.MutationStatusV1.REPLAYED, "debt replay");
    check(client.observation().sequence() == 1L, "debt replay sequence");
    transport.close = success("CLOSED", 1L, 1L, 0L, HASH_B, null, null);
    client.close();
  }

  private static void validateProductCatalogContract() {
    FakeTransport transport = new FakeTransport();
    transport.initialize = success("INITIALIZED", 0L, 1L, 0L, HASH_A, null, null);
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize("{}", transport);
    String catalogJson = productCatalogJson(HASH_D);
    try {
      transport.readProductCatalog =
          success("NO_PRODUCT_CATALOG", 0L, 1L, 0L, HASH_A, null, null);
      check(
          !client.readProductCatalog(0L).isPresent(),
          "missing product catalog must map to Optional.empty");
      Map<String, Object> absentRequest =
          StrictJson.parseObject(transport.lastReadProductCatalogRequest);
      check(
          absentRequest.keySet().equals(keys("expectedGeneration", "expectedSequence")),
          "product catalog read request fields");
      check(
          ((Long) absentRequest.get("expectedSequence")).longValue() == 0L,
          "product catalog read sequence");

      transport.installProductCatalog =
          success(
              "PRODUCT_CATALOG_INSTALLED",
              1L,
              1L,
              0L,
              HASH_A,
              productCatalogInstallResult(catalogJson, HASH_D, true),
              null);
      LiveRuntimeClientV1.ProductCatalogMutationResultV1 installed =
          client.installProductCatalog(catalogJson, 0L);
      Map<String, Object> installRequest =
          StrictJson.parseObject(transport.lastInstallProductCatalogRequest);
      check(
          installRequest
              .keySet()
              .equals(keys("expectedGeneration", "expectedSequence", "catalogJson")),
          "product catalog install request fields");
      check(catalogJson.equals(installRequest.get("catalogJson")), "product catalog request value");
      check(
          installed.status() == LiveRuntimeClientV1.MutationStatusV1.APPLIED,
          "product catalog applied status");
      check(installed.changed(), "product catalog changed");
      check(installed.observation().sequence() == 1L, "product catalog applied sequence");
      check(installed.observation().stateHash().equals(HASH_A), "product catalog runtime hash");
      check(installed.catalogStateHash().equals(HASH_D), "product catalog independent hash");
      check(installed.catalogJson().equals(catalogJson), "product catalog canonical echo");

      transport.installProductCatalog =
          success(
              "UNCHANGED",
              2L,
              1L,
              0L,
              HASH_A,
              productCatalogInstallResult(catalogJson, HASH_D, false),
              null);
      LiveRuntimeClientV1.ProductCatalogMutationResultV1 unchanged =
          client.installProductCatalog(catalogJson, 1L);
      check(
          unchanged.status() == LiveRuntimeClientV1.MutationStatusV1.UNCHANGED,
          "product catalog unchanged status");
      check(!unchanged.changed(), "product catalog unchanged flag");
      check(unchanged.observation().sequence() == 2L, "product catalog unchanged sequence");

      transport.installProductCatalog =
          success(
              "UNCHANGED",
              2L,
              1L,
              0L,
              HASH_A,
              productCatalogInstallResult(catalogJson, HASH_D, false),
              null);
      LiveRuntimeClientV1.ProductCatalogMutationResultV1 repeated =
          client.installProductCatalog(catalogJson, 2L);
      check(repeated.observation().sequence() == 2L, "product catalog repeated sequence");

      transport.readProductCatalog =
          success(
              "PRODUCT_CATALOG",
              2L,
              1L,
              0L,
              HASH_A,
              productCatalogReadResult(catalogJson, HASH_D),
              null);
      LiveRuntimeClientV1.ProductCatalogViewV1 view =
          required(client.readProductCatalog(2L));
      check(view.catalogJson().equals(catalogJson), "product catalog read echo");
      check(view.catalogStateHash().equals(HASH_D), "product catalog read hash");
      check(view.observation().sequence() == 2L, "product catalog read observation");

      transport.installProductCatalog =
          success(
              "PRODUCT_CATALOG_INSTALLED",
              3L,
              1L,
              0L,
              HASH_A,
              productCatalogInstallResult(catalogJson, HASH_D, false),
              null);
      expectFailure(
          () -> client.installProductCatalog(catalogJson, 2L),
          LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
          "product catalog status and changed flag mismatch");
      check(client.observation().sequence() == 2L, "product catalog failure must not advance");

      transport.installProductCatalog =
          success(
              "PRODUCT_CATALOG_INSTALLED",
              3L,
              1L,
              0L,
              HASH_A,
              productCatalogInstallResult(catalogJson, HASH_C, true),
              null);
      expectFailure(
          () -> client.installProductCatalog(catalogJson, 2L),
          LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
          "product catalog declared and result hash mismatch");

      expectFailure(
          () -> client.installProductCatalog(" " + catalogJson, 2L),
          LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
          "product catalog outer whitespace");
      expectFailure(
          () -> client.installProductCatalog(catalogJson.replace(":\"", ": \""), 2L),
          LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
          "product catalog internal whitespace");
      expectFailure(
          () ->
              client.installProductCatalog(
                  catalogJson.replace("\"policy\":{", "\"policy\":{\"unknown\":1,"), 2L),
          LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
          "product catalog unknown nested field");
      expectFailure(
          () ->
              client.installProductCatalog(
                  catalogJson.replace(
                      "[\"ACTIVE_TRADE_DAYS_PENDING\",\"HISTORY_PENDING\"]",
                      "[\"HISTORY_PENDING\",\"ACTIVE_TRADE_DAYS_PENDING\"]"),
                  2L),
          LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
          "product catalog reason persisted-name order");
      expectFailure(
          () -> client.installProductCatalog(catalogJson.replace("SAMPLE_ONLY", "UNKNOWN"), 2L),
          LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
          "product catalog unknown state");
      String reversedSources =
          catalogJson
              .replace("\"sourceModId\":\"aa\"", "\"sourceModId\":\"tmp\"")
              .replace("\"sourceModId\":\"z\"", "\"sourceModId\":\"aa\"")
              .replace("\"sourceModId\":\"tmp\"", "\"sourceModId\":\"z\"");
      expectFailure(
          () -> client.installProductCatalog(reversedSources, 2L),
          LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
          "product catalog source-major ordering");
      expectFailure(
          () ->
              client.installProductCatalog(
                  catalogJson.replace("\"minimumHistoryGameDays\":30", "\"minimumHistoryGameDays\":0"),
                  2L),
          LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
          "product catalog invalid policy threshold");
    } finally {
      transport.close = success("CLOSED", 2L, 1L, 0L, HASH_A, null, null);
      client.close();
    }
  }

  private static void validateProductCatalogObservationContract() {
    FakeTransport transport = new FakeTransport();
    transport.initialize = success("INITIALIZED", 0L, 1L, 0L, HASH_A, null, null);
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize("{}", transport);
    String body = productCatalogObservationBody();
    String catalogJson = productCatalogJson(HASH_D);
    try {
      transport.observeProductCatalog =
          success(
              "PRODUCT_CATALOG_UPDATED",
              1L,
              1L,
              0L,
              HASH_A,
              productCatalogInstallResult(catalogJson, HASH_D, true),
              null);
      LiveRuntimeClientV1.ProductCatalogMutationResultV1 result =
          client.observeProductCatalog(body, 0L);
      Map<String, Object> request =
          StrictJson.parseObject(transport.lastObserveProductCatalogRequest);
      check(
          request.keySet().equals(
              keys(
                  "expectedGeneration",
                  "expectedSequence",
                  "policy",
                  "venue",
                  "observations",
                  "sourceMissingCommodityKeys",
                  "sourceMissingAsOfGameDay")),
          "product catalog observation request fields");
      check(result.status() == LiveRuntimeClientV1.MutationStatusV1.APPLIED, "observation status");
      check(result.changed(), "observation changed");
      check(result.observation().sequence() == 1L, "observation sequence");

      expectFailure(
          () ->
              client.observeProductCatalog(
                  body.replace(
                      "\"sourceMissingCommodityKeys\":[]",
                      "\"sourceMissingCommodityKeys\":[],\"observations\":[]"),
                  1L),
          LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
          "product catalog observation duplicate field");
    } finally {
      transport.close = success("CLOSED", 1L, 1L, 0L, HASH_A, null, null);
      client.close();
    }
  }

  private static void validateProductCatalogObservationResyncContract() {
    FakeTransport transport = new FakeTransport();
    transport.initialize = success("INITIALIZED", 0L, 1L, 0L, HASH_A, null, null);
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize("{}", transport);
    try {
      transport.observeProductCatalog = "{malformed";
      transport.snapshot = snapshotResponse(1L, HASH_A);
      expectFailure(
          () -> client.observeProductCatalog(productCatalogObservationBody(), 0L),
          LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
          "ambiguous product observation response");
      check(
          client.observation().sequence() == 1L,
          "ambiguous product observation response must resynchronize sequence");

      String catalogJson = productCatalogJson(HASH_D);
      transport.observeProductCatalog =
          success(
              "PRODUCT_CATALOG_UPDATED",
              2L,
              1L,
              0L,
              HASH_A,
              productCatalogInstallResult(catalogJson, HASH_C, true),
              null);
      transport.snapshot = snapshotResponse(2L, HASH_A);
      expectFailure(
          () -> client.observeProductCatalog(productCatalogObservationBody(), 1L),
          LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
          "semantically invalid product observation response");
      check(
          client.observation().sequence() == 2L,
          "semantic product observation failure must resynchronize sequence");
    } finally {
      transport.close = success("CLOSED", 2L, 1L, 0L, HASH_A, null, null);
      client.close();
    }
  }

  private static void validateProductIndexReplacementContract() {
    FakeTransport transport = new FakeTransport();
    transport.initialize = success("INITIALIZED", 0L, 1L, 0L, HASH_A, null, null);
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize("{}", transport);
    String body =
        "{\"indices\":[{\"indexId\":\"sxb-composite\","
            + "\"displayNameKey\":\"sxb.index.composite\",\"kind\":\"COMPOSITE\","
            + "\"components\":[{\"instrumentId\":\"eq.alpha\",\"weightPpm\":600000},"
            + "{\"instrumentId\":\"eq.beta\",\"weightPpm\":400000}]}]}";
    String catalogJson = productCatalogJson(HASH_D);
    try {
      transport.replaceProductIndices =
          success(
              "PRODUCT_INDICES_REPLACED",
              1L,
              1L,
              0L,
              HASH_A,
              productCatalogInstallResult(catalogJson, HASH_D, true),
              null);
      LiveRuntimeClientV1.ProductCatalogMutationResultV1 replaced =
          client.replaceProductIndices(body, 0L);
      Map<String, Object> request =
          StrictJson.parseObject(transport.lastReplaceProductIndicesRequest);
      check(
          request
              .keySet()
              .equals(keys("expectedGeneration", "expectedSequence", "indices")),
          "product index replacement request fields");
      check(
          replaced.status() == LiveRuntimeClientV1.MutationStatusV1.APPLIED,
          "product index replacement status");
      check(replaced.changed(), "product index replacement changed");
      check(
          replaced.observation().sequence() == 1L,
          "product index replacement sequence");

      transport.replaceProductIndices =
          success(
              "UNCHANGED",
              1L,
              1L,
              0L,
              HASH_A,
              productCatalogInstallResult(catalogJson, HASH_D, false),
              null);
      LiveRuntimeClientV1.ProductCatalogMutationResultV1 unchanged =
          client.replaceProductIndices(body, 1L);
      check(
          unchanged.status() == LiveRuntimeClientV1.MutationStatusV1.UNCHANGED,
          "product index replacement unchanged status");
      check(!unchanged.changed(), "product index replacement unchanged flag");

      expectFailure(
          () ->
              client.replaceProductIndices(
                  body.replace("\"weightPpm\":400000", "\"weightPpm\":399999"), 1L),
          LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
          "product index weight closure");
      expectFailure(
          () ->
              client.replaceProductIndices(
                  "{\"indices\":[],\"indices\":[]}", 1L),
          LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
          "product index duplicate field");
    } finally {
      transport.close = success("CLOSED", 1L, 1L, 0L, HASH_A, null, null);
      client.close();
    }
  }

  private static void validateCurrentCommodityContractsContract() {
    FakeTransport transport = new FakeTransport();
    transport.initialize = success("INITIALIZED", 0L, 1L, 0L, HASH_A, null, null);
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize("{}", transport);
    String policy =
        "{\"policyId\":\"commodity-contract-v1\",\"cycleGameDays\":30,"
            + "\"settlementWindowGameDays\":2,\"multiplierUnits\":100,"
            + "\"marginPolicyId\":\"commodity-margin-v1\"}";
    String contracts =
        "{\"catalogStateHash\":\""
            + HASH_D
            + "\",\"contracts\":[{\"commodityKey\":{\"commodityId\":\"ore\","
            + "\"sourceModId\":\"vanilla\"},"
            + "\"contractInstrumentId\":\"commodity-contract:ore:0\","
            + "\"expiryGameDay\":30,\"lastTradeGameDay\":28,"
            + "\"marginPolicyId\":\"commodity-margin-v1\",\"multiplierUnits\":100,"
            + "\"seriesId\":\"commodity-series\"}]}";
    try {
      transport.readCurrentCommodityContracts =
          success("PRODUCT_CONTRACTS", 0L, 1L, 0L, HASH_A, contracts, null);
      LiveRuntimeClientV1.CurrentCommodityContractsViewV1 view =
          required(client.readCurrentCommodityContracts(policy, 0L));
      Map<String, Object> request =
          StrictJson.parseObject(transport.lastReadCurrentCommodityContractsRequest);
      check(
          request
              .keySet()
              .equals(keys("expectedGeneration", "expectedSequence", "gameDay", "policy")),
          "commodity contract request fields");
      check(((Long) request.get("gameDay")).longValue() == 1L, "commodity contract game day");
      check(view.contracts().size() == 1, "commodity contract count");
      check(view.catalogStateHash().equals(HASH_D), "commodity contract catalog hash");
      LiveRuntimeClientV1.CommodityContractViewV1 contract = view.contracts().get(0);
      check(contract.sourceModId().equals("vanilla"), "commodity contract source");
      check(contract.commodityId().equals("ore"), "commodity contract commodity");
      check(contract.lastTradeGameDay() == 28L, "commodity last trade day");
      check(contract.expiryGameDay() == 30L, "commodity expiry day");
      check(contract.multiplierUnits().units() == 100L, "commodity multiplier");

      transport.readCurrentCommodityContracts =
          success("NO_PRODUCT_CATALOG", 0L, 1L, 0L, HASH_A, null, null);
      check(
          !client.readCurrentCommodityContracts(policy, 0L).isPresent(),
          "missing commodity catalog must map to Optional.empty");

      transport.readCurrentCommodityContracts =
          success("PRODUCT_CONTRACTS", 0L, 1L, 0L, HASH_A, contracts, null);
      expectFailure(
          () ->
              client.readCurrentCommodityContracts(
                  policy.replace("\"cycleGameDays\":30", "\"cycleGameDays\":2"), 0L),
          LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
          "commodity contract settlement window"
      );
    } finally {
      transport.close = success("CLOSED", 0L, 1L, 0L, HASH_A, null, null);
      client.close();
    }
  }

  private static void validateLedgerCommitContract() {
    FakeTransport transport = new FakeTransport();
    transport.initialize = success("INITIALIZED", 0L, 1L, 0L, HASH_A, null, null);
    transport.commitLedger =
        success(
            "APPLIED",
            1L,
            1L,
            0L,
            HASH_B,
            "{\"transactionId\":\"tx-ledger-1\",\"replayed\":false,"
                + "\"cashMinorUnits\":100000}",
            null);
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize("{}", transport);
    try {
      LiveRuntimeClientV1.LedgerCommitResultV1 applied =
          client.commitLedgerTransaction("{}");
      check(applied.status() == LiveRuntimeClientV1.MutationStatusV1.APPLIED, "ledger applied");
      check(applied.transactionId().equals("tx-ledger-1"), "ledger transaction id");
      check(applied.cashMinorUnits() == 100_000L, "ledger cash");
      check(applied.observation().sequence() == 1L, "ledger sequence");
      check(transport.lastCommitLedgerRequest.contains("\"transaction\":{}"), "ledger request");

      transport.commitLedger =
          success(
              "REPLAYED",
              1L,
              1L,
              0L,
              HASH_B,
              "{\"transactionId\":\"tx-ledger-1\",\"replayed\":true,"
                  + "\"cashMinorUnits\":100000}",
              null);
      LiveRuntimeClientV1.LedgerCommitResultV1 replayed =
          client.commitLedgerTransaction("{}");
      check(replayed.replayed(), "ledger replay flag");
      check(replayed.observation().sequence() == 1L, "ledger replay sequence");
    } finally {
      transport.close = success("CLOSED", 1L, 1L, 0L, HASH_B, null, null);
      client.close();
    }
  }

  private static void validateTerminationContract() {
    FakeTransport transport = new FakeTransport();
    transport.initialize = success("INITIALIZED", 0L, 1L, 0L, HASH_A, null, null);
    transport.settleTermination =
        success(
            "APPLIED",
            1L,
            1L,
            0L,
            HASH_B,
            terminationResult(TERMINATION_TX, false, 120L, 199_880L, true),
            null);
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize("{}", transport);
    TerminationSettlementCommandV1 command =
        new TerminationSettlementCommandV1(
            "termination-contract",
            "acct-alpha",
            "company-alpha",
            "equity:aaa",
            "plan-termination",
            "quote-termination",
            HASH_A,
            HASH_B,
            HASH_C,
            GENERATION,
            5L,
            0L);
    Price referencePrice = Price.ofRaw(20_000L);
    RatePpm feeRate = RatePpm.ofUnitInterval(100L);
    Money fixedFee = Money.ofMinorUnits(100L);
    RateBps haircut = RateBps.ofMinorUnits(0L);
    try {
      LiveRuntimeClientV1.TerminationSettlementReceiptV1 receipt =
          client.settleTermination(
              command,
              TERMINATION_BATCH_IDENTITY,
              referencePrice,
              feeRate,
              fixedFee,
              haircut);
      check(
          receipt.status() == LiveRuntimeClientV1.MutationStatusV1.APPLIED,
          "termination applied");
      check(receipt.settledQuantity() == 10L, "termination quantity");
      check(receipt.terminationFee().minorUnits() == 120L, "termination fee");
      check(receipt.netCashflow().minorUnits() == 199_880L, "termination net cashflow");
      check(receipt.beforePositionVersion().get().longValue() == 1L, "termination before version");
      check(receipt.afterPositionVersion().get().longValue() == 2L, "termination after version");
      check(client.observation().sequence() == 1L, "termination sequence");
      check(
          transport.lastSettleTerminationRequest.contains("\"feeRatePpm\":100"),
          "termination request terms");
      transport.readTerminationReceipt =
          success(
              "TERMINATION_RECEIPT",
              1L,
              1L,
              0L,
              HASH_B,
              terminationResult(TERMINATION_TX, false, 120L, 199_880L, true),
              null);
      LiveRuntimeClientV1.TerminationReceiptViewV1 persistedReceipt =
          client
              .terminationReceiptByIdempotencyKey("acct-alpha", "termination-contract")
              .orElseThrow(() -> new IllegalStateException("persisted receipt lookup is empty"));
      check(
          persistedReceipt.transactionId().equals(TERMINATION_TX),
          "persisted receipt transaction id");
      check(
          persistedReceipt.auditBatchIdentityHash().equals(TERMINATION_BATCH_IDENTITY),
          "persisted receipt audit identity");
      check(
          transport.lastReadTerminationReceiptRequest.contains("\"idempotencyKey\"")
              && transport.lastReadTerminationReceiptRequest.contains("\"transactionId\":null"),
          "persisted receipt lookup request");
      transport.readTerminationReceipt =
          success("NOT_FOUND", 1L, 1L, 0L, HASH_B, null, null);
      check(
          !client
              .terminationReceiptByTransactionId("acct-alpha", "term-tx-" + HASH_A)
              .isPresent(),
          "persisted receipt not-found result");
      transport.snapshot =
          success(
              "SNAPSHOT",
              1L,
              1L,
              0L,
              HASH_B,
              null,
              snapshotDocumentV2(
                  HASH_B, terminationLedgerJson(TERMINATION_TX, 120L, 199_880L)));
      LiveRuntimeClientV1.SnapshotResultV1 persisted = client.snapshot();
      check(
          persisted.snapshotJson().contains("\"termination_receipts\":["),
          "v2 snapshot termination receipts");
      transport.snapshot =
          success(
              "SNAPSHOT",
              1L,
              1L,
              0L,
              HASH_B,
              null,
              snapshotDocumentV2(
                      HASH_B, terminationLedgerJson(TERMINATION_TX, 120L, 199_880L))
                  .replace("\"canonical_encoding_version\":2", "\"canonical_encoding_version\":3"));
      expectFailure(
          client::snapshot,
          LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
          "v3 snapshot without explicit audit identity");
      transport.snapshot =
          success(
              "SNAPSHOT",
              1L,
              1L,
              0L,
              HASH_B,
              null,
              snapshotDocumentV3(
                  HASH_B,
                  terminationLedgerJson("term-tx-" + HASH_D, HASH_D, 120L, 199_880L)));
      LiveRuntimeClientV1.SnapshotResultV1 auditBound = client.snapshot();
      check(
          auditBound.snapshotJson().contains("\"canonical_encoding_version\":3"),
          "v3 snapshot audit batch identity");
      transport.snapshot =
          success("SNAPSHOT", 1L, 1L, 0L, HASH_B, null, mixedSnapshotDocumentV3(HASH_B));
      LiveRuntimeClientV1.SnapshotResultV1 mixed = client.snapshot();
      check(
          mixed.snapshotJson().contains("\"audit_batch_identity_hash\""),
          "v3 mixed receipt field sets");
      transport.snapshot =
          success(
              "SNAPSHOT",
              1L,
              1L,
              0L,
              HASH_B,
              null,
              snapshotDocumentV2(
                      HASH_B,
                      terminationLedgerJson(TERMINATION_TX, 120L, 199_880L))
                  .replace(
                      "\"gross_cashflow_minor_units\":200000",
                      "\"gross_cashflow_minor_units\":199999"));
      expectFailure(
          client::snapshot,
          LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
          "v2 snapshot termination closure");

      transport.settleTermination =
          success(
              "APPLIED",
              2L,
              1L,
              0L,
              HASH_C,
              terminationResult("termination-tx-wrong-fee", false, 121L, 199_879L, true),
              null);
      expectFailure(
          () ->
              client.settleTermination(
                  command,
                  TERMINATION_BATCH_IDENTITY,
                  referencePrice,
                  feeRate,
                  fixedFee,
                  haircut),
          LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
          "termination fee must re-derive from terms");
      check(client.observation().sequence() == 1L, "termination fee failure must not advance");

      transport.settleTermination =
          success(
              "APPLIED",
              2L,
              1L,
              0L,
              HASH_C,
              terminationResultWithLedger(
                  "termination-tx-invalid-ledger", "{}", false, 120L, 199_880L, true),
              null);
      expectFailure(
          () ->
              client.settleTermination(
                  command,
                  TERMINATION_BATCH_IDENTITY,
                  referencePrice,
                  feeRate,
                  fixedFee,
                  haircut),
          LiveRuntimeClientV1.FORMAT_DIAGNOSTIC,
          "termination ledger JSON must be canonical");
      check(client.observation().sequence() == 1L, "invalid ledger failure must not advance");

      transport.settleTermination =
          success(
              "APPLIED",
              2L,
              1L,
              0L,
              HASH_C,
              terminationResultWithLedger(
                  "term-tx-" + HASH_A,
                  terminationLedgerJson(TERMINATION_TX, 120L, 199_880L),
                  false,
                  120L,
                  199_880L,
                  true),
              null);
      expectFailure(
          () ->
              client.settleTermination(
                  command,
                  TERMINATION_BATCH_IDENTITY,
                  referencePrice,
                  feeRate,
                  fixedFee,
                  haircut),
          LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
          "termination ledger batch identity must match transaction id");
      check(client.observation().sequence() == 1L, "ledger identity failure must not advance");

      transport.settleTermination =
          success(
              "APPLIED",
              2L,
              1L,
              0L,
              HASH_C,
              terminationResult(TERMINATION_TX, false, 120L, 199_880L, true)
                  .replace(
                      "\"auditBatchIdentityHash\":\"" + TERMINATION_BATCH_IDENTITY + "\"",
                      "\"auditBatchIdentityHash\":\"" + HASH_A + "\""),
              null);
      expectFailure(
          () -> client.settleTermination(
              command,
              HASH_A,
              referencePrice,
              feeRate,
              fixedFee,
              haircut),
          LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
          "termination result audit identity must match ledger identity");
      check(client.observation().sequence() == 1L, "audit identity failure must not advance");

      transport.settleTermination =
          success(
              "REPLAYED",
              1L,
              1L,
              0L,
              HASH_B,
              terminationResult(TERMINATION_TX, true, 120L, 199_880L, false),
              null);
      expectFailure(
          () ->
              client.settleTermination(
                  command,
                  TERMINATION_BATCH_IDENTITY,
                  referencePrice,
                  feeRate,
                  fixedFee,
                  haircut),
          LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
          "replayed termination requires position evidence");
      check(client.observation().sequence() == 1L, "missing evidence failure must not advance");

      transport.settleTermination =
          success(
              "REPLAYED",
              1L,
              1L,
              0L,
              HASH_B,
              terminationResult(TERMINATION_TX, true, 120L, 199_880L, true),
              null);
      LiveRuntimeClientV1.TerminationSettlementReceiptV1 replayed =
          client.settleTermination(
              command,
              TERMINATION_BATCH_IDENTITY,
              referencePrice,
              feeRate,
              fixedFee,
              haircut);
      check(replayed.replayed(), "termination replay flag");
      check(
          replayed
                  .beforePositionVersion()
                  .orElseThrow(
                      () -> new IllegalStateException("termination replay before is absent"))
              == 1L,
          "termination replay preserves before");
      check(
          replayed
                  .afterPositionVersion()
                  .orElseThrow(
                      () -> new IllegalStateException("termination replay after is absent"))
              == 2L,
          "termination replay preserves after");

      transport.settleTermination =
          success(
              "REPLAYED",
              3L,
              1L,
              1L,
              HASH_D,
              terminationResult(TERMINATION_TX, true, 120L, 199_880L, true),
              null);
      LiveRuntimeClientV1.TerminationSettlementReceiptV1 caughtUp =
          client.settleTermination(
              command,
              TERMINATION_BATCH_IDENTITY,
              referencePrice,
              feeRate,
              fixedFee,
              haircut);
      check(caughtUp.replayed(), "termination lost-response replay");
      check(client.observation().sequence() == 3L, "termination replay catches up sequence");
      check(client.observation().dayId() == 1L, "termination replay catches up day");
      check(client.observation().tick() == 1L, "termination replay catches up tick");
      check(client.observation().stateHash().equals(HASH_D), "termination replay catches up hash");
      transport.readTerminationReceipt =
          success("NOT_FOUND", 4L, 1L, 1L, HASH_A, null, null);
      check(
          !client
              .terminationReceiptByTransactionId("acct-alpha", "term-tx-" + HASH_A)
              .isPresent(),
          "read-only receipt lookup advances stale observation");
      check(client.observation().sequence() == 4L, "receipt lookup observation catch-up");
    } finally {
      transport.close =
          success(
              "CLOSED",
              client.observation().sequence(),
              client.observation().dayId(),
              client.observation().tick(),
              client.observation().stateHash(),
              null,
              null);
      client.close();
    }
  }

  private static void validateMarginCapacityContract() {
    FakeTransport transport = new FakeTransport();
    transport.initialize = success("INITIALIZED", 0L, 1L, 0L, HASH_A, null, null);
    transport.reserveMarginCapacity =
        success(
            "APPLIED",
            1L,
            1L,
            0L,
            HASH_B,
            marginCapacityResult(
                "RESERVED",
                1_000L,
                "HELD",
                0L,
                0L,
                null,
                0L,
                null),
            null);
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize("{}", transport);
    MarginCapacityReserveCommandV1 reserve =
        new MarginCapacityReserveCommandV1(
            "reservation-contract",
            "order-contract",
            "equity:aaa",
            Money.ofMinorUnits(1_000L),
            0L,
            0L,
            "reserve-command-contract");
    try {
      LiveRuntimeClientV1.MarginCapacityMutationResultV1 applied =
          client.reserveMarginCapacity("acct-alpha", reserve);
      check(
          applied.status() == LiveRuntimeClientV1.MutationStatusV1.APPLIED,
          "margin reserve applied");
      check(
          applied.resultStatus() == LiveRuntimeClientV1.MarginCapacityMutationStatusV1.RESERVED,
          "margin reserve result status");
      check(applied.entry().amount().minorUnits() == 1_000L, "margin reserve amount");
      check(applied.entry().status().name().equals("HELD"), "margin reserve entry status");
      check(applied.accountId().equals("acct-alpha"), "margin reserve account");
      check(applied.totalHeld().minorUnits() == 1_000L, "margin reserve total held");
      check(applied.observation().sequence() == 1L, "margin reserve sequence");
      check(
          transport.lastReserveMarginCapacityRequest.contains("\"amountMinorUnits\":1000"),
          "margin reserve request");

      transport.reserveMarginCapacity =
          success(
              "REPLAYED",
              1L,
              1L,
              0L,
              HASH_B,
              marginCapacityResult(
                  "REPLAYED",
                  1_000L,
                  "HELD",
                  0L,
                  0L,
                  null,
                  0L,
                  null),
              null);
      LiveRuntimeClientV1.MarginCapacityMutationResultV1 replayed =
          client.reserveMarginCapacity("acct-alpha", reserve);
      check(
          replayed.status() == LiveRuntimeClientV1.MutationStatusV1.REPLAYED,
          "margin reserve replay status");

      transport.reserveMarginCapacity =
          success(
              "REPLAYED",
              2L,
              1L,
              0L,
              HASH_D,
              marginCapacityResult(
                  "REPLAYED",
                  1_000L,
                  "HELD",
                  0L,
                  0L,
                  null,
                  0L,
                  null),
              null);
      LiveRuntimeClientV1.MarginCapacityMutationResultV1 caughtUpReplay =
          client.reserveMarginCapacity("acct-alpha", reserve, 1L);
      check(caughtUpReplay.observation().sequence() == 2L, "margin replay catch-up sequence");

      transport.reserveMarginCapacity =
          success(
              "REPLAYED",
              2L,
              1L,
              0L,
              HASH_D,
              marginCapacityResult(
                      "REPLAYED",
                      999L,
                      "HELD",
                      0L,
                      0L,
                      null,
                      0L,
                      null),
              null);
      expectFailure(
          () -> client.reserveMarginCapacity("acct-alpha", reserve),
          LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
          "margin held replay total mismatch");
      check(client.observation().sequence() == 2L, "replay mismatch must not advance");

      transport.reserveMarginCapacity =
          success(
              "APPLIED",
              3L,
              1L,
              0L,
              HASH_C,
              marginCapacityResult(
                      "RESERVED",
                      1_000L,
                      "HELD",
                      0L,
                      0L,
                      null,
                      0L,
                      null)
                  .replace(
                      "\"reservationId\":\"reservation-contract\"",
                      "\"reservationId\":\"reservation-other\""),
              null);
      expectFailure(
          () -> client.reserveMarginCapacity("acct-alpha", reserve),
          LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
          "margin reserve entry identity mismatch");
      check(client.observation().sequence() == 2L, "margin mismatch must not advance");

      transport.reserveMarginCapacity =
          success(
              "APPLIED",
              3L,
              1L,
              0L,
              HASH_C,
              marginCapacityResult(
                      "RESERVED",
                      1_000L,
                      "HELD",
                      0L,
                      0L,
                      null,
                      0L,
                      null)
                  .replace("\"totalHeldMinorUnits\":1000", "\"totalHeldMinorUnits\":999"),
              null);
      expectFailure(
          () -> client.reserveMarginCapacity("acct-alpha", reserve),
          LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
          "margin reserve total held mismatch");

      transport.settleMarginCapacity =
          success(
              "APPLIED",
              3L,
              1L,
              0L,
              HASH_C,
              marginCapacityResult(
                  "RELEASED",
                  0L,
                  "RELEASED",
                  0L,
                  1_000L,
                  0L,
                  1L,
                  "settle-command-contract"),
              null);
      LiveRuntimeClientV1.MarginCapacityMutationResultV1 settled =
          client.settleMarginCapacity(
              "acct-alpha",
              new MarginCapacitySettleCommandV1(
                  "reservation-contract",
                  Money.zero(),
                  0L,
                  "settle-command-contract"));
      check(
          settled.resultStatus() == LiveRuntimeClientV1.MarginCapacityMutationStatusV1.RELEASED,
          "margin settle result status");
      check(settled.entry().releasedAmount().minorUnits() == 1_000L, "margin released amount");
      check(settled.totalHeld().isZero(), "margin settled total held");
      check(settled.entry().settlementTick().orElse(-1L) == 0L, "margin settlement tick");
      check(settled.observation().sequence() == 3L, "margin settle sequence");
      check(
          transport.lastSettleMarginCapacityRequest.contains("\"settlementTick\":0"),
          "margin settle request");
    } finally {
      transport.close = success("CLOSED", 3L, 1L, 0L, HASH_C, null, null);
      client.close();
    }
  }

  private static String marginCapacityResult(
      String resultStatus,
      long totalHeld,
      String entryStatus,
      long consumed,
      long released,
      Long settlementTick,
      long version,
      String settleCommandId) {
    return "{"
        + "\"accountId\":\"acct-alpha\","
        + "\"status\":"
        + jsonString(resultStatus)
        + ",\"entry\":{"
        + "\"reservationId\":\"reservation-contract\","
        + "\"orderId\":\"order-contract\","
        + "\"instrumentId\":\"equity:aaa\","
        + "\"amountMinorUnits\":1000,"
        + "\"accountLedgerVersion\":0,"
        + "\"createdTick\":0,"
        + "\"status\":"
        + jsonString(entryStatus)
        + ",\"consumedAmountMinorUnits\":"
        + consumed
        + ",\"releasedAmountMinorUnits\":"
        + released
        + ",\"settlementTick\":"
        + (settlementTick == null ? "null" : Long.toString(settlementTick))
        + ",\"version\":"
        + version
        + ",\"reserveCommandId\":\"reserve-command-contract\","
        + "\"settleCommandId\":"
        + (settleCommandId == null ? "null" : jsonString(settleCommandId))
        + "},\"totalHeldMinorUnits\":"
        + totalHeld
        + ",\"journalStateHash\":\""
        + HASH_C
        + "\"}";
  }

  private static String terminationResult(
      String transactionId,
      boolean replayed,
      long fee,
      long netCashflow,
      boolean includePositionEvidence) {
    return terminationResultWithLedger(
        transactionId,
        terminationLedgerJson(transactionId, fee, netCashflow),
        replayed,
        fee,
        netCashflow,
        includePositionEvidence);
  }

  private static String terminationResultWithLedger(
      String transactionId,
      String ledgerTransactionJson,
      boolean replayed,
      long fee,
      long netCashflow,
      boolean includePositionEvidence) {
    return "{\"transactionId\":\""
        + transactionId
        + "\",\"auditBatchIdentityHash\":\""
        + TERMINATION_BATCH_IDENTITY
        + "\",\"ledgerTransactionJson\":"
        + jsonString(ledgerTransactionJson)
        + ",\"replayed\":"
        + replayed
        + ",\"settledQuantityUnits\":10,\"referencePriceRaw\":20000,"
        + "\"grossNotionalMinorUnits\":200000,\"explicitHaircutMinorUnits\":0,"
        + "\"grossCashflowMinorUnits\":200000,\"carryingAmountMinorUnits\":10000,"
        + "\"terminationFeeMinorUnits\":"
        + fee
        + ",\"netCashflowMinorUnits\":"
        + netCashflow
        + ",\"cashIncreaseMinorUnits\":"
        + netCashflow
        + ",\"cashDecreaseMinorUnits\":0,\"debtIncreaseMinorUnits\":0,"
        + "\"realizedPnlMinorUnits\":190000,"
        + (includePositionEvidence
            ? "\"beforePositionVersion\":1,\"beforePositionHash\":\""
                + HASH_A
                + "\",\"afterPositionVersion\":2,\"afterPositionHash\":\""
                + HASH_B
                + "\"}"
            : "\"beforePositionVersion\":null,\"beforePositionHash\":null,"
                + "\"afterPositionVersion\":null,\"afterPositionHash\":null}");
  }

  private static String terminationLedgerJson(String transactionId, long fee, long netCashflow) {
    return terminationLedgerJson(transactionId, HASH_C, fee, netCashflow);
  }

  private static String terminationLedgerJson(
      String transactionId, String batchIdentityHash, long fee, long netCashflow) {
    try {
      return RuntimeLedgerSnapshotCodec.encodeTransaction(
          new LedgerTransaction(
              transactionId,
              "acct-alpha",
              "termination-contract",
              0L,
              LedgerTransactionKind.TERMINATION_SETTLEMENT,
              LedgerStatus.COMMITTED,
              "term-receipt-" + batchIdentityHash,
              "sector_bourse.termination-batch/" + batchIdentityHash + "/v1",
              batchIdentityHash,
              1,
              Arrays.asList(
                  new LedgerPosting(
                      AccountCode.FEE_EXPENSE,
                      Money.ofMinorUnits(fee),
                      Money.zero(),
                      "equity:aaa",
                      0L,
                      batchIdentityHash,
                      1,
                      "test.termination.fee"),
                  new LedgerPosting(
                      AccountCode.LONG_POSITION,
                      Money.zero(),
                      Money.ofMinorUnits(10_000L),
                      "equity:aaa",
                      10L,
                      batchIdentityHash,
                      1,
                      "test.termination.position"),
                  new LedgerPosting(
                      AccountCode.CASH_FREE,
                      Money.ofMinorUnits(netCashflow),
                      Money.zero(),
                      "equity:aaa",
                      0L,
                      batchIdentityHash,
                      1,
                      "test.termination.cash"),
                  new LedgerPosting(
                      AccountCode.REALIZED_PNL,
                      Money.zero(),
                      Money.ofMinorUnits(190_000L),
                      "equity:aaa",
                      0L,
                      batchIdentityHash,
                      1,
                      "test.termination.pnl"))));
    } catch (RuntimeException failure) {
      throw new IllegalStateException("termination test transaction is invalid", failure);
    }
  }

  private static void validateOrderSubmitFixture() {
    FakeTransport transport = new FakeTransport();
    transport.initialize = success("INITIALIZED", 0L, 1L, 0L, HASH_A, null, null);
    String fixtureResult = readFixture("live-order-submit-result-v1.json");
    transport.submit = orderResponse("APPLIED", 1L, HASH_B, fixtureResult);
    transport.close = success("CLOSED", 1L, 1L, 0L, HASH_B, null, null);
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize("{}", transport);
    try {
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
      OrderResultV1 result = client.submit(command, 0L).toDomainResultOrThrow();
      OrderReadViewV1 view =
          result
              .orderView()
              .orElseThrow(() -> new IllegalStateException("fixture order view is missing"));
      check(result.status() == OrderCommandStatusV1.ACCEPTED, "fixture command status");
      check(view.order().orderId().equals("ord-acct-alpha-1"), "fixture order identity");
      check(view.order().status() == OrderStatus.ACTIVE, "fixture order status");
      check(view.reservation().isPresent(), "fixture reservation");
      check(view.reservation().get().reservationVersion() == 1L, "fixture reservation version");
      check(view.events().size() == 1, "fixture event count");
      check(view.events().get(0).eventSequence() == 1L, "fixture event sequence");
      check(view.events().get(0).toStatus() == OrderStatus.ACTIVE, "fixture event status");
      transport.submit =
          orderResponse(
              "APPLIED",
              2L,
              HASH_C,
              fixtureResult.replaceFirst(
                  "\"orderStatus\":\"ACCEPTED\"", "\"orderStatus\":\"UPDATED\""));
      OrderResultV1 updated = client.submit(command, 1L).toDomainResultOrThrow();
      check(updated.status() == OrderCommandStatusV1.UPDATED, "fixture updated status");
      transport.close = success("CLOSED", 2L, 1L, 0L, HASH_C, null, null);
      String mismatchedReservation =
          fixtureResult.replace(
              "\"reservation\":{\"accountId\":\"acct-alpha\"",
              "\"reservation\":{\"accountId\":\"wrong-account\"");
      transport.submit = orderResponse("APPLIED", 3L, HASH_A, mismatchedReservation);
      expectFailure(
          () -> client.submit(command, 2L),
          LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
          "reservation/order mismatch");
      String mismatchedOrderAccount =
          fixtureResult.replace(
              "\"order\":{\"accountId\":\"acct-alpha\"",
              "\"order\":{\"accountId\":\"wrong-account\"");
      transport.submit = orderResponse("APPLIED", 3L, HASH_A, mismatchedOrderAccount);
      expectFailure(
          () -> client.submit(command, 2L),
          LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
          "order account mismatch");
      String mismatchedOrderInstrument =
          fixtureResult.replace(
              "\"order\":{\"accountId\":\"acct-alpha\",\"createdMoment\":0,"
                  + "\"fillPolicy\":\"PARTIAL_CANCEL\",\"generationId\":\"0000000001\","
                  + "\"globalSequenceNo\":1,\"idempotencyKey\":\"abi-buy\","
                  + "\"instrumentId\":\"equity:aaa\"",
              "\"order\":{\"accountId\":\"acct-alpha\",\"createdMoment\":0,"
                  + "\"fillPolicy\":\"PARTIAL_CANCEL\",\"generationId\":\"0000000001\","
                  + "\"globalSequenceNo\":1,\"idempotencyKey\":\"abi-buy\","
                  + "\"instrumentId\":\"equity:other\"");
      if (mismatchedOrderInstrument.equals(fixtureResult)) {
        throw new IllegalStateException("order instrument fixture token was not found");
      }
      transport.submit = orderResponse("APPLIED", 3L, HASH_A, mismatchedOrderInstrument);
      expectFailure(
          () -> client.submit(command, 2L),
          LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
          "order instrument mismatch");
    } finally {
      client.close();
    }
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

  private static OrderSubmissionCommandV1 limitGtcBuy() {
    return new OrderSubmissionCommandV1(
        "acct-alpha",
        "equity:aaa",
        OrderType.LIMIT,
        OrderSide.BUY,
        Quantity.ofUnits(1L),
        Price.ofRaw(50_000L),
        null,
        null,
        TimeInForce.GTC,
        GENERATION,
        "client-limit-gtc",
        3L,
        0L);
  }

  private static OrderSubmissionCommandV1 withGeneration(
      OrderSubmissionCommandV1 command, String generation) {
    return new OrderSubmissionCommandV1(
        command.accountId(),
        command.instrumentId(),
        command.orderType(),
        command.side(),
        command.requestedQuantity(),
        command.limitPrice().orElse(null),
        command.triggerPrice().orElse(null),
        command.protectionBps().orElse(null),
        command.timeInForce(),
        new GenerationId(generation),
        command.idempotencyKey(),
        command.createdMoment(),
        command.globalSequenceNo());
  }

  private static OrderCancelCommandV1 cancelCommand() {
    return new OrderCancelCommandV1(
        "acct-alpha",
        "ord-limit-1",
        1L,
        OrderStatus.CANCELLED,
        OrderReasonCode.USER_CANCELLED,
        3L,
        GENERATION,
        "client-cancel",
        0L);
  }

  private static void validateSubmissionRequest(
      String source, long sequence, OrderSubmissionCommandV1 command) {
    check(source != null, "submission request captured");
    Map<String, Object> root = StrictJson.parseObject(source);
    check(
        root.keySet().equals(keys("expectedGeneration", "expectedSequence", "command")),
        "submission envelope fields");
    check(command.generationId().value().equals(root.get("expectedGeneration")), "generation");
    check(((Long) root.get("expectedSequence")).longValue() == sequence, "sequence");
    @SuppressWarnings("unchecked")
    Map<String, Object> body = (Map<String, Object>) root.get("command");
    check(
        body.keySet()
            .equals(
                keys(
                    "accountId",
                    "instrumentId",
                    "orderType",
                    "side",
                    "requestedQuantityUnits",
                    "limitPriceRaw",
                    "triggerPriceRaw",
                    "protectionBps",
                    "timeInForce",
                    "fillPolicy",
                    "idempotencyKey",
                    "createdMoment",
                    "globalSequenceNo",
                    "marginLeverageHalfUnits")),
        "submission command fields");
    check(command.accountId().equals(body.get("accountId")), "account id encoding");
    check(command.instrumentId().equals(body.get("instrumentId")), "instrument id encoding");
    check("LIMIT".equals(body.get("orderType")), "order type encoding");
    check("BUY".equals(body.get("side")), "side encoding");
    check(((Long) body.get("requestedQuantityUnits")).longValue() == 1L, "quantity units");
    check(((Long) body.get("limitPriceRaw")).longValue() == 50_000L, "limit raw");
    check(
        body.containsKey("triggerPriceRaw") && body.get("triggerPriceRaw") == null, "trigger null");
    check(
        body.containsKey("protectionBps") && body.get("protectionBps") == null, "protection null");
    check("GTC".equals(body.get("timeInForce")), "time-in-force encoding");
    check(command.fillPolicy().name().equals(body.get("fillPolicy")), "fill policy encoding");
    check(
        ((Long) body.get("createdMoment")).longValue() == command.createdMoment(), "created tick");
    check(
        ((Long) body.get("globalSequenceNo")).longValue() == command.globalSequenceNo(),
        "global sequence");
    check(
        ((Long) body.get("marginLeverageHalfUnits")).intValue()
            == command.marginLeverage().halfUnits(),
        "margin leverage");
  }

  private static void validateCancellationRequest(
      String source, long sequence, OrderCancelCommandV1 command) {
    check(source != null, "cancel request captured");
    Map<String, Object> root = StrictJson.parseObject(source);
    check(
        root.keySet().equals(keys("expectedGeneration", "expectedSequence", "command")),
        "cancel envelope fields");
    check(((Long) root.get("expectedSequence")).longValue() == sequence, "cancel sequence");
    @SuppressWarnings("unchecked")
    Map<String, Object> body = (Map<String, Object>) root.get("command");
    check(
        body.keySet()
            .equals(
                keys(
                    "accountId",
                    "orderId",
                    "expectedVersion",
                    "targetStatus",
                    "reasonCode",
                    "tick",
                    "idempotencyKey",
                    "globalSequenceNo")),
        "cancel command fields");
    check(command.orderId().equals(body.get("orderId")), "cancel order id");
    check(((Long) body.get("expectedVersion")).longValue() == 1L, "cancel version");
    check("CANCELLED".equals(body.get("targetStatus")), "cancel target");
    check("USER_CANCELLED".equals(body.get("reasonCode")), "cancel reason");
  }

  private static void validateReadViewRequest(
      String source, long sequence, String accountId, String instrumentId, String orderId) {
    check(source != null, "read-view request captured");
    Map<String, Object> root = StrictJson.parseObject(source);
    check(
        root.keySet()
            .equals(
                keys(
                    "expectedGeneration",
                    "expectedSequence",
                    "accountId",
                    "instrumentId",
                    "orderId")),
        "read-view request fields");
    check(GENERATION.value().equals(root.get("expectedGeneration")), "read-view generation");
    check(((Long) root.get("expectedSequence")).longValue() == sequence, "read-view sequence");
    check(accountId.equals(root.get("accountId")), "read-view account");
    check(
        instrumentId == null
            ? root.get("instrumentId") == null
            : instrumentId.equals(root.get("instrumentId")),
        "read-view instrument");
    check(
        orderId == null ? root.get("orderId") == null : orderId.equals(root.get("orderId")),
        "read-view order");
  }

  private static void validateReadRiskRequest(
      String source, long sequence, String accountId, String riskPolicyId) {
    check(source != null, "read-risk request captured");
    Map<String, Object> root = StrictJson.parseObject(source);
    check(
        root.keySet()
            .equals(keys("expectedGeneration", "expectedSequence", "accountId", "riskPolicyId")),
        "read-risk request fields");
    check(GENERATION.value().equals(root.get("expectedGeneration")), "read-risk generation");
    check(((Long) root.get("expectedSequence")).longValue() == sequence, "read-risk sequence");
    check(accountId.equals(root.get("accountId")), "read-risk account");
    check(riskPolicyId.equals(root.get("riskPolicyId")), "read-risk policy");
  }

  private static String readViewResponse(
      long sequence, String hash, String accountId, String instrumentId, String orderId) {
    String result =
        "{"
            + "\"accountId\":\""
            + accountId
            + "\","
            + "\"instrumentId\":"
            + (instrumentId == null ? "null" : jsonString(instrumentId))
            + ","
            + "\"orderId\":"
            + (orderId == null ? "null" : jsonString(orderId))
            + ","
            + "\"cash\":{\"freeMinorUnits\":800000,"
            + "\"reservedMinorUnits\":200000,\"totalMinorUnits\":1000000,"
            + "\"ledgerVersion\":7,\"ledgerHash\":\""
            + HASH_A
            + "\"},"
            + "\"positions\":[{\"instrumentId\":\"equity:aaa\","
            + "\"quantityUnits\":3,\"costMinorUnits\":297000,\"lotCount\":2}],"
            + "\"orders\":{\"active\":["
            + orderSummaryJson()
            + "],\"terminal\":[]},"
            + "\"recentFills\":[{\"fillId\":\"fill-1\",\"orderId\":\"ord-limit-1\","
            + "\"instrumentId\":\"equity:aaa\",\"side\":\"BUY\",\"gameDay\":2,"
            + "\"transactionTick\":3,"
            + "\"quantityUnits\":1,\"fillPriceRaw\":100000,"
            + "\"feeMinorUnits\":100,\"realizedPnlMinorUnits\":0,"
            + "\"positionEffect\":\"OPEN_LONG\"}],"
            + "\"realizedPnl\":{\"available\":true,\"valueMinorUnits\":44000,"
            + "\"source\":\"LEDGER_REALIZED_PNL_POSTINGS\",\"unavailableReason\":null}"
            + "}";
    return success("READ_VIEW", sequence, 1L, 0L, hash, result, null);
  }

  private static String orderSummaryJson() {
    return "{\"orderId\":\"ord-limit-1\",\"instrumentId\":\"equity:aaa\","
        + "\"side\":\"BUY\",\"orderType\":\"LIMIT\",\"status\":\"ACTIVE\","
        + "\"requestedQuantityUnits\":1,\"remainingQuantityUnits\":1,"
        + "\"limitPriceRaw\":50000,\"timeInForce\":\"GTC\",\"version\":1,"
        + "\"globalSequenceNo\":1,\"reasonCode\":null}";
  }

  private static String riskResponse(
      String envelopeStatus,
      long sequence,
      String hash,
      String riskStatus,
      boolean requiresLiquidation,
      boolean withPositions) {
    long cash = 100_000L;
    long reservedCash = 20_000L;
    long exposure = withPositions ? 300_000L : 0L;
    long initialMargin = withPositions ? 150_000L : 0L;
    long maintenanceMargin = withPositions ? 90_000L : 0L;
    long liability;
    long equity;
    if (withPositions) {
      switch (riskStatus) {
        case "HEALTHY":
          equity = 400_000L;
          break;
        case "WARNING":
          equity = 100_000L;
          break;
        case "MARGIN_CALL":
          equity = 75_000L;
          break;
        case "LIQUIDATION_REQUIRED":
          equity = 50_000L;
          break;
        default:
          throw new IllegalArgumentException("unsupported fake risk status: " + riskStatus);
      }
      liability = cash + exposure - equity;
    } else {
      equity = cash;
      liability = 0L;
    }
    long availableMargin = equity - initialMargin - reservedCash;
    long riskBuffer = equity - maintenanceMargin;
    Long marginRatioPpm =
        withPositions ? Long.valueOf(Math.floorDiv(equity * 1_000_000L, exposure)) : null;
    boolean canOpenRisk =
        (equity > 0L)
            && ("HEALTHY".equals(riskStatus) || "NO_EXPOSURE".equals(riskStatus))
            && availableMargin >= 0L;
    String snapshot =
        "{"
            + "\"cashMinorUnits\":"
            + cash
            + ","
            + "\"cashFreeMinorUnits\":80000,"
            + "\"cashReservedOrderMinorUnits\":20000,"
            + "\"cashRestrictedShortMinorUnits\":0,"
            + "\"cashSettlementHoldbackMinorUnits\":0,"
            + "\"cashPayableReserveMinorUnits\":0,"
            + "\"loanMinorUnits\":"
            + liability
            + ","
            + "\"debtMinorUnits\":0,"
            + "\"payableMinorUnits\":0,"
            + "\"longRiskValueMinorUnits\":"
            + exposure
            + ","
            + "\"shortRiskValueMinorUnits\":0,"
            + "\"grossExposureMinorUnits\":"
            + exposure
            + ","
            + "\"netExposureMinorUnits\":"
            + exposure
            + ","
            + "\"marginEquityMinorUnits\":"
            + equity
            + ","
            + "\"initialMarginMinorUnits\":"
            + initialMargin
            + ","
            + "\"maintenanceMarginMinorUnits\":"
            + maintenanceMargin
            + ","
            + "\"warningMarginMinorUnits\":"
            + (withPositions ? 105_000L : 0L)
            + ",\"liquidationMarginMinorUnits\":"
            + (withPositions ? 69_000L : 0L)
            + ",\"explicitMarginAmounts\":false,"
            + "\"reservedMarginCapacityMinorUnits\":0,"
            + "\"availableMarginMinorUnits\":"
            + availableMargin
            + ","
            + "\"riskBufferMinorUnits\":"
            + riskBuffer
            + ","
            + "\"marginRatioPpm\":"
            + (marginRatioPpm == null ? "null" : marginRatioPpm.toString())
            + ",\"canOpenRisk\":"
            + canOpenRisk
            + ","
            + "\"requiresLiquidation\":"
            + requiresLiquidation
            + ",\"positions\":"
            + (withPositions
                ? "[{\"instrumentId\":\"equity:aaa\",\"signedUnits\":3,"
                    + "\"isLong\":true,\"riskNotionalMinorUnits\":300000,"
                    + "\"initialMarginMinorUnits\":150000,"
                    + "\"maintenanceMarginMinorUnits\":90000,"
                    + "\"warningMarginMinorUnits\":105000,"
                    + "\"liquidationMarginMinorUnits\":69000,"
                    + "\"markPriceRaw\":100000,\"markTick\":0,"
                    + "\"markEvidenceHash\":\""
                    + HASH_A
                    + "\"}]"
                : "[]")
            + "}";
    String result =
        "{\"evaluationStatus\":\"AVAILABLE\","
            + "\"riskStatus\":\""
            + riskStatus
            + "\",\"reasonCode\":null,"
            + "\"riskPolicyId\":\"stock-risk-retail-2x-v1\","
            + "\"riskPolicyHash\":\""
            + RISK_POLICY_HASH
            + "\","
            + "\"snapshot\":"
            + snapshot
            + ",\"circuitBreakers\":[]}";
    return success(envelopeStatus, sequence, 1L, 0L, hash, result, null);
  }

  private static String riskUnavailableResponse(long sequence, String hash, String reasonCode) {
    String result =
        "{\"evaluationStatus\":\"UNAVAILABLE\",\"riskStatus\":null,"
            + "\"reasonCode\":\""
            + reasonCode
            + "\","
            + "\"riskPolicyId\":\"stock-risk-retail-2x-v1\","
            + "\"riskPolicyHash\":\""
            + RISK_POLICY_HASH
            + "\",\"snapshot\":null,\"circuitBreakers\":[]}";
    return success("RISK_UNAVAILABLE", sequence, 1L, 0L, hash, result, null);
  }

  private static String previewResponse(
      long sequence, String hash, OrderSubmissionCommandV1 command) {
    String result =
        "{"
            + "\"orderId\":\"ord-limit-1\","
            + "\"accountId\":\""
            + command.accountId()
            + "\","
            + "\"instrumentId\":\""
            + command.instrumentId()
            + "\","
            + "\"side\":\"BUY\","
            + "\"orderType\":\"LIMIT\","
            + "\"requestedQuantityUnits\":1,"
            + "\"limitPriceRaw\":50000,"
            + "\"referencePriceRaw\":100000,"
            + "\"expectedFillPriceRaw\":101000,"
            + "\"estimatedNotionalMinorUnits\":100000,"
            + "\"estimatedFeeMinorUnits\":0,"
            + "\"reservedCashMinorUnits\":50000,"
            + "\"limitSatisfied\":false,"
            + "\"marginLong\":null,"
            + "\"reservation\":"
            + limitReservationJson(ReservationState.HELD, 1L)
            + "}";
    return orderResponse("PREVIEWED", sequence, hash, result);
  }

  private static String acceptedOrderResult() {
    return fullOrderResult(
        "ACCEPTED",
        null,
        limitOrderJson(OrderStatus.ACTIVE, 1L, 1L, OrderReasonCode.ACCEPTED),
        limitReservationJson(ReservationState.HELD, 1L),
        "[" + acceptedEventJson() + "]");
  }

  private static String replayedOrderResult() {
    return fullOrderResult(
        "REPLAYED",
        null,
        limitOrderJson(OrderStatus.ACTIVE, 1L, 1L, OrderReasonCode.ACCEPTED),
        limitReservationJson(ReservationState.HELD, 1L),
        "[" + acceptedEventJson() + "]");
  }

  private static String cancelledOrderResult() {
    return fullOrderResult(
        "CANCELLED",
        "USER_CANCELLED",
        limitOrderJson(OrderStatus.CANCELLED, 2L, 2L, OrderReasonCode.USER_CANCELLED),
        limitReservationJson(ReservationState.RELEASED, 2L),
        "[" + acceptedEventJson() + "," + cancelledEventJson() + "]");
  }

  private static String fullOrderResult(
      String orderStatus, String reasonCode, String order, String reservation, String events) {
    return "{\"orderStatus\":\""
        + orderStatus
        + "\",\"reasonCode\":"
        + (reasonCode == null ? "null" : jsonString(reasonCode))
        + ",\"order\":"
        + order
        + ",\"reservation\":"
        + reservation
        + ",\"events\":"
        + events
        + "}";
  }

  private static String limitOrderJson(
      OrderStatus status, long version, long globalSequence, OrderReasonCode reasonCode) {
    return "{\"accountId\":\"acct-alpha\",\"generationId\":\"0000000001\","
        + "\"orderId\":\"ord-limit-1\",\"instrumentId\":\"equity:aaa\","
        + "\"orderType\":\"LIMIT\",\"side\":\"BUY\",\"requestedQuantityUnits\":1,"
        + "\"remainingQuantityUnits\":1,\"limitPriceRaw\":50000,"
        + "\"triggerPriceRaw\":null,\"protectionBps\":null,\"timeInForce\":\"GTC\","
        + "\"status\":\""
        + status.name()
        + "\",\"reservationId\":\"res-ord-limit-1\",\"fillPolicy\":\"PARTIAL_CANCEL\","
        + "\"version\":"
        + version
        + ",\"idempotencyKey\":\"client-limit-gtc\",\"createdMoment\":3,"
        + "\"sequenceNo\":1,\"globalSequenceNo\":"
        + globalSequence
        + ",\"reasonCode\":"
        + (reasonCode == null ? "null" : jsonString(reasonCode.name()))
        + "}";
  }

  private static String limitReservationJson(ReservationState state, long reservationVersion) {
    return "{\"reservationId\":\"res-ord-limit-1\",\"accountId\":\"acct-alpha\","
        + "\"generationId\":\"0000000001\",\"orderId\":\"ord-limit-1\","
        + "\"instrumentId\":\"equity:aaa\",\"kind\":\"OPEN_CASH_BUY\","
        + "\"reservedQuantityUnits\":1,\"referencePriceRaw\":50000,"
        + "\"marginAmountMinorUnits\":50000,\"feeBufferMinorUnits\":0,"
        + "\"impactBufferMinorUnits\":0,\"cashBufferMinorUnits\":0,"
        + "\"marginLeverageHalfUnits\":2,"
        + "\"riskPolicyId\":\"cash-standard\","
        + "\"riskPolicyHash\":\"f6c081f1d33e1ba89d0f9dddb29eddb2f692873fbdb6cdc600f8677078e50b55\","
        + "\"reservationVersion\":"
        + reservationVersion
        + ",\"createdMoment\":3,\"state\":\""
        + state.name()
        + "\"}";
  }

  private static String acceptedEventJson() {
    return eventJson(
        1L, null, OrderStatus.ACTIVE, 50_000L, OrderReasonCode.ACCEPTED, "create-ord-limit-1");
  }

  private static String cancelledEventJson() {
    return eventJson(
        2L,
        OrderStatus.ACTIVE,
        OrderStatus.CANCELLED,
        -50_000L,
        OrderReasonCode.USER_CANCELLED,
        "cancel-ord-limit-1");
  }

  private static String eventJson(
      long sequence,
      OrderStatus fromStatus,
      OrderStatus toStatus,
      long reservationDelta,
      OrderReasonCode reasonCode,
      String correlationId) {
    return "{\"eventId\":\"ord-limit-1-event-"
        + sequence
        + "\",\"orderSequence\":"
        + sequence
        + ",\"fromStatus\":"
        + (fromStatus == null ? "null" : jsonString(fromStatus.name()))
        + ",\"toStatus\":\""
        + toStatus.name()
        + "\",\"tick\":3,\"attemptId\":null,"
        + "\"reservationDeltaMinorUnits\":"
        + reservationDelta
        + ",\"tradeId\":null,\"reasonCode\":\""
        + reasonCode.name()
        + "\",\"correlationId\":\""
        + correlationId
        + "\",\"snapshotHash\":null}";
  }

  private static String success(
      String status,
      long sequence,
      long dayId,
      long tick,
      String hash,
      String result,
      String snapshot) {
    return "{\"status\":\""
        + status
        + "\",\"diagnosticCode\":null,\"diagnostic\":null,\"handleId\":"
        + HANDLE_ID
        + ",\"sequence\":"
        + sequence
        + ",\"generation\":\""
        + GENERATION.value()
        + "\",\"dayId\":"
        + dayId
        + ",\"tick\":"
        + tick
        + ",\"ledgerTick\":"
        + tick
        + ",\"stateHash\":\""
        + hash
        + "\",\"result\":"
        + (result == null ? "null" : result)
        + ",\"snapshotJson\":"
        + (snapshot == null ? "null" : jsonString(snapshot))
        + "}";
  }

  private static String borrowFeeAccrualResult(long gameDay) {
    return "{\"accountId\":\"acct-alpha\",\"borrowId\":\"borrow-1\",\"gameDay\":"
        + gameDay
        + ",\"quantityUnits\":10,\"riskMarkRaw\":100000,\"dailyFeeRateBps\":50,"
        + "\"feeMinorUnits\":5000,\"totalAccruedFeeMinorUnits\":5000}";
  }

  private static String productCatalogJson(String catalogStateHash) {
    return "{\"schemaVersion\":2,\"jsonSchemaVersion\":2,"
        + "\"policy\":{\"policyId\":\"commodity-listing-v1\","
        + "\"minimumHistoryGameDays\":30,\"minimumActiveTradeDays\":20,"
        + "\"minimumProductionMarkets\":1,\"minimumDemandMarkets\":1,"
        + "\"minimumEconomicScale\":1},"
        + "\"venue\":{\"venueId\":\"sector-bourse\",\"jurisdictionId\":\"core\","
        + "\"prohibitedCommodities\":[],\"policyHash\":\""
        + HASH_A
        + "\"},\"commodities\":[{\"schemaVersion\":2,"
        + "\"key\":{\"sourceModId\":\"aa\",\"commodityId\":\"ore\"},"
        + "\"state\":\"SAMPLE_ONLY\",\"firstSeenGameDay\":0,"
        + "\"lastEvaluatedGameDay\":10,\"activeTradeGameDays\":10,"
        + "\"reasons\":[\"ACTIVE_TRADE_DAYS_PENDING\",\"HISTORY_PENDING\"]},"
        + "{\"schemaVersion\":2,"
        + "\"key\":{\"sourceModId\":\"z\",\"commodityId\":\"ore\"},"
        + "\"state\":\"SAMPLE_ONLY\",\"firstSeenGameDay\":0,"
        + "\"lastEvaluatedGameDay\":10,\"activeTradeGameDays\":10,"
        + "\"reasons\":[\"ACTIVE_TRADE_DAYS_PENDING\",\"HISTORY_PENDING\"]}],"
        + "\"indices\":[],\"stateHash\":\""
        + catalogStateHash
        + "\"}";
  }

  private static String productCatalogObservationBody() {
    return "{\"policy\":{\"policyId\":\"commodity-listing-v1\","
        + "\"minimumHistoryGameDays\":30,\"minimumActiveTradeDays\":20,"
        + "\"minimumProductionMarkets\":1,\"minimumDemandMarkets\":1,"
        + "\"minimumEconomicScale\":1},"
        + "\"venue\":{\"venueId\":\"sector-bourse\",\"jurisdictionId\":\"core\","
        + "\"prohibitedCommodities\":[]},"
        + "\"observations\":[{\"key\":{\"sourceModId\":\"aa\","
        + "\"commodityId\":\"ore\"},\"asOfGameDay\":0,"
        + "\"productionMarketCount\":1,\"demandMarketCount\":1,"
        + "\"economicScale\":100,\"hasEconomicSample\":true,"
        + "\"positiveReferencePrice\":true,\"stableIdentity\":true,"
        + "\"nonEconomic\":false,\"meta\":false,\"personnel\":false,"
        + "\"storyOnlyMarket\":false}],"
        + "\"sourceMissingCommodityKeys\":[],\"sourceMissingAsOfGameDay\":null}";
  }

  private static String productCatalogInstallResult(
      String catalogJson, String catalogStateHash, boolean changed) {
    return "{\"catalogJson\":"
        + jsonString(catalogJson)
        + ",\"catalogStateHash\":\""
        + catalogStateHash
        + "\",\"changed\":"
        + changed
        + "}";
  }

  private static String productCatalogReadResult(
      String catalogJson, String catalogStateHash) {
    return "{\"catalogJson\":"
        + jsonString(catalogJson)
        + ",\"catalogStateHash\":\""
        + catalogStateHash
        + "\"}";
  }

  private static String orderResponse(String status, long sequence, String hash, String result) {
    return success(status, sequence, 1L, 0L, hash, result, null);
  }

  private static String rejectedResponse(long sequence, String hash, String result) {
    return "{\"status\":\"REJECTED\",\"diagnosticCode\":\"SXB-LIVE-COMMAND-REJECTED\","
        + "\"diagnostic\":null,\"handleId\":"
        + HANDLE_ID
        + ",\"sequence\":"
        + sequence
        + ",\"generation\":\""
        + GENERATION.value()
        + "\",\"dayId\":1,\"tick\":0,\"ledgerTick\":0,\"stateHash\":\""
        + hash
        + "\",\"result\":"
        + result
        + ",\"snapshotJson\":null}";
  }

  private static String snapshotResponse(long sequence, String hash) {
    return success("SNAPSHOT", sequence, 1L, 0L, hash, null, snapshotDocument(hash));
  }

  private static String snapshotDocument(String hash) {
    return "{\"schema_version\":1,\"canonical_encoding_version\":1,"
        + "\"generation_id\":\""
        + GENERATION.value()
        + "\",\"day_id\":1,\"tick\":0,\"ticks_per_day\":2,\"max_active_orders\":16,"
        + "\"reservation_policy\":{},\"quotes\":[],\"account_ids\":[],\"ledger\":{},"
        + "\"positions\":{},\"orders\":{},\"tick_consumed\":[],\"day_consumed\":[],"
        + "\"tick_receipts\":[],\"state_hash\":\""
        + hash
        + "\"}";
  }

  private static String snapshotDocumentV2(String hash, String ledgerTransactionJson) {
    return "{\"schema_version\":1,\"canonical_encoding_version\":2,"
        + "\"generation_id\":\""
        + GENERATION.value()
        + "\",\"day_id\":1,\"tick\":0,\"ticks_per_day\":2,\"max_active_orders\":16,"
        + "\"reservation_policy\":{},\"quotes\":[],\"account_ids\":[],\"ledger\":{},"
        + "\"positions\":{},\"orders\":{},\"tick_consumed\":[],\"day_consumed\":[],"
        + "\"tick_receipts\":[],\"termination_receipts\":[{"
        + "\"idempotency_key\":\"termination-contract\","
        + "\"account_id\":\"acct-alpha\","
        + "\"company_id\":\"company-alpha\","
        + "\"instrument_id\":\"equity:aaa\","
        + "\"plan_id\":\"plan-termination\","
        + "\"quote_id\":\"quote-termination\","
        + "\"quote_hash\":\""
        + HASH_A
        + "\",\"expected_company_state_hash\":\""
        + HASH_B
        + "\",\"expected_market_evidence_hash\":\""
        + HASH_C
        + "\",\"expected_generation_id\":\""
        + GENERATION.value()
        + "\",\"settlement_game_day\":5,\"state_generation\":0,"
        + "\"reference_price_raw\":20000,\"fee_rate_ppm\":100,"
        + "\"fixed_fee_minor_units\":100,\"explicit_haircut_bps\":0,"
        + "\"terms_hash\":\""
        + HASH_C
        + "\",\"transaction_id\":\""
        + TERMINATION_TX
        + "\","
        + "\"ledger_transaction_json\":"
        + jsonString(ledgerTransactionJson)
        + ",\"settled_quantity_units\":10,\"gross_notional_minor_units\":200000,"
        + "\"explicit_haircut_minor_units\":0,\"gross_cashflow_minor_units\":200000,"
        + "\"carrying_amount_minor_units\":10000,\"termination_fee_minor_units\":120,"
        + "\"net_cashflow_minor_units\":199880,\"cash_increase_minor_units\":199880,"
        + "\"cash_decrease_minor_units\":0,\"debt_increase_minor_units\":0,"
        + "\"realized_pnl_minor_units\":190000,\"before_position_version\":1,"
        + "\"before_position_hash\":\""
        + HASH_A
        + "\",\"after_position_version\":2,\"after_position_hash\":\""
        + HASH_B
        + "\"}],\"state_hash\":\""
        + hash
        + "\"}";
  }

  private static String snapshotDocumentV3(String hash, String ledgerTransactionJson) {
    return snapshotDocumentV2(hash, ledgerTransactionJson)
        .replace("\"canonical_encoding_version\":2", "\"canonical_encoding_version\":3")
        .replace(
            "\"explicit_haircut_bps\":0,",
            "\"explicit_haircut_bps\":0,\"audit_batch_identity_hash\":\""
                + HASH_D
                + "\",")
        .replace(
            "\"transaction_id\":\"" + TERMINATION_TX + "\"",
            "\"transaction_id\":\"term-tx-" + HASH_D + "\"");
  }

  private static String mixedSnapshotDocumentV3(String hash) {
    String v3 =
        snapshotDocumentV3(
            hash, terminationLedgerJson("term-tx-" + HASH_D, HASH_D, 120L, 199_880L));
    String v2 =
        snapshotDocumentV2(
            hash, terminationLedgerJson(TERMINATION_TX, 120L, 199_880L));
    String marker = "\"termination_receipts\":[";
    int legacyStart = v2.indexOf(marker);
    int legacyEnd = v2.indexOf("],\"state_hash\"", legacyStart);
    if (legacyStart < 0 || legacyEnd < 0) {
      throw new IllegalStateException("v2 receipt fixture is malformed");
    }
    String legacyReceipt = v2.substring(legacyStart + marker.length(), legacyEnd);
    int insertion = v3.lastIndexOf("],\"state_hash\"");
    if (insertion < 0) {
      throw new IllegalStateException("v3 receipt fixture is malformed");
    }
    return v3.substring(0, insertion) + "," + legacyReceipt + v3.substring(insertion);
  }

  private static String malformedDuplicateResponse(long sequence, String hash) {
    return snapshotResponse(sequence, hash)
        .replace("{\"status\":\"SNAPSHOT\"", "{\"status\":\"SNAPSHOT\",\"status\":\"SNAPSHOT\"");
  }

  private static String unknownFieldResponse(long sequence, String hash) {
    return snapshotResponse(sequence, hash).replaceFirst("\\}$", ",\"unknown\":1}");
  }

  private static String overflowHandleResponse(long sequence, String hash) {
    return snapshotResponse(sequence, hash)
        .replace("\"handleId\":7", "\"handleId\":9223372036854775808");
  }

  private static String error(
      long handleId,
      long sequence,
      String generation,
      long dayId,
      long tick,
      String hash,
      String code,
      String diagnostic) {
    return "{\"status\":\"ERROR\",\"diagnosticCode\":\""
        + code
        + "\",\"diagnostic\":\""
        + diagnostic
        + "\",\"handleId\":"
        + handleId
        + ",\"sequence\":"
        + sequence
        + ",\"generation\":\""
        + generation
        + "\",\"dayId\":"
        + dayId
        + ",\"tick\":"
        + tick
        + ",\"ledgerTick\":"
        + tick
        + ",\"stateHash\":\""
        + hash
        + "\",\"result\":null,\"snapshotJson\":null}";
  }

  private static void expectFailure(
      ThrowingRunnable operation, String diagnosticCode, String label) {
    try {
      operation.run();
    } catch (LiveRuntimeClientException expected) {
      check(
          diagnosticCode.equals(expected.diagnosticCode()),
          label + ": expected " + diagnosticCode + " but received " + expected.diagnosticCode());
      return;
    }
    throw new IllegalStateException(label + ": expected failure " + diagnosticCode);
  }

  private static void check(boolean condition, String label) {
    if (!condition) {
      throw new IllegalStateException(label);
    }
  }

  private static <T> T required(Optional<T> value) {
    return value.orElseThrow(() -> new IllegalStateException("required optional is empty"));
  }

  private static Set<String> keys(String... values) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(values)));
  }

  private static void join(Thread thread) {
    try {
      thread.join(5000L);
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("owner-thread check interrupted", exception);
    }
    check(!thread.isAlive(), "owner-thread check did not terminate");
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

  private static String repeat(char value) {
    StringBuilder output = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      output.append(value);
    }
    return output.toString();
  }

  @FunctionalInterface
  private interface ThrowingRunnable {
    void run();
  }

  private static final class FakeTransport implements LiveRuntimeClientV1.Transport {
    private String initialize;
    private String preview;
    private String submit;
    private String cancel;
    private String commitLedger = "";
    private String settleTermination = "";
    private String readTerminationReceipt = "";
    private String reserveMarginCapacity = "";
    private String settleMarginCapacity = "";
    private String accrueBorrowFee = "";
    private String repayDebt = "";
    private String installProductCatalog = "";
    private String readProductCatalog = "";
    private String observeProductCatalog = "";
    private String replaceProductIndices = "";
    private String readCurrentCommodityContracts = "";
    private String readView;
    private String readRisk;
    private String snapshot;
    private String close;
    private String lastPreviewRequest;
    private String lastSubmitRequest;
    private String lastCancelRequest;
    private String lastCommitLedgerRequest = "";
    private String lastSettleTerminationRequest = "";
    private String lastReadTerminationReceiptRequest = "";
    private String lastReserveMarginCapacityRequest = "";
    private String lastSettleMarginCapacityRequest = "";
    private String lastAccrueBorrowFeeRequest = "";
    private String lastRepayDebtRequest = "";
    private String lastInstallProductCatalogRequest = "";
    private String lastReadProductCatalogRequest = "";
    private String lastObserveProductCatalogRequest = "";
    private String lastReplaceProductIndicesRequest = "";
    private String lastReadCurrentCommodityContractsRequest = "";
    private String lastReadViewRequest;
    private String lastReadRiskRequest;
    private final AtomicInteger closeCalls = new AtomicInteger();

    @Override
    public String initialize(String requestJson) {
      return initialize;
    }

    @Override
    public String restore(String requestJson) {
      throw new IllegalStateException("restore transport is not used by this self-test");
    }

    @Override
    public String preview(long handleId, String requestJson) {
      lastPreviewRequest = requestJson;
      return preview;
    }

    @Override
    public String submit(long handleId, String requestJson) {
      lastSubmitRequest = requestJson;
      return submit;
    }

    @Override
    public String cancel(long handleId, String requestJson) {
      lastCancelRequest = requestJson;
      return cancel;
    }

    @Override
    public String commitLedger(long handleId, String requestJson) {
      lastCommitLedgerRequest = requestJson;
      return commitLedger;
    }

    @Override
    public String settleTermination(long handleId, String requestJson) {
      lastSettleTerminationRequest = requestJson;
      return settleTermination;
    }

    @Override
    public String readTerminationReceipt(long handleId, String requestJson) {
      lastReadTerminationReceiptRequest = requestJson;
      return readTerminationReceipt;
    }

    @Override
    public String reserveMarginCapacity(long handleId, String requestJson) {
      lastReserveMarginCapacityRequest = requestJson;
      return reserveMarginCapacity;
    }

    @Override
    public String settleMarginCapacity(long handleId, String requestJson) {
      lastSettleMarginCapacityRequest = requestJson;
      return settleMarginCapacity;
    }

    @Override
    public String accrueBorrowFee(long handleId, String requestJson) {
      lastAccrueBorrowFeeRequest = requestJson;
      return accrueBorrowFee;
    }

    @Override
    public String repayDebt(long handleId, String requestJson) {
      lastRepayDebtRequest = requestJson;
      return repayDebt;
    }

    @Override
    public String installProductCatalog(long handleId, String requestJson) {
      lastInstallProductCatalogRequest = requestJson;
      return installProductCatalog;
    }

    @Override
    public String readProductCatalog(long handleId, String requestJson) {
      lastReadProductCatalogRequest = requestJson;
      return readProductCatalog;
    }

    @Override
    public String observeProductCatalog(long handleId, String requestJson) {
      lastObserveProductCatalogRequest = requestJson;
      return observeProductCatalog;
    }

    @Override
    public String replaceProductIndices(long handleId, String requestJson) {
      lastReplaceProductIndicesRequest = requestJson;
      return replaceProductIndices;
    }

    @Override
    public String readCurrentCommodityContracts(long handleId, String requestJson) {
      lastReadCurrentCommodityContractsRequest = requestJson;
      return readCurrentCommodityContracts;
    }

    @Override
    public String setQuotes(long handleId, String requestJson) {
      throw new IllegalStateException("setQuotes transport is not used by this self-test");
    }

    @Override
    public String advanceTick(long handleId, String requestJson) {
      throw new IllegalStateException("advanceTick transport is not used by this self-test");
    }

    @Override
    public String readView(long handleId, String requestJson) {
      lastReadViewRequest = requestJson;
      return readView;
    }

    @Override
    public String readRisk(long handleId, String requestJson) {
      lastReadRiskRequest = requestJson;
      return readRisk;
    }

    @Override
    public String accountSnapshot(long handleId, String requestJson) {
      throw new IllegalStateException("accountSnapshot is not used by this self-test");
    }

    @Override
    public String orderSnapshot(long handleId, String requestJson) {
      throw new IllegalStateException("orderSnapshot is not used by this self-test");
    }

    @Override
    public String snapshot(long handleId) {
      return snapshot;
    }

    @Override
    public String close(long handleId) {
      closeCalls.incrementAndGet();
      return close;
    }
  }
}
