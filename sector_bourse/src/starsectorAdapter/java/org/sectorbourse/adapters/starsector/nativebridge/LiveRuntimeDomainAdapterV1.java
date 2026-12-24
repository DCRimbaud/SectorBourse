/*
 * 文件职责：把生成 typed FlatBuffers 请求/结果映射到既有宿主领域 DTO 的薄适配器。
 * 边界：所有 wire 编解码、字段校验、业务规则与持久化均在 Rust；本类不解析 JSON 或动态字段树。
 * 线程/生命周期：owner-thread handle 由 LiveRuntimeTypedClientV1 持有，失败关闭且不发布半响应。
 * 最近修改：2026-12-24。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogOriginV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyMarketOwnership;
import org.sectorbourse.contracts.company.CompanyMarketVisibility;
import org.sectorbourse.contracts.company.HistoryMaturity;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.company.MarketExistence;
import org.sectorbourse.contracts.company.ObservationQuality;
import org.sectorbourse.contracts.company.OwnershipReview;
import org.sectorbourse.contracts.economy.IndustryDisruptionFacilityEvidenceV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveEntryV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.order.MarginLongPreviewV1;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderEventV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.ReservationKind;
import org.sectorbourse.contracts.order.ReservationState;
import org.sectorbourse.contracts.order.ReservationV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.CircuitBreakerEvidenceV1;
import org.sectorbourse.contracts.risk.CircuitBreakerModeV1;
import org.sectorbourse.contracts.risk.MarginCapacityEntryV1;
import org.sectorbourse.contracts.risk.StockBorrowContractStatusV1;
import org.sectorbourse.contracts.risk.StockBorrowContractViewV1;
import org.sectorbourse.contracts.risk.StockBorrowPoolViewV1;
import org.sectorbourse.contracts.risk.StockShortPreviewV1;
import org.sectorbourse.contracts.runtime.AccountLedgerEventV1;
import org.sectorbourse.contracts.runtime.AccountUnrealizedPnlReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingKernelCommandPortV1;
import org.sectorbourse.contracts.runtime.CashTradingObservationV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderScopeV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.CompanyFinancialProjectionReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyLifecycleTerminalStatusReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyValuationGapReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyValuationQueryV1;
import org.sectorbourse.contracts.runtime.CompanyValuationReadViewV1;
import org.sectorbourse.contracts.runtime.FillPositionEffectV1;
import org.sectorbourse.contracts.runtime.MonthlyReportDividendClaimV1;
import org.sectorbourse.contracts.settlement.SettlementCashflowV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionBatchV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionQueueV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementCommandV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.modules.participant.ParticipantMarketContextBinaryCodecV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;

/**
 * 面向一个 live cash-stock handle 的 owner 线程 typed 领域适配器。
 *
 * <p>本适配器只持有 typed 传输核心和 owner-thread handle，并把生成 DTO 映射为既有宿主接口。
 *
 * <p>不拥有生产权威或持久化；wire 字段、fence 或响应形状漂移都在提交前 fail closed。
 */
public final class LiveRuntimeDomainAdapterV1
    implements CashTradingKernelCommandPortV1, AutoCloseable {
  /** 生成 DTO 格式或类型错误的稳定诊断。 */
  public static final String FORMAT_DIAGNOSTIC = "SXB-JAVA-LIVE-FORMAT";

  /** 响应包语义错误的稳定诊断。 */
  public static final String ENVELOPE_DIAGNOSTIC = "SXB-JAVA-LIVE-ENVELOPE";

  /** 状态 fence 错误的稳定诊断。 */
  public static final String STATE_FENCE_DIAGNOSTIC = "SXB-JAVA-LIVE-STATE-FENCE";

  /** 非 owner 线程调用的稳定诊断。 */
  public static final String THREAD_DIAGNOSTIC = "SXB-JAVA-LIVE-THREAD";

  /** handle 已关闭的稳定诊断。 */
  public static final String CLOSED_DIAGNOSTIC = "SXB-JAVA-LIVE-CLOSED";

  /** direct-buffer 传输错误的稳定诊断。 */
  public static final String TRANSPORT_DIAGNOSTIC = "SXB-JAVA-LIVE-TRANSPORT";

  /** 原生结果无法映射到既有领域 DTO 的稳定诊断。 */
  public static final String DOMAIN_MAPPING_DIAGNOSTIC = "SXB-JAVA-LIVE-DOMAIN-MAPPING";

  /** 唯一单 key committed snapshot 的持久化 key。 */
  public static final String SINGLE_KEY_SNAPSHOT_KEY = "sector_bourse.save";

  /** 单 key committed snapshot 稳定文本的版本前缀。 */
  public static final String SINGLE_KEY_SNAPSHOT_PREFIX = "SXB1:";

  private static final int MAX_OFFICIAL_CLOSE_TICKS_PER_DAY = 4_096;
  private static final String OFFICIAL_CLOSE_POLICY_ID = "sxb-official-close-tick-median-v1";
  private static final long OFFICIAL_CLOSE_POLICY_VERSION = 1L;

  private static final int COMMODITY_ABI_SCHEMA_VERSION = 1;

  private final long handleId;
  private final Thread ownerThread;
  private final LiveRuntimeTypedClientV1 typedCore;
  private ObservationV1 observation;
  private volatile boolean closed;

  private LiveRuntimeDomainAdapterV1(LiveRuntimeTypedClientV1 typedCore) {
    if (typedCore.handleId() <= 0L) {
      throw new IllegalArgumentException("handleId must be positive");
    }
    this.typedCore = Objects.requireNonNull(typedCore, "typedCore");
    this.handleId = typedCore.handleId();
    this.ownerThread = Thread.currentThread();
    this.observation = Objects.requireNonNull(typedCore.observation(), "observation");
  }

  static LiveRuntimeDomainAdapterV1 fromTypedCore(LiveRuntimeTypedClientV1 typedCore) {
    return new LiveRuntimeDomainAdapterV1(typedCore);
  }

  /** 使用生成 typed bootstrap DTO 创建生产客户端。 */
  public static LiveRuntimeDomainAdapterV1 bootstrapHostRuntimeClient(
      sxb.protocol.SxbOp114BootstrapHostRuntimeRequestV1T request, long diagnosticSessionHandleId) {
    return new LiveRuntimeDomainAdapterV1(
        LiveRuntimeTypedClientV1.bootstrap(request, diagnosticSessionHandleId));
  }

  /** 使用生成 typed restore DTO 恢复生产客户端。 */
  public static LiveRuntimeDomainAdapterV1 restoreCommittedSnapshot(
      sxb.protocol.SxbOp121RestoreCommittedSnapshotRequestV1T request,
      long diagnosticSessionHandleId) {
    return new LiveRuntimeDomainAdapterV1(
        LiveRuntimeTypedClientV1.restore(request, diagnosticSessionHandleId));
  }

  private sxb.protocol.ResponseEnvelopeV1T invokeTyped(
      int operation,
      Object typedBody,
      LiveRuntimeOperationContextV1.Origin origin,
      String logicalKey) {
    sxb.protocol.ResponseEnvelopeV1T response =
        typedCore.invokeRaw(operation, typedBody, origin, logicalKey);
    return response;
  }

  private static byte[] wireBytes(int[] source, String label) {
    Objects.requireNonNull(source, label);
    byte[] output = new byte[source.length];
    for (int index = 0; index < source.length; index++) {
      if (source[index] < 0 || source[index] > 255) {
        throw new IllegalArgumentException(label + " contains a non-byte value");
      }
      output[index] = (byte) source[index];
    }
    return output;
  }

  /**
   * 返回正的原生 handle 身份。
   *
   * @return 正的原生 handle 身份
   */
  public long handleId() {
    return handleId;
  }

  /**
   * 返回最近一次完整验证的权威 observation。
   *
   * @return 权威 observation
   */
  public ObservationV1 observation() {
    requireOwnerThread();
    return observation;
  }

  /** 在 owner 线程上调用生成 typed ABI125 钱包短事务。 */
  sxb.protocol.ResponseEnvelopeV1T invokeWalletShortTransaction(
      sxb.protocol.SxbOp125WalletShortTransactionRequestV1T request, String stableLogicalKey) {
    requireOwnerThread();
    requireOpen();
    return invokeTyped(
        sxb.protocol.LiveOperation.WALLET_SHORT_TRANSACTION,
        Objects.requireNonNull(request, "request"),
        LiveRuntimeOperationContextV1.Origin.WALLET,
        Objects.requireNonNull(stableLogicalKey, "stableLogicalKey"));
  }

  /** 从已由 typed 核心校验的响应中取出下一个 observation。 */
  ObservationV1 typedWalletObservation(sxb.protocol.ResponseEnvelopeV1T response, String label) {
    if (response == null || response.getObservation() == null) {
      throw envelopeFailure(label + " response observation is missing");
    }
    return typedCore.observation();
  }

  /**
   * 在接受钱包响应后同步 observation；只有 APPLIED 允许 sequence 前进。
   *
   * @param next Rust 响应 observation
   * @param appliedMutation 是否为已提交的 APPLIED 响应
   */
  void acceptWalletShortTransactionObservation(ObservationV1 next, boolean appliedMutation) {
    requireOwnerThread();
    requireOpen();
    requireMutationObservation(next, appliedMutation, false);
    observation = next;
  }

  /**
   * 返回该 Java 包装器是否已完成关闭。
   *
   * @return 成功关闭后为 {@code true}
   */
  public boolean isClosed() {
    return closed || (typedCore != null && typedCore.isClosed());
  }

  @Override
  public OrderPreviewV1 preview(OrderSubmissionCommandV1 command) {
    return preview(command, currentSequence()).toDomainPreviewOrThrow();
  }

  /**
   * 在不修改状态的前提下预检一个 fenced 提交。
   *
   * @param command 已验证订单意图
   * @param expectedSequence 显式权威 sequence fence
   * @return 完整强类型适配预检
   */
  public OrderPreviewResultV1 preview(OrderSubmissionCommandV1 command, long expectedSequence) {
    return previewWithFinancing(command, expectedSequence, OrderFinancing.CASH);
  }

  /**
   * 在当前权威 sequence 下预检一笔保证金多头订单。
   *
   * @param command 已验证的买入订单意图
   * @return 强类型领域预览
   */
  public OrderPreviewV1 previewMarginLong(OrderSubmissionCommandV1 command) {
    return previewMarginLong(command, currentSequence()).toDomainPreviewOrThrow();
  }

  /**
   * 在显式 sequence fence 下预检一笔保证金多头订单。
   *
   * @param command 已验证的买入订单意图
   * @param expectedSequence 显式权威 sequence fence
   * @return 完整强类型适配预检
   */
  public OrderPreviewResultV1 previewMarginLong(
      OrderSubmissionCommandV1 command, long expectedSequence) {
    return previewWithFinancing(command, expectedSequence, OrderFinancing.MARGIN_LONG);
  }

  /** 在当前权威 sequence 下预览一笔股票空头买入回补。 */
  public OrderPreviewResultV1 previewCloseShort(OrderSubmissionCommandV1 command) {
    return previewCloseShort(command, currentSequence());
  }

  /** 在显式 sequence fence 下预览一笔股票空头买入回补。 */
  public OrderPreviewResultV1 previewCloseShort(
      OrderSubmissionCommandV1 command, long expectedSequence) {
    return previewWithFinancing(command, expectedSequence, OrderFinancing.CLOSE_SHORT);
  }

  /** 在当前权威 sequence 下预览一笔股票空头开仓。 */
  public StockShortPreviewV1 previewOpenShort(OrderSubmissionCommandV1 command) {
    return previewOpenShort(command, currentSequence());
  }

  /** 在显式 sequence fence 下预览一笔股票空头开仓。 */
  public StockShortPreviewV1 previewOpenShort(
      OrderSubmissionCommandV1 command, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(command, "command");
    requireNonNegative(expectedSequence, "expectedSequence");
    if (command.side() != OrderSide.SELL) {
      throw new IllegalArgumentException("short preview requires SELL");
    }
    if (command.orderType() != OrderType.MARKET && command.orderType() != OrderType.LIMIT) {
      throw new IllegalArgumentException("short preview accepts MARKET and LIMIT only");
    }
    ObservationV1 before = observation;
    sxb.protocol.SxbOp021PreviewOpenShortRequestV1T request =
        new sxb.protocol.SxbOp021PreviewOpenShortRequestV1T();
    request.setExpectedGeneration(command.generationId().value());
    request.setExpectedSequence(expectedSequence);
    request.setCommand(typedSubmissionCommand(command));
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.PREVIEW_OPEN_SHORT,
            request,
            LiveRuntimeOperationContextV1.Origin.UI_CLICK,
            "order-preview-short:"
                + command.generationId().value()
                + ":"
                + command.idempotencyKey());
    sxb.protocol.SxbOp021PreviewOpenShortResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp021(response);
    requireTypedReadObservation(response, before, "short preview");
    return typedShortPreview(result, command, observation);
  }

  /** 在当前权威 sequence 下提交一笔股票空头开仓委托。 */
  public OrderResultV1 submitOpenShort(OrderSubmissionCommandV1 command) {
    return submitOpenShort(command, currentSequence()).toDomainResultOrThrow();
  }

  /** 在显式 sequence fence 下提交一笔股票空头开仓委托。 */
  public OrderCommandResultV1 submitOpenShort(
      OrderSubmissionCommandV1 command, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(command, "command");
    requireNonNegative(expectedSequence, "expectedSequence");
    if (command.side() != OrderSide.SELL) {
      throw new IllegalArgumentException("short submit requires SELL");
    }
    if (command.orderType() != OrderType.MARKET && command.orderType() != OrderType.LIMIT) {
      throw new IllegalArgumentException("short submit accepts MARKET and LIMIT only");
    }
    ObservationV1 before = observation;
    sxb.protocol.SxbOp022SubmitOpenShortRequestV1T request =
        new sxb.protocol.SxbOp022SubmitOpenShortRequestV1T();
    request.setExpectedGeneration(command.generationId().value());
    request.setExpectedSequence(expectedSequence);
    request.setCommand(typedSubmissionCommand(command));
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.SUBMIT_OPEN_SHORT,
            request,
            LiveRuntimeOperationContextV1.Origin.UI_CLICK,
            "order-submit-short:"
                + command.generationId().value()
                + ":"
                + command.idempotencyKey());
    sxb.protocol.SxbOp022SubmitOpenShortResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp022(response);
    if (response.getObservation() == null) {
      throw envelopeFailure("short submit response observation is missing");
    }
    ObservationV1 next = typedCore.observation();
    requireHandleAndObservation(next);
    OrderCommandResultV1 mapped = typedOrderResult(result.getPayload(), next);
    applyTypedOrderCommandObservation(
        response, mapped, OrderOperation.SUBMIT, command, null, before, next);
    return mapped;
  }

  private OrderPreviewResultV1 previewWithFinancing(
      OrderSubmissionCommandV1 command, long expectedSequence, OrderFinancing financing) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(command, "command");
    Objects.requireNonNull(financing, "financing");
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = observation;
    sxb.protocol.SxbHandleSubmissionCommandDtoV1T body = typedSubmissionCommand(command);
    sxb.protocol.ResponseEnvelopeV1T response;
    sxb.protocol.SxbOrderPreviewResultV1T payload;
    int operation;
    String logicalKey;
    switch (financing) {
      case CASH:
        {
          sxb.protocol.SxbOp002PreviewRequestV1T request =
              new sxb.protocol.SxbOp002PreviewRequestV1T();
          request.setExpectedGeneration(command.generationId().value());
          request.setExpectedSequence(expectedSequence);
          request.setCommand(body);
          operation = sxb.protocol.LiveOperation.PREVIEW;
          logicalKey =
              "order-preview:" + command.generationId().value() + ":" + command.idempotencyKey();
          response =
              invokeTyped(
                  operation, request, LiveRuntimeOperationContextV1.Origin.UI_CLICK, logicalKey);
          payload = GeneratedLiveOperationBindingsV1.requireResultOp002(response).getPayload();
          break;
        }
      case MARGIN_LONG:
        {
          sxb.protocol.SxbOp018PreviewMarginLongRequestV1T request =
              new sxb.protocol.SxbOp018PreviewMarginLongRequestV1T();
          request.setExpectedGeneration(command.generationId().value());
          request.setExpectedSequence(expectedSequence);
          request.setCommand(body);
          operation = sxb.protocol.LiveOperation.PREVIEW_MARGIN_LONG;
          logicalKey =
              "order-preview-margin:"
                  + command.generationId().value()
                  + ":"
                  + command.idempotencyKey();
          response =
              invokeTyped(
                  operation, request, LiveRuntimeOperationContextV1.Origin.UI_CLICK, logicalKey);
          payload = GeneratedLiveOperationBindingsV1.requireResultOp018(response).getPayload();
          break;
        }
      case CLOSE_SHORT:
        {
          sxb.protocol.SxbOp023PreviewCloseShortRequestV1T request =
              new sxb.protocol.SxbOp023PreviewCloseShortRequestV1T();
          request.setExpectedGeneration(command.generationId().value());
          request.setExpectedSequence(expectedSequence);
          request.setCommand(body);
          operation = sxb.protocol.LiveOperation.PREVIEW_CLOSE_SHORT;
          logicalKey =
              "order-preview-close-short:"
                  + command.generationId().value()
                  + ":"
                  + command.idempotencyKey();
          response =
              invokeTyped(
                  operation, request, LiveRuntimeOperationContextV1.Origin.UI_CLICK, logicalKey);
          payload = GeneratedLiveOperationBindingsV1.requireResultOp023(response).getPayload();
          break;
        }
      default:
        throw new IllegalStateException("unsupported preview financing");
    }
    requireTypedReadObservation(response, before, "order preview");
    return typedPreview(
        payload,
        command,
        observation,
        financing == OrderFinancing.CASH
            ? ReservationKind.OPEN_CASH_BUY
            : financing == OrderFinancing.MARGIN_LONG
                ? ReservationKind.OPEN_MARGIN_LONG
                : ReservationKind.CLOSE_SHORT);
  }

  @Override
  public OrderResultV1 submit(OrderSubmissionCommandV1 command) {
    return submit(command, currentSequence()).toDomainResultOrThrow();
  }

  /**
   * 提交一个 fenced 订单。
   *
   * @param command 已验证订单意图
   * @param expectedSequence 显式权威 sequence fence
   * @return 完整强类型适配结果
   */
  public OrderCommandResultV1 submit(OrderSubmissionCommandV1 command, long expectedSequence) {
    return submitWithFinancing(command, expectedSequence, OrderFinancing.CASH);
  }

  /**
   * 在当前权威 sequence 下提交一笔保证金多头订单。
   *
   * @param command 已验证的买入订单意图
   * @return 强类型领域结果
   */
  public OrderResultV1 submitMarginLong(OrderSubmissionCommandV1 command) {
    return submitMarginLong(command, currentSequence()).toDomainResultOrThrow();
  }

  /**
   * 在显式 sequence fence 下提交一笔保证金多头订单。
   *
   * @param command 已验证的买入订单意图
   * @param expectedSequence 显式权威 sequence fence
   * @return 完整强类型适配结果
   */
  public OrderCommandResultV1 submitMarginLong(
      OrderSubmissionCommandV1 command, long expectedSequence) {
    return submitWithFinancing(command, expectedSequence, OrderFinancing.MARGIN_LONG);
  }

  /** 在当前权威 sequence 下提交一笔股票空头买入回补。 */
  public OrderResultV1 submitCloseShort(OrderSubmissionCommandV1 command) {
    return submitCloseShort(command, currentSequence()).toDomainResultOrThrow();
  }

  /** 在显式 sequence fence 下提交一笔股票空头买入回补。 */
  public OrderCommandResultV1 submitCloseShort(
      OrderSubmissionCommandV1 command, long expectedSequence) {
    return submitWithFinancing(command, expectedSequence, OrderFinancing.CLOSE_SHORT);
  }

  private OrderCommandResultV1 submitWithFinancing(
      OrderSubmissionCommandV1 command, long expectedSequence, OrderFinancing financing) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(command, "command");
    Objects.requireNonNull(financing, "financing");
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = observation;
    sxb.protocol.SxbHandleSubmissionCommandDtoV1T body = typedSubmissionCommand(command);
    sxb.protocol.ResponseEnvelopeV1T response;
    sxb.protocol.SxbOrderCommandResultV1T payload;
    switch (financing) {
      case CASH:
        {
          sxb.protocol.SxbOp003SubmitRequestV1T request =
              new sxb.protocol.SxbOp003SubmitRequestV1T();
          request.setExpectedGeneration(command.generationId().value());
          request.setExpectedSequence(expectedSequence);
          request.setCommand(body);
          response =
              invokeTyped(
                  sxb.protocol.LiveOperation.SUBMIT,
                  request,
                  LiveRuntimeOperationContextV1.Origin.UI_CLICK,
                  "order-submit:"
                      + command.generationId().value()
                      + ":"
                      + command.idempotencyKey());
          payload = GeneratedLiveOperationBindingsV1.requireResultOp003(response).getPayload();
          break;
        }
      case MARGIN_LONG:
        {
          sxb.protocol.SxbOp019SubmitMarginLongRequestV1T request =
              new sxb.protocol.SxbOp019SubmitMarginLongRequestV1T();
          request.setExpectedGeneration(command.generationId().value());
          request.setExpectedSequence(expectedSequence);
          request.setCommand(body);
          response =
              invokeTyped(
                  sxb.protocol.LiveOperation.SUBMIT_MARGIN_LONG,
                  request,
                  LiveRuntimeOperationContextV1.Origin.UI_CLICK,
                  "order-submit-margin:"
                      + command.generationId().value()
                      + ":"
                      + command.idempotencyKey());
          payload = GeneratedLiveOperationBindingsV1.requireResultOp019(response).getPayload();
          break;
        }
      case CLOSE_SHORT:
        {
          sxb.protocol.SxbOp024SubmitCloseShortRequestV1T request =
              new sxb.protocol.SxbOp024SubmitCloseShortRequestV1T();
          request.setExpectedGeneration(command.generationId().value());
          request.setExpectedSequence(expectedSequence);
          request.setCommand(body);
          response =
              invokeTyped(
                  sxb.protocol.LiveOperation.SUBMIT_CLOSE_SHORT,
                  request,
                  LiveRuntimeOperationContextV1.Origin.UI_CLICK,
                  "order-submit-close-short:"
                      + command.generationId().value()
                      + ":"
                      + command.idempotencyKey());
          payload = GeneratedLiveOperationBindingsV1.requireResultOp024(response).getPayload();
          break;
        }
      default:
        throw new IllegalStateException("unsupported submit financing");
    }
    if (response.getObservation() == null) {
      throw envelopeFailure("order submit response observation is missing");
    }
    ObservationV1 next = typedCore.observation();
    requireHandleAndObservation(next);
    OrderCommandResultV1 mapped = typedOrderResult(payload, next);
    applyTypedOrderCommandObservation(
        response, mapped, OrderOperation.SUBMIT, command, null, before, next);
    return mapped;
  }

  @Override
  public OrderResultV1 cancel(OrderCancelCommandV1 command) {
    return cancel(command, currentSequence()).toDomainResultOrThrow();
  }

  /**
   * 撤销或过期一个 fenced 订单。
   *
   * @param command 已验证终止命令
   * @param expectedSequence 显式权威 sequence fence
   * @return 完整强类型适配结果
   */
  public OrderCommandResultV1 cancel(OrderCancelCommandV1 command, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(command, "command");
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = observation;
    sxb.protocol.SxbOp004CancelRequestV1T request = new sxb.protocol.SxbOp004CancelRequestV1T();
    request.setExpectedGeneration(command.generationId().value());
    request.setExpectedSequence(expectedSequence);
    request.setCommand(typedCancelCommand(command));
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.CANCEL,
            request,
            LiveRuntimeOperationContextV1.Origin.UI_CLICK,
            "order-cancel:" + command.generationId().value() + ":" + command.idempotencyKey());
    if (response.getObservation() == null) {
      throw envelopeFailure("order cancel response observation is missing");
    }
    ObservationV1 next = typedCore.observation();
    requireHandleAndObservation(next);
    OrderCommandResultV1 mapped =
        typedOrderResult(
            GeneratedLiveOperationBindingsV1.requireResultOp004(response).getPayload(), next);
    applyTypedOrderCommandObservation(
        response, mapped, OrderOperation.CANCEL, null, command, before, next);
    return mapped;
  }

  /** 在当前权威 sequence 下召回借券合同。 */
  public BorrowRecallResultV1 recallBorrow(
      String accountId, String borrowId, long recallTick, long buyInWindowTicks) {
    return recallBorrow(accountId, borrowId, recallTick, buyInWindowTicks, currentSequence());
  }

  /** 在显式 sequence fence 下召回借券合同。 */
  public BorrowRecallResultV1 recallBorrow(
      String accountId,
      String borrowId,
      long recallTick,
      long buyInWindowTicks,
      long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    String account = requireText(accountId, "accountId");
    String borrow = requireText(borrowId, "borrowId");
    requireNonNegative(recallTick, "recallTick");
    if (buyInWindowTicks <= 0L) {
      throw new IllegalArgumentException("buyInWindowTicks must be positive");
    }
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = observation;
    sxb.protocol.SxbOp025RecallBorrowRequestV1T request =
        new sxb.protocol.SxbOp025RecallBorrowRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    request.setAccountId(account);
    request.setBorrowId(borrow);
    request.setRecallTick(recallTick);
    request.setBuyInWindowTicks(buyInWindowTicks);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.RECALL_BORROW,
            request,
            LiveRuntimeOperationContextV1.Origin.UI_CLICK,
            "borrow-recall:" + account + ":" + borrow + ":" + recallTick);
    int status = response.getStatus();
    if (status != sxb.protocol.LiveStatus.APPLIED && status != sxb.protocol.LiveStatus.REPLAYED) {
      throw envelopeFailure("recallBorrow returned an unsupported status");
    }
    sxb.protocol.SxbOp025RecallBorrowResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp025(response);
    long deadline = requireTypedNonNegative(result.getBuyInDeadlineTick(), "buyInDeadlineTick");
    if (result.getRecallTick() != recallTick
        || requireTypedNonNegative(result.getRecallTick(), "recallTick") != recallTick
        || deadline < recallTick) {
      throw envelopeFailure("borrow recall result does not match its request");
    }
    ObservationV1 next =
        typedMutationObservation(
            response, before, status == sxb.protocol.LiveStatus.APPLIED, false, "recallBorrow");
    observation = next;
    return new BorrowRecallResultV1(
        next,
        status == sxb.protocol.LiveStatus.APPLIED
            ? MutationStatusV1.APPLIED
            : MutationStatusV1.REPLAYED,
        recallTick,
        deadline);
  }

  /** 在当前权威 sequence 下执行强制买券。 */
  public BuyInResultV1 executeBuyIn(
      String accountId, String borrowId, String evidenceHash, long executionTick) {
    return executeBuyIn(accountId, borrowId, evidenceHash, executionTick, currentSequence());
  }

  /** 在显式 sequence fence 下执行强制买券。 */
  public BuyInResultV1 executeBuyIn(
      String accountId,
      String borrowId,
      String evidenceHash,
      long executionTick,
      long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    String account = requireText(accountId, "accountId");
    String borrow = requireText(borrowId, "borrowId");
    String evidence = requireSha256Text(evidenceHash, "evidenceHash");
    requireNonNegative(executionTick, "executionTick");
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = observation;
    sxb.protocol.SxbOp026ExecuteBuyInRequestV1T request =
        new sxb.protocol.SxbOp026ExecuteBuyInRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    request.setAccountId(account);
    request.setBorrowId(borrow);
    request.setEvidenceHash(evidence);
    request.setExecutionTick(executionTick);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.EXECUTE_BUY_IN,
            request,
            LiveRuntimeOperationContextV1.Origin.UI_CLICK,
            "buy-in:" + account + ":" + borrow + ":" + executionTick);
    if (response.getStatus() != sxb.protocol.LiveStatus.APPLIED) {
      throw envelopeFailure("executeBuyIn returned an unsupported status");
    }
    sxb.protocol.SxbOp026ExecuteBuyInResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp026(response);
    String transactionId = requireTypedText(result.getTransactionId(), "transactionId");
    ObservationV1 next = typedMutationObservation(response, before, true, false, "executeBuyIn");
    observation = next;
    return new BuyInResultV1(next, transactionId);
  }

  /** 在当前权威 sequence 下为一个活动借券合同计提当前游戏日费用。 */
  public BorrowFeeAccrualResultV1 accrueBorrowFee(String accountId, String borrowId, long gameDay) {
    return accrueBorrowFee(accountId, borrowId, gameDay, currentSequence());
  }

  /** 在显式 sequence fence 下为一个活动借券合同计提当前游戏日费用。 */
  public BorrowFeeAccrualResultV1 accrueBorrowFee(
      String accountId, String borrowId, long gameDay, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    String account = requireText(accountId, "accountId");
    String borrow = requireText(borrowId, "borrowId");
    requireNonNegative(gameDay, "gameDay");
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = observation;
    sxb.protocol.SxbOp027AccrueBorrowFeeRequestV1T request =
        new sxb.protocol.SxbOp027AccrueBorrowFeeRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    request.setAccountId(account);
    request.setBorrowId(borrow);
    request.setGameDay(gameDay);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.ACCRUE_BORROW_FEE,
            request,
            LiveRuntimeOperationContextV1.Origin.TICK,
            "borrow-fee:" + account + ":" + borrow + ":" + gameDay);
    int status = response.getStatus();
    if (status != sxb.protocol.LiveStatus.APPLIED && status != sxb.protocol.LiveStatus.REPLAYED) {
      throw envelopeFailure("accrueBorrowFee returned an unsupported status");
    }
    sxb.protocol.SxbOp027AccrueBorrowFeeResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp027(response);
    String returnedAccount = requireTypedText(result.getAccountId(), "accountId");
    String returnedBorrow = requireTypedText(result.getBorrowId(), "borrowId");
    long returnedDay = requireTypedNonNegative(result.getGameDay(), "gameDay");
    long quantityUnits = result.getQuantityUnits();
    long riskMarkRaw = result.getRiskMarkRaw();
    long dailyFeeRateBps = requireTypedNonNegative(result.getDailyFeeRateBps(), "dailyFeeRateBps");
    long feeMinorUnits = requireTypedNonNegative(result.getFeeMinorUnits(), "feeMinorUnits");
    long totalAccrued =
        requireTypedNonNegative(result.getTotalAccruedFeeMinorUnits(), "totalAccruedFeeMinorUnits");
    if (!returnedAccount.equals(account)
        || !returnedBorrow.equals(borrow)
        || returnedDay != gameDay
        || quantityUnits <= 0L
        || riskMarkRaw <= 0L
        || totalAccrued < feeMinorUnits) {
      throw envelopeFailure("borrow fee accrual result does not match its request");
    }
    ObservationV1 next =
        typedMutationObservation(
            response, before, status == sxb.protocol.LiveStatus.APPLIED, false, "accrueBorrowFee");
    observation = next;
    return new BorrowFeeAccrualResultV1(
        next,
        status == sxb.protocol.LiveStatus.APPLIED
            ? MutationStatusV1.APPLIED
            : MutationStatusV1.REPLAYED,
        returnedAccount,
        returnedBorrow,
        returnedDay,
        quantityUnits,
        riskMarkRaw,
        dailyFeeRateBps,
        feeMinorUnits,
        totalAccrued);
  }

  /** 在当前权威 sequence 下使用自由现金偿还无担保债务。 */
  public DebtRepaymentResultV1 repayDebt(String accountId, Money amount, String idempotencyKey) {
    return repayDebt(accountId, amount, idempotencyKey, currentSequence());
  }

  /** 在显式 sequence fence 下使用自由现金偿还无担保债务。 */
  public DebtRepaymentResultV1 repayDebt(
      String accountId, Money amount, String idempotencyKey, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    String account = requireText(accountId, "accountId");
    Objects.requireNonNull(amount, "amount");
    if (amount.isNegative() || amount.isZero()) {
      throw new IllegalArgumentException("amount must be positive");
    }
    String key = requireText(idempotencyKey, "idempotencyKey");
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = observation;
    sxb.protocol.SxbOp028RepayDebtRequestV1T request =
        new sxb.protocol.SxbOp028RepayDebtRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    request.setAccountId(account);
    request.setAmountMinorUnits(amount.minorUnits());
    request.setIdempotencyKey(key);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.REPAY_DEBT,
            request,
            LiveRuntimeOperationContextV1.Origin.UI_CLICK,
            "repay-debt:" + account + ":" + key);
    int status = response.getStatus();
    if (status != sxb.protocol.LiveStatus.APPLIED && status != sxb.protocol.LiveStatus.REPLAYED) {
      throw envelopeFailure("repayDebt returned an unsupported status");
    }
    sxb.protocol.SxbOp028RepayDebtResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp028(response);
    String transactionId = requireTypedText(result.getTransactionId(), "transactionId");
    long repaid = result.getAmountMinorUnits();
    long outstanding =
        requireTypedNonNegative(result.getOutstandingDebtMinorUnits(), "outstandingDebtMinorUnits");
    long cashFree = requireTypedNonNegative(result.getCashFreeMinorUnits(), "cashFreeMinorUnits");
    if (repaid != amount.minorUnits()) {
      throw envelopeFailure("debt repayment result amount differs");
    }
    ObservationV1 next =
        typedMutationObservation(
            response, before, status == sxb.protocol.LiveStatus.APPLIED, false, "repayDebt");
    observation = next;
    return new DebtRepaymentResultV1(
        next,
        status == sxb.protocol.LiveStatus.APPLIED
            ? MutationStatusV1.APPLIED
            : MutationStatusV1.REPLAYED,
        transactionId,
        amount,
        Money.ofMinorUnits(outstanding),
        Money.ofMinorUnits(cashFree));
  }

  /**
   * 在显式 sequence fence 下安装或替换 canonical 产品目录。
   *
   * @param catalogSnapshot Rust 版本化二进制产品目录快照
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 已安装或未变化的强类型结果
   */
  public ProductCatalogMutationResultV1 installProductCatalog(
      byte[] catalogSnapshot, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    Objects.requireNonNull(catalogSnapshot, "catalogSnapshot");
    ObservationV1 before = observation;
    sxb.protocol.SxbOp029InstallProductCatalogRequestV1T request =
        new sxb.protocol.SxbOp029InstallProductCatalogRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    request.setCatalogSnapshot(toUnsignedInts(catalogSnapshot));
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.INSTALL_PRODUCT_CATALOG,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "product-catalog-install:" + before.generation.value() + ":" + expectedSequence);
    sxb.protocol.SxbProductCatalogMutationResultV1T payload =
        GeneratedLiveOperationBindingsV1.requireResultOp029(response).getPayload();
    return typedCatalogMutation(
        response,
        payload,
        before,
        expectedSequence,
        sxb.protocol.LiveStatus.PRODUCT_CATALOG_INSTALLED,
        sxb.protocol.LiveStatus.UNCHANGED);
  }

  /** 以生成 typed ABI031 请求提交主线程产品目录观察。 */
  public ProductCatalogMutationResultV1 observeProductCatalog(
      sxb.protocol.SxbOp031ObserveProductCatalogRequestV1T request, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    Objects.requireNonNull(request, "request");
    ObservationV1 before = observation;
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.OBSERVE_PRODUCT_CATALOG,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "product-catalog-observe:" + before.generation.value() + ":" + expectedSequence);
    sxb.protocol.SxbProductCatalogMutationResultV1T payload =
        GeneratedLiveOperationBindingsV1.requireResultOp031(response).getPayload();
    return typedCatalogMutation(
        response,
        payload,
        before,
        expectedSequence,
        sxb.protocol.LiveStatus.PRODUCT_CATALOG_UPDATED,
        sxb.protocol.LiveStatus.UNCHANGED);
  }

  /** 以生成 typed ABI032 请求替换产品目录全部指数定义。 */
  public ProductCatalogMutationResultV1 replaceProductIndices(
      sxb.protocol.SxbOp032ReplaceProductIndicesRequestV1T request, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    Objects.requireNonNull(request, "request");
    ObservationV1 before = observation;
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.REPLACE_PRODUCT_INDICES,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "product-indices-replace:" + before.generation.value() + ":" + expectedSequence);
    sxb.protocol.SxbProductCatalogMutationResultV1T payload =
        GeneratedLiveOperationBindingsV1.requireResultOp032(response).getPayload();
    return typedCatalogMutation(
        response,
        payload,
        before,
        expectedSequence,
        sxb.protocol.LiveStatus.PRODUCT_INDICES_REPLACED,
        sxb.protocol.LiveStatus.UNCHANGED);
  }

  /**
   * 读取当前商品主力合约派生视图，不推进 sequence。
   *
   * @param policy 强类型商品合约周期策略
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 产品目录存在时的强类型当前合约视图
   */
  public Optional<CurrentCommodityContractsViewV1> readCurrentCommodityContracts(
      sxb.protocol.SxbHandleCommodityContractPolicyDtoV1T policy, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    Objects.requireNonNull(policy, "policy");
    ObservationV1 before = observation;
    sxb.protocol.SxbOp033ReadCurrentCommodityContractsRequestV1T request =
        new sxb.protocol.SxbOp033ReadCurrentCommodityContractsRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    request.setGameDay(before.dayId);
    request.setPolicy(policy);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.READ_CURRENT_COMMODITY_CONTRACTS,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "commodity-contracts:" + before.generation.value() + ":" + expectedSequence);
    requireTypedReadObservation(response, before, "current commodity contracts");
    if (response.getStatus() == sxb.protocol.LiveStatus.NO_PRODUCT_CATALOG) {
      return Optional.empty();
    }
    if (response.getStatus() != sxb.protocol.LiveStatus.PRODUCT_CONTRACTS) {
      throw envelopeFailure("current commodity contracts returned an unsupported status");
    }
    sxb.protocol.SxbCurrentCommodityContractsResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp033(response).getPayload();
    if (result == null) {
      throw envelopeFailure("current commodity contracts payload is missing");
    }
    return Optional.of(
        new CurrentCommodityContractsViewV1(
            observation,
            requireTypedSha256(result.getCatalogStateHash(), "catalogStateHash"),
            typedCommodityContracts(result.getContracts())));
  }

  /**
   * 读取同一 handle 上当前已提交 product catalog 与 commodity quotes，形成后续商品命令的
   * generation/sequence/day/tick/state-hash 引用。该引用不包含快照正文，不推进 sequence。
   *
   * @return 当前商品市场证据引用
   */
  public CommodityMarketReferenceV1 commodityMarketReference() {
    requireOwnerThread();
    requireOpen();
    long expectedSequence = observation.sequence;
    ProductCatalogViewV1 catalog =
        readProductCatalog(expectedSequence)
            .orElseThrow(() -> envelopeFailure("commodity product catalog is unavailable"));
    ProductQuotesViewV1 quotes =
        readProductQuotes(expectedSequence)
            .orElseThrow(() -> envelopeFailure("commodity quote state is unavailable"));
    if (!observation.equals(catalog.observation()) || !observation.equals(quotes.observation())) {
      throw stateFenceFailure("commodity market reads crossed the authority observation");
    }
    return new CommodityMarketReferenceV1(
        observation, catalog.catalogStateHash(), quotes.quoteStateHash());
  }

  /** 预览商品 LONG 开仓，不修改 book、账本或 sequence。 */
  public CommodityTradePreviewV1 previewCommodityOpen(
      String accountId,
      String sourceModId,
      String commodityId,
      long quantityUnits,
      CommodityMarketReferenceV1 market) {
    requireCommodityMarketReference(market);
    ObservationV1 before = observation;
    sxb.protocol.SxbOp045PreviewCommodityOrderRequestV1T request =
        new sxb.protocol.SxbOp045PreviewCommodityOrderRequestV1T();
    setCommodityPreviewFence(request, market, before);
    request.setAccountId(requireText(accountId, "accountId"));
    request.setAction(sxb.protocol.SxbEnumCommoditiesCommodityOrderActionDtoV1.Open);
    request.setSide(sxb.protocol.SxbEnumCommoditiesCommoditySideDtoV1.Long);
    request.setQuantityUnits(requirePositive(quantityUnits, "quantityUnits"));
    request.setCommodityKey(typedCommodityKey(sourceModId, commodityId));
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.PREVIEW_COMMODITY_ORDER,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "commodity-preview-open:"
                + before.generation.value()
                + ":"
                + accountId
                + ":"
                + commodityId
                + ":"
                + quantityUnits);
    if (response.getStatus() != sxb.protocol.LiveStatus.COMMODITY_ORDER_PREVIEWED) {
      throw envelopeFailure("commodity preview returned an unsupported status");
    }
    requireTypedReadObservation(response, before, "commodity preview");
    sxb.protocol.SxbCommodityTradePreviewResultV1T payload =
        GeneratedLiveOperationBindingsV1.requireResultOp045(response).getPayload();
    return typedCommodityTradePreview(before, payload, CommodityCashflowKindV1.OPEN);
  }

  /** 预览商品 LONG FIFO 平仓，不修改 book、账本或 sequence。 */
  public CommodityTradePreviewV1 previewCommodityClose(
      String accountId,
      String contractInstrumentId,
      long quantityUnits,
      CommodityMarketReferenceV1 market) {
    requireCommodityMarketReference(market);
    ObservationV1 before = observation;
    sxb.protocol.SxbOp045PreviewCommodityOrderRequestV1T request =
        new sxb.protocol.SxbOp045PreviewCommodityOrderRequestV1T();
    setCommodityPreviewFence(request, market, before);
    request.setAccountId(requireText(accountId, "accountId"));
    request.setAction(sxb.protocol.SxbEnumCommoditiesCommodityOrderActionDtoV1.Close);
    request.setSide(sxb.protocol.SxbEnumCommoditiesCommoditySideDtoV1.Long);
    request.setQuantityUnits(requirePositive(quantityUnits, "quantityUnits"));
    request.setContractInstrumentId(
        requireVisibleText(contractInstrumentId, "contractInstrumentId", 160));
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.PREVIEW_COMMODITY_ORDER,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "commodity-preview-close:"
                + before.generation.value()
                + ":"
                + accountId
                + ":"
                + contractInstrumentId
                + ":"
                + quantityUnits);
    if (response.getStatus() != sxb.protocol.LiveStatus.COMMODITY_ORDER_PREVIEWED) {
      throw envelopeFailure("commodity preview returned an unsupported status");
    }
    requireTypedReadObservation(response, before, "commodity preview");
    sxb.protocol.SxbCommodityTradePreviewResultV1T payload =
        GeneratedLiveOperationBindingsV1.requireResultOp045(response).getPayload();
    return typedCommodityTradePreview(before, payload, CommodityCashflowKindV1.CLOSE);
  }

  /** 提交商品 LONG 全额现金开仓。 */
  public CommodityTradeResultV1 openCommodityPosition(
      String requestId,
      String accountId,
      String sourceModId,
      String commodityId,
      long quantityUnits,
      CommodityMarketReferenceV1 market) {
    requireCommodityMarketReference(market);
    ObservationV1 before = observation;
    sxb.protocol.SxbOp046OpenCommodityPositionRequestV1T request =
        new sxb.protocol.SxbOp046OpenCommodityPositionRequestV1T();
    request.setSchemaVersion(COMMODITY_ABI_SCHEMA_VERSION);
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(before.sequence);
    request.setExpectedDayId(before.dayId);
    request.setExpectedTick(before.tick);
    request.setExpectedCatalogStateHash(market.catalogStateHash());
    request.setExpectedQuoteStateHash(market.quoteStateHash());
    request.setRequestId(requireVisibleText(requestId, "requestId", 128));
    request.setAccountId(requireText(accountId, "accountId"));
    request.setCommodityKey(typedCommodityKey(sourceModId, commodityId));
    request.setSide(sxb.protocol.SxbEnumCommoditiesCommoditySideDtoV1.Long);
    request.setQuantityUnits(requirePositive(quantityUnits, "quantityUnits"));
    try {
      sxb.protocol.ResponseEnvelopeV1T response =
          invokeTyped(
              sxb.protocol.LiveOperation.OPEN_COMMODITY_POSITION,
              request,
              LiveRuntimeOperationContextV1.Origin.UI_CLICK,
              "commodity-open:" + before.generation.value() + ":" + request.getRequestId());
      boolean applied = response.getStatus() == sxb.protocol.LiveStatus.COMMODITY_POSITION_OPENED;
      if (!applied && response.getStatus() != sxb.protocol.LiveStatus.REPLAYED) {
        throw envelopeFailure("commodity open returned an unsupported status");
      }
      ObservationV1 next =
          typedMutationObservation(response, before, applied, false, "openCommodityPosition");
      observation = next;
      CommodityTradeResultV1 result =
          typedCommodityTradeResult(
              next,
              GeneratedLiveOperationBindingsV1.requireResultOp046(response).getPayload(),
              CommodityCashflowKindV1.OPEN);
      if ((applied && result.status() != MutationStatusV1.APPLIED)
          || (!applied && result.status() != MutationStatusV1.REPLAYED)) {
        throw envelopeFailure("commodity open result status differs from envelope");
      }
      return result;
    } catch (RuntimeException failure) {
      resynchronizeCommodityMutation(failure);
      throw failure;
    }
  }

  /** 提交商品 LONG FIFO 平仓。 */
  public CommodityTradeResultV1 closeCommodityPosition(
      String requestId,
      String accountId,
      String contractInstrumentId,
      long quantityUnits,
      CommodityMarketReferenceV1 market) {
    requireCommodityMarketReference(market);
    ObservationV1 before = observation;
    sxb.protocol.SxbOp047CloseCommodityPositionRequestV1T request =
        new sxb.protocol.SxbOp047CloseCommodityPositionRequestV1T();
    request.setSchemaVersion(COMMODITY_ABI_SCHEMA_VERSION);
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(before.sequence);
    request.setExpectedDayId(before.dayId);
    request.setExpectedTick(before.tick);
    request.setExpectedCatalogStateHash(market.catalogStateHash());
    request.setExpectedQuoteStateHash(market.quoteStateHash());
    request.setRequestId(requireVisibleText(requestId, "requestId", 128));
    request.setAccountId(requireText(accountId, "accountId"));
    request.setContractInstrumentId(
        requireVisibleText(contractInstrumentId, "contractInstrumentId", 160));
    request.setSide(sxb.protocol.SxbEnumCommoditiesCommoditySideDtoV1.Long);
    request.setQuantityUnits(requirePositive(quantityUnits, "quantityUnits"));
    try {
      sxb.protocol.ResponseEnvelopeV1T response =
          invokeTyped(
              sxb.protocol.LiveOperation.CLOSE_COMMODITY_POSITION,
              request,
              LiveRuntimeOperationContextV1.Origin.UI_CLICK,
              "commodity-close:" + before.generation.value() + ":" + request.getRequestId());
      boolean applied = response.getStatus() == sxb.protocol.LiveStatus.COMMODITY_POSITION_CLOSED;
      if (!applied && response.getStatus() != sxb.protocol.LiveStatus.REPLAYED) {
        throw envelopeFailure("commodity close returned an unsupported status");
      }
      ObservationV1 next =
          typedMutationObservation(response, before, applied, false, "closeCommodityPosition");
      observation = next;
      CommodityTradeResultV1 result =
          typedCommodityTradeResult(
              next,
              GeneratedLiveOperationBindingsV1.requireResultOp047(response).getPayload(),
              CommodityCashflowKindV1.CLOSE);
      if ((applied && result.status() != MutationStatusV1.APPLIED)
          || (!applied && result.status() != MutationStatusV1.REPLAYED)) {
        throw envelopeFailure("commodity close result status differs from envelope");
      }
      return result;
    } catch (RuntimeException failure) {
      resynchronizeCommodityMutation(failure);
      throw failure;
    }
  }

  /** 使用 handle 当前认证报价标记一组已持有商品合约。 */
  public CommodityMarkResultV1 markCommodityContracts(
      List<String> contractInstrumentIds, CommodityMarketReferenceV1 market) {
    Objects.requireNonNull(contractInstrumentIds, "contractInstrumentIds");
    if (contractInstrumentIds.isEmpty()) {
      throw new IllegalArgumentException("contractInstrumentIds count is invalid");
    }
    List<String> encodedIds = new ArrayList<String>(contractInstrumentIds.size());
    for (String contractInstrumentId : contractInstrumentIds) {
      encodedIds.add(requireVisibleText(contractInstrumentId, "contractInstrumentId", 160));
    }
    requireSortedUniqueText(encodedIds, "contractInstrumentIds", 160);
    requireCommodityMarketReference(market);
    ObservationV1 before = observation;
    sxb.protocol.SxbOp048MarkCommodityContractsRequestV1T request =
        new sxb.protocol.SxbOp048MarkCommodityContractsRequestV1T();
    request.setSchemaVersion(COMMODITY_ABI_SCHEMA_VERSION);
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(before.sequence);
    request.setExpectedDayId(before.dayId);
    request.setExpectedTick(before.tick);
    request.setExpectedCatalogStateHash(market.catalogStateHash());
    request.setExpectedQuoteStateHash(market.quoteStateHash());
    request.setContractInstrumentIds(encodedIds.toArray(new String[0]));
    try {
      sxb.protocol.ResponseEnvelopeV1T response =
          invokeTyped(
              sxb.protocol.LiveOperation.MARK_COMMODITY_CONTRACTS,
              request,
              LiveRuntimeOperationContextV1.Origin.SETTLEMENT,
              "commodity-mark:"
                  + before.generation.value()
                  + ":"
                  + encodedIds.get(0)
                  + ":"
                  + encodedIds.size());
      boolean applied = response.getStatus() == sxb.protocol.LiveStatus.COMMODITY_CONTRACTS_MARKED;
      if (!applied && response.getStatus() != sxb.protocol.LiveStatus.REPLAYED) {
        throw envelopeFailure("commodity mark returned an unsupported status");
      }
      ObservationV1 next =
          typedMutationObservation(response, before, applied, false, "markCommodityContracts");
      observation = next;
      sxb.protocol.SxbCommodityMarkResultV1T payload =
          GeneratedLiveOperationBindingsV1.requireResultOp048(response).getPayload();
      if (payload == null || payload.getSchemaVersion() != COMMODITY_ABI_SCHEMA_VERSION) {
        throw envelopeFailure("commodity mark result schema is unsupported");
      }
      MutationStatusV1 mappedStatus =
          enumValue(
              MutationStatusV1.class,
              requireTypedText(payload.getStatus(), "status"),
              "commodity mark status");
      if ((applied && mappedStatus != MutationStatusV1.APPLIED)
          || (!applied && mappedStatus != MutationStatusV1.REPLAYED)) {
        throw envelopeFailure("commodity mark result status differs from envelope");
      }
      List<String> ids =
          typedStringList(payload.getContractInstrumentIds(), "contractInstrumentIds", 160);
      requireSortedUniqueText(ids, "contractInstrumentIds", 160);
      return new CommodityMarkResultV1(next, mappedStatus, ids);
    } catch (RuntimeException failure) {
      resynchronizeCommodityMutation(failure);
      throw failure;
    }
  }

  /** 使用 handle 当前认证最终报价结算一个到期商品合约的全部账户。 */
  public CommodityExpiryResultV1 settleCommodityExpiry(
      String requestId, String contractInstrumentId, CommodityMarketReferenceV1 market) {
    requireCommodityMarketReference(market);
    ObservationV1 before = observation;
    sxb.protocol.SxbOp049SettleCommodityExpiryRequestV1T request =
        new sxb.protocol.SxbOp049SettleCommodityExpiryRequestV1T();
    request.setSchemaVersion(COMMODITY_ABI_SCHEMA_VERSION);
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(before.sequence);
    request.setExpectedDayId(before.dayId);
    request.setExpectedTick(before.tick);
    request.setExpectedCatalogStateHash(market.catalogStateHash());
    request.setExpectedQuoteStateHash(market.quoteStateHash());
    request.setRequestId(requireVisibleText(requestId, "requestId", 128));
    request.setContractInstrumentId(
        requireVisibleText(contractInstrumentId, "contractInstrumentId", 160));
    try {
      sxb.protocol.ResponseEnvelopeV1T response =
          invokeTyped(
              sxb.protocol.LiveOperation.SETTLE_COMMODITY_EXPIRY,
              request,
              LiveRuntimeOperationContextV1.Origin.SETTLEMENT,
              "commodity-expiry:" + before.generation.value() + ":" + request.getRequestId());
      boolean applied = response.getStatus() == sxb.protocol.LiveStatus.COMMODITY_EXPIRY_SETTLED;
      if (!applied && response.getStatus() != sxb.protocol.LiveStatus.REPLAYED) {
        throw envelopeFailure("commodity expiry returned an unsupported status");
      }
      ObservationV1 next =
          typedMutationObservation(response, before, applied, false, "settleCommodityExpiry");
      observation = next;
      sxb.protocol.SxbCommodityExpiryResultV1T payload =
          GeneratedLiveOperationBindingsV1.requireResultOp049(response).getPayload();
      if (payload == null || payload.getSchemaVersion() != COMMODITY_ABI_SCHEMA_VERSION) {
        throw envelopeFailure("commodity expiry result schema is unsupported");
      }
      MutationStatusV1 mappedStatus =
          enumValue(
              MutationStatusV1.class,
              requireTypedText(payload.getStatus(), "status"),
              "commodity expiry status");
      if ((applied && mappedStatus != MutationStatusV1.APPLIED)
          || (!applied && mappedStatus != MutationStatusV1.REPLAYED)) {
        throw envelopeFailure("commodity expiry result status differs from envelope");
      }
      sxb.protocol.SxbCommodityExpirySettlementV1T[] encoded = payload.getSettlements();
      if (encoded == null || encoded.length == 0) {
        throw envelopeFailure("commodity expiry settlement count is invalid");
      }
      List<CommodityExpirySettlementV1> settlements =
          new ArrayList<CommodityExpirySettlementV1>(encoded.length);
      String previousAccount = null;
      for (sxb.protocol.SxbCommodityExpirySettlementV1T value : encoded) {
        CommodityExpirySettlementV1 settlement = typedCommodityExpirySettlement(value);
        if (previousAccount != null && previousAccount.compareTo(settlement.accountId()) >= 0) {
          throw envelopeFailure("commodity expiry settlements are not sorted");
        }
        previousAccount = settlement.accountId();
        settlements.add(settlement);
      }
      return new CommodityExpiryResultV1(next, mappedStatus, settlements);
    } catch (RuntimeException failure) {
      resynchronizeCommodityMutation(failure);
      throw failure;
    }
  }

  /** 读取商品持仓、到期记录和公开 mark；不推进 sequence。 */
  public CommodityBookViewV1 readCommodityBook(
      String accountId, String contractInstrumentId, CommodityMarketReferenceV1 market) {
    requireCommodityMarketReference(market);
    ObservationV1 before = observation;
    sxb.protocol.SxbOp050ReadCommodityBookRequestV1T request =
        new sxb.protocol.SxbOp050ReadCommodityBookRequestV1T();
    request.setSchemaVersion(COMMODITY_ABI_SCHEMA_VERSION);
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(before.sequence);
    request.setExpectedDayId(before.dayId);
    request.setExpectedTick(before.tick);
    request.setExpectedCatalogStateHash(market.catalogStateHash());
    request.setExpectedQuoteStateHash(market.quoteStateHash());
    if (accountId != null) {
      request.setAccountId(requireText(accountId, "accountId"));
    }
    if (contractInstrumentId != null) {
      request.setContractInstrumentId(
          requireVisibleText(contractInstrumentId, "contractInstrumentId", 160));
    }
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.READ_COMMODITY_BOOK,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "commodity-book:"
                + before.generation.value()
                + ":"
                + (accountId == null ? "" : accountId)
                + ":"
                + (contractInstrumentId == null ? "" : contractInstrumentId));
    if (response.getStatus() != sxb.protocol.LiveStatus.COMMODITY_BOOK) {
      throw envelopeFailure("commodity book returned an unsupported status");
    }
    requireTypedReadObservation(response, before, "commodity book");
    return typedCommodityBook(
        before, GeneratedLiveOperationBindingsV1.requireResultOp050(response).getPayload());
  }

  /** 以生成 typed ABI034 请求提交主线程商品公开报价观测。 */
  public ProductQuoteMutationResultV1 observeProductQuotes(
      sxb.protocol.SxbOp034ObserveProductQuotesRequestV1T request, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    Objects.requireNonNull(request, "request");
    ObservationV1 before = observation;
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.OBSERVE_PRODUCT_QUOTES,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "product-quotes-observe:" + before.generation.value() + ":" + expectedSequence);
    sxb.protocol.SxbProductQuoteMutationResultV1T payload =
        GeneratedLiveOperationBindingsV1.requireResultOp034(response).getPayload();
    return typedQuoteMutation(
        response,
        payload,
        before,
        expectedSequence,
        sxb.protocol.LiveStatus.PRODUCT_QUOTES_UPDATED,
        sxb.protocol.LiveStatus.UNCHANGED);
  }

  /** 从版本化二进制快照安装商品报价，catalog 哈希保持显式绑定。 */
  public ProductQuoteMutationResultV1 installProductQuotes(
      byte[] quoteSnapshot, String catalogStateHash, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    Objects.requireNonNull(quoteSnapshot, "quoteSnapshot");
    String catalogHash = requireSha256Text(catalogStateHash, "catalogStateHash");
    ObservationV1 before = observation;
    sxb.protocol.SxbOp036InstallProductQuotesRequestV1T request =
        new sxb.protocol.SxbOp036InstallProductQuotesRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    request.setCatalogStateHash(catalogHash);
    request.setQuoteSnapshot(toUnsignedInts(quoteSnapshot));
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.INSTALL_PRODUCT_QUOTES,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "product-quotes-install:" + before.generation.value() + ":" + expectedSequence);
    sxb.protocol.SxbProductQuoteMutationResultV1T payload =
        GeneratedLiveOperationBindingsV1.requireResultOp036(response).getPayload();
    return typedQuoteMutation(
        response,
        payload,
        before,
        expectedSequence,
        sxb.protocol.LiveStatus.PRODUCT_QUOTES_INSTALLED,
        sxb.protocol.LiveStatus.UNCHANGED);
  }

  /**
   * 读取全部商品最新报价，不推进 sequence。
   *
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 报价状态存在时的强类型视图
   */
  public Optional<ProductQuotesViewV1> readProductQuotes(long expectedSequence) {
    return readProductQuotes(null, null, 0, expectedSequence);
  }

  /**
   * 读取单个商品最新报价和指定数量的日线尾部。
   *
   * @param sourceModId 商品来源 Mod
   * @param commodityId 来源内商品 ID
   * @param historyDays 返回的最近日线数量，范围 0 到 8192
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 报价状态存在时的强类型视图
   */
  public Optional<ProductQuotesViewV1> readProductQuotes(
      String sourceModId, String commodityId, int historyDays, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    if ((sourceModId == null) != (commodityId == null)) {
      throw new IllegalArgumentException("product quote key must be present in both fields");
    }
    if (historyDays < 0 || historyDays > 8192) {
      throw new IllegalArgumentException("historyDays must be between 0 and 8192");
    }
    ObservationV1 before = observation;
    sxb.protocol.SxbOp035ReadProductQuotesRequestV1T request =
        new sxb.protocol.SxbOp035ReadProductQuotesRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    if (sourceModId != null) {
      sxb.protocol.SxbProductQuotesCommodityKeyDtoV1T key =
          new sxb.protocol.SxbProductQuotesCommodityKeyDtoV1T();
      key.setSourceModId(requireText(sourceModId, "sourceModId"));
      key.setCommodityId(requireText(commodityId, "commodityId"));
      request.setKey(key);
    }
    request.setHistoryDays(historyDays);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.READ_PRODUCT_QUOTES,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "product-quotes-read:"
                + before.generation.value()
                + ":"
                + expectedSequence
                + ":"
                + Objects.toString(sourceModId, "")
                + ":"
                + Objects.toString(commodityId, "")
                + ":"
                + historyDays);
    requireTypedReadObservation(response, before, "product quote read");
    if (response.getStatus() == sxb.protocol.LiveStatus.NO_PRODUCT_QUOTES) {
      return Optional.empty();
    }
    if (response.getStatus() != sxb.protocol.LiveStatus.PRODUCT_QUOTES) {
      throw envelopeFailure("product quote read returned an unsupported status");
    }
    sxb.protocol.SxbProductQuoteReadResultV1T payload =
        GeneratedLiveOperationBindingsV1.requireResultOp035(response).getPayload();
    if (payload == null) {
      throw envelopeFailure("product quote read payload is missing");
    }
    return Optional.of(
        new ProductQuotesViewV1(
            observation,
            requireTypedSha256(payload.getQuoteStateHash(), "quoteStateHash"),
            typedCommodityQuotes(payload.getQuotes(), "product quote read result"),
            typedCommodityDailyBars(payload.getHistory(), "product quote read result")));
  }

  /**
   * 读取完整 canonical 商品报价快照，供 HISTORY owner 保存。
   *
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 报价状态存在时的强类型快照
   */
  public Optional<ProductQuoteSnapshotViewV1> readProductQuoteSnapshot(long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = observation;
    sxb.protocol.SxbOp037ReadProductQuoteSnapshotRequestV1T request =
        new sxb.protocol.SxbOp037ReadProductQuoteSnapshotRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.READ_PRODUCT_QUOTE_SNAPSHOT,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "product-quotes-snapshot:" + before.generation.value() + ":" + expectedSequence);
    sxb.protocol.SxbOp037ReadProductQuoteSnapshotResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp037(response);
    requireTypedReadObservation(response, before, "product quote snapshot");
    if (response.getStatus() == sxb.protocol.LiveStatus.NO_PRODUCT_QUOTES) {
      return Optional.empty();
    }
    if (response.getStatus() != sxb.protocol.LiveStatus.PRODUCT_QUOTE_SNAPSHOT) {
      throw envelopeFailure("product quote snapshot returned an unsupported status");
    }
    return Optional.of(
        new ProductQuoteSnapshotViewV1(
            observation,
            wireBytes(result.getQuoteSnapshot(), "quoteSnapshot"),
            requireTypedSha256(result.getQuoteStateHash(), "quoteStateHash")));
  }

  /**
   * 使用当前已提交股票报价计算产品目录中的全部指数水平。
   *
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 指数水平视图；缺少成分时单项返回 UNAVAILABLE
   */
  public Optional<ProductIndexLevelsViewV1> readProductIndexLevels(long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = observation;
    sxb.protocol.SxbOp038ReadProductIndexLevelsRequestV1T request =
        new sxb.protocol.SxbOp038ReadProductIndexLevelsRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.READ_PRODUCT_INDEX_LEVELS,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "product-index-levels:" + before.generation.value() + ":" + expectedSequence);
    requireTypedReadObservation(response, before, "product index levels");
    if (response.getStatus() == sxb.protocol.LiveStatus.NO_PRODUCT_CATALOG) {
      return Optional.empty();
    }
    if (response.getStatus() != sxb.protocol.LiveStatus.PRODUCT_INDEX_LEVELS) {
      throw envelopeFailure("product index levels returned an unsupported status");
    }
    sxb.protocol.SxbProductIndexLevelsResultV1T payload =
        GeneratedLiveOperationBindingsV1.requireResultOp038(response).getPayload();
    if (payload == null) {
      throw envelopeFailure("product index levels payload is missing");
    }
    return Optional.of(
        new ProductIndexLevelsViewV1(
            observation,
            requireTypedSha256(payload.getCatalogStateHash(), "catalogStateHash"),
            requireTypedNonNegative(payload.getGameDay(), "gameDay"),
            typedProductIndexLevels(payload.getIndices(), "product index level result")));
  }

  /**
   * 读取指定标的最近一段已认证官方日收盘。
   *
   * @param instrumentId 稳定标的身份
   * @param throughGameDay 包含在内的截止游戏日
   * @param targetWindowDays 任意正整数窗口大小
   * @return 严格排序的认证历史
   */
  public OfficialCloseHistoryViewV1 readOfficialCloseHistory(
      String instrumentId, long throughGameDay, int targetWindowDays) {
    requireOwnerThread();
    requireOpen();
    String checkedInstrument = requireVisibleText(instrumentId, "instrumentId", 128);
    requireNonNegative(throughGameDay, "throughGameDay");
    if (targetWindowDays < 1) {
      throw new IllegalArgumentException("targetWindowDays must be positive");
    }
    ObservationV1 before = observation;
    sxb.protocol.SxbOp051ReadOfficialCloseHistoryRequestV1T request =
        new sxb.protocol.SxbOp051ReadOfficialCloseHistoryRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(before.sequence);
    request.setInstrumentId(checkedInstrument);
    request.setThroughGameDay(throughGameDay);
    request.setTargetWindowDays(targetWindowDays);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.READ_OFFICIAL_CLOSE_HISTORY,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "official-close:" + checkedInstrument + ":" + throughGameDay + ":" + targetWindowDays);
    sxb.protocol.SxbOp051ReadOfficialCloseHistoryResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp051(response);
    requireTypedReadObservation(response, before, "official close history");
    if (!OFFICIAL_CLOSE_POLICY_ID.equals(result.getPolicyId())
        || result.getPolicyVersion() != OFFICIAL_CLOSE_POLICY_VERSION
        || !checkedInstrument.equals(result.getInstrumentId())
        || result.getThroughGameDay() != throughGameDay
        || result.getTargetWindowDays() != targetWindowDays
        || result.getSnapshots() == null) {
      throw envelopeFailure("official close history identity does not match request");
    }
    boolean noSamples = "NO_CERTIFIED_SAMPLES".equals(result.getAvailability());
    if (!noSamples && !"CERTIFIED_SAMPLES".equals(result.getAvailability())) {
      throw envelopeFailure("official close availability is unsupported");
    }
    sxb.protocol.SxbOfficialCloseOfficialCloseSnapshotViewV1T[] encoded = result.getSnapshots();
    if (encoded.length > targetWindowDays
        || result.getAvailableCount() != (long) encoded.length
        || (encoded.length == 0) != noSamples) {
      throw envelopeFailure("official close availability and count do not reconcile");
    }
    List<OfficialCloseSnapshotViewV1> snapshots =
        new ArrayList<OfficialCloseSnapshotViewV1>(encoded.length);
    long previousDay = -1L;
    for (sxb.protocol.SxbOfficialCloseOfficialCloseSnapshotViewV1T value : encoded) {
      if (value == null) {
        throw envelopeFailure("official close snapshot is missing");
      }
      long gameDay = requireTypedNonNegative(value.getGameDay(), "gameDay");
      if (gameDay <= previousDay || gameDay > throughGameDay) {
        throw envelopeFailure("official close snapshots are not strictly ordered");
      }
      previousDay = gameDay;
      long closeRaw = value.getOfficialCloseRaw();
      if (closeRaw <= 0L) {
        throw envelopeFailure("official close price must be positive");
      }
      long rawCount = value.getRawObservationCount();
      long eligibleCount = value.getEligibleObservationCount();
      if (rawCount <= 0L || rawCount != eligibleCount || eligibleCount > Integer.MAX_VALUE) {
        throw envelopeFailure("official close observation counts do not reconcile");
      }
      snapshots.add(
          new OfficialCloseSnapshotViewV1(
              requireTypedText(value.getSnapshotId(), "snapshotId"),
              gameDay,
              Price.ofRaw(closeRaw),
              Math.toIntExact(eligibleCount),
              requireTypedNonNegative(value.getCapturedTick(), "capturedTick"),
              requireTypedNonNegative(value.getSourceStateVersion(), "sourceStateVersion"),
              requireTypedSha256(value.getSourceHash(), "sourceHash")));
    }
    return new OfficialCloseHistoryViewV1(
        observation,
        result.getInstrumentId(),
        result.getThroughGameDay(),
        targetWindowDays,
        Collections.unmodifiableList(snapshots));
  }

  /**
   * 读取各工具当前日消耗，不构造或解析 canonical snapshot。
   *
   * @return 工具身份到已提交日消耗单位的不可变映射
   */
  public Map<String, Long> dayConsumedByInstrument() {
    requireOwnerThread();
    requireOpen();
    ObservationV1 before = observation;
    sxb.protocol.SxbOp052ReadDayConsumedRequestV1T request =
        new sxb.protocol.SxbOp052ReadDayConsumedRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(before.sequence);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.READ_DAY_CONSUMED,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "day-consumed:" + before.generation.value() + ":" + before.sequence);
    sxb.protocol.SxbOp052ReadDayConsumedResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp052(response);
    sxb.protocol.SxbDayConsumedResultV1T payload = result.getPayload();
    if (payload == null || payload.getDayConsumed() == null) {
      throw envelopeFailure("day-consumed payload is missing");
    }
    requireTypedReadObservation(response, before, "day-consumed read");
    Map<String, Long> consumed = new TreeMap<String, Long>();
    for (sxb.protocol.SxbDayConsumedEntryV1T entry : payload.getDayConsumed()) {
      if (entry == null) {
        throw envelopeFailure("day-consumed entry is missing");
      }
      String instrumentId = requireTypedText(entry.getInstrumentId(), "instrumentId");
      requireTypedNonNegative(entry.getConsumedUnits(), "consumedUnits");
      if (consumed.put(instrumentId, Long.valueOf(entry.getConsumedUnits())) != null) {
        throw envelopeFailure("day-consumed instrument is duplicated");
      }
    }
    return Collections.unmodifiableMap(consumed);
  }

  /**
   * 查询指定账户是否已提交某笔账本交易，不读取完整 canonical snapshot。
   *
   * @param accountId 账户身份
   * @param transactionId 账本交易身份
   * @return 已提交时为 {@code true}
   */
  public boolean hasCommittedTransaction(String accountId, String transactionId) {
    requireOwnerThread();
    requireOpen();
    String requiredAccountId = requireText(accountId, "accountId");
    String requiredTransactionId = requireText(transactionId, "transactionId");
    ObservationV1 before = observation;
    sxb.protocol.SxbOp054HasCommittedTransactionRequestV1T request =
        new sxb.protocol.SxbOp054HasCommittedTransactionRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(before.sequence);
    request.setAccountId(requiredAccountId);
    request.setTransactionId(requiredTransactionId);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.HAS_COMMITTED_TRANSACTION,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "transaction-status:" + requiredAccountId + ":" + requiredTransactionId);
    sxb.protocol.SxbOp054HasCommittedTransactionResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp054(response);
    sxb.protocol.SxbTransactionStatusResultV1T payload = result.getPayload();
    if (payload == null
        || !requiredAccountId.equals(payload.getAccountId())
        || !requiredTransactionId.equals(payload.getTransactionId())) {
      throw envelopeFailure("transaction status identity differs from request");
    }
    requireTypedReadObservation(response, before, "transaction status read");
    return payload.getCommitted();
  }

  /**
   * 执行一条严格 canonical 的基金领域命令。
   *
   * @param request 不包含 generation/sequence 的强类型基金命令
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 基金命令结果
   */
  public FundCommandResultV1 executeFundCommand(
      sxb.protocol.SxbOp039FundCommandRequestV1T request, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    Objects.requireNonNull(request, "request");
    String kind = requireText(request.getKind(), "kind");
    request.setExpectedGeneration(observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    return executeFundTyped(
        request,
        expectedSequence,
        LiveRuntimeOperationContextV1.Origin.UI_CLICK,
        fundLogicalKey(kind, request));
  }

  /**
   * 安装一个经过 Rust 校验的 canonical 基金 runtime 快照。
   *
   * @param runtimeSnapshot 版本化二进制基金 runtime 快照
   * @return runtime 安装结果
   */
  public FundCommandResultV1 installFundRuntimeSnapshot(byte[] runtimeSnapshot) {
    Objects.requireNonNull(runtimeSnapshot, "runtimeSnapshot");
    if (runtimeSnapshot.length == 0) {
      throw new IllegalArgumentException("runtimeSnapshot must not be empty");
    }
    sxb.protocol.SxbOp039FundCommandRequestV1T request =
        new sxb.protocol.SxbOp039FundCommandRequestV1T();
    request.setKind("INSTALL_RUNTIME_SNAPSHOT");
    request.setRuntimeSnapshot(toUnsignedInts(runtimeSnapshot));
    return executeFundBody(request, LiveRuntimeOperationContextV1.Origin.LOAD);
  }

  /**
   * 用固定双产品定义和当前服务时钟初始化基金 runtime。
   *
   * @param runtimeId 稳定 runtime 身份
   * @param serviceTick 初始服务 tick
   * @param serviceDay 初始服务日
   * @param indexId 综合指数身份
   * @param moneyMarketPolicyId 货币基金估值策略身份
   * @return runtime 初始化结果
   */
  public FundCommandResultV1 initializeStage5FundRuntime(
      String runtimeId,
      long serviceTick,
      long serviceDay,
      String indexId,
      String moneyMarketPolicyId) {
    requireNonNegative(serviceTick, "serviceTick");
    requireNonNegative(serviceDay, "serviceDay");
    sxb.protocol.SxbOp039FundCommandRequestV1T request =
        new sxb.protocol.SxbOp039FundCommandRequestV1T();
    request.setKind("INITIALIZE_STAGE5_RUNTIME");
    request.setRuntimeId(requireText(runtimeId, "runtimeId"));
    request.setHasServiceTick(true);
    request.setServiceTick(serviceTick);
    request.setHasServiceDay(true);
    request.setServiceDay(serviceDay);
    request.setIndexId(requireText(indexId, "indexId"));
    request.setMoneyMarketPolicyId(requireText(moneyMarketPolicyId, "moneyMarketPolicyId"));
    return executeFundBody(request, LiveRuntimeOperationContextV1.Origin.LOAD);
  }

  /**
   * 推进基金服务时钟并处理到期确认和结算准备。
   *
   * @param serviceTick 新服务 tick
   * @param serviceDay 新服务日
   * @return 服务推进结果
   */
  public FundCommandResultV1 advanceFundServiceClock(long serviceTick, long serviceDay) {
    requireNonNegative(serviceTick, "serviceTick");
    requireNonNegative(serviceDay, "serviceDay");
    sxb.protocol.SxbOp039FundCommandRequestV1T request =
        new sxb.protocol.SxbOp039FundCommandRequestV1T();
    request.setKind("ADVANCE_SERVICE_CLOCK");
    request.setHasServiceTick(true);
    request.setServiceTick(serviceTick);
    request.setHasServiceDay(true);
    request.setServiceDay(serviceDay);
    return executeFundBody(request, LiveRuntimeOperationContextV1.Origin.TICK);
  }

  /**
   * 发布认证的综合指数收盘 NAV。
   *
   * @param fundId 基金身份
   * @param cutoffTick NAV 截止 tick
   * @param publishedTick NAV 发布 tick
   * @param navRaw 官方 NAV 原始定点值
   * @param sourceIndexId 指数身份
   * @param certifiedSnapshotId 认证快照身份
   * @param sourceVersion 来源版本
   * @return NAV 发布结果
   */
  public FundCommandResultV1 publishCompositeIndexFundNav(
      String fundId,
      long cutoffTick,
      long publishedTick,
      long navRaw,
      String sourceIndexId,
      String certifiedSnapshotId,
      String sourceVersion) {
    requireNonNegative(cutoffTick, "cutoffTick");
    requireNonNegative(publishedTick, "publishedTick");
    sxb.protocol.SxbOp039FundCommandRequestV1T request =
        new sxb.protocol.SxbOp039FundCommandRequestV1T();
    request.setKind("PUBLISH_NAV");
    request.setFundId(requireText(fundId, "fundId"));
    request.setHasCutoffTick(true);
    request.setCutoffTick(cutoffTick);
    request.setHasPublishedTick(true);
    request.setPublishedTick(publishedTick);
    request.setHasNavRaw(true);
    request.setNavRaw(navRaw);
    request.setSourceKind("COMPOSITE_INDEX_CLOSE");
    request.setSourceIndexId(requireText(sourceIndexId, "sourceIndexId"));
    request.setCertifiedSnapshotId(requireText(certifiedSnapshotId, "certifiedSnapshotId"));
    request.setSourceVersion(requireText(sourceVersion, "sourceVersion"));
    return executeFundBody(request, LiveRuntimeOperationContextV1.Origin.SETTLEMENT);
  }

  /**
   * 发布认证的货币基金估值 NAV。
   *
   * @param fundId 基金身份
   * @param cutoffTick NAV 截止 tick
   * @param publishedTick NAV 发布 tick
   * @param navRaw 官方 NAV 原始定点值
   * @param sourcePolicyId 估值策略身份
   * @param valuationId 认证估值身份
   * @param sourceVersion 来源版本
   * @return NAV 发布结果
   */
  public FundCommandResultV1 publishMoneyMarketFundNav(
      String fundId,
      long cutoffTick,
      long publishedTick,
      long navRaw,
      String sourcePolicyId,
      String valuationId,
      String sourceVersion) {
    requireNonNegative(cutoffTick, "cutoffTick");
    requireNonNegative(publishedTick, "publishedTick");
    sxb.protocol.SxbOp039FundCommandRequestV1T request =
        new sxb.protocol.SxbOp039FundCommandRequestV1T();
    request.setKind("PUBLISH_NAV");
    request.setFundId(requireText(fundId, "fundId"));
    request.setHasCutoffTick(true);
    request.setCutoffTick(cutoffTick);
    request.setHasPublishedTick(true);
    request.setPublishedTick(publishedTick);
    request.setHasNavRaw(true);
    request.setNavRaw(navRaw);
    request.setSourceKind("MONEY_MARKET_VALUATION");
    request.setSourcePolicyId(requireText(sourcePolicyId, "sourcePolicyId"));
    request.setValuationId(requireText(valuationId, "valuationId"));
    request.setSourceVersion(requireText(sourceVersion, "sourceVersion"));
    return executeFundBody(request, LiveRuntimeOperationContextV1.Origin.SETTLEMENT);
  }

  /**
   * 提交基金申购订单。
   *
   * @param accountId 账户身份
   * @param fundId 基金身份
   * @param clientRequestId 稳定客户端请求身份
   * @param amountMinorUnits 申购金额 minor units
   * @return 订单提交结果
   */
  public FundCommandResultV1 submitFundSubscription(
      String accountId, String fundId, String clientRequestId, long amountMinorUnits) {
    sxb.protocol.SxbOp039FundCommandRequestV1T request =
        new sxb.protocol.SxbOp039FundCommandRequestV1T();
    request.setKind("SUBMIT_ORDER");
    request.setAccountId(requireText(accountId, "accountId"));
    request.setFundId(requireText(fundId, "fundId"));
    request.setClientRequestId(requireText(clientRequestId, "clientRequestId"));
    request.setHasAmountMinorUnits(true);
    request.setAmountMinorUnits(amountMinorUnits);
    return executeFundBody(request, LiveRuntimeOperationContextV1.Origin.UI_CLICK);
  }

  /**
   * 提交基金赎回订单。
   *
   * @param accountId 账户身份
   * @param fundId 基金身份
   * @param clientRequestId 稳定客户端请求身份
   * @param units 赎回份额
   * @return 订单提交结果
   */
  public FundCommandResultV1 submitFundRedemption(
      String accountId, String fundId, String clientRequestId, long units) {
    sxb.protocol.SxbOp039FundCommandRequestV1T request =
        new sxb.protocol.SxbOp039FundCommandRequestV1T();
    request.setKind("SUBMIT_ORDER");
    request.setAccountId(requireText(accountId, "accountId"));
    request.setFundId(requireText(fundId, "fundId"));
    request.setClientRequestId(requireText(clientRequestId, "clientRequestId"));
    request.setHasUnits(true);
    request.setUnits(units);
    return executeFundBody(request, LiveRuntimeOperationContextV1.Origin.UI_CLICK);
  }

  /**
   * 取消尚未进入禁止取消状态的基金订单。
   *
   * @param orderId 订单身份
   * @param reasonCode 稳定原因码
   * @return 取消结果
   */
  public FundCommandResultV1 cancelFundOrder(String orderId, String reasonCode) {
    sxb.protocol.SxbOp039FundCommandRequestV1T request =
        new sxb.protocol.SxbOp039FundCommandRequestV1T();
    request.setKind("CANCEL_ORDER");
    request.setOrderId(requireText(orderId, "orderId"));
    request.setReasonCode(requireText(reasonCode, "reasonCode"));
    return executeFundBody(request, LiveRuntimeOperationContextV1.Origin.UI_CLICK);
  }

  /**
   * 在不移动服务时钟的前提下处理已到期确认窗口。
   *
   * @param fundId 基金身份
   * @param cutoffTick 当前窗口截止 tick
   * @return 窗口确认结果
   */
  public FundCommandResultV1 confirmFundWindow(String fundId, long cutoffTick) {
    requireNonNegative(cutoffTick, "cutoffTick");
    sxb.protocol.SxbOp039FundCommandRequestV1T request =
        new sxb.protocol.SxbOp039FundCommandRequestV1T();
    request.setKind("CONFIRM_WINDOW");
    request.setFundId(requireText(fundId, "fundId"));
    request.setHasCutoffTick(true);
    request.setCutoffTick(cutoffTick);
    return executeFundBody(request, LiveRuntimeOperationContextV1.Origin.UI_CLICK);
  }

  /**
   * 准备基金订单的结算 intent；本方法不修改账本或钱包。
   *
   * @param orderId 已确认订单身份
   * @return 结算 intent
   */
  public FundCommandResultV1 prepareFundSettlement(String orderId) {
    sxb.protocol.SxbOp039FundCommandRequestV1T request =
        new sxb.protocol.SxbOp039FundCommandRequestV1T();
    request.setKind("PREPARE_SETTLEMENT");
    request.setOrderId(requireText(orderId, "orderId"));
    return executeFundBody(request, LiveRuntimeOperationContextV1.Origin.SETTLEMENT);
  }

  /**
   * 在外部账本已提交后回报基金结算完成。
   *
   * @param orderId 基金订单身份
   * @param ledgerTransactionId 已提交账本交易身份
   * @return 结算完成结果
   */
  public FundCommandResultV1 markFundOrderSettled(String orderId, String ledgerTransactionId) {
    sxb.protocol.SxbOp039FundCommandRequestV1T request =
        new sxb.protocol.SxbOp039FundCommandRequestV1T();
    request.setKind("MARK_SETTLED");
    request.setOrderId(requireText(orderId, "orderId"));
    request.setLedgerTransactionId(requireText(ledgerTransactionId, "ledgerTransactionId"));
    return executeFundBody(request, LiveRuntimeOperationContextV1.Origin.SETTLEMENT);
  }

  /**
   * 开始基金终止等待流程。
   *
   * @param fundId 基金身份
   * @param terminationId 终止流程身份
   * @return 终止开始结果
   */
  public FundCommandResultV1 beginFundTermination(String fundId, String terminationId) {
    sxb.protocol.SxbOp039FundCommandRequestV1T request =
        new sxb.protocol.SxbOp039FundCommandRequestV1T();
    request.setKind("BEGIN_TERMINATION");
    request.setFundId(requireText(fundId, "fundId"));
    request.setTerminationId(requireText(terminationId, "terminationId"));
    return executeFundBody(request, LiveRuntimeOperationContextV1.Origin.SETTLEMENT);
  }

  /**
   * 使用已验证最终 NAV 完成基金终止。
   *
   * @param fundId 基金身份
   * @param terminationId 终止流程身份
   * @param finalNavSnapshotId 最终 NAV 快照身份
   * @return 终止完成结果
   */
  public FundCommandResultV1 completeFundTermination(
      String fundId, String terminationId, String finalNavSnapshotId) {
    sxb.protocol.SxbOp039FundCommandRequestV1T request =
        new sxb.protocol.SxbOp039FundCommandRequestV1T();
    request.setKind("COMPLETE_TERMINATION");
    request.setFundId(requireText(fundId, "fundId"));
    request.setTerminationId(requireText(terminationId, "terminationId"));
    request.setFinalNavSnapshotId(requireText(finalNavSnapshotId, "finalNavSnapshotId"));
    return executeFundBody(request, LiveRuntimeOperationContextV1.Origin.SETTLEMENT);
  }

  private FundCommandResultV1 executeFundBody(
      sxb.protocol.SxbOp039FundCommandRequestV1T request,
      LiveRuntimeOperationContextV1.Origin origin) {
    requireOwnerThread();
    requireOpen();
    long expectedSequence = currentSequence();
    request.setExpectedGeneration(observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    String kind = requireText(request.getKind(), "kind");
    return executeFundTyped(request, expectedSequence, origin, fundLogicalKey(kind, request));
  }

  private FundCommandResultV1 executeFundTyped(
      sxb.protocol.SxbOp039FundCommandRequestV1T request,
      long expectedSequence,
      LiveRuntimeOperationContextV1.Origin origin,
      String logicalKey) {
    ObservationV1 before = observation;
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(sxb.protocol.LiveOperation.FUND_COMMAND, request, origin, logicalKey);
    int status = response.getStatus();
    if (status != sxb.protocol.LiveStatus.FUND_COMMAND_APPLIED
        && status != sxb.protocol.LiveStatus.FUND_RUNTIME_INSTALLED
        && status != sxb.protocol.LiveStatus.FUND_RUNTIME_INITIALIZED
        && status != sxb.protocol.LiveStatus.UNCHANGED) {
      throw envelopeFailure("fund command returned an unsupported status");
    }
    sxb.protocol.SxbOp039FundCommandResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp039(response);
    if (!requireTypedText(result.getKind(), "kind").equals(request.getKind())) {
      throw envelopeFailure("fund command result kind differs from request");
    }
    String bookStateHash = requireTypedSha256(result.getBookStateHash(), "bookStateHash");
    String runtimeStateHash = requireTypedSha256(result.getRuntimeStateHash(), "runtimeStateHash");
    long runtimeSchemaVersion = result.getRuntimeSchemaVersion();
    if (runtimeSchemaVersion <= 0L || runtimeSchemaVersion > 0xffff_ffffL) {
      throw envelopeFailure("fund runtime schema version is invalid");
    }
    if (!result.getHasServiceTick() || !result.getHasServiceDay()) {
      throw envelopeFailure("fund command result lacks its service clock");
    }
    long serviceTick = requireTypedNonNegative(result.getServiceTick(), "serviceTick");
    long serviceDay = requireTypedNonNegative(result.getServiceDay(), "serviceDay");
    boolean changed = status != sxb.protocol.LiveStatus.UNCHANGED;
    ObservationV1 next = typedCore.observation();
    requireCatalogMutationObservation(before, next, changed, expectedSequence);
    observation = next;
    return new FundCommandResultV1(
        changed ? MutationStatusV1.APPLIED : MutationStatusV1.UNCHANGED,
        next,
        bookStateHash,
        runtimeStateHash,
        runtimeSchemaVersion,
        serviceTick,
        serviceDay);
  }

  private static String fundLogicalKey(
      String kind, sxb.protocol.SxbOp039FundCommandRequestV1T request) {
    String stable = request.getClientRequestId();
    if (stable == null || stable.isEmpty()) {
      stable = request.getTerminationId();
    }
    if (stable == null || stable.isEmpty()) {
      stable = request.getOrderId();
    }
    if (stable == null || stable.isEmpty()) {
      stable = request.getFundId();
    }
    if (stable == null || stable.isEmpty()) {
      stable = request.getRuntimeId();
    }
    return "fund:" + kind + ":" + (stable == null ? "" : stable);
  }

  /**
   * 读取 canonical 基金 runtime 快照。
   *
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 基金 runtime 快照；尚未安装时为空
   */
  public Optional<FundSnapshotViewV1> readFundSnapshot(long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = observation;
    sxb.protocol.SxbOp040ReadFundSnapshotRequestV1T request =
        new sxb.protocol.SxbOp040ReadFundSnapshotRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.READ_FUND_SNAPSHOT,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "fund-snapshot:" + before.generation.value() + ":" + expectedSequence);
    requireTypedReadObservation(response, before, "fund snapshot");
    if (response.getStatus() == sxb.protocol.LiveStatus.NO_FUND_RUNTIME) {
      return Optional.empty();
    }
    if (response.getStatus() != sxb.protocol.LiveStatus.FUND_RUNTIME_SNAPSHOT) {
      throw envelopeFailure("fund snapshot returned an unsupported status");
    }
    sxb.protocol.SxbOp040ReadFundSnapshotResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp040(response);
    byte[] runtimeSnapshot = wireBytes(result.getRuntimeSnapshot(), "runtimeSnapshot");
    if (runtimeSnapshot.length == 0
        || !result.getHasServiceTick()
        || !result.getHasServiceDay()
        || result.getRuntimeSchemaVersion() <= 0L) {
      throw envelopeFailure("fund snapshot payload is incomplete");
    }
    return Optional.of(
        new FundSnapshotViewV1(
            before,
            runtimeSnapshot,
            requireTypedSha256(result.getRuntimeStateHash(), "runtimeStateHash"),
            requireTypedSha256(result.getBookStateHash(), "bookStateHash"),
            result.getRuntimeSchemaVersion(),
            requireTypedNonNegative(result.getServiceTick(), "serviceTick"),
            requireTypedNonNegative(result.getServiceDay(), "serviceDay")));
  }

  /**
   * 读取基金定义、订单和生命周期视图。
   *
   * @param expectedSequence 客户端最后观察到的 sequence
   * @param orderId 可选订单过滤
   * @return 基金视图；尚未注册基金时为空
   */
  public Optional<FundViewV1> readFundView(long expectedSequence, String orderId) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = observation;
    sxb.protocol.SxbOp041ReadFundViewRequestV1T request =
        new sxb.protocol.SxbOp041ReadFundViewRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    if (orderId != null) {
      request.setOrderId(requireText(orderId, "orderId"));
    }
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.READ_FUND_VIEW,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "fund-view:"
                + before.generation.value()
                + ":"
                + expectedSequence
                + ":"
                + (orderId == null ? "" : orderId));
    requireTypedReadObservation(response, before, "fund view");
    if (response.getStatus() == sxb.protocol.LiveStatus.NO_FUND_RUNTIME) {
      return Optional.empty();
    }
    if (response.getStatus() != sxb.protocol.LiveStatus.FUND_VIEW) {
      throw envelopeFailure("fund view returned an unsupported status");
    }
    sxb.protocol.SxbOp041ReadFundViewResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp041(response);
    if (!result.getHasServiceTick()
        || !result.getHasServiceDay()
        || result.getRuntimeSchemaVersion() <= 0L
        || result.getNavCursors() == null
        || result.getDefinitions() == null
        || result.getOrders() == null
        || result.getRuntime() == null) {
      throw envelopeFailure("fund view payload is incomplete");
    }
    return Optional.of(
        new FundViewV1(
            before,
            requireTypedSha256(result.getBookStateHash(), "bookStateHash"),
            requireTypedSha256(result.getRuntimeStateHash(), "runtimeStateHash"),
            result.getRuntimeSchemaVersion(),
            requireTypedNonNegative(result.getServiceTick(), "serviceTick"),
            requireTypedNonNegative(result.getServiceDay(), "serviceDay")));
  }

  /**
   * 安装经过 Rust 校验的 canonical 分红 runtime 快照。
   *
   * @param runtimeSnapshot 版本化二进制分红 runtime 快照
   * @return runtime 安装结果
   */
  public DividendRuntimeMutationV1 installDividendRuntimeSnapshot(byte[] runtimeSnapshot) {
    Objects.requireNonNull(runtimeSnapshot, "runtimeSnapshot");
    if (runtimeSnapshot.length == 0) {
      throw new IllegalArgumentException("runtimeSnapshot must not be empty");
    }
    long expectedSequence = currentSequence();
    sxb.protocol.SxbOp042DividendCommandRequestV1T request =
        new sxb.protocol.SxbOp042DividendCommandRequestV1T();
    request.setKind("INSTALL_SNAPSHOT");
    request.setRuntimeSnapshot(toUnsignedInts(runtimeSnapshot));
    request.setExpectedGeneration(observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    ObservationV1 before = observation;
    return mapDividendRuntimeMutation(
        invokeDividendTyped(
            request, LiveRuntimeOperationContextV1.Origin.LOAD, "dividend:INSTALL_SNAPSHOT"),
        before,
        expectedSequence);
  }

  /**
   * 初始化一个空分红 runtime。
   *
   * @param runtimeId 稳定 runtime 身份
   * @param serviceDay 可选初始服务日
   * @return runtime 初始化结果
   */
  public DividendRuntimeMutationV1 initializeDividendRuntime(String runtimeId, Long serviceDay) {
    long expectedSequence = currentSequence();
    sxb.protocol.SxbOp042DividendCommandRequestV1T request =
        new sxb.protocol.SxbOp042DividendCommandRequestV1T();
    request.setKind("INITIALIZE_RUNTIME");
    request.setRuntimeId(requireText(runtimeId, "runtimeId"));
    if (serviceDay != null) {
      requireNonNegative(serviceDay.longValue(), "serviceDay");
      request.setHasServiceDay(true);
      request.setServiceDay(serviceDay.longValue());
    }
    request.setExpectedGeneration(observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    ObservationV1 before = observation;
    return mapDividendRuntimeMutation(
        invokeDividendTyped(
            request,
            LiveRuntimeOperationContextV1.Origin.LOAD,
            "dividend:INITIALIZE_RUNTIME:" + request.getRuntimeId()),
        before,
        expectedSequence);
  }

  /**
   * 注册一份现金分红公告。
   *
   * @return 公告注册结果
   */
  public DividendActionMutationV1 registerDividendAction(
      String actionId,
      String companyId,
      String instrumentId,
      long announceDay,
      long recordDay,
      long exDay,
      long payDay,
      long amountPerShareMinorUnits) {
    requireNonNegative(announceDay, "announceDay");
    requireNonNegative(recordDay, "recordDay");
    requireNonNegative(exDay, "exDay");
    requireNonNegative(payDay, "payDay");
    if (announceDay > recordDay || recordDay >= exDay || exDay > payDay) {
      throw formatFailure("dividend action day ordering is invalid");
    }
    if (amountPerShareMinorUnits <= 0L) {
      throw formatFailure("amountPerShareMinorUnits must be positive");
    }
    long expectedSequence = currentSequence();
    sxb.protocol.SxbOp042DividendCommandRequestV1T request =
        new sxb.protocol.SxbOp042DividendCommandRequestV1T();
    request.setKind("REGISTER_ACTION");
    request.setActionId(requireText(actionId, "actionId"));
    request.setCompanyId(requireText(companyId, "companyId"));
    request.setInstrumentId(requireText(instrumentId, "instrumentId"));
    request.setHasAnnounceDay(true);
    request.setAnnounceDay(announceDay);
    request.setHasRecordDay(true);
    request.setRecordDay(recordDay);
    request.setHasExDay(true);
    request.setExDay(exDay);
    request.setHasPayDay(true);
    request.setPayDay(payDay);
    request.setHasAmountPerShareMinorUnits(true);
    request.setAmountPerShareMinorUnits(amountPerShareMinorUnits);
    request.setExpectedGeneration(observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    ObservationV1 before = observation;
    return mapDividendActionMutation(
        invokeDividendTyped(
            request,
            LiveRuntimeOperationContextV1.Origin.DIVIDEND,
            "dividend:REGISTER_ACTION:" + request.getActionId()),
        before,
        expectedSequence);
  }

  /**
   * 在记录日前取消分红公告。
   *
   * @param actionId 公告身份
   * @return 公告取消结果
   */
  public DividendActionMutationV1 cancelDividendAction(String actionId) {
    long expectedSequence = currentSequence();
    sxb.protocol.SxbOp042DividendCommandRequestV1T request =
        new sxb.protocol.SxbOp042DividendCommandRequestV1T();
    request.setKind("CANCEL_ACTION");
    request.setActionId(requireText(actionId, "actionId"));
    request.setExpectedGeneration(observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    ObservationV1 before = observation;
    return mapDividendActionMutation(
        invokeDividendTyped(
            request,
            LiveRuntimeOperationContextV1.Origin.DIVIDEND,
            "dividend:CANCEL_ACTION:" + request.getActionId()),
        before,
        expectedSequence);
  }

  /**
   * 推进分红服务日。
   *
   * @param serviceDay 新服务日
   * @return 服务日推进结果
   */
  public DividendAdvanceResultV1 advanceDividendServiceDay(long serviceDay) {
    requireNonNegative(serviceDay, "serviceDay");
    long expectedSequence = currentSequence();
    sxb.protocol.SxbOp042DividendCommandRequestV1T request =
        new sxb.protocol.SxbOp042DividendCommandRequestV1T();
    request.setKind("ADVANCE_TO");
    request.setHasServiceDay(true);
    request.setServiceDay(serviceDay);
    request.setExpectedGeneration(observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    ObservationV1 before = observation;
    return mapDividendAdvanceResult(
        invokeDividendTyped(
            request,
            LiveRuntimeOperationContextV1.Origin.DIVIDEND,
            "dividend:ADVANCE_TO:" + serviceDay),
        before,
        expectedSequence);
  }

  /**
   * 在记录日冻结持仓并生成 claim。
   *
   * @param actionId 公告身份
   * @param recordDay 精确记录日
   * @param positions 不可变记录日持仓
   * @return 冻结结果
   */
  public DividendFreezeResultV1 freezeDividendRecordDay(
      String actionId, long recordDay, DividendPositionSnapshotV1 positions) {
    requireNonNegative(recordDay, "recordDay");
    Objects.requireNonNull(positions, "positions");
    long expectedSequence = currentSequence();
    sxb.protocol.SxbOp042DividendCommandRequestV1T request =
        new sxb.protocol.SxbOp042DividendCommandRequestV1T();
    request.setKind("FREEZE_RECORD_DAY");
    request.setActionId(requireText(actionId, "actionId"));
    request.setHasRecordDay(true);
    request.setRecordDay(recordDay);
    request.setPositions(dividendPositionSnapshot(positions));
    request.setExpectedGeneration(observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    ObservationV1 before = observation;
    return mapDividendFreezeResult(
        invokeDividendTyped(
            request,
            LiveRuntimeOperationContextV1.Origin.DIVIDEND,
            "dividend:FREEZE_RECORD_DAY:" + request.getActionId()),
        before,
        expectedSequence);
  }

  /**
   * 请 Rust 判定当前游戏日回调是否关闭月度周期，并在关闭时登记原版月报的唯一入账域。
   *
   * @param gameDay 非负宿主观察日
   * @param monthBoundaryObserved 本次刷新是否首次观察到宿主周期或月份切换
   * @param accountId 月报所属账户
   * @param signedUnitsByInstrument 按标的净持仓
   * @param cleanMarksByInstrument 按标的已提交洁净价
   * @return Rust 已计算的周期与投影
   */
  public MonthlyReportDividendClaimV1 claimMonthlyReportDividendIncome(
      long gameDay,
      boolean monthBoundaryObserved,
      String accountId,
      Map<String, Long> signedUnitsByInstrument,
      Map<String, Price> cleanMarksByInstrument) {
    requireNonNegative(gameDay, "gameDay");
    String checkedAccountId = requireText(accountId, "accountId");
    Objects.requireNonNull(signedUnitsByInstrument, "signedUnitsByInstrument");
    Objects.requireNonNull(cleanMarksByInstrument, "cleanMarksByInstrument");
    sxb.protocol.SxbDividendsDividendSignedUnitsRequestV1T[] signedUnits =
        new sxb.protocol.SxbDividendsDividendSignedUnitsRequestV1T[signedUnitsByInstrument.size()];
    int signedIndex = 0;
    for (Map.Entry<String, Long> entry :
        new TreeMap<String, Long>(signedUnitsByInstrument).entrySet()) {
      sxb.protocol.SxbDividendsDividendSignedUnitsRequestV1T item =
          new sxb.protocol.SxbDividendsDividendSignedUnitsRequestV1T();
      item.setInstrumentId(
          requireVisibleIdentifierValue(
              entry.getKey(), "instrumentId", 128, "monthly report positions"));
      item.setSignedUnits(Objects.requireNonNull(entry.getValue(), "signedUnits").longValue());
      signedUnits[signedIndex++] = item;
    }
    sxb.protocol.SxbDividendsDividendCleanMarkRequestV1T[] cleanMarks =
        new sxb.protocol.SxbDividendsDividendCleanMarkRequestV1T[cleanMarksByInstrument.size()];
    int markIndex = 0;
    for (Map.Entry<String, Price> entry :
        new TreeMap<String, Price>(cleanMarksByInstrument).entrySet()) {
      Price price = Objects.requireNonNull(entry.getValue(), "cleanMark");
      sxb.protocol.SxbDividendsDividendCleanMarkRequestV1T item =
          new sxb.protocol.SxbDividendsDividendCleanMarkRequestV1T();
      item.setInstrumentId(
          requireVisibleIdentifierValue(
              entry.getKey(), "instrumentId", 128, "monthly report clean marks"));
      item.setPriceRaw(price.raw());
      cleanMarks[markIndex++] = item;
    }
    long expectedSequence = currentSequence();
    sxb.protocol.SxbOp042DividendCommandRequestV1T request =
        new sxb.protocol.SxbOp042DividendCommandRequestV1T();
    request.setKind("CLAIM_MONTHLY_REPORT_INCOME");
    request.setHasGameDay(true);
    request.setGameDay(gameDay);
    request.setHasMonthBoundaryObserved(true);
    request.setMonthBoundaryObserved(monthBoundaryObserved);
    request.setAccountId(checkedAccountId);
    request.setSignedUnits(signedUnits);
    request.setCleanMarks(cleanMarks);
    request.setExpectedGeneration(observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    ObservationV1 before = observation;
    return mapMonthlyReportDividendClaim(
        invokeDividendTyped(
            request,
            LiveRuntimeOperationContextV1.Origin.MONTHLY_REPORT,
            "dividend:CLAIM_MONTHLY_REPORT_INCOME:" + gameDay + ":" + checkedAccountId),
        before,
        expectedSequence);
  }

  /**
   * 读取当前公告的支付批次；不提交账本。
   *
   * @param actionId 公告身份
   * @return 支付批次结果
   */
  public DividendPaymentBatchV1 prepareDividendPaymentBatch(String actionId) {
    long expectedSequence = currentSequence();
    sxb.protocol.SxbOp042DividendCommandRequestV1T request =
        new sxb.protocol.SxbOp042DividendCommandRequestV1T();
    request.setKind("PREPARE_PAYMENT_BATCH");
    request.setActionId(requireText(actionId, "actionId"));
    request.setExpectedGeneration(observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    ObservationV1 before = observation;
    return mapDividendPaymentBatch(
        invokeDividendTyped(
            request,
            LiveRuntimeOperationContextV1.Origin.DIVIDEND,
            "dividend:PREPARE_PAYMENT_BATCH:" + request.getActionId()),
        before,
        expectedSequence);
  }

  /**
   * 结算一个 claim。请求只携带 claimId，金额由 Rust 当前 payment item 决定。
   *
   * @param claimId claim 身份
   * @return 账本结算结果
   */
  public DividendPaymentSettlementV1 settleDividendPayment(String claimId) {
    long expectedSequence = currentSequence();
    sxb.protocol.SxbOp042DividendCommandRequestV1T request =
        new sxb.protocol.SxbOp042DividendCommandRequestV1T();
    request.setKind("SETTLE_PAYMENT");
    request.setClaimId(requireText(claimId, "claimId"));
    request.setExpectedGeneration(observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    ObservationV1 before = observation;
    return mapDividendPaymentSettlement(
        invokeDividendTyped(
            request,
            LiveRuntimeOperationContextV1.Origin.SETTLEMENT,
            "dividend:SETTLE_PAYMENT:" + request.getClaimId()),
        before,
        expectedSequence);
  }

  /**
   * 读取 canonical 分红 runtime 快照。
   *
   * @param expectedSequence 最后观察到的 sequence
   * @return 尚未安装 runtime 时为空
   */
  public Optional<DividendSnapshotViewV1> readDividendSnapshot(long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = observation;
    sxb.protocol.SxbOp043ReadDividendSnapshotRequestV1T request =
        new sxb.protocol.SxbOp043ReadDividendSnapshotRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.READ_DIVIDEND_SNAPSHOT,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "dividend-snapshot:" + before.generation.value() + ":" + expectedSequence);
    requireTypedReadObservation(response, before, "dividend snapshot");
    if (response.getStatus() == sxb.protocol.LiveStatus.NO_DIVIDEND_RUNTIME) {
      return Optional.empty();
    }
    if (response.getStatus() != sxb.protocol.LiveStatus.DIVIDEND_RUNTIME_SNAPSHOT) {
      throw envelopeFailure("dividend snapshot returned an unsupported status");
    }
    sxb.protocol.SxbOp043ReadDividendSnapshotResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp043(response);
    byte[] runtimeSnapshot = wireBytes(result.getRuntimeSnapshot(), "runtimeSnapshot");
    if (runtimeSnapshot.length == 0 || result.getRuntimeSchemaVersion() != 2L) {
      throw envelopeFailure("dividend snapshot payload is unsupported");
    }
    OptionalLong serviceDay =
        result.getHasServiceDay()
            ? OptionalLong.of(requireTypedNonNegative(result.getServiceDay(), "serviceDay"))
            : OptionalLong.empty();
    return Optional.of(
        new DividendSnapshotViewV1(
            before,
            runtimeSnapshot,
            requireTypedSha256(result.getRuntimeStateHash(), "runtimeStateHash"),
            serviceDay,
            result.getRuntimeSchemaVersion()));
  }

  /**
   * 读取公告、claim、支付回执和当前 payment item。
   *
   * @param expectedSequence 最后观察到的 sequence
   * @param activeScenario 可选的 UI 场景名称
   * @return 尚未安装 runtime 时为空
   */
  public Optional<DividendViewV1> readDividendView(long expectedSequence, String activeScenario) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    if (activeScenario != null) {
      requireText(activeScenario, "activeScenario");
    }
    ObservationV1 before = observation;
    sxb.protocol.SxbOp044ReadDividendViewRequestV1T request =
        new sxb.protocol.SxbOp044ReadDividendViewRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    if (activeScenario != null) {
      request.setActiveScenario(activeScenario);
    }
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.READ_DIVIDEND_VIEW,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "dividend-view:"
                + before.generation.value()
                + ":"
                + expectedSequence
                + ":"
                + (activeScenario == null ? "" : activeScenario));
    requireTypedReadObservation(response, before, "dividend view");
    if (response.getStatus() == sxb.protocol.LiveStatus.NO_DIVIDEND_RUNTIME) {
      return Optional.empty();
    }
    if (response.getStatus() != sxb.protocol.LiveStatus.DIVIDEND_VIEW) {
      throw envelopeFailure("dividend view returned an unsupported status");
    }
    return Optional.of(
        mapDividendView(
            before, GeneratedLiveOperationBindingsV1.requireResultOp044(response), activeScenario));
  }

  /** 以生成 typed ABI100 请求执行公司生命周期命令并校验完整快照结果。 */
  public CompanyLifecycleCommandResultV1 invokeCompanyLifecycleCommand(
      sxb.protocol.SxbOp100CompanyLifecycleCommandRequestV1T request) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(request, "request");
    ObservationV1 before = observation;
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(before.sequence);
    String kind = requireTypedText(request.getKind(), "kind");
    String stableIdentity =
        request.getCompanyId() != null
            ? request.getCompanyId()
            : request.getIdempotencyKey() != null
                ? request.getIdempotencyKey()
                : request.getSettlementId() != null
                    ? request.getSettlementId()
                    : request.getHasCandidateId()
                        ? Long.toString(request.getCandidateId())
                        : "batch";
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.COMPANY_LIFECYCLE_COMMAND,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "company-lifecycle:" + kind + ":" + stableIdentity);
    if (response.getStatus() != sxb.protocol.LiveStatus.COMPANY_LIFECYCLE_RESULT) {
      throw envelopeFailure("company lifecycle command returned an unsupported status");
    }
    sxb.protocol.SxbOp100CompanyLifecycleCommandResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp100(response);
    String status = requireTypedText(result.getStatus(), "company lifecycle status");
    if (!(status.equals("APPLIED")
        || status.equals("REPLAYED")
        || status.equals("CONFLICT")
        || status.equals("REJECTED")
        || status.equals("PREPARED")
        || status.equals("PUBLISHED")
        || status.equals("ROLLED_BACK")
        || status.equals("UNCHANGED"))) {
      throw envelopeFailure("company lifecycle status is unsupported");
    }
    String reasonCode = nullableTypedNonBlank(result.getReasonCode(), "reasonCode");
    String[] rawEventKeys = result.getEventKeys();
    if (rawEventKeys == null) {
      throw envelopeFailure("company lifecycle eventKeys are missing");
    }
    List<String> eventKeys = new ArrayList<String>(rawEventKeys.length);
    for (String eventKey : rawEventKeys) {
      eventKeys.add(requireTypedText(eventKey, "eventKey"));
    }
    CompanyLifecycleSnapshotV1 snapshot =
        CompanyLifecycleWireCodecV1.decodeSnapshot(
            result.getSnapshot(), "company lifecycle command");
    String snapshotStateHash =
        requireTypedSha256(result.getSnapshotStateHash(), "company lifecycle snapshotStateHash");
    if (!snapshot.stateHash().equals(snapshotStateHash)) {
      throw envelopeFailure("company lifecycle snapshot stateHash mismatch");
    }
    Long candidateId =
        result.getHasCandidateId()
            ? Long.valueOf(requireTypedPositive(result.getCandidateId(), "candidateId"))
            : null;
    boolean changed =
        status.equals("APPLIED") || status.equals("PUBLISHED") || status.equals("ROLLED_BACK");
    ObservationV1 next =
        typedMutationObservation(response, before, changed, false, "company lifecycle command");
    observation = next;
    return new CompanyLifecycleCommandResultV1(
        next,
        status,
        reasonCode,
        Collections.unmodifiableList(eventKeys),
        snapshot,
        snapshotStateHash,
        candidateId);
  }

  /** 以生成 typed ABI101 请求读取公司生命周期快照。 */
  public Optional<CompanyLifecycleSnapshotResultV1> readCompanyLifecycleSnapshotTyped(
      long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = observation;
    sxb.protocol.SxbOp101ReadCompanyLifecycleSnapshotRequestV1T request =
        new sxb.protocol.SxbOp101ReadCompanyLifecycleSnapshotRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.READ_COMPANY_LIFECYCLE_SNAPSHOT,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "company-lifecycle-read:" + before.generation.value() + ":" + expectedSequence);
    if (response.getStatus() != sxb.protocol.LiveStatus.COMPANY_LIFECYCLE_SNAPSHOT) {
      throw envelopeFailure("company lifecycle snapshot returned an unsupported status");
    }
    requireTypedReadObservation(response, before, "company lifecycle snapshot");
    sxb.protocol.SxbOp101ReadCompanyLifecycleSnapshotResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp101(response);
    if (result.getSnapshot() == null && result.getStateHash() == null) {
      return Optional.empty();
    }
    if (result.getSnapshot() == null || result.getStateHash() == null) {
      throw envelopeFailure("company lifecycle snapshot and stateHash must be paired");
    }
    CompanyLifecycleSnapshotV1 snapshot =
        CompanyLifecycleWireCodecV1.decodeSnapshot(
            result.getSnapshot(), "company lifecycle snapshot");
    String stateHash = requireTypedSha256(result.getStateHash(), "stateHash");
    if (!snapshot.stateHash().equals(stateHash)) {
      throw envelopeFailure("company lifecycle snapshot stateHash mismatch");
    }
    return Optional.of(new CompanyLifecycleSnapshotResultV1(observation, snapshot, stateHash));
  }

  private sxb.protocol.ResponseEnvelopeV1T invokeDividendTyped(
      sxb.protocol.SxbOp042DividendCommandRequestV1T request,
      LiveRuntimeOperationContextV1.Origin origin,
      String logicalKey) {
    return invokeTyped(sxb.protocol.LiveOperation.DIVIDEND_COMMAND, request, origin, logicalKey);
  }

  private DividendRuntimeMutationV1 mapDividendRuntimeMutation(
      sxb.protocol.ResponseEnvelopeV1T response, ObservationV1 before, long expectedSequence) {
    int status = response.getStatus();
    if (status != sxb.protocol.LiveStatus.DIVIDEND_RUNTIME_INSTALLED
        && status != sxb.protocol.LiveStatus.DIVIDEND_RUNTIME_INITIALIZED
        && status != sxb.protocol.LiveStatus.UNCHANGED) {
      throw envelopeFailure("dividend runtime mutation returned an unsupported status");
    }
    sxb.protocol.SxbOp042DividendCommandResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp042(response);
    boolean changed = status != sxb.protocol.LiveStatus.UNCHANGED;
    ObservationV1 next = typedCore.observation();
    requireCatalogMutationObservation(before, next, changed, expectedSequence);
    observation = next;
    return new DividendRuntimeMutationV1(
        changed ? MutationStatusV1.APPLIED : MutationStatusV1.UNCHANGED,
        next,
        requireTypedSha256(result.getRuntimeStateHash(), "runtimeStateHash"),
        optionalTypedDay(result.getHasServiceDay(), result.getServiceDay(), "serviceDay"));
  }

  private DividendActionMutationV1 mapDividendActionMutation(
      sxb.protocol.ResponseEnvelopeV1T response, ObservationV1 before, long expectedSequence) {
    int status = response.getStatus();
    if (status != sxb.protocol.LiveStatus.DIVIDEND_COMMAND_APPLIED
        && status != sxb.protocol.LiveStatus.UNCHANGED) {
      throw envelopeFailure("dividend action mutation returned an unsupported status");
    }
    sxb.protocol.SxbOp042DividendCommandResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp042(response);
    boolean changed = status != sxb.protocol.LiveStatus.UNCHANGED;
    ObservationV1 next = typedCore.observation();
    requireCatalogMutationObservation(before, next, changed, expectedSequence);
    observation = next;
    return new DividendActionMutationV1(
        changed ? MutationStatusV1.APPLIED : MutationStatusV1.UNCHANGED,
        next,
        requireVisibleIdentifierValue(
            result.getActionId(), "actionId", 128, "dividend action mutation"),
        enumValue(
            DividendActionStatusV1.class,
            requireTypedText(result.getStatus(), "status"),
            "dividend action status"),
        enumValue(
            DividendOutcomeV1.class,
            requireTypedText(result.getOutcome(), "outcome"),
            "dividend action outcome"),
        requireTypedSha256(result.getRuntimeStateHash(), "runtimeStateHash"),
        optionalTypedDay(result.getHasServiceDay(), result.getServiceDay(), "serviceDay"));
  }

  private DividendAdvanceResultV1 mapDividendAdvanceResult(
      sxb.protocol.ResponseEnvelopeV1T response, ObservationV1 before, long expectedSequence) {
    int status = response.getStatus();
    if (status != sxb.protocol.LiveStatus.DIVIDEND_COMMAND_APPLIED
        && status != sxb.protocol.LiveStatus.UNCHANGED) {
      throw envelopeFailure("dividend advance returned an unsupported status");
    }
    sxb.protocol.SxbOp042DividendCommandResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp042(response);
    if (!result.getHasPreviousDay() || !result.getHasCurrentDay()) {
      throw envelopeFailure("dividend advance day fields are missing");
    }
    long previousDay = requireTypedNonNegative(result.getPreviousDay(), "previousDay");
    long currentDay = requireTypedNonNegative(result.getCurrentDay(), "currentDay");
    if (currentDay < previousDay) {
      throw envelopeFailure("dividend currentDay precedes previousDay");
    }
    List<String> newlyPayable =
        typedStringList(result.getNewlyPayableActionIds(), "newlyPayableActionIds", 128);
    requireSortedUniqueText(newlyPayable, "newlyPayableActionIds", 128);
    OptionalLong serviceDay =
        optionalTypedDay(result.getHasServiceDay(), result.getServiceDay(), "serviceDay");
    if (!serviceDay.isPresent() || serviceDay.getAsLong() != currentDay) {
      throw envelopeFailure("dividend advance serviceDay differs from currentDay");
    }
    boolean changed = status != sxb.protocol.LiveStatus.UNCHANGED;
    ObservationV1 next = typedCore.observation();
    requireCatalogMutationObservation(before, next, changed, expectedSequence);
    observation = next;
    return new DividendAdvanceResultV1(
        changed ? MutationStatusV1.APPLIED : MutationStatusV1.UNCHANGED,
        next,
        previousDay,
        currentDay,
        newlyPayable,
        requireTypedSha256(result.getRuntimeStateHash(), "runtimeStateHash"),
        serviceDay);
  }

  private DividendFreezeResultV1 mapDividendFreezeResult(
      sxb.protocol.ResponseEnvelopeV1T response, ObservationV1 before, long expectedSequence) {
    int status = response.getStatus();
    if (status != sxb.protocol.LiveStatus.DIVIDEND_COMMAND_APPLIED
        && status != sxb.protocol.LiveStatus.UNCHANGED) {
      throw envelopeFailure("dividend freeze returned an unsupported status");
    }
    sxb.protocol.SxbOp042DividendCommandResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp042(response);
    requireTypedSha256(result.getReceiptHash(), "receiptHash");
    List<String> claimIds = typedStringList(result.getClaimIds(), "claimIds", 160);
    requireSortedUniqueText(claimIds, "claimIds", 160);
    if (!result.getHasClaimCount() || result.getClaimCount() != (long) claimIds.size()) {
      throw envelopeFailure("dividend freeze claimCount differs from claimIds");
    }
    boolean changed = status != sxb.protocol.LiveStatus.UNCHANGED;
    ObservationV1 next = typedCore.observation();
    requireCatalogMutationObservation(before, next, changed, expectedSequence);
    observation = next;
    return new DividendFreezeResultV1(
        changed ? MutationStatusV1.APPLIED : MutationStatusV1.UNCHANGED,
        next,
        claimIds,
        enumValue(
            DividendOutcomeV1.class,
            requireTypedText(result.getOutcome(), "outcome"),
            "dividend freeze outcome"),
        requireTypedSha256(result.getRuntimeStateHash(), "runtimeStateHash"),
        optionalTypedDay(result.getHasServiceDay(), result.getServiceDay(), "serviceDay"));
  }

  private MonthlyReportDividendClaimV1 mapMonthlyReportDividendClaim(
      sxb.protocol.ResponseEnvelopeV1T response, ObservationV1 before, long expectedSequence) {
    int status = response.getStatus();
    if (status != sxb.protocol.LiveStatus.DIVIDEND_COMMAND_APPLIED
        && status != sxb.protocol.LiveStatus.UNCHANGED) {
      throw envelopeFailure("monthly report dividend claim returned an unsupported status");
    }
    sxb.protocol.SxbOp042DividendCommandResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp042(response);
    if (!result.getHasReportingDay()
        || !result.getHasPeriod()
        || !result.getHasWriteReport()
        || !result.getHasMonthlyYieldPpm()
        || !result.getHasTotalIncomeMinorUnits()
        || !result.getHasTotalUpkeepMinorUnits()
        || !result.getHasNetMinorUnits()) {
      throw envelopeFailure("monthly report dividend payload is incomplete");
    }
    requireTypedSha256(result.getRuntimeStateHash(), "runtimeStateHash");
    long reportingDay = requireTypedNonNegative(result.getReportingDay(), "reportingDay");
    long period = requireTypedNonNegative(result.getPeriod(), "period");
    MonthlyReportDividendClaimV1.OutcomeV1 outcome =
        enumValue(
            MonthlyReportDividendClaimV1.OutcomeV1.class,
            requireTypedText(result.getOutcome(), "outcome"),
            "monthly report claim outcome");
    if (result.getWriteReport() != (outcome == MonthlyReportDividendClaimV1.OutcomeV1.APPLIED)) {
      throw envelopeFailure("monthly report writeReport disagrees with outcome");
    }
    String policyVersion =
        requireVisibleIdentifierValue(
            result.getPolicyVersion(), "policyVersion", 128, "monthly report claim policy");
    long monthlyYieldPpm = result.getMonthlyYieldPpm();
    if (monthlyYieldPpm <= 0L || monthlyYieldPpm > 1_000_000L) {
      throw envelopeFailure("monthly report yield ppm is out of bounds");
    }
    sxb.protocol.SxbDividendsMonthlyDividendReportLineViewV1T[] encodedLines = result.getLines();
    if (encodedLines == null) {
      throw envelopeFailure("monthly report claim lines are missing");
    }
    List<MonthlyReportDividendClaimV1.IncomeLineV1> lines =
        new ArrayList<MonthlyReportDividendClaimV1.IncomeLineV1>(encodedLines.length);
    String previousInstrumentId = null;
    for (sxb.protocol.SxbDividendsMonthlyDividendReportLineViewV1T line : encodedLines) {
      if (line == null) {
        throw envelopeFailure("monthly report claim line is null");
      }
      String instrumentId =
          requireVisibleIdentifierValue(
              line.getInstrumentId(), "instrumentId", 128, "monthly report claim line");
      if (previousInstrumentId != null && previousInstrumentId.compareTo(instrumentId) >= 0) {
        throw envelopeFailure("monthly report claim lines are not uniquely sorted");
      }
      previousInstrumentId = instrumentId;
      if (line.getSignedUnits() == 0L) {
        throw envelopeFailure("monthly report claim line signedUnits must be non-zero");
      }
      Price cleanMark = positivePrice(line.getCleanMarkRaw());
      Money amount =
          Money.ofMinorUnits(requireTypedPositive(line.getAmountMinorUnits(), "amountMinorUnits"));
      if (line.getPayable() != (line.getSignedUnits() < 0L)) {
        throw envelopeFailure("monthly report line direction disagrees with signedUnits");
      }
      lines.add(
          new MonthlyReportDividendClaimV1.IncomeLineV1(
              instrumentId, line.getSignedUnits(), cleanMark, amount, line.getPayable()));
    }
    Money totalIncome = Money.ofMinorUnits(result.getTotalIncomeMinorUnits());
    Money totalUpkeep = Money.ofMinorUnits(result.getTotalUpkeepMinorUnits());
    if (totalIncome.isNegative() || totalUpkeep.isNegative()) {
      throw envelopeFailure("monthly report claim totals must be non-negative");
    }
    Money net = Money.ofMinorUnits(result.getNetMinorUnits());
    try {
      if (net.minorUnits()
          != Math.subtractExact(totalIncome.minorUnits(), totalUpkeep.minorUnits())) {
        throw envelopeFailure("monthly report claim net differs from income minus upkeep");
      }
    } catch (ArithmeticException overflow) {
      throw envelopeFailure("monthly report claim totals overflow");
    }
    boolean changed = status == sxb.protocol.LiveStatus.DIVIDEND_COMMAND_APPLIED;
    ObservationV1 next = typedCore.observation();
    requireCatalogMutationObservation(before, next, changed, expectedSequence);
    observation = next;
    boolean expectsChange =
        outcome == MonthlyReportDividendClaimV1.OutcomeV1.APPLIED && !lines.isEmpty();
    if (changed != expectsChange) {
      throw envelopeFailure("monthly report mutation status disagrees with outcome");
    }
    optionalTypedDay(result.getHasServiceDay(), result.getServiceDay(), "serviceDay");
    return new MonthlyReportDividendClaimV1(
        reportingDay,
        period,
        outcome,
        result.getWriteReport(),
        policyVersion,
        monthlyYieldPpm,
        lines,
        totalIncome,
        totalUpkeep,
        net);
  }

  private DividendPaymentBatchV1 mapDividendPaymentBatch(
      sxb.protocol.ResponseEnvelopeV1T response, ObservationV1 before, long expectedSequence) {
    int status = response.getStatus();
    if (status != sxb.protocol.LiveStatus.DIVIDEND_COMMAND_APPLIED
        && status != sxb.protocol.LiveStatus.UNCHANGED) {
      throw envelopeFailure("dividend payment batch returned an unsupported status");
    }
    sxb.protocol.SxbOp042DividendCommandResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp042(response);
    String batchId =
        requireVisibleIdentifierValue(
            result.getBatchId(), "batchId", 160, "dividend payment batch");
    requireTypedSha256(result.getBatchHash(), "batchHash");
    String actionId =
        requireVisibleIdentifierValue(
            result.getActionId(), "actionId", 128, "dividend payment batch");
    sxb.protocol.SxbDividendsDividendPaymentItemViewV1T[] encodedItems = result.getItems();
    if (encodedItems == null) {
      throw envelopeFailure("dividend payment batch items are missing");
    }
    List<DividendPaymentItemViewV1> items =
        new ArrayList<DividendPaymentItemViewV1>(encodedItems.length);
    String previousClaimId = null;
    for (sxb.protocol.SxbDividendsDividendPaymentItemViewV1T encoded : encodedItems) {
      DividendPaymentItemViewV1 item = typedDividendPaymentItem(encoded);
      if (!actionId.equals(item.actionId())) {
        throw envelopeFailure("dividend payment item action differs from batch");
      }
      if (previousClaimId != null && previousClaimId.compareTo(item.claimId()) >= 0) {
        throw envelopeFailure("dividend payment batch items are not sorted");
      }
      previousClaimId = item.claimId();
      items.add(item);
    }
    boolean changed = status != sxb.protocol.LiveStatus.UNCHANGED;
    ObservationV1 next = typedCore.observation();
    requireCatalogMutationObservation(before, next, changed, expectedSequence);
    observation = next;
    return new DividendPaymentBatchV1(
        changed ? MutationStatusV1.APPLIED : MutationStatusV1.UNCHANGED,
        next,
        batchId,
        actionId,
        items,
        requireTypedSha256(result.getRuntimeStateHash(), "runtimeStateHash"),
        optionalTypedDay(result.getHasServiceDay(), result.getServiceDay(), "serviceDay"));
  }

  private DividendPaymentSettlementV1 mapDividendPaymentSettlement(
      sxb.protocol.ResponseEnvelopeV1T response, ObservationV1 before, long expectedSequence) {
    if (response.getStatus() != sxb.protocol.LiveStatus.DIVIDEND_PAYMENT_SETTLED) {
      throw envelopeFailure("dividend settlement returned an unsupported status");
    }
    sxb.protocol.SxbOp042DividendCommandResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp042(response);
    DividendLedgerStatusV1 ledgerStatus =
        enumValue(
            DividendLedgerStatusV1.class,
            requireTypedText(result.getLedgerStatus(), "ledgerStatus"),
            "dividend ledger status");
    boolean changed = ledgerStatus == DividendLedgerStatusV1.COMMITTED;
    ObservationV1 next = typedCore.observation();
    requireCatalogMutationObservation(before, next, changed, expectedSequence);
    observation = next;
    if (!result.getHasPaymentAmountMinorUnits()) {
      throw envelopeFailure("dividend settlement payment amount is missing");
    }
    return new DividendPaymentSettlementV1(
        next,
        ledgerStatus,
        requireVisibleIdentifierValue(result.getClaimId(), "claimId", 160, "dividend settlement"),
        requireTypedPositive(result.getPaymentAmountMinorUnits(), "paymentAmountMinorUnits"),
        requireTypedSha256(result.getRuntimeStateHash(), "runtimeStateHash"),
        optionalTypedDay(result.getHasServiceDay(), result.getServiceDay(), "serviceDay"));
  }

  private static DividendPaymentItemViewV1 typedDividendPaymentItem(
      sxb.protocol.SxbDividendsDividendPaymentItemViewV1T value) {
    if (value == null) {
      throw envelopeFailure("dividend payment item is null");
    }
    requireTypedSha256(value.getClaimHash(), "claimHash");
    String claimId =
        requireVisibleIdentifierValue(value.getClaimId(), "claimId", 160, "dividend payment item");
    String ledgerSource =
        requireVisibleIdentifierValue(
            value.getLedgerSource(), "ledgerSource", 256, "dividend payment item");
    if (!("sector_bourse.dividend-payment/" + claimId).equals(ledgerSource)) {
      throw envelopeFailure("dividend payment item ledgerSource is invalid");
    }
    return new DividendPaymentItemViewV1(
        claimId,
        requireVisibleIdentifierValue(
            value.getActionId(), "actionId", 128, "dividend payment item"),
        requireVisibleIdentifierValue(
            value.getAccountId(), "accountId", 160, "dividend payment item"),
        requireVisibleIdentifierValue(
            value.getInstrumentId(), "instrumentId", 128, "dividend payment item"),
        enumValue(
            DividendDirectionV1.class,
            requireTypedText(value.getDirection(), "direction"),
            "dividend payment item direction"),
        requireTypedPositive(value.getClaimAmountMinorUnits(), "claimAmountMinorUnits"),
        requireTypedNonNegative(value.getCumulativePaidMinorUnits(), "cumulativePaidMinorUnits"),
        requireTypedPositive(value.getRemainingAmountMinorUnits(), "remainingAmountMinorUnits"));
  }

  private DividendViewV1 mapDividendView(
      ObservationV1 observationValue,
      sxb.protocol.SxbOp044ReadDividendViewResultV1T result,
      String requestedScenario) {
    String runtimeStateHash = requireTypedSha256(result.getRuntimeStateHash(), "runtimeStateHash");
    long serviceDay = requireTypedNonNegative(result.getServiceDay(), "serviceDay");
    String activeScenario = result.getActiveScenario();
    if (activeScenario != null && activeScenario.trim().isEmpty()) {
      throw envelopeFailure("dividend activeScenario is blank");
    }
    if ((requestedScenario == null) != (activeScenario == null)
        || (requestedScenario != null && !requestedScenario.equals(activeScenario))) {
      throw envelopeFailure("dividend activeScenario differs from request");
    }
    sxb.protocol.SxbDividendsDividendActionViewV1T[] encodedActions = result.getActions();
    sxb.protocol.SxbDividendsDividendClaimViewV1T[] encodedClaims = result.getClaims();
    sxb.protocol.SxbDividendsDividendPaymentReceiptViewV1T[] encodedReceipts =
        result.getPaymentReceipts();
    sxb.protocol.SxbDividendsDividendPaymentItemViewV1T[] encodedItems = result.getPaymentItems();
    if (encodedActions == null
        || encodedClaims == null
        || encodedReceipts == null
        || encodedItems == null) {
      throw envelopeFailure("dividend view payload is incomplete");
    }
    TreeMap<String, DividendActionViewV1> actions = new TreeMap<String, DividendActionViewV1>();
    for (sxb.protocol.SxbDividendsDividendActionViewV1T value : encodedActions) {
      if (value == null) {
        throw envelopeFailure("dividend action is null");
      }
      String actionId =
          requireVisibleIdentifierValue(value.getActionId(), "actionId", 128, "dividend action");
      String companyId =
          requireVisibleIdentifierValue(value.getCompanyId(), "companyId", 128, "dividend action");
      String instrumentId =
          requireVisibleIdentifierValue(
              value.getInstrumentId(), "instrumentId", 128, "dividend action");
      long announceDay = requireTypedNonNegative(value.getAnnounceDay(), "announceDay");
      long recordDay = requireTypedNonNegative(value.getRecordDay(), "recordDay");
      long exDay = requireTypedNonNegative(value.getExDay(), "exDay");
      long payDay = requireTypedNonNegative(value.getPayDay(), "payDay");
      if (announceDay > recordDay || recordDay >= exDay || exDay > payDay) {
        throw envelopeFailure("dividend action day ordering is invalid");
      }
      requireTypedSha256(value.getActionHash(), "actionHash");
      DividendActionViewV1 action =
          new DividendActionViewV1(
              actionId,
              companyId,
              instrumentId,
              announceDay,
              recordDay,
              exDay,
              payDay,
              requireTypedPositive(value.getAmountPerShareMinorUnits(), "amountPerShareMinorUnits"),
              enumValue(
                  DividendActionStatusV1.class,
                  requireTypedText(value.getStatus(), "status"),
                  "dividend action status"));
      if (actions.put(action.actionId(), action) != null) {
        throw envelopeFailure("dividend action identities are duplicated");
      }
    }
    TreeMap<String, DividendClaimViewV1> claims = new TreeMap<String, DividendClaimViewV1>();
    for (sxb.protocol.SxbDividendsDividendClaimViewV1T value : encodedClaims) {
      if (value == null) {
        throw envelopeFailure("dividend claim is null");
      }
      requireTypedSha256(value.getClaimHash(), "claimHash");
      DividendClaimViewV1 claim =
          new DividendClaimViewV1(
              requireVisibleIdentifierValue(value.getClaimId(), "claimId", 160, "dividend claim"),
              requireVisibleIdentifierValue(value.getActionId(), "actionId", 128, "dividend claim"),
              requireVisibleIdentifierValue(
                  value.getAccountId(), "accountId", 160, "dividend claim"),
              requireVisibleIdentifierValue(
                  value.getInstrumentId(), "instrumentId", 128, "dividend claim"),
              requireTypedPositive(value.getQuantityUnits(), "quantityUnits"),
              enumValue(
                  DividendDirectionV1.class,
                  requireTypedText(value.getDirection(), "direction"),
                  "dividend direction"),
              requireTypedPositive(value.getAmountMinorUnits(), "amountMinorUnits"),
              requireTypedNonNegative(value.getRecordDay(), "recordDay"));
      if (claims.put(claim.claimId(), claim) != null) {
        throw envelopeFailure("dividend claim identities are duplicated");
      }
      DividendActionViewV1 action = actions.get(claim.actionId());
      if (action == null || !action.instrumentId().equals(claim.instrumentId())) {
        throw envelopeFailure("dividend claim does not close with its action");
      }
    }
    TreeMap<String, DividendPaymentReceiptViewV1> receipts =
        new TreeMap<String, DividendPaymentReceiptViewV1>();
    for (sxb.protocol.SxbDividendsDividendPaymentReceiptViewV1T value : encodedReceipts) {
      if (value == null) {
        throw envelopeFailure("dividend payment receipt is null");
      }
      requireTypedSha256(value.getReceiptHash(), "receiptHash");
      String ledgerTransactionId = value.getLedgerTransactionId();
      if (ledgerTransactionId != null
          && (ledgerTransactionId.trim().isEmpty() || ledgerTransactionId.length() > 160)) {
        throw envelopeFailure("dividend ledgerTransactionId is invalid");
      }
      DividendPaymentReceiptViewV1 receipt =
          new DividendPaymentReceiptViewV1(
              requireVisibleIdentifierValue(
                  value.getClaimId(), "claimId", 160, "dividend payment receipt"),
              requireVisibleIdentifierValue(
                  value.getActionId(), "actionId", 128, "dividend payment receipt"),
              ledgerTransactionId,
              enumValue(
                  DividendPaymentStatusV1.class,
                  requireTypedText(value.getStatus(), "status"),
                  "dividend payment status"),
              requireTypedNonNegative(
                  value.getPreviousCumulativePaidMinorUnits(), "previousCumulativePaidMinorUnits"),
              requireTypedNonNegative(
                  value.getPaymentAmountMinorUnits(), "paymentAmountMinorUnits"),
              requireTypedNonNegative(
                  value.getCumulativePaidMinorUnits(), "cumulativePaidMinorUnits"),
              requireTypedNonNegative(
                  value.getRemainingAmountMinorUnits(), "remainingAmountMinorUnits"),
              requireTypedNonNegative(value.getObservedDay(), "observedDay"));
      if (receipts.put(receipt.claimId(), receipt) != null) {
        throw envelopeFailure("dividend payment receipt identities are duplicated");
      }
      DividendClaimViewV1 claim = claims.get(receipt.claimId());
      if (claim == null || !claim.actionId().equals(receipt.actionId())) {
        throw envelopeFailure("dividend receipt does not close with its claim");
      }
      receipt.requireClosedFor(claim);
      if (receipt.observedDay() > serviceDay) {
        throw envelopeFailure("dividend receipt observedDay is in the future");
      }
    }
    TreeMap<String, DividendPaymentItemViewV1> items =
        new TreeMap<String, DividendPaymentItemViewV1>();
    String previousItemKey = null;
    for (sxb.protocol.SxbDividendsDividendPaymentItemViewV1T value : encodedItems) {
      DividendPaymentItemViewV1 item = typedDividendPaymentItem(value);
      String itemKey = item.actionId() + "\u0000" + item.claimId();
      if (previousItemKey != null && previousItemKey.compareTo(itemKey) >= 0) {
        throw envelopeFailure("dividend payment items are not sorted");
      }
      previousItemKey = itemKey;
      if (items.put(item.claimId(), item) != null) {
        throw envelopeFailure("dividend payment item identities are duplicated");
      }
      DividendClaimViewV1 claim = claims.get(item.claimId());
      DividendPaymentReceiptViewV1 receipt = receipts.get(item.claimId());
      if (claim == null) {
        throw envelopeFailure("dividend payment item has no claim");
      }
      item.requireClosedFor(claim, receipt);
    }
    return new DividendViewV1(
        observationValue,
        runtimeStateHash,
        serviceDay,
        activeScenario,
        new ArrayList<DividendActionViewV1>(actions.values()),
        new ArrayList<DividendClaimViewV1>(claims.values()),
        new ArrayList<DividendPaymentReceiptViewV1>(receipts.values()),
        new ArrayList<DividendPaymentItemViewV1>(items.values()));
  }

  private static sxb.protocol.SxbDividendPositionSnapshotV1T dividendPositionSnapshot(
      DividendPositionSnapshotV1 positions) {
    TreeMap<String, Map<String, Long>> accounts = new TreeMap<String, Map<String, Long>>();
    for (Map.Entry<String, Map<String, Long>> account : positions.positions().entrySet()) {
      accounts.put(
          Objects.requireNonNull(account.getKey(), "accountId"),
          new TreeMap<String, Long>(Objects.requireNonNull(account.getValue(), "positions")));
    }
    sxb.protocol.SxbDividendPositionAccountV1T[] accountValues =
        new sxb.protocol.SxbDividendPositionAccountV1T[accounts.size()];
    int accountIndex = 0;
    for (Map.Entry<String, Map<String, Long>> account : accounts.entrySet()) {
      sxb.protocol.SxbDividendPositionInstrumentV1T[] instrumentValues =
          new sxb.protocol.SxbDividendPositionInstrumentV1T[account.getValue().size()];
      int instrumentIndex = 0;
      for (Map.Entry<String, Long> instrument : account.getValue().entrySet()) {
        sxb.protocol.SxbDividendPositionInstrumentV1T target =
            new sxb.protocol.SxbDividendPositionInstrumentV1T();
        target.setInstrumentId(
            requireVisibleIdentifierValue(
                instrument.getKey(), "instrumentId", 128, "dividend position snapshot"));
        target.setUnits(Objects.requireNonNull(instrument.getValue(), "units").longValue());
        instrumentValues[instrumentIndex++] = target;
      }
      sxb.protocol.SxbDividendPositionAccountV1T target =
          new sxb.protocol.SxbDividendPositionAccountV1T();
      target.setAccountId(
          requireVisibleIdentifierValue(
              account.getKey(), "accountId", 160, "dividend position snapshot"));
      target.setPositions(instrumentValues);
      accountValues[accountIndex++] = target;
    }
    sxb.protocol.SxbDividendPositionSnapshotV1T result =
        new sxb.protocol.SxbDividendPositionSnapshotV1T();
    result.setAccounts(accountValues);
    return result;
  }

  private static OptionalLong optionalTypedDay(boolean present, long value, String label) {
    return present ? OptionalLong.of(requireTypedNonNegative(value, label)) : OptionalLong.empty();
  }

  private static long requireTypedPositive(long value, String label) {
    if (value <= 0L) {
      throw envelopeFailure(label + " must be positive");
    }
    return value;
  }

  private static List<String> typedStringList(String[] values, String label, int maximumLength) {
    if (values == null) {
      throw envelopeFailure(label + " is missing");
    }
    List<String> output = new ArrayList<String>(values.length);
    for (String value : values) {
      output.add(requireVisibleIdentifierValue(value, label + " element", maximumLength, label));
    }
    return Collections.unmodifiableList(output);
  }

  private void requireCommodityMarketReference(CommodityMarketReferenceV1 market) {
    requireOwnerThread();
    requireOpen();
    CommodityMarketReferenceV1 reference = Objects.requireNonNull(market, "market");
    if (!observation.equals(reference.observation())) {
      throw stateFenceFailure("commodity market reference is stale");
    }
  }

  private static sxb.protocol.SxbCommoditiesCommodityKeyDtoV1T typedCommodityKey(
      String sourceModId, String commodityId) {
    sxb.protocol.SxbCommoditiesCommodityKeyDtoV1T key =
        new sxb.protocol.SxbCommoditiesCommodityKeyDtoV1T();
    key.setSourceModId(requireText(sourceModId, "sourceModId"));
    key.setCommodityId(requireText(commodityId, "commodityId"));
    return key;
  }

  private static CommodityCashContractViewV1 typedCommodityContract(
      sxb.protocol.SxbCommodityCashContractViewV1T value) {
    if (value == null || value.getCommodity() == null) {
      throw envelopeFailure("commodity cash contract is missing");
    }
    String contractInstrumentId =
        requireVisibleIdentifierValue(
            value.getContractInstrumentId(),
            "contractInstrumentId",
            160,
            "commodity cash contract");
    long lastTrade = requireTypedNonNegative(value.getLastTradeGameDay(), "lastTradeGameDay");
    long expiry = requireTypedNonNegative(value.getExpiryGameDay(), "expiryGameDay");
    if (expiry <= lastTrade) {
      throw envelopeFailure("commodity contract day ordering is invalid");
    }
    return new CommodityCashContractViewV1(
        requireVisibleIdentifierValue(
            value.getCommodity().getSourceModId(), "sourceModId", 128, "commodity cash contract"),
        requireVisibleIdentifierValue(
            value.getCommodity().getCommodityId(), "commodityId", 160, "commodity cash contract"),
        contractInstrumentId,
        lastTrade,
        expiry,
        Quantity.ofUnits(requireTypedPositive(value.getMultiplierUnits(), "multiplierUnits")));
  }

  private static CommodityTradePreviewV1 typedCommodityTradePreview(
      ObservationV1 observationValue,
      sxb.protocol.SxbCommodityTradePreviewResultV1T value,
      CommodityCashflowKindV1 expectedKind) {
    if (value == null || value.getSchemaVersion() != COMMODITY_ABI_SCHEMA_VERSION) {
      throw envelopeFailure("commodity preview schema is unsupported");
    }
    CommodityCashflowKindV1 kind =
        enumValue(
            CommodityCashflowKindV1.class,
            requireTypedText(value.getKind(), "kind"),
            "commodity preview kind");
    if (kind != expectedKind) {
      throw envelopeFailure("commodity preview kind differs from the operation");
    }
    CommodityPositionSideV1 side =
        enumValue(
            CommodityPositionSideV1.class,
            requireTypedText(value.getSide(), "side"),
            "commodity preview side");
    if (side != CommodityPositionSideV1.LONG) {
      throw envelopeFailure("commodity preview side must be LONG");
    }
    Quantity quantity =
        Quantity.ofUnits(requireTypedPositive(value.getQuantityUnits(), "quantityUnits"));
    Price price = positivePrice(value.getPriceRaw());
    Money notional =
        Money.ofMinorUnits(
            requireTypedNonNegative(value.getNotionalMinorUnits(), "notionalMinorUnits"));
    Money fee =
        Money.ofMinorUnits(requireTypedNonNegative(value.getFeeMinorUnits(), "feeMinorUnits"));
    Money marginDelta = Money.ofMinorUnits(value.getMarginDeltaMinorUnits());
    Money realizedPnl = Money.ofMinorUnits(value.getRealizedPnlMinorUnits());
    Money cashDelta = Money.ofMinorUnits(value.getCashDeltaMinorUnits());
    Money availableCash =
        Money.ofMinorUnits(
            requireTypedNonNegative(value.getAvailableCashMinorUnits(), "availableCashMinorUnits"));
    Money requiredCash =
        Money.ofMinorUnits(
            requireTypedNonNegative(value.getRequiredCashMinorUnits(), "requiredCashMinorUnits"));
    Money expectedRequired = commodityPreviewRequiredCash(marginDelta, cashDelta);
    if (!requiredCash.equals(expectedRequired)
        || value.getSufficientCash() != (availableCash.compareTo(requiredCash) >= 0)) {
      throw envelopeFailure("commodity preview cash requirement does not reconcile");
    }
    if (kind == CommodityCashflowKindV1.OPEN) {
      if (!marginDelta.equals(notional)
          || !cashDelta.equals(fee.negated())
          || !realizedPnl.isZero()) {
        throw envelopeFailure("commodity open preview economics do not reconcile");
      }
    } else if (!marginDelta.isNegative()) {
      throw envelopeFailure("commodity close preview must release margin");
    }
    return new CommodityTradePreviewV1(
        observationValue,
        kind,
        requireTypedText(value.getAccountId(), "accountId"),
        typedCommodityContract(value.getContract()),
        quantity,
        price,
        notional,
        fee,
        marginDelta,
        realizedPnl,
        cashDelta,
        availableCash,
        requiredCash,
        value.getSufficientCash());
  }

  private static CommodityTradeResultV1 typedCommodityTradeResult(
      ObservationV1 observationValue,
      sxb.protocol.SxbCommodityTradeResultV1T value,
      CommodityCashflowKindV1 expectedKind) {
    if (value == null || value.getSchemaVersion() != COMMODITY_ABI_SCHEMA_VERSION) {
      throw envelopeFailure("commodity trade result schema is unsupported");
    }
    MutationStatusV1 status =
        enumValue(
            MutationStatusV1.class,
            requireTypedText(value.getStatus(), "status"),
            "commodity trade status");
    CommodityCashflowKindV1 kind =
        enumValue(
            CommodityCashflowKindV1.class,
            requireTypedText(value.getKind(), "kind"),
            "commodity trade kind");
    if (kind != expectedKind) {
      throw envelopeFailure("commodity trade kind differs from the operation");
    }
    CommodityPositionSideV1 side =
        enumValue(
            CommodityPositionSideV1.class,
            requireTypedText(value.getSide(), "side"),
            "commodity trade side");
    if (side != CommodityPositionSideV1.LONG) {
      throw envelopeFailure("commodity trade side must be LONG");
    }
    return new CommodityTradeResultV1(
        observationValue,
        status,
        kind,
        requireTypedText(value.getAccountId(), "accountId"),
        typedCommodityContract(value.getContract()),
        Quantity.ofUnits(requireTypedPositive(value.getQuantityUnits(), "quantityUnits")),
        positivePrice(value.getPriceRaw()),
        Money.ofMinorUnits(
            requireTypedNonNegative(value.getNotionalMinorUnits(), "notionalMinorUnits")),
        Money.ofMinorUnits(requireTypedNonNegative(value.getFeeMinorUnits(), "feeMinorUnits")),
        Money.ofMinorUnits(value.getMarginDeltaMinorUnits()),
        Money.ofMinorUnits(value.getRealizedPnlMinorUnits()),
        Money.ofMinorUnits(value.getCashDeltaMinorUnits()));
  }

  private static CommodityFinalMarkV1 typedCommodityFinalMark(
      sxb.protocol.SxbCommodityFinalMarkV1T value) {
    if (value == null) {
      throw envelopeFailure("commodity final mark is missing");
    }
    return new CommodityFinalMarkV1(
        requireTypedNonNegative(value.getGameDay(), "finalMark.gameDay"),
        positivePrice(value.getPriceRaw()),
        requireTypedNonNegative(value.getCertifiedAtTick(), "finalMark.certifiedAtTick"));
  }

  private static CommodityExpirySettlementV1 typedCommodityExpirySettlement(
      sxb.protocol.SxbCommodityExpirySettlementV1T value) {
    if (value == null) {
      throw envelopeFailure("commodity expiry settlement is missing");
    }
    return new CommodityExpirySettlementV1(
        requireVisibleIdentifierValue(
            value.getAccountId(), "accountId", 160, "commodity expiry settlement"),
        typedCommodityContract(value.getContract()),
        requireTypedNonNegative(value.getGameDay(), "expiry gameDay"),
        Quantity.ofUnits(
            requireTypedNonNegative(value.getLongQuantityUnits(), "longQuantityUnits")),
        Quantity.ofUnits(
            requireTypedNonNegative(value.getShortQuantityUnits(), "shortQuantityUnits")),
        Money.ofMinorUnits(value.getCashDeltaMinorUnits()),
        Money.ofMinorUnits(
            requireTypedNonNegative(value.getMarginReleaseMinorUnits(), "marginReleaseMinorUnits")),
        Money.ofMinorUnits(value.getRealizedPnlMinorUnits()),
        typedCommodityFinalMark(value.getFinalMark()));
  }

  private static CommodityBookPositionV1 typedCommodityBookPosition(
      sxb.protocol.SxbCommodityBookPositionV1T value) {
    if (value == null) {
      throw envelopeFailure("commodity book position is missing");
    }
    CommodityBookPositionMarkV1 lastMark = null;
    if (value.getLastMark() != null) {
      lastMark =
          new CommodityBookPositionMarkV1(
              requireTypedNonNegative(value.getLastMark().getGameDay(), "lastMark.gameDay"),
              positivePrice(value.getLastMark().getPriceRaw()),
              Money.ofMinorUnits(value.getLastMark().getUnrealizedPnlMinorUnits()));
    }
    return new CommodityBookPositionV1(
        requireVisibleIdentifierValue(
            value.getAccountId(), "accountId", 160, "commodity book position"),
        typedCommodityContract(value.getContract()),
        enumValue(
            CommodityPositionSideV1.class,
            requireTypedText(value.getSide(), "side"),
            "commodity book position side"),
        Quantity.ofUnits(requireTypedPositive(value.getQuantityUnits(), "quantityUnits")),
        positivePrice(value.getEntryPriceRaw()),
        requireTypedNonNegative(value.getOpenedGameDay(), "openedGameDay"),
        Money.ofMinorUnits(
            requireTypedNonNegative(value.getInitialMarginMinorUnits(), "initialMarginMinorUnits")),
        Money.ofMinorUnits(
            requireTypedNonNegative(
                value.getMaintenanceMarginMinorUnits(), "maintenanceMarginMinorUnits")),
        lastMark);
  }

  private static CommodityBookViewV1 typedCommodityBook(
      ObservationV1 observationValue, sxb.protocol.SxbCommodityBookResultV1T result) {
    if (result == null || result.getSchemaVersion() != COMMODITY_ABI_SCHEMA_VERSION) {
      throw envelopeFailure("commodity book schema is unsupported");
    }
    sxb.protocol.SxbCommodityBookPositionV1T[] encodedPositions = result.getPositions();
    sxb.protocol.SxbCommodityExpirySettlementV1T[] encodedExpiries = result.getExpiries();
    sxb.protocol.SxbCommodityBookMarkV1T[] encodedMarks = result.getMarks();
    if (encodedPositions == null || encodedExpiries == null || encodedMarks == null) {
      throw envelopeFailure("commodity book collections are missing");
    }
    if (result.getPositionCount() != (long) encodedPositions.length
        || result.getExpiryCount() != (long) encodedExpiries.length) {
      throw envelopeFailure("commodity book collection counts are invalid");
    }
    List<CommodityBookPositionV1> positions =
        new ArrayList<CommodityBookPositionV1>(encodedPositions.length);
    TreeMap<String, CommodityBookPositionV1> positionKeys =
        new TreeMap<String, CommodityBookPositionV1>();
    for (sxb.protocol.SxbCommodityBookPositionV1T value : encodedPositions) {
      CommodityBookPositionV1 position = typedCommodityBookPosition(value);
      String key = position.accountId() + "\u0000" + position.contract().contractInstrumentId();
      if (positionKeys.put(key, position) != null) {
        throw envelopeFailure("commodity book position identities are duplicated");
      }
      positions.add(position);
    }
    List<CommodityExpirySettlementV1> expiries =
        new ArrayList<CommodityExpirySettlementV1>(encodedExpiries.length);
    String previousExpiryKey = null;
    for (sxb.protocol.SxbCommodityExpirySettlementV1T value : encodedExpiries) {
      CommodityExpirySettlementV1 settlement = typedCommodityExpirySettlement(value);
      String key = settlement.accountId() + "\u0000" + settlement.contract().contractInstrumentId();
      if (previousExpiryKey != null && previousExpiryKey.compareTo(key) >= 0) {
        throw envelopeFailure("commodity book expiries are not sorted");
      }
      previousExpiryKey = key;
      expiries.add(settlement);
    }
    List<CommodityBookMarkV1> marks = new ArrayList<CommodityBookMarkV1>(encodedMarks.length);
    String previousMarkContract = null;
    for (sxb.protocol.SxbCommodityBookMarkV1T value : encodedMarks) {
      if (value == null) {
        throw envelopeFailure("commodity book mark is missing");
      }
      String contractId =
          requireVisibleIdentifierValue(
              value.getContractInstrumentId(), "contractInstrumentId", 160, "commodity book mark");
      if (previousMarkContract != null && previousMarkContract.compareTo(contractId) >= 0) {
        throw envelopeFailure("commodity book marks are not sorted");
      }
      previousMarkContract = contractId;
      marks.add(
          new CommodityBookMarkV1(
              contractId,
              requireTypedNonNegative(value.getGameDay(), "book mark gameDay"),
              positivePrice(value.getPriceRaw())));
    }
    return new CommodityBookViewV1(observationValue, positions, expiries, marks);
  }

  private static void setCommodityPreviewFence(
      sxb.protocol.SxbOp045PreviewCommodityOrderRequestV1T request,
      CommodityMarketReferenceV1 market,
      ObservationV1 observationValue) {
    request.setSchemaVersion(COMMODITY_ABI_SCHEMA_VERSION);
    request.setExpectedGeneration(observationValue.generation.value());
    request.setExpectedSequence(observationValue.sequence);
    request.setExpectedDayId(observationValue.dayId);
    request.setExpectedTick(observationValue.tick);
    request.setExpectedCatalogStateHash(market.catalogStateHash());
    request.setExpectedQuoteStateHash(market.quoteStateHash());
  }

  private static Money commodityPreviewRequiredCash(Money marginDelta, Money cashDelta) {
    try {
      long netFreeCashChange = Math.subtractExact(cashDelta.minorUnits(), marginDelta.minorUnits());
      return Money.ofMinorUnits(netFreeCashChange < 0L ? Math.negateExact(netFreeCashChange) : 0L);
    } catch (ArithmeticException overflow) {
      throw formatFailure("commodity preview cash requirement overflows", overflow);
    }
  }

  private static void requireSortedUniqueText(
      List<String> values, String field, int maximumLength) {
    String previous = null;
    for (String value : values) {
      if (value == null
          || value.isEmpty()
          || value.length() > maximumLength
          || !value.matches("[\\x21-\\x7e]+")
          || (previous != null && previous.compareTo(value) >= 0)) {
        throw formatFailure(field + " must contain sorted unique visible identifiers");
      }
      previous = value;
    }
  }

  /**
   * 在当前 generation 和显式 sequence fence 下读取产品目录。
   *
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 目录存在时的强类型视图；不存在时为空
   */
  public Optional<ProductCatalogViewV1> readProductCatalog(long expectedSequence) {
    return readProductCatalog(observation.generation, expectedSequence);
  }

  /**
   * 在显式 generation/sequence fence 下读取产品目录。
   *
   * @param expectedGeneration 显式 generation fence
   * @param expectedSequence 显式 sequence fence
   * @return 目录存在时的强类型视图；不存在时为空
   */
  public Optional<ProductCatalogViewV1> readProductCatalog(
      GenerationId expectedGeneration, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(expectedGeneration, "expectedGeneration");
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = observation;
    sxb.protocol.SxbOp030ReadProductCatalogRequestV1T request =
        new sxb.protocol.SxbOp030ReadProductCatalogRequestV1T();
    request.setExpectedGeneration(expectedGeneration.value());
    request.setExpectedSequence(expectedSequence);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.READ_PRODUCT_CATALOG,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "product-catalog-read:" + expectedGeneration.value() + ":" + expectedSequence);
    sxb.protocol.SxbOp030ReadProductCatalogResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp030(response);
    requireTypedReadObservation(response, before, "product catalog read");
    if (response.getStatus() == sxb.protocol.LiveStatus.NO_PRODUCT_CATALOG) {
      return Optional.empty();
    }
    if (response.getStatus() != sxb.protocol.LiveStatus.PRODUCT_CATALOG) {
      throw envelopeFailure("product catalog read returned an unsupported status");
    }
    return Optional.of(
        new ProductCatalogViewV1(
            observation,
            wireBytes(result.getCatalogSnapshot(), "catalogSnapshot"),
            requireTypedSha256(result.getCatalogStateHash(), "catalogStateHash")));
  }

  /**
   * 对当前账户和标的执行一次全量 NPC 现金终止结算。
   *
   * <p>公司生命周期与终止计划仍由调用方在提交前完成校验；该命令负责 Rust 权威账户侧的最后一道
   * generation、day、tick、活动订单、持仓、费用、现金和账本闭包检查。相同终止命令与相同经济条款 会返回账本重放回执，不同条款复用同一幂等键会被拒绝。
   *
   * @param command 已冻结的终止结算命令
   * @param auditBatchIdentityHash Java termination-batch 合约派生的审计身份
   * @param referencePrice 已认证终止参考价
   * @param feeRate 比例终止费用率
   * @param fixedFee 固定终止费用
   * @param explicitHaircut 显式终止折价
   * @return 已应用或重放的强类型结算回执；ledgerTransaction 为 Rust typed 对象，金额为 minor units、数量为 units
   */
  public TerminationSettlementReceiptV1 settleTermination(
      TerminationSettlementCommandV1 command,
      String auditBatchIdentityHash,
      Price referencePrice,
      RatePpm feeRate,
      Money fixedFee,
      RateBps explicitHaircut) {
    return settleTermination(
        command,
        auditBatchIdentityHash,
        referencePrice,
        feeRate,
        fixedFee,
        explicitHaircut,
        currentSequence());
  }

  /**
   * 使用显式 sequence fence 执行终止结算。
   *
   * <p>首次执行仍要求 sequence 精确匹配。若同一账本交易已经提交，传入较旧的 sequence 只允许精确 重放并把客户端 observation
   * 受控追赶到原生当前值，不会再次修改账本或持仓。
   *
   * @param command 已冻结的终止结算命令
   * @param auditBatchIdentityHash Java termination-batch 合约派生的审计身份
   * @param referencePrice 已认证终止参考价
   * @param feeRate 比例终止费用率
   * @param fixedFee 固定终止费用
   * @param explicitHaircut 显式终止折价
   * @param expectedSequence 显式 sequence fence
   * @return 已应用或重放的强类型结算回执
   */
  public TerminationSettlementReceiptV1 settleTermination(
      TerminationSettlementCommandV1 command,
      String auditBatchIdentityHash,
      Price referencePrice,
      RatePpm feeRate,
      Money fixedFee,
      RateBps explicitHaircut,
      long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(command, "command");
    requireLowerHex64(auditBatchIdentityHash, "auditBatchIdentityHash");
    Objects.requireNonNull(referencePrice, "referencePrice");
    Objects.requireNonNull(feeRate, "feeRate");
    Objects.requireNonNull(fixedFee, "fixedFee");
    Objects.requireNonNull(explicitHaircut, "explicitHaircut");
    requireNonNegative(expectedSequence, "expectedSequence");
    sxb.protocol.SxbHandleTerminationSettlementCommandDtoV1T payload =
        new sxb.protocol.SxbHandleTerminationSettlementCommandDtoV1T();
    payload.setIdempotencyKey(command.idempotencyKey());
    payload.setAccountId(command.accountId());
    payload.setCompanyId(command.companyId());
    payload.setInstrumentId(command.instrumentId());
    payload.setPlanId(command.planId());
    payload.setQuoteId(command.quoteId());
    payload.setQuoteHash(command.quoteHash());
    payload.setExpectedCompanyStateHash(command.expectedCompanyStateHash());
    payload.setExpectedMarketEvidenceHash(command.expectedMarketEvidenceHash());
    payload.setExpectedGenerationId(command.expectedGenerationId().value());
    payload.setSettlementGameDay(command.settlementGameDay());
    payload.setStateGeneration(command.stateGeneration());
    payload.setReferencePriceRaw(referencePrice.raw());
    payload.setFeeRatePpm(feeRate.ppm());
    payload.setFixedFeeMinorUnits(fixedFee.minorUnits());
    payload.setExplicitHaircutMinorUnits(explicitHaircut.minorUnits());
    payload.setAuditBatchIdentityHash(auditBatchIdentityHash);
    sxb.protocol.SxbOp014SettleTerminationRequestV1T request =
        new sxb.protocol.SxbOp014SettleTerminationRequestV1T();
    request.setExpectedGeneration(observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    request.setCommand(payload);
    ObservationV1 before = observation;
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.SETTLE_TERMINATION,
            request,
            LiveRuntimeOperationContextV1.Origin.SETTLEMENT,
            "termination-settlement:" + command.idempotencyKey() + ":" + expectedSequence);
    int status = response.getStatus();
    if (status != sxb.protocol.LiveStatus.APPLIED && status != sxb.protocol.LiveStatus.REPLAYED) {
      throw envelopeFailure("settleTermination returned an unsupported status");
    }
    sxb.protocol.SxbOp014SettleTerminationResultV1T body =
        GeneratedLiveOperationBindingsV1.requireResultOp014(response);
    sxb.protocol.SxbTerminationSettlementResultV1T result = body == null ? null : body.getPayload();
    if (result == null) {
      throw envelopeFailure("termination settlement result payload is missing");
    }
    boolean applied = status == sxb.protocol.LiveStatus.APPLIED;
    boolean replayed = result.getReplayed();
    if (replayed != !applied || response.getObservation() == null) {
      throw envelopeFailure("termination settlement status and payload disagree");
    }
    ObservationV1 next = typedCore.observation();
    requireTerminationObservation(next, applied, expectedSequence);
    TerminationReceiptViewV1 parsed =
        typedTerminationReceiptView(result, next, command.accountId(), true);
    try {
      long expectedHaircut =
          terminationHaircut(parsed.grossNotional().minorUnits(), explicitHaircut.minorUnits());
      long expectedGross = Math.subtractExact(parsed.grossNotional().minorUnits(), expectedHaircut);
      long expectedFee = terminationFee(expectedGross, feeRate, fixedFee);
      long expectedNet = Math.subtractExact(expectedGross, expectedFee);
      if (!parsed.auditBatchIdentityHash().equals(auditBatchIdentityHash)
          || !parsed.referencePrice().equals(referencePrice)
          || parsed.explicitHaircut().minorUnits() != expectedHaircut
          || parsed.grossCashflow().minorUnits() != expectedGross
          || parsed.terminationFee().minorUnits() != expectedFee
          || parsed.netCashflow().minorUnits() != expectedNet
          || parsed.ledgerTransaction().tick() != command.stateGeneration()
          || !parsed.ledgerTransaction().idempotencyKey().equals(command.idempotencyKey())) {
        throw envelopeFailure("termination settlement result is inconsistent");
      }
    } catch (ArithmeticException overflow) {
      throw envelopeFailure("termination settlement result overflows", overflow);
    }
    observation = next;
    return new TerminationSettlementReceiptV1(
        applied ? MutationStatusV1.APPLIED : MutationStatusV1.REPLAYED,
        next,
        parsed.transactionId(),
        parsed.ledgerTransaction(),
        replayed,
        parsed.settledQuantity(),
        parsed.referencePrice(),
        parsed.grossNotional(),
        parsed.explicitHaircut(),
        parsed.grossCashflow(),
        parsed.carryingAmount(),
        parsed.terminationFee(),
        parsed.netCashflow(),
        parsed.cashIncrease(),
        parsed.cashDecrease(),
        parsed.debtIncrease(),
        parsed.realizedPnl(),
        Long.valueOf(parsed.beforePositionVersion()),
        parsed.beforePositionHash(),
        Long.valueOf(parsed.afterPositionVersion()),
        parsed.afterPositionHash());
  }

  /**
   * 按幂等键读取持久化终止回执，不推进 handle sequence。
   *
   * @param accountId 所属账户
   * @param idempotencyKey 原终止命令幂等键
   * @return 回执视图；不存在时为空
   */
  public Optional<TerminationReceiptViewV1> terminationReceiptByIdempotencyKey(
      String accountId, String idempotencyKey) {
    return terminationReceiptByIdempotencyKey(accountId, idempotencyKey, currentSequence());
  }

  /**
   * 使用显式 sequence fence 按幂等键读取持久化终止回执。
   *
   * @param accountId 所属账户
   * @param idempotencyKey 原终止命令幂等键
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 回执视图；不存在时为空
   */
  public Optional<TerminationReceiptViewV1> terminationReceiptByIdempotencyKey(
      String accountId, String idempotencyKey, long expectedSequence) {
    return readTerminationReceipt(
        accountId, requireText(idempotencyKey, "idempotencyKey"), null, expectedSequence);
  }

  /**
   * 按交易身份读取持久化终止回执，不推进 handle sequence。
   *
   * @param accountId 所属账户
   * @param transactionId 终止账本交易身份
   * @return 回执视图；不存在时为空
   */
  public Optional<TerminationReceiptViewV1> terminationReceiptByTransactionId(
      String accountId, String transactionId) {
    return terminationReceiptByTransactionId(accountId, transactionId, currentSequence());
  }

  /**
   * 使用显式 sequence fence 按交易身份读取持久化终止回执。
   *
   * @param accountId 所属账户
   * @param transactionId 终止账本交易身份
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 回执视图；不存在时为空
   */
  public Optional<TerminationReceiptViewV1> terminationReceiptByTransactionId(
      String accountId, String transactionId, long expectedSequence) {
    return readTerminationReceipt(
        accountId, null, requireText(transactionId, "transactionId"), expectedSequence);
  }

  private Optional<TerminationReceiptViewV1> readTerminationReceipt(
      String accountId, String idempotencyKey, String transactionId, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    String requiredAccountId = requireText(accountId, "accountId");
    requireNonNegative(expectedSequence, "expectedSequence");
    sxb.protocol.SxbOp015ReadTerminationReceiptRequestV1T request =
        new sxb.protocol.SxbOp015ReadTerminationReceiptRequestV1T();
    request.setExpectedGeneration(observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    request.setAccountId(requiredAccountId);
    request.setIdempotencyKey(idempotencyKey);
    request.setTransactionId(transactionId);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.READ_TERMINATION_RECEIPT,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "termination-receipt:"
                + requiredAccountId
                + ":"
                + expectedSequence
                + ":"
                + Objects.toString(idempotencyKey, "")
                + ":"
                + Objects.toString(transactionId, ""));
    if (response.getObservation() == null) {
      throw envelopeFailure("termination receipt response observation is missing");
    }
    ObservationV1 next = typedCore.observation();
    requireTerminationObservation(next, false, expectedSequence);
    int status = response.getStatus();
    if (status != sxb.protocol.LiveStatus.NOT_FOUND
        && status != sxb.protocol.LiveStatus.TERMINATION_RECEIPT) {
      throw envelopeFailure("readTerminationReceipt returned an unsupported status");
    }
    sxb.protocol.SxbOp015ReadTerminationReceiptResultV1T body =
        GeneratedLiveOperationBindingsV1.requireResultOp015(response);
    if (body == null) {
      throw envelopeFailure("termination receipt result table is missing");
    }
    observation = next;
    if (status == sxb.protocol.LiveStatus.NOT_FOUND) {
      if (body.getPayload() != null) {
        throw envelopeFailure("termination receipt NOT_FOUND response contains a payload");
      }
      return Optional.empty();
    }
    sxb.protocol.SxbTerminationSettlementResultV1T payload = body.getPayload();
    if (payload == null) {
      throw envelopeFailure("termination receipt payload is missing");
    }
    return Optional.of(typedTerminationReceiptView(payload, next, requiredAccountId, false));
  }

  private static void validateMarketAdvanceEndpoint(
      AdvanceMarketSessionResultV1.PositionV1 position, ObservationV1 observation, String label) {
    long expectedObservationTick =
        position.closed() ? Math.subtractExact(position.localTick(), 1L) : position.localTick();
    if (position.dayId() != observation.dayId()
        || position.ledgerTick() != observation.ledgerTick()
        || expectedObservationTick != observation.tick()) {
      throw envelopeFailure("market advance " + label + " position differs from observation");
    }
  }

  private static int compareAdvancePosition(
      AdvanceMarketSessionResultV1.PositionV1 left, AdvanceMarketSessionResultV1.PositionV1 right) {
    return compareAdvanceTuple(left.dayId(), left.localTick(), right.dayId(), right.localTick());
  }

  private static int compareAdvanceTuple(
      long leftDay, long leftTick, long rightDay, long rightTick) {
    int dayComparison = Long.compare(leftDay, rightDay);
    return dayComparison != 0 ? dayComparison : Long.compare(leftTick, rightTick);
  }

  /**
   * 在当前 observation 下读取一个账户视图。
   *
   * @param accountId 账户身份
   * @param instrumentId 可选工具过滤条件
   * @param orderId 可选订单过滤条件
   * @return 不可变强类型账户视图
   */
  public ReadViewResultV1 readView(String accountId, String instrumentId, String orderId) {
    return readView(observation.generation, currentSequence(), accountId, instrumentId, orderId);
  }

  /**
   * 在当前 generation 和显式 sequence 下读取一个账户视图。
   *
   * @param accountId 账户身份
   * @param instrumentId 可选工具过滤条件
   * @param orderId 可选订单过滤条件
   * @param expectedSequence 显式 sequence fence
   * @return 不可变强类型账户视图
   */
  public ReadViewResultV1 readView(
      String accountId, String instrumentId, String orderId, long expectedSequence) {
    return readView(observation.generation, expectedSequence, accountId, instrumentId, orderId);
  }

  /**
   * 读取一个账户视图，不修改 handle，也不缓存新的 observation。
   *
   * @param expectedGeneration 显式 generation fence
   * @param expectedSequence 显式 sequence fence
   * @param accountId 账户身份
   * @param instrumentId 可选工具过滤条件
   * @param orderId 可选订单过滤条件
   * @return 不可变强类型账户视图
   */
  public ReadViewResultV1 readView(
      GenerationId expectedGeneration,
      long expectedSequence,
      String accountId,
      String instrumentId,
      String orderId) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(expectedGeneration, "expectedGeneration");
    requireNonNegative(expectedSequence, "expectedSequence");
    requireText(accountId, "accountId");
    requireOptionalText(instrumentId, "instrumentId");
    requireOptionalText(orderId, "orderId");
    ObservationV1 before = observation;
    sxb.protocol.SxbOp009ReadViewRequestV1T request = new sxb.protocol.SxbOp009ReadViewRequestV1T();
    request.setExpectedGeneration(expectedGeneration.value());
    request.setExpectedSequence(expectedSequence);
    request.setAccountId(accountId);
    request.setInstrumentId(instrumentId);
    request.setOrderId(orderId);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.READ_VIEW,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "read-view:"
                + expectedGeneration.value()
                + ":"
                + expectedSequence
                + ":"
                + accountId
                + ":"
                + Objects.toString(instrumentId, "")
                + ":"
                + Objects.toString(orderId, ""));
    sxb.protocol.SxbOp009ReadViewResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp009(response);
    requireTypedReadObservation(response, before, "readView");
    return typedReadView(result, observation, accountId, instrumentId, orderId);
  }

  /**
   * 在当前 observation 下读取一个股票风险投影。
   *
   * @param accountId 账户身份
   * @param riskPolicyId 风险策略身份
   * @return 不可变强类型风险投影
   */
  public RiskReadResultV1 readRisk(String accountId, String riskPolicyId) {
    return readRisk(
        observation.generation, currentSequence(), accountId, riskPolicyId, false, null);
  }

  /**
   * 在当前 generation 和显式 sequence 下读取一个股票风险投影。
   *
   * @param accountId 账户身份
   * @param riskPolicyId 风险策略身份
   * @param expectedSequence 显式 sequence fence
   * @return 不可变强类型风险投影
   */
  public RiskReadResultV1 readRisk(String accountId, String riskPolicyId, long expectedSequence) {
    return readRisk(observation.generation, expectedSequence, accountId, riskPolicyId, false, null);
  }

  /** 在当前 observation 下读取风险结果和 Rust 风险账户投影。 */
  public RiskReadResultV1 readRiskWithAccountProjection(
      String accountId, String riskPolicyId, String borrowInstrumentId) {
    return readRisk(
        observation.generation,
        currentSequence(),
        accountId,
        riskPolicyId,
        true,
        borrowInstrumentId);
  }

  /**
   * 读取一个股票风险投影，不修改 handle，也不缓存新的 observation。
   *
   * @param expectedGeneration 显式 generation fence
   * @param expectedSequence 显式 sequence fence
   * @param accountId 账户身份
   * @param riskPolicyId 风险策略身份
   * @return 不可变强类型风险投影
   */
  public RiskReadResultV1 readRisk(
      GenerationId expectedGeneration,
      long expectedSequence,
      String accountId,
      String riskPolicyId) {
    return readRisk(expectedGeneration, expectedSequence, accountId, riskPolicyId, false, null);
  }

  private RiskReadResultV1 readRisk(
      GenerationId expectedGeneration,
      long expectedSequence,
      String accountId,
      String riskPolicyId,
      boolean includeRiskAccountProjection,
      String borrowInstrumentId) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(expectedGeneration, "expectedGeneration");
    requireNonNegative(expectedSequence, "expectedSequence");
    requireText(accountId, "accountId");
    requireText(riskPolicyId, "riskPolicyId");
    requireOptionalText(borrowInstrumentId, "borrowInstrumentId");
    ObservationV1 before = observation;
    sxb.protocol.SxbOp010ReadRiskRequestV1T request = new sxb.protocol.SxbOp010ReadRiskRequestV1T();
    request.setExpectedGeneration(expectedGeneration.value());
    request.setExpectedSequence(expectedSequence);
    request.setAccountId(accountId);
    request.setRiskPolicyId(riskPolicyId);
    request.setIncludeRiskAccountProjection(includeRiskAccountProjection);
    request.setBorrowInstrumentId(borrowInstrumentId);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.READ_RISK,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "read-risk:"
                + expectedGeneration.value()
                + ":"
                + expectedSequence
                + ":"
                + accountId
                + ":"
                + riskPolicyId
                + ":"
                + includeRiskAccountProjection
                + ":"
                + Objects.toString(borrowInstrumentId, ""));
    if (response.getStatus() != sxb.protocol.LiveStatus.RISK_AVAILABLE
        && response.getStatus() != sxb.protocol.LiveStatus.RISK_UNAVAILABLE) {
      throw envelopeFailure("readRisk returned an unsupported status");
    }
    sxb.protocol.SxbOp010ReadRiskResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp010(response);
    requireTypedReadObservation(response, before, "readRisk");
    return typedRiskRead(
        response.getStatus(),
        result,
        observation,
        accountId,
        riskPolicyId,
        includeRiskAccountProjection,
        borrowInstrumentId);
  }

  /** 在当前 observation 下读取 Rust 公司财务投影与估值缺口。 */
  public CompanyValuationReadViewV1 readCompanyValuation(CompanyValuationQueryV1 query) {
    return readCompanyValuation(observation.generation, currentSequence(), query);
  }

  /** 在显式 generation/sequence 栅栏下读取公司财务投影与估值缺口，不推进 handle。 */
  public CompanyValuationReadViewV1 readCompanyValuation(
      GenerationId expectedGeneration, long expectedSequence, CompanyValuationQueryV1 query) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(expectedGeneration, "expectedGeneration");
    requireNonNegative(expectedSequence, "expectedSequence");
    Objects.requireNonNull(query, "query");
    ObservationV1 before = observation;
    sxb.protocol.SxbOp057ReadCompanyValuationRequestV1T request =
        new sxb.protocol.SxbOp057ReadCompanyValuationRequestV1T();
    request.setExpectedGeneration(expectedGeneration.value());
    request.setExpectedSequence(expectedSequence);
    request.setInstrumentId(query.instrumentId());
    request.setRole(query.role().name());
    request.setIncome(typedValuationMetricRequest(query.income()));
    request.setUpkeep(typedValuationMetricRequest(query.upkeep()));
    request.setSharesOutstandingUnits(query.sharesOutstandingUnits());
    request.setMinimumMarketCapCredits(query.minimumMarketCapCredits());
    request.setMaximumMarketCapCredits(query.maximumMarketCapCredits());
    request.setTickSizeRaw(query.tickSize().raw());
    request.setCurrentPriceRaw(query.currentPrice().raw());
    sxb.protocol.SxbCompanyValuationDisruptionRequestV1T disruption =
        new sxb.protocol.SxbCompanyValuationDisruptionRequestV1T();
    CompanyValuationQueryV1.DisruptionV1 source = query.disruption();
    disruption.setFullyComplete(source.fullyComplete());
    setNullableLong(
        source.knownTotalExposureMinorUnits(),
        disruption::setHasKnownTotalExposureMinorUnits,
        disruption::setKnownTotalExposureMinorUnits);
    setNullableLong(
        source.knownCurrentRemainingLossMinorUnits(),
        disruption::setHasKnownCurrentRemainingLossMinorUnits,
        disruption::setKnownCurrentRemainingLossMinorUnits);
    setNullableLong(
        source.knownOneDayIncomeLossMinorUnits(),
        disruption::setHasKnownOneDayIncomeLossMinorUnits,
        disruption::setKnownOneDayIncomeLossMinorUnits);
    setNullableLong(
        source.knownSixtyDayIncomeLossMinorUnits(),
        disruption::setHasKnownSixtyDayIncomeLossMinorUnits,
        disruption::setKnownSixtyDayIncomeLossMinorUnits);
    setNullableLong(
        source.knownOneHundredTwentyDayIncomeLossMinorUnits(),
        disruption::setHasKnownOneHundredTwentyDayIncomeLossMinorUnits,
        disruption::setKnownOneHundredTwentyDayIncomeLossMinorUnits);
    setNullableLong(
        source.knownPermanentDamageMinorUnits(),
        disruption::setHasKnownPermanentDamageMinorUnits,
        disruption::setKnownPermanentDamageMinorUnits);
    setNullableLong(
        source.knownRestartCostMinorUnits(),
        disruption::setHasKnownRestartCostMinorUnits,
        disruption::setKnownRestartCostMinorUnits);
    request.setDisruption(disruption);
    request.setGameDay(query.gameDay());
    sxb.protocol.SxbCompanyValuationSignalRequestV1T[] signals =
        new sxb.protocol.SxbCompanyValuationSignalRequestV1T[query.signals().size()];
    for (int index = 0; index < signals.length; index++) {
      CompanyValuationQueryV1.SignalV1 signal = query.signals().get(index);
      sxb.protocol.SxbCompanyValuationSignalRequestV1T encoded =
          new sxb.protocol.SxbCompanyValuationSignalRequestV1T();
      encoded.setSourceId(signal.sourceId());
      encoded.setSourceDay(signal.sourceDay());
      encoded.setExpiresAfterDays(signal.expiresAfterDays());
      encoded.setPressureDeltaBpsRaw(signal.pressureDeltaBpsRaw());
      encoded.setSourceWeightPpm(signal.sourceWeightPpm());
      signals[index] = encoded;
    }
    request.setSignals(signals);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.READ_COMPANY_VALUATION,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "company-valuation:"
                + expectedGeneration.value()
                + ":"
                + expectedSequence
                + ":"
                + query.instrumentId()
                + ":"
                + query.gameDay());
    sxb.protocol.SxbOp057ReadCompanyValuationResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp057(response);
    requireTypedReadObservation(response, before, "company valuation");
    return typedCompanyValuation(result, query);
  }

  /**
   * 读取当前 observation 下的股票借券池。
   *
   * @param accountId 可选账户过滤，空值表示全部合同
   * @param instrumentId 可选标的过滤，空值表示全部池
   * @return 不可变借券池和合同视图
   */
  public List<StockBorrowPoolViewV1> readBorrowPools(String accountId, String instrumentId) {
    return readBorrowPools(observation.generation, currentSequence(), accountId, instrumentId);
  }

  /**
   * 在显式 sequence 下读取股票借券池。
   *
   * @param accountId 可选账户过滤
   * @param instrumentId 可选标的过滤
   * @param expectedSequence 显式 sequence fence
   * @return 不可变借券池和合同视图
   */
  public List<StockBorrowPoolViewV1> readBorrowPools(
      String accountId, String instrumentId, long expectedSequence) {
    return readBorrowPools(observation.generation, expectedSequence, accountId, instrumentId);
  }

  /**
   * 读取股票借券池，不推进 sequence，也不缓存新的 observation。
   *
   * @param expectedGeneration 显式 generation fence
   * @param expectedSequence 显式 sequence fence
   * @param accountId 可选账户过滤
   * @param instrumentId 可选标的过滤
   * @return 不可变借券池和合同视图
   */
  public List<StockBorrowPoolViewV1> readBorrowPools(
      GenerationId expectedGeneration,
      long expectedSequence,
      String accountId,
      String instrumentId) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(expectedGeneration, "expectedGeneration");
    requireNonNegative(expectedSequence, "expectedSequence");
    requireOptionalText(accountId, "accountId");
    requireOptionalText(instrumentId, "instrumentId");
    ObservationV1 before = observation;
    sxb.protocol.SxbOp020ReadBorrowPoolsRequestV1T request =
        new sxb.protocol.SxbOp020ReadBorrowPoolsRequestV1T();
    request.setExpectedGeneration(expectedGeneration.value());
    request.setExpectedSequence(expectedSequence);
    request.setAccountId(accountId);
    request.setInstrumentId(instrumentId);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.READ_BORROW_POOLS,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "borrow-pools:"
                + expectedGeneration.value()
                + ":"
                + expectedSequence
                + ":"
                + Objects.toString(accountId, "")
                + ":"
                + Objects.toString(instrumentId, ""));
    sxb.protocol.SxbOp020ReadBorrowPoolsResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp020(response);
    requireTypedReadObservation(response, before, "borrow-pools read");
    return Collections.unmodifiableList(
        new ArrayList<StockBorrowPoolViewV1>(
            typedBorrowPools(result.getPools(), accountId, instrumentId)));
  }

  /**
   * 在当前 observation 下读取一个完整账户快照。
   *
   * @param accountId 账户身份
   * @return 带 canonical 证据的完整账户视图
   */
  public CashTradingAccountReadViewV1 accountSnapshot(String accountId) {
    return accountSnapshot(
        accountId, Collections.<CashTradingAccountReadViewV1.LifecycleMarketContextV1>emptyList());
  }

  /** 在当前 observation 下读取账户快照并附带 Rust 生命周期终止就绪投影。 */
  public CashTradingAccountReadViewV1 accountSnapshot(
      String accountId,
      List<CashTradingAccountReadViewV1.LifecycleMarketContextV1> lifecycleMarkets) {
    return accountSnapshot(observation.generation, currentSequence(), accountId, lifecycleMarkets);
  }

  /**
   * 读取一个完整账户快照，不修改 handle。
   *
   * @param expectedGeneration 显式 generation fence
   * @param expectedSequence 显式 sequence fence
   * @param accountId 账户身份
   * @return 带 canonical 证据的完整账户视图
   */
  public CashTradingAccountReadViewV1 accountSnapshot(
      GenerationId expectedGeneration, long expectedSequence, String accountId) {
    return accountSnapshot(
        expectedGeneration,
        expectedSequence,
        accountId,
        Collections.<CashTradingAccountReadViewV1.LifecycleMarketContextV1>emptyList());
  }

  /** 在显式 generation/sequence 栅栏下读取账户快照和生命周期终止就绪投影。 */
  public CashTradingAccountReadViewV1 accountSnapshot(
      GenerationId expectedGeneration,
      long expectedSequence,
      String accountId,
      List<CashTradingAccountReadViewV1.LifecycleMarketContextV1> lifecycleMarkets) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(expectedGeneration, "expectedGeneration");
    requireNonNegative(expectedSequence, "expectedSequence");
    requireText(accountId, "accountId");
    Objects.requireNonNull(lifecycleMarkets, "lifecycleMarkets");
    ObservationV1 before = observation;
    sxb.protocol.SxbOp011AccountSnapshotRequestV1T request =
        new sxb.protocol.SxbOp011AccountSnapshotRequestV1T();
    request.setExpectedGeneration(expectedGeneration.value());
    request.setExpectedSequence(expectedSequence);
    request.setAccountId(accountId);
    sxb.protocol.SxbAccountSnapshotLifecycleMarketRequestV1T[] encodedLifecycle =
        new sxb.protocol.SxbAccountSnapshotLifecycleMarketRequestV1T[lifecycleMarkets.size()];
    for (int index = 0; index < encodedLifecycle.length; index++) {
      CashTradingAccountReadViewV1.LifecycleMarketContextV1 context =
          Objects.requireNonNull(lifecycleMarkets.get(index), "lifecycleMarket");
      sxb.protocol.SxbAccountSnapshotLifecycleMarketRequestV1T target =
          new sxb.protocol.SxbAccountSnapshotLifecycleMarketRequestV1T();
      target.setInstrumentId(context.instrumentId());
      target.setMarketStatus(context.marketStatus().name());
      target.setMarketAvailability(context.marketAvailability().name());
      target.setCompanyPresent(context.companyPresent());
      target.setCompanyLifecycle(
          context.companyLifecycle() == null ? null : context.companyLifecycle().name());
      target.setHasCompanyListed(context.companyListed() != null);
      if (context.companyListed() != null) {
        target.setCompanyListed(context.companyListed().booleanValue());
      }
      encodedLifecycle[index] = target;
    }
    request.setLifecycleMarkets(encodedLifecycle);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.ACCOUNT_SNAPSHOT,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "account-snapshot:"
                + expectedGeneration.value()
                + ":"
                + expectedSequence
                + ":"
                + accountId);
    sxb.protocol.SxbOp011AccountSnapshotResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp011(response);
    requireTypedReadObservation(response, before, "accountSnapshot");
    return typedAccountSnapshot(result, observation, accountId);
  }

  /**
   * 在当前 observation 下读取完整订单视图。
   *
   * @param accountId 账户身份
   * @param instrumentId 可选工具过滤条件
   * @param orderId 可选订单过滤条件
   * @param scope ALL、ACTIVE 或 TERMINAL
   * @return 带预占与事件历史的完整订单视图
   */
  public CashTradingOrderReadViewV1 orderSnapshot(
      String accountId, String instrumentId, String orderId, CashTradingOrderScopeV1 scope) {
    return orderSnapshot(
        observation.generation, currentSequence(), accountId, instrumentId, orderId, scope);
  }

  /**
   * 读取完整订单视图，不修改 handle。
   *
   * @param expectedGeneration 显式 generation fence
   * @param expectedSequence 显式 sequence fence
   * @param accountId 账户身份
   * @param instrumentId 可选工具过滤条件
   * @param orderId 可选订单过滤条件
   * @param scope ALL、ACTIVE 或 TERMINAL
   * @return 带预占与事件历史的完整订单视图
   */
  public CashTradingOrderReadViewV1 orderSnapshot(
      GenerationId expectedGeneration,
      long expectedSequence,
      String accountId,
      String instrumentId,
      String orderId,
      CashTradingOrderScopeV1 scope) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(expectedGeneration, "expectedGeneration");
    Objects.requireNonNull(scope, "scope");
    requireNonNegative(expectedSequence, "expectedSequence");
    requireText(accountId, "accountId");
    requireOptionalText(instrumentId, "instrumentId");
    requireOptionalText(orderId, "orderId");
    ObservationV1 before = observation;
    sxb.protocol.SxbOp012OrderSnapshotRequestV1T request =
        new sxb.protocol.SxbOp012OrderSnapshotRequestV1T();
    request.setExpectedGeneration(expectedGeneration.value());
    request.setExpectedSequence(expectedSequence);
    request.setAccountId(accountId);
    request.setInstrumentId(instrumentId);
    request.setOrderId(orderId);
    request.setScope(scope.name());
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.ORDER_SNAPSHOT,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "order-snapshot:"
                + expectedGeneration.value()
                + ":"
                + expectedSequence
                + ":"
                + accountId
                + ":"
                + Objects.toString(instrumentId, "")
                + ":"
                + Objects.toString(orderId, "")
                + ":"
                + scope.name());
    sxb.protocol.SxbOp012OrderSnapshotResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp012(response);
    requireTypedReadObservation(response, before, "orderSnapshot");
    return typedOrderSnapshot(result, observation, accountId, instrumentId, orderId, scope);
  }

  /**
   * 在单一 committed 市场 owner 上以生成 typed ABI117 DTO 原子推进会话。
   *
   * @param request 生成 typed 市场推进请求
   * @return 已校验的 APPLIED、REPLAYED 或 REJECTED 推进结果
   */
  public AdvanceMarketSessionResultV1 advanceMarketSession(
      sxb.protocol.SxbOp117AdvanceMarketSessionRequestV1T request) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(request, "request");
    if (request.getSchemaVersion() != 1L
        || request.getTarget() == null
        || !Objects.equals(request.getExpectedGeneration(), observation.generation.value())
        || request.getExpectedSequence() != observation.sequence) {
      throw stateFenceFailure("advanceMarketSession request fence is stale or malformed");
    }
    ObservationV1 beforeObservation = observation;
    String requestId = request.getRequestId();
    String logicalKey =
        requestId == null
            ? "market:"
                + beforeObservation.generation.value()
                + ":"
                + beforeObservation.sequence
                + ":"
                + request.getTarget().getDayId()
                + ":"
                + request.getTarget().getLocalTick()
            : "market-request:" + requestId;
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.ADVANCE_MARKET_SESSION,
            request,
            LiveRuntimeOperationContextV1.Origin.TICK,
            logicalKey);
    if (response.getObservation() == null) {
      throw envelopeFailure("market advance response observation is missing");
    }
    ObservationV1 nextObservation = typedCore.observation();
    requireHandleAndObservation(nextObservation);
    sxb.protocol.SxbOp117AdvanceMarketSessionResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp117(response);
    if (response.getStatus() == sxb.protocol.LiveStatus.REJECTED) {
      String rejectedRequestId = requireTypedText(result.getRequestId(), "requestId");
      String reasonCode = requireTypedText(result.getReasonCode(), "reasonCode");
      String diagnosticCode = requireTypedText(response.getDiagnosticCode(), "diagnosticCode");
      String diagnostic = requireTypedText(response.getDiagnostic(), "diagnostic");
      if (requestId != null && !requestId.equals(rejectedRequestId)) {
        throw envelopeFailure("market advance rejection requestId differs from request");
      }
      requireSameTypedObservation(beforeObservation, nextObservation, "market advance rejection");
      observation = nextObservation;
      return AdvanceMarketSessionResultV1.rejected(
          nextObservation, rejectedRequestId, reasonCode, diagnosticCode, diagnostic);
    }
    boolean applied;
    if (response.getStatus() == sxb.protocol.LiveStatus.APPLIED) {
      applied = true;
    } else if (response.getStatus() == sxb.protocol.LiveStatus.REPLAYED) {
      applied = false;
    } else {
      throw envelopeFailure("market advance status must be APPLIED, REPLAYED, or REJECTED");
    }
    String resultRequestId = requireTypedText(result.getRequestId(), "requestId");
    if (requestId != null && !requestId.equals(resultRequestId)) {
      throw envelopeFailure("market advance result requestId differs from request");
    }
    AdvanceMarketSessionResultV1.PositionV1 from =
        typedAdvancePosition(result.getFrom(), "market advance from");
    AdvanceMarketSessionResultV1.PositionV1 to =
        typedAdvancePosition(result.getTo(), "market advance to");
    if (applied) {
      validateMarketAdvanceEndpoint(from, beforeObservation, "from");
    }
    validateMarketAdvanceEndpoint(to, nextObservation, "to");
    int endpointComparison = compareAdvancePosition(to, from);
    if (endpointComparison < 0 || (applied && endpointComparison == 0)) {
      throw envelopeFailure("market advance endpoints are not monotonic");
    }
    sxb.protocol.SxbMarketAdvanceAdvanceMarketTickV1T[] tickValues = result.getTicks();
    if (tickValues == null) {
      throw envelopeFailure("market advance ticks are missing");
    }
    List<AdvanceMarketSessionResultV1.TickV1> ticks =
        new ArrayList<AdvanceMarketSessionResultV1.TickV1>(tickValues.length);
    long previousTickDay = -1L;
    long previousTickLocal = -1L;
    long previousTickLedger = -1L;
    for (sxb.protocol.SxbMarketAdvanceAdvanceMarketTickV1T value : tickValues) {
      if (value == null) {
        throw envelopeFailure("market advance tick is missing");
      }
      long dayId = requireTypedNonNegative(value.getDayId(), "dayId");
      long localTick = requireTypedNonNegative(value.getLocalTick(), "localTick");
      long ledgerTick = requireTypedNonNegative(value.getLedgerTick(), "ledgerTick");
      if (compareAdvanceTuple(dayId, localTick, previousTickDay, previousTickLocal) <= 0
          || ledgerTick < previousTickLedger) {
        throw envelopeFailure("market advance ticks are not strictly ordered");
      }
      List<String> fillIds = typedStringList(value.getFillIds(), "fillIds");
      List<String> expiredOrderIds = typedStringList(value.getExpiredOrderIds(), "expiredOrderIds");
      ticks.add(
          new AdvanceMarketSessionResultV1.TickV1(
              dayId, localTick, ledgerTick, fillIds, expiredOrderIds));
      previousTickDay = dayId;
      previousTickLocal = localTick;
      previousTickLedger = ledgerTick;
    }
    if (result.getClosedDays() == null) {
      throw envelopeFailure("market advance closedDays is missing");
    }
    List<Long> closedDays = new ArrayList<Long>(result.getClosedDays().length);
    long previousClosedDay = -1L;
    for (long value : result.getClosedDays()) {
      requireTypedNonNegative(value, "closedDay");
      if (value <= previousClosedDay) {
        throw envelopeFailure("market advance closedDays is not strictly ordered");
      }
      closedDays.add(Long.valueOf(value));
      previousClosedDay = value;
    }
    if (result.getOpenedDays() == null) {
      throw envelopeFailure("market advance openedDays is missing");
    }
    for (sxb.protocol.SxbMarketAdvanceAdvanceMarketOpenDayV1T value : result.getOpenedDays()) {
      if (value == null) {
        throw envelopeFailure("market advance opened day is missing");
      }
      requireTypedNonNegative(value.getDayId(), "opened dayId");
      requireTypedSha256(value.getFactsHash(), "factsHash");
      requireTypedSha256(value.getBundleHash(), "bundleHash");
    }
    if (result.getCompanyDays() == null) {
      throw envelopeFailure("market advance companyDays is missing");
    }
    for (sxb.protocol.SxbMarketAdvanceAdvanceMarketCompanyDayV1T value : result.getCompanyDays()) {
      if (value == null) {
        throw envelopeFailure("market advance company day is missing");
      }
      requireTypedNonNegative(value.getGameDay(), "company gameDay");
      String companyStatus = requireTypedText(value.getStatus(), "company status");
      if (!"APPLIED".equals(companyStatus) && !"REPLAYED".equals(companyStatus)) {
        throw envelopeFailure("market advance company day status is unsupported");
      }
      String lifecycleStatus = value.getLifecycleStatus();
      if (lifecycleStatus != null
          && !"APPLIED".equals(lifecycleStatus)
          && !"REPLAYED".equals(lifecycleStatus)) {
        throw envelopeFailure("market advance company lifecycle status is unsupported");
      }
      String shutdown = requireTypedText(value.getShutdownBaseline(), "shutdownBaseline");
      if (!"UNCHANGED".equals(shutdown)
          && !"APPLIED".equals(shutdown)
          && !"REPLAYED".equals(shutdown)) {
        throw envelopeFailure("market advance shutdown baseline is unsupported");
      }
      requireTypedSha256(value.getStateHash(), "stateHash");
    }
    sxb.protocol.SxbMarketAdvanceAdvanceMarketFundServiceV1T fund = result.getFundService();
    if (fund == null) {
      throw envelopeFailure("market advance fundService is missing");
    }
    if (fund.getHasBeforeTick() != fund.getHasBeforeDay()
        || fund.getHasAfterTick() != fund.getHasAfterDay()) {
      throw envelopeFailure("market advance fund service clock is not paired");
    }
    Long afterFundTick = fund.getHasAfterTick() ? Long.valueOf(fund.getAfterTick()) : null;
    Long afterFundDay = fund.getHasAfterDay() ? Long.valueOf(fund.getAfterDay()) : null;
    if ((afterFundTick != null && afterFundTick.longValue() < 0L)
        || (afterFundDay != null && afterFundDay.longValue() < 0L)) {
      throw envelopeFailure("market advance fund service clock is negative");
    }
    sxb.protocol.SxbMarketAdvanceAdvanceMarketDividendServiceV1T dividend =
        result.getDividendService();
    if (dividend == null) {
      throw envelopeFailure("market advance dividendService is missing");
    }
    Long afterDividendDay = dividend.getHasAfterDay() ? Long.valueOf(dividend.getAfterDay()) : null;
    if (afterDividendDay != null && afterDividendDay.longValue() < 0L) {
      throw envelopeFailure("market advance dividend service day is negative");
    }
    if (dividend.getHasBeforeDay()
        && afterDividendDay != null
        && afterDividendDay.longValue() < dividend.getBeforeDay()) {
      throw envelopeFailure("market advance dividend service day regressed");
    }
    if (applied) {
      requireMutationObservationBetween(beforeObservation, nextObservation, true, true);
    } else {
      requireMarketAdvanceReplayObservationBetween(beforeObservation, nextObservation);
    }
    observation = nextObservation;
    return new AdvanceMarketSessionResultV1(
        nextObservation,
        applied
            ? AdvanceMarketSessionResultV1.StatusV1.APPLIED
            : AdvanceMarketSessionResultV1.StatusV1.REPLAYED,
        resultRequestId,
        from,
        to,
        ticks,
        closedDays,
        afterFundTick,
        afterFundDay,
        afterDividendDay,
        null,
        null,
        null);
  }

  private static AdvanceMarketSessionResultV1.PositionV1 typedAdvancePosition(
      sxb.protocol.SxbMarketAdvanceAdvanceMarketPositionV1T source, String label) {
    if (source == null) {
      throw envelopeFailure(label + " is missing");
    }
    return new AdvanceMarketSessionResultV1.PositionV1(
        requireTypedNonNegative(source.getDayId(), label + " dayId"),
        requireTypedNonNegative(source.getLocalTick(), label + " localTick"),
        requireTypedNonNegative(source.getLedgerTick(), label + " ledgerTick"),
        source.getClosed());
  }

  private static void requireSameTypedObservation(
      ObservationV1 before, ObservationV1 after, String label) {
    if (before == null
        || after == null
        || before.sequence != after.sequence
        || !before.generation.equals(after.generation)
        || before.dayId != after.dayId
        || before.tick != after.tick
        || before.ledgerTick != after.ledgerTick
        || !before.stateHash.equals(after.stateHash)) {
      throw envelopeFailure(label + " changed committed observation");
    }
  }

  private void requireTypedReadObservation(
      sxb.protocol.ResponseEnvelopeV1T response, ObservationV1 before, String label) {
    if (response.getObservation() == null) {
      throw envelopeFailure(label + " response observation is missing");
    }
    ObservationV1 next = typedCore.observation();
    requireSameTypedObservation(before, next, label);
    observation = next;
  }

  private ObservationV1 typedMutationObservation(
      sxb.protocol.ResponseEnvelopeV1T response,
      ObservationV1 before,
      boolean applied,
      boolean allowClockAdvance,
      String label) {
    if (response.getObservation() == null) {
      throw envelopeFailure(label + " response observation is missing");
    }
    ObservationV1 next = typedCore.observation();
    requireMutationObservationBetween(before, next, applied, allowClockAdvance);
    return next;
  }

  private static void setNullableLong(
      OptionalLong value,
      java.util.function.Consumer<Boolean> hasSetter,
      java.util.function.LongConsumer valueSetter) {
    if (Objects.requireNonNull(value, "optionalLong").isPresent()) {
      hasSetter.accept(Boolean.TRUE);
      valueSetter.accept(value.getAsLong());
    }
  }

  private static int[] toUnsignedInts(byte[] source) {
    Objects.requireNonNull(source, "source");
    int[] output = new int[source.length];
    for (int index = 0; index < source.length; index++) {
      output[index] = source[index] & 0xff;
    }
    return output;
  }

  private ProductCatalogMutationResultV1 typedCatalogMutation(
      sxb.protocol.ResponseEnvelopeV1T response,
      sxb.protocol.SxbProductCatalogMutationResultV1T payload,
      ObservationV1 before,
      long expectedSequence,
      int appliedStatus,
      int unchangedStatus) {
    if (payload == null) {
      throw envelopeFailure("product catalog mutation payload is missing");
    }
    int status = response.getStatus();
    boolean changed;
    if (status == appliedStatus) {
      changed = true;
    } else if (status == unchangedStatus) {
      changed = false;
    } else {
      throw envelopeFailure("product catalog mutation returned an unsupported status");
    }
    if (payload.getChanged() != changed) {
      throw envelopeFailure("product catalog mutation changed flag differs from status");
    }
    if (response.getObservation() == null) {
      throw envelopeFailure("product catalog mutation observation is missing");
    }
    ObservationV1 next = typedCore.observation();
    requireCatalogMutationObservation(before, next, changed, expectedSequence);
    observation = next;
    return new ProductCatalogMutationResultV1(
        changed ? MutationStatusV1.APPLIED : MutationStatusV1.UNCHANGED,
        next,
        requireTypedSha256(payload.getCatalogStateHash(), "catalogStateHash"));
  }

  private ProductQuoteMutationResultV1 typedQuoteMutation(
      sxb.protocol.ResponseEnvelopeV1T response,
      sxb.protocol.SxbProductQuoteMutationResultV1T payload,
      ObservationV1 before,
      long expectedSequence,
      int appliedStatus,
      int unchangedStatus) {
    if (payload == null) {
      throw envelopeFailure("product quote mutation payload is missing");
    }
    int status = response.getStatus();
    boolean changed;
    if (status == appliedStatus) {
      changed = true;
    } else if (status == unchangedStatus) {
      changed = false;
    } else {
      throw envelopeFailure("product quote mutation returned an unsupported status");
    }
    if (payload.getChanged() != changed) {
      throw envelopeFailure("product quote mutation changed flag differs from status");
    }
    int changedCount = Math.toIntExact(payload.getChangedCount());
    int matchedCount = Math.toIntExact(payload.getMatchedCount());
    if (response.getObservation() == null) {
      throw envelopeFailure("product quote mutation observation is missing");
    }
    ObservationV1 next = typedCore.observation();
    requireCatalogMutationObservation(before, next, changed, expectedSequence);
    observation = next;
    return new ProductQuoteMutationResultV1(
        changed ? MutationStatusV1.APPLIED : MutationStatusV1.UNCHANGED,
        next,
        requireTypedSha256(payload.getQuoteStateHash(), "quoteStateHash"),
        changedCount,
        matchedCount,
        typedCommodityQuotes(payload.getQuotes(), "product quote mutation"));
  }

  private static List<CommodityQuoteViewV1> typedCommodityQuotes(
      sxb.protocol.SxbCommodityQuoteViewV1T[] values, String label) {
    if (values == null) {
      throw envelopeFailure(label + " quotes are missing");
    }
    List<CommodityQuoteViewV1> output = new ArrayList<CommodityQuoteViewV1>(values.length);
    String previousSource = null;
    String previousCommodity = null;
    for (sxb.protocol.SxbCommodityQuoteViewV1T value : values) {
      if (value == null || value.getCommodityKey() == null) {
        throw envelopeFailure(label + " quote is incomplete");
      }
      String source = requireTypedText(value.getCommodityKey().getSourceModId(), "sourceModId");
      String commodity = requireTypedText(value.getCommodityKey().getCommodityId(), "commodityId");
      int order =
          previousSource == null
              ? 1
              : previousSource.equals(source)
                  ? previousCommodity.compareTo(commodity)
                  : previousSource.compareTo(source);
      if (previousSource != null && order >= 0) {
        throw envelopeFailure(label + " quotes must be strictly sorted and unique");
      }
      previousSource = source;
      previousCommodity = commodity;
      long gameDay = requireTypedNonNegative(value.getGameDay(), "gameDay");
      long tick = requireTypedNonNegative(value.getTick(), "tick");
      Long bid = value.getHasBidRaw() ? Long.valueOf(value.getBidRaw()) : null;
      Long ask = value.getHasAskRaw() ? Long.valueOf(value.getAskRaw()) : null;
      if ((bid != null && bid.longValue() <= 0L) || (ask != null && ask.longValue() <= 0L)) {
        throw envelopeFailure(label + " quote bid/ask must be positive");
      }
      if (bid == null && ask == null) {
        throw envelopeFailure(label + " quote must carry bid or ask");
      }
      long expectedMid =
          bid != null && ask != null
              ? Math.floorDiv(Math.addExact(bid.longValue(), ask.longValue()) + 1L, 2L)
              : bid != null ? bid.longValue() : ask.longValue();
      if (value.getMidRaw() <= 0L || value.getMidRaw() != expectedMid) {
        throw envelopeFailure(label + " quote midpoint differs from bid/ask");
      }
      long marketCount = value.getMarketCount();
      if (marketCount <= 0L || marketCount > Integer.MAX_VALUE) {
        throw envelopeFailure(label + " quote market count is invalid");
      }
      output.add(
          new CommodityQuoteViewV1(
              source,
              commodity,
              gameDay,
              tick,
              bid,
              ask,
              value.getMidRaw(),
              requireTypedNonNegative(value.getSupplyUnits(), "supplyUnits"),
              requireTypedNonNegative(value.getDemandUnits(), "demandUnits"),
              (int) marketCount,
              requireTypedSha256(value.getSourceHash(), "sourceHash")));
    }
    return Collections.unmodifiableList(output);
  }

  private static List<CommodityDailyBarViewV1> typedCommodityDailyBars(
      sxb.protocol.SxbQuoteHistorySeriesV1T[] values, String label) {
    if (values == null) {
      throw envelopeFailure(label + " history is missing");
    }
    List<CommodityDailyBarViewV1> output = new ArrayList<CommodityDailyBarViewV1>();
    long previousDay = -1L;
    for (sxb.protocol.SxbQuoteHistorySeriesV1T series : values) {
      if (series == null || series.getBars() == null) {
        throw envelopeFailure(label + " history series is incomplete");
      }
      requireTypedText(series.getInstrumentId(), "history instrumentId");
      for (sxb.protocol.SxbQuoteDailyBarViewV1T value : series.getBars()) {
        if (value == null) {
          throw envelopeFailure(label + " daily bar is missing");
        }
        long day = requireTypedNonNegative(value.getGameDay(), "gameDay");
        if (previousDay >= 0L && day <= previousDay) {
          throw envelopeFailure(label + " daily bars must be strictly ordered");
        }
        previousDay = day;
        long open = value.getOpenRaw();
        long high = value.getHighRaw();
        long low = value.getLowRaw();
        long close = value.getCloseRaw();
        long firstTick = requireTypedNonNegative(value.getFirstTick(), "firstTick");
        long lastTick = requireTypedNonNegative(value.getLastTick(), "lastTick");
        long observationCount = value.getObservationCount();
        if (open <= 0L
            || high <= 0L
            || low <= 0L
            || close <= 0L
            || high < open
            || high < close
            || low > open
            || low > close
            || high < low
            || firstTick > lastTick
            || observationCount <= 0L
            || observationCount > Integer.MAX_VALUE) {
          throw envelopeFailure(label + " daily bar is inconsistent");
        }
        if (output.size() >= 8_192) {
          throw envelopeFailure(label + " daily bar count exceeds 8192");
        }
        output.add(
            new CommodityDailyBarViewV1(
                day, open, high, low, close, firstTick, lastTick, (int) observationCount));
      }
    }
    return Collections.unmodifiableList(output);
  }

  private static List<CommodityContractViewV1> typedCommodityContracts(
      sxb.protocol.SxbCommodityContractViewV1T[] values) {
    if (values == null) {
      throw envelopeFailure("commodity contracts are missing");
    }
    List<CommodityContractViewV1> output = new ArrayList<CommodityContractViewV1>(values.length);
    String previousSource = null;
    String previousCommodity = null;
    Set<String> seriesIds = new LinkedHashSet<String>();
    Set<String> instruments = new LinkedHashSet<String>();
    for (sxb.protocol.SxbCommodityContractViewV1T value : values) {
      if (value == null || value.getCommodityKey() == null) {
        throw envelopeFailure("commodity contract is incomplete");
      }
      String source = requireTypedText(value.getCommodityKey().getSourceModId(), "sourceModId");
      String commodity = requireTypedText(value.getCommodityKey().getCommodityId(), "commodityId");
      int order =
          previousSource == null
              ? 1
              : previousSource.equals(source)
                  ? previousCommodity.compareTo(commodity)
                  : previousSource.compareTo(source);
      if (previousSource != null && order >= 0) {
        throw envelopeFailure("commodity contracts must be sorted by unique commodity key");
      }
      previousSource = source;
      previousCommodity = commodity;
      String seriesId = requireTypedText(value.getSeriesId(), "seriesId");
      String instrumentId =
          requireTypedText(value.getContractInstrumentId(), "contractInstrumentId");
      if (!seriesIds.add(seriesId) || !instruments.add(instrumentId)) {
        throw envelopeFailure("commodity contracts contain duplicate identity");
      }
      long lastTrade = requireTypedNonNegative(value.getLastTradeGameDay(), "lastTradeGameDay");
      long expiry = requireTypedNonNegative(value.getExpiryGameDay(), "expiryGameDay");
      if (lastTrade >= expiry || value.getMultiplierUnits() <= 0L) {
        throw envelopeFailure("commodity contract dates or multiplier are invalid");
      }
      output.add(
          new CommodityContractViewV1(
              source,
              commodity,
              seriesId,
              instrumentId,
              lastTrade,
              expiry,
              Quantity.ofUnits(value.getMultiplierUnits()),
              requireTypedText(value.getMarginPolicyId(), "marginPolicyId")));
    }
    return Collections.unmodifiableList(output);
  }

  private static List<ProductIndexLevelViewV1> typedProductIndexLevels(
      sxb.protocol.SxbProductIndexLevelViewV1T[] values, String label) {
    if (values == null) {
      throw envelopeFailure(label + " indices are missing");
    }
    List<ProductIndexLevelViewV1> output = new ArrayList<ProductIndexLevelViewV1>(values.length);
    String previousId = null;
    for (sxb.protocol.SxbProductIndexLevelViewV1T value : values) {
      if (value == null) {
        throw envelopeFailure(label + " index level is missing");
      }
      String indexId = requireTypedText(value.getIndexId(), "indexId");
      if (previousId != null && previousId.compareTo(indexId) >= 0) {
        throw envelopeFailure(label + " indices must be sorted and unique");
      }
      previousId = indexId;
      String kind = requireTypedText(value.getKind(), "kind");
      String definitionHash = requireTypedSha256(value.getDefinitionHash(), "definitionHash");
      String status = requireTypedText(value.getStatus(), "status");
      Long level = value.getHasLevelRaw() ? Long.valueOf(value.getLevelRaw()) : null;
      List<String> missing = typedStringList(value.getMissingComponentIds(), "missingComponentIds");
      String previousMissing = null;
      for (String component : missing) {
        if (previousMissing != null && previousMissing.compareTo(component) >= 0) {
          throw envelopeFailure(label + " missing components must be sorted and unique");
        }
        previousMissing = component;
      }
      if ((status.equals("AVAILABLE")
              && (level == null || level.longValue() <= 0L || !missing.isEmpty()))
          || (status.equals("UNAVAILABLE") && (level != null || missing.isEmpty()))
          || (!status.equals("AVAILABLE") && !status.equals("UNAVAILABLE"))) {
        throw envelopeFailure(label + " index level/status is inconsistent");
      }
      output.add(
          new ProductIndexLevelViewV1(indexId, kind, definitionHash, status, level, missing));
    }
    return Collections.unmodifiableList(output);
  }

  private static void setNullableLong(
      OptionalLong value,
      java.util.function.Consumer<Boolean> hasSetter,
      java.util.function.Consumer<Boolean> nullSetter,
      java.util.function.LongConsumer valueSetter) {
    Objects.requireNonNull(value, "optionalLong");
    hasSetter.accept(Boolean.TRUE);
    nullSetter.accept(Boolean.valueOf(!value.isPresent()));
    if (value.isPresent()) {
      valueSetter.accept(value.getAsLong());
    }
  }

  private static List<String> typedStringList(String[] values, String label) {
    if (values == null) {
      throw envelopeFailure(label + " is missing");
    }
    List<String> output = new ArrayList<String>(values.length);
    for (String value : values) {
      output.add(requireTypedText(value, label));
    }
    return output;
  }

  private static long requireTypedNonNegative(long value, String label) {
    if (value < 0L) {
      throw envelopeFailure(label + " must be non-negative");
    }
    return value;
  }

  private static String requireTypedSha256(String value, String label) {
    String checked = requireTypedText(value, label);
    if (!checked.matches("[0-9a-f]{64}")) {
      throw envelopeFailure(label + " must be a lower-case SHA-256 digest");
    }
    return checked;
  }

  private static String requireTypedText(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw envelopeFailure(label + " is missing");
    }
    return value;
  }

  /**
   * 在同一 committed observation 下读取闭合宿主运行时快照。
   *
   * @param accountId 目标账户身份
   * @param riskPolicyId 风险策略身份
   * @return 只读市场、账户、订单、风险与公司投影
   */
  public HostRuntimeSnapshotResultV1 readHostRuntimeSnapshot(
      String accountId, String riskPolicyId) {
    requireOwnerThread();
    requireOpen();
    String requiredAccountId = requireText(accountId, "accountId");
    String requiredRiskPolicy = requireText(riskPolicyId, "riskPolicyId");
    sxb.protocol.SxbOp122ReadHostRuntimeSnapshotRequestV1T request =
        new sxb.protocol.SxbOp122ReadHostRuntimeSnapshotRequestV1T();
    request.setSchemaVersion(1L);
    request.setAccountId(requiredAccountId);
    request.setRiskPolicyId(requiredRiskPolicy);
    request.setExpectedGeneration(observation.generation.value());
    request.setExpectedSequence(observation.sequence);
    ObservationV1 before = observation;
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.READ_HOST_RUNTIME_SNAPSHOT,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "host-snapshot:" + requiredAccountId + ":" + requiredRiskPolicy);
    requireTypedReadObservation(response, before, "host runtime snapshot");
    if (response.getStatus() != sxb.protocol.LiveStatus.HOST_RUNTIME_SNAPSHOT) {
      throw envelopeFailure("host runtime snapshot returned an unsupported status");
    }
    return typedHostRuntimeSnapshotResult(
        GeneratedLiveOperationBindingsV1.requireResultOp122(response),
        observation,
        requiredAccountId,
        requiredRiskPolicy);
  }

  /**
   * 以 typed ABI122 读取当前 committed 宿主快照中的战役开局配置二进制快照。
   *
   * @param accountId 目标账户身份
   * @param riskPolicyId 风险策略身份
   * @return Rust 生成的版本化二进制配置快照
   */
  public byte[] readCampaignStartConfigurationSnapshot(String accountId, String riskPolicyId) {
    requireOwnerThread();
    requireOpen();
    String requiredAccountId = requireText(accountId, "accountId");
    String requiredRiskPolicy = requireText(riskPolicyId, "riskPolicyId");
    sxb.protocol.SxbOp122ReadHostRuntimeSnapshotRequestV1T request =
        new sxb.protocol.SxbOp122ReadHostRuntimeSnapshotRequestV1T();
    request.setSchemaVersion(1L);
    request.setAccountId(requiredAccountId);
    request.setRiskPolicyId(requiredRiskPolicy);
    request.setExpectedGeneration(observation.generation.value());
    request.setExpectedSequence(observation.sequence);
    ObservationV1 before = observation;
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.READ_HOST_RUNTIME_SNAPSHOT,
            request,
            LiveRuntimeOperationContextV1.Origin.LOAD,
            "host-snapshot:" + requiredAccountId + ":" + requiredRiskPolicy);
    sxb.protocol.SxbOp122ReadHostRuntimeSnapshotResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp122(response);
    requireTypedReadObservation(response, before, "host runtime snapshot");
    return wireBytes(
        result.getCampaignStartConfigurationSnapshot(), "campaignStartConfigurationSnapshot");
  }

  /**
   * 分页读取 Rust 已提交价格历史。
   *
   * @param instrumentId 标的身份
   * @param maximumSamples 单页样本数
   * @param beforeDayId 可选排他游标市场日
   * @param beforeTick 可选排他游标 tick
   * @return 单页价格样本
   */
  public HostRuntimePriceHistoryResultV1 readHostRuntimePriceHistory(
      String instrumentId, int maximumSamples, Long beforeDayId, Long beforeTick) {
    requireOwnerThread();
    requireOpen();
    String requiredInstrument = requireText(instrumentId, "instrumentId");
    if (maximumSamples <= 0
        || maximumSamples > TradingRuntimeSessionV1.MAX_PRICE_HISTORY_PAGE_SAMPLES) {
      throw new IllegalArgumentException("maximumSamples is outside the read page range");
    }
    if ((beforeDayId == null) != (beforeTick == null)) {
      throw new IllegalArgumentException("beforeDayId and beforeTick must be paired");
    }
    if (beforeDayId != null && (beforeDayId.longValue() < 0L || beforeTick.longValue() < 0L)) {
      throw new IllegalArgumentException("before cursor must be non-negative");
    }
    sxb.protocol.SxbOp124ReadHostRuntimePriceHistoryRequestV1T request =
        new sxb.protocol.SxbOp124ReadHostRuntimePriceHistoryRequestV1T();
    request.setSchemaVersion(1L);
    request.setExpectedGeneration(observation.generation.value());
    request.setExpectedSequence(observation.sequence);
    request.setInstrumentId(requiredInstrument);
    request.setMaximumSamples(maximumSamples);
    if (beforeDayId != null) {
      request.setHasBeforeDayId(true);
      request.setBeforeDayId(beforeDayId.longValue());
      request.setHasBeforeTick(true);
      request.setBeforeTick(beforeTick.longValue());
    }
    ObservationV1 before = observation;
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.READ_HOST_RUNTIME_PRICE_HISTORY,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "host-price-history:"
                + requiredInstrument
                + ":"
                + maximumSamples
                + ":"
                + Objects.toString(beforeDayId, "")
                + ":"
                + Objects.toString(beforeTick, ""));
    requireTypedReadObservation(response, before, "host runtime price history");
    if (response.getStatus() != sxb.protocol.LiveStatus.HOST_RUNTIME_PRICE_HISTORY) {
      throw envelopeFailure("host runtime price history returned an unsupported status");
    }
    sxb.protocol.SxbOp124ReadHostRuntimePriceHistoryResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp124(response);
    return typedHostRuntimePriceHistoryResult(
        result, observation, requiredInstrument, maximumSamples);
  }

  /**
   * 读取最新一页 Rust 已提交价格历史。
   *
   * @param instrumentId 标的身份
   * @param maximumSamples 单页样本数
   * @return 最新价格样本
   */
  public List<CommittedPriceSampleV1> readHostRuntimePriceHistory(
      String instrumentId, int maximumSamples) {
    return readHostRuntimePriceHistory(instrumentId, maximumSamples, null, null).samples();
  }

  /** 将生成 typed ABI132 公开事件事实写入 Rust committed 状态。 */
  public PublicEventRecordResultV1 recordPublicEvent(
      sxb.protocol.SxbOp132RecordPublicEventRequestV1T request) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(request, "request");
    if (request.getSchemaVersion() != 1L || request.getGameDay() < 0L) {
      throw formatFailure("public event record request version or gameDay is invalid");
    }
    ObservationV1 before = observation;
    String eventId = request.getEventId();
    String logicalKey =
        eventId == null || eventId.trim().isEmpty()
            ? "public-event:" + request.getGameDay()
            : "public-event:" + eventId;
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.RECORD_PUBLIC_EVENT,
            request,
            LiveRuntimeOperationContextV1.Origin.TICK,
            logicalKey);
    int status = response.getStatus();
    if (status != sxb.protocol.LiveStatus.PUBLIC_EVENT_RECORDED
        && status != sxb.protocol.LiveStatus.PUBLIC_EVENT_OBSERVED) {
      throw envelopeFailure("recordPublicEvent returned an unsupported status: " + status);
    }
    boolean recorded = status == sxb.protocol.LiveStatus.PUBLIC_EVENT_RECORDED;
    sxb.protocol.SxbOp132RecordPublicEventResultV1T body =
        GeneratedLiveOperationBindingsV1.requireResultOp132(response);
    ObservationV1 next =
        typedMutationObservation(response, before, recorded, false, "public event record");
    observation = next;
    return typedPublicEventRecordResult(body, next, recorded);
  }

  /**
   * 只读查询当前日与前一游戏日仍可参与市场信号的公开事件事实。
   *
   * @param currentDay 非负当前游戏日
   * @return 已校验的事件窗口；调用前后 observation 必须逐字段一致
   */
  public PublicEventsReadResultV1 readPendingPublicEvents(long currentDay) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(currentDay, "currentDay");
    sxb.protocol.SxbOp133ReadPendingPublicEventsRequestV1T request =
        new sxb.protocol.SxbOp133ReadPendingPublicEventsRequestV1T();
    request.setSchemaVersion(1L);
    request.setCurrentDay(currentDay);
    return readPendingPublicEvents(request);
  }

  /** 读取生成 typed ABI133 请求对应的公开事件窗口。 */
  public PublicEventsReadResultV1 readPendingPublicEvents(
      sxb.protocol.SxbOp133ReadPendingPublicEventsRequestV1T request) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(request, "request");
    if (request.getSchemaVersion() != 1L || request.getCurrentDay() < 0L) {
      throw formatFailure("public events read request version or currentDay is invalid");
    }
    ObservationV1 before = observation;
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.READ_PENDING_PUBLIC_EVENTS,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "public-events:" + request.getCurrentDay());
    requireTypedReadObservation(response, before, "public events read");
    if (response.getStatus() != sxb.protocol.LiveStatus.PUBLIC_EVENTS_READ) {
      throw envelopeFailure("public events read returned an unsupported status");
    }
    sxb.protocol.SxbOp133ReadPendingPublicEventsResultV1T body =
        GeneratedLiveOperationBindingsV1.requireResultOp133(response);
    return typedPublicEventsReadResult(body, observation, request.getCurrentDay());
  }

  /**
   * 以单条 ABI123 命令执行 NPC 终止并映射回既有结算结果 DTO。
   *
   * @param accountId 玩家账户身份
   * @param instrumentId 已退市待结算股票身份
   * @param idempotencyKey 稳定 UI 幂等键
   * @return 已应用、重放、延迟、拒绝、冲突或需要恢复的结算结果
   */
  public TerminationSettlementResultV1 executeNpcTermination(
      String accountId, String instrumentId, String idempotencyKey) {
    requireOwnerThread();
    requireOpen();
    String requiredAccount = requireText(accountId, "accountId");
    String requiredInstrument = requireText(instrumentId, "instrumentId");
    String requiredKey = requireText(idempotencyKey, "idempotencyKey");
    sxb.protocol.SxbOp123ExecuteNpcTerminationRequestV1T request =
        new sxb.protocol.SxbOp123ExecuteNpcTerminationRequestV1T();
    request.setSchemaVersion(1L);
    request.setExpectedGeneration(observation.generation.value());
    request.setExpectedSequence(observation.sequence);
    request.setAccountId(requiredAccount);
    request.setInstrumentId(requiredInstrument);
    request.setIdempotencyKey(requiredKey);
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.EXECUTE_NPC_TERMINATION,
            request,
            LiveRuntimeOperationContextV1.Origin.SETTLEMENT,
            "npc-termination:" + requiredAccount + ":" + requiredInstrument + ":" + requiredKey);
    int status = response.getStatus();
    if (status != sxb.protocol.LiveStatus.APPLIED
        && status != sxb.protocol.LiveStatus.REPLAYED
        && status != sxb.protocol.LiveStatus.DEFERRED
        && status != sxb.protocol.LiveStatus.REJECTED
        && status != sxb.protocol.LiveStatus.CONFLICT
        && status != sxb.protocol.LiveStatus.RECOVERY_REQUIRED) {
      throw envelopeFailure("executeNpcTermination returned an unsupported status");
    }
    if (status == sxb.protocol.LiveStatus.REJECTED
        && !"SXB-LIVE-COMMAND-REJECTED".equals(response.getDiagnosticCode())) {
      throw envelopeFailure("NPC termination rejection diagnosticCode is invalid");
    }
    if (response.getObservation() == null) {
      throw envelopeFailure("NPC termination response observation is missing");
    }
    ObservationV1 next = typedCore.observation();
    requireMutationObservation(next, status == sxb.protocol.LiveStatus.APPLIED, false);
    sxb.protocol.SxbOp123ExecuteNpcTerminationResultV1T payload =
        GeneratedLiveOperationBindingsV1.requireResultOp123(response);
    TerminationSettlementResultV1 result =
        typedNpcTerminationReceipt(
            payload, status, requiredAccount, requiredInstrument, requiredKey);
    observation = next;
    return result;
  }

  /**
   * 导出完整 committed 状态的单个 sector_bourse.save 不透明快照文本。
   *
   * <p>该操作只读，不推进本地 observation；只有完整元数据和当前 observation 一致时才返回。
   *
   * @return 单 key 快照文本及其已校验元数据
   */
  public CommittedSnapshotExportResultV1 exportCommittedSnapshot() {
    sxb.protocol.ResponseEnvelopeV1T response =
        invokeTyped(
            sxb.protocol.LiveOperation.EXPORT_COMMITTED_SNAPSHOT,
            new sxb.protocol.SxbOp120ExportCommittedSnapshotRequestV1T(),
            LiveRuntimeOperationContextV1.Origin.SAVE,
            "export-committed-" + observation.sequence);
    sxb.protocol.SxbOp120ExportCommittedSnapshotResultV1T result =
        sxb.protocol.GeneratedLiveOperationBindingsV1.requireResultOp120(response);
    CommittedSnapshotMetadataV1 metadata =
        new CommittedSnapshotMetadataV1(
            Objects.requireNonNull(result.getSnapshotKey(), "snapshotKey"),
            Objects.requireNonNull(result.getBuildId(), "buildId"),
            Math.toIntExact(result.getStateSchemaVersion()),
            Math.toIntExact(result.getEnvelopeSchemaVersion()),
            Objects.requireNonNull(result.getCommittedStateHash(), "committedStateHash"),
            result.getSequence(),
            result.getStateLen(),
            result.getCompressedLen(),
            result.getEnvelopeLen(),
            Objects.requireNonNull(result.getStateSha256(), "stateSha256"),
            Objects.requireNonNull(result.getCompressedSha256(), "compressedSha256"));
    return new CommittedSnapshotExportResultV1(
        observation, wireBytes(result.getSnapshotEnvelope(), "snapshotEnvelope"), metadata);
  }

  /** 在 owner 线程上只关闭一次原生 handle；重复调用保持幂等。 */
  @Override
  public void close() {
    typedCore.close();
    observation = typedCore.observation();
    closed = true;
    return;
  }

  private static void validateFullOrderReadView(
      OrderReadViewV1 readView, ObservationV1 responseObservation) {
    OrderV2 order = readView.order();
    List<OrderEventV1> events = readView.events();
    if (!order.generationId().equals(responseObservation.generation)) {
      throw envelopeFailure("order generation differs from the response observation");
    }
    if (order.version() > 0L) {
      if (events.isEmpty()) {
        throw envelopeFailure("order version requires a non-empty event history");
      }
      long expectedSequence = 1L;
      OrderStatus previousStatus = null;
      for (OrderEventV1 event : events) {
        if (event.eventSequence() != expectedSequence) {
          throw envelopeFailure("order event sequence has a gap");
        }
        if (expectedSequence == 1L) {
          if (event.fromStatus().isPresent()) {
            throw envelopeFailure("first order event must not have a source status");
          }
        } else if (!event.fromStatus().equals(Optional.ofNullable(previousStatus))) {
          throw envelopeFailure("order event status chain is discontinuous");
        }
        previousStatus = event.toStatus();
        expectedSequence++;
      }
      if (previousStatus != order.status()) {
        throw envelopeFailure("last order event does not match order status");
      }
    }
    if (!order.reservationId().isPresent()) {
      if (readView.reservation().isPresent()) {
        throw envelopeFailure("order has a reservation without its identity");
      }
      return;
    }
    ReservationV1 reservation =
        readView.reservation().orElseThrow(() -> envelopeFailure("order reservation is missing"));
    if (!order.reservationId().get().equals(reservation.reservationId())
        || !order.accountId().equals(reservation.accountId())
        || !order.instrumentId().equals(reservation.instrumentId())
        || !order.generationId().equals(reservation.generationId())
        || !reservation.generationId().equals(responseObservation.generation)
        || (order.side() == OrderSide.BUY
            ? reservation.kind() != ReservationKind.OPEN_CASH_BUY
                && reservation.kind() != ReservationKind.OPEN_MARGIN_LONG
                && reservation.kind() != ReservationKind.CLOSE_SHORT
            : reservation.kind() != ReservationKind.CLOSE_LONG
                && reservation.kind() != ReservationKind.OPEN_SHORT)
        || reservation.state() != reservationStateFor(order.status())) {
      throw envelopeFailure("order reservation does not close with the order");
    }
  }

  private static ReservationState reservationStateFor(OrderStatus status) {
    switch (status) {
      case PENDING_TRIGGER:
      case ACTIVE:
      case PARTIALLY_FILLED:
      case PENDING_PROTECTION:
      case SUSPENDED:
        return ReservationState.HELD;
      case COMPLETED:
        return ReservationState.CONSUMED;
      case CANCELLED:
      case PARTIALLY_FILLED_CANCELLED:
      case EXPIRED:
        return ReservationState.RELEASED;
      case REJECTED:
      default:
        throw envelopeFailure("terminal order status cannot carry a reservation");
    }
  }

  private static void requireSubmittedOrder(OrderV2 order, OrderSubmissionCommandV1 command) {
    if (command == null
        || !order.accountId().equals(command.accountId())
        || !order.instrumentId().equals(command.instrumentId())
        || order.orderType() != command.orderType()
        || order.side() != command.side()
        || !order.requestedQuantity().equals(command.requestedQuantity())
        || !Objects.equals(order.limitPrice().orElse(null), command.limitPrice().orElse(null))
        || !Objects.equals(order.triggerPrice().orElse(null), command.triggerPrice().orElse(null))
        || !Objects.equals(order.protectionBps().orElse(null), command.protectionBps().orElse(null))
        || order.timeInForce() != command.timeInForce()
        || !order.generationId().equals(command.generationId())
        || !order.idempotencyKey().equals(command.idempotencyKey())
        || order.createdMoment() != command.createdMoment()) {
      throw envelopeFailure("submitted order does not match its command");
    }
  }

  private static void requireCancelledOrder(OrderV2 order, OrderCancelCommandV1 command) {
    if (command == null
        || !order.accountId().equals(command.accountId())
        || !order.orderId().equals(command.orderId())
        || !order.generationId().equals(command.generationId())
        || (command.expectedVersion() == Long.MAX_VALUE
            || order.version() != command.expectedVersion() + 1L)
        || !cancelledTargetSatisfied(command.targetStatus(), order.status())) {
      throw envelopeFailure("cancelled order does not match its command");
    }
  }

  private static boolean cancelledTargetSatisfied(
      OrderStatus targetStatus, OrderStatus actualStatus) {
    return targetStatus == OrderStatus.CANCELLED
        ? actualStatus == OrderStatus.CANCELLED
            || actualStatus == OrderStatus.PARTIALLY_FILLED_CANCELLED
        : targetStatus == OrderStatus.EXPIRED && actualStatus == OrderStatus.EXPIRED;
  }

  private static CashTradingObservationV1 coreObservation(ObservationV1 observation) {
    return new CashTradingObservationV1(
        observation.generation(),
        observation.sequence(),
        observation.dayId(),
        observation.tick(),
        observation.ledgerTick(),
        observation.stateHash());
  }

  private static List<StockBorrowPoolViewV1> typedBorrowPools(
      sxb.protocol.SxbBorrowStockBorrowPoolViewV1T[] encodedPools,
      String accountFilter,
      String instrumentFilter) {
    if (encodedPools == null || encodedPools.length > 1_024) {
      throw envelopeFailure("borrow-pool result exceeds the pool limit");
    }
    List<StockBorrowPoolViewV1> pools = new ArrayList<StockBorrowPoolViewV1>();
    Set<String> poolIds = new LinkedHashSet<String>();
    Set<String> instruments = new LinkedHashSet<String>();
    String previousPoolId = null;
    long visibleContracts = 0L;
    for (sxb.protocol.SxbBorrowStockBorrowPoolViewV1T encodedPool : encodedPools) {
      if (encodedPool == null) {
        throw envelopeFailure("borrow pool is missing");
      }
      StockBorrowPoolViewV1 pool = typedBorrowPool(encodedPool);
      if (!poolIds.add(pool.poolId())
          || !instruments.add(pool.instrumentId())
          || (previousPoolId != null && previousPoolId.compareTo(pool.poolId()) >= 0)
          || (instrumentFilter != null && !instrumentFilter.equals(pool.instrumentId()))) {
        throw envelopeFailure("borrow pools are duplicated, unsorted or outside the filter");
      }
      if (accountFilter != null) {
        for (StockBorrowContractViewV1 contract : pool.contracts()) {
          if (!accountFilter.equals(contract.accountId())) {
            throw envelopeFailure("borrow contract is outside the account filter");
          }
        }
      }
      previousPoolId = pool.poolId();
      pools.add(pool);
      try {
        visibleContracts = Math.addExact(visibleContracts, pool.visibleContractCount());
      } catch (ArithmeticException exception) {
        throw envelopeFailure("borrow-pool contract count overflows long", exception);
      }
      if (visibleContracts > 4_096L) {
        throw envelopeFailure("borrow-pool result exceeds the contract limit");
      }
    }
    return pools;
  }

  private static StockBorrowPoolViewV1 typedBorrowPool(
      sxb.protocol.SxbBorrowStockBorrowPoolViewV1T value) {
    sxb.protocol.SxbBorrowStockBorrowContractViewV1T[] encodedContracts = value.getContracts();
    if (encodedContracts == null) {
      throw envelopeFailure("borrow pool contracts are missing");
    }
    List<StockBorrowContractViewV1> contracts =
        new ArrayList<StockBorrowContractViewV1>(encodedContracts.length);
    String previousBorrowId = null;
    for (sxb.protocol.SxbBorrowStockBorrowContractViewV1T encoded : encodedContracts) {
      if (encoded == null) {
        throw envelopeFailure("borrow contract is missing");
      }
      StockBorrowContractViewV1 contract = typedBorrowContract(encoded);
      if (previousBorrowId != null && previousBorrowId.compareTo(contract.borrowId()) >= 0) {
        throw envelopeFailure("borrow contracts are duplicated or unsorted");
      }
      previousBorrowId = contract.borrowId();
      contracts.add(contract);
    }
    try {
      return new StockBorrowPoolViewV1(
          requireTypedText(value.getPoolId(), "poolId"),
          requireTypedText(value.getInstrumentId(), "instrumentId"),
          requireTypedNonNegative(value.getDailyFeeRateBps(), "dailyFeeRateBps"),
          value.getTotalSupplyUnits(),
          requireTypedNonNegative(
              value.getUnencumberedQuantityUnits(), "unencumberedQuantityUnits"),
          requireTypedNonNegative(value.getReservedQuantityUnits(), "reservedQuantityUnits"),
          requireTypedNonNegative(value.getBorrowedQuantityUnits(), "borrowedQuantityUnits"),
          requireTypedNonNegative(value.getReservationCount(), "reservationCount"),
          requireTypedNonNegative(value.getReleasedRequestCount(), "releasedRequestCount"),
          requireTypedNonNegative(value.getCommittedRequestCount(), "committedRequestCount"),
          requireTypedNonNegative(value.getVisibleContractCount(), "visibleContractCount"),
          requireTypedNonNegative(value.getReleaseRecordCount(), "releaseRecordCount"),
          requireTypedSha256(value.getPoolStateHash(), "poolStateHash"),
          contracts);
    } catch (IllegalArgumentException exception) {
      throw envelopeFailure("borrow pool payload is invalid", exception);
    }
  }

  private static StockBorrowContractViewV1 typedBorrowContract(
      sxb.protocol.SxbBorrowStockBorrowContractViewV1T value) {
    StockBorrowContractStatusV1 status;
    try {
      status =
          StockBorrowContractStatusV1.valueOf(
              requireTypedText(value.getStatus(), "borrow contract status"));
    } catch (IllegalArgumentException exception) {
      throw envelopeFailure("borrow contract status is unsupported", exception);
    }
    return new StockBorrowContractViewV1(
        requireTypedText(value.getBorrowId(), "borrowId"),
        requireTypedText(value.getAccountId(), "accountId"),
        requireTypedText(value.getInstrumentId(), "instrumentId"),
        requireTypedText(value.getLenderPoolId(), "lenderPoolId"),
        value.getOriginalQuantityUnits(),
        requireTypedNonNegative(value.getRemainingQuantityUnits(), "remainingQuantityUnits"),
        requireTypedNonNegative(value.getDailyFeeRateBps(), "dailyFeeRateBps"),
        requireTypedNonNegative(value.getOpenedTick(), "openedTick"),
        requireTypedNonNegative(value.getRecallEligibleTick(), "recallEligibleTick"),
        status,
        value.getHasRecallTick() ? Long.valueOf(value.getRecallTick()) : null,
        value.getHasBuyInDeadlineTick() ? Long.valueOf(value.getBuyInDeadlineTick()) : null,
        value.getHasBuyInTick() ? Long.valueOf(value.getBuyInTick()) : null,
        value.getBuyInEvidenceHash(),
        requireTypedNonNegative(value.getTotalAccruedFeeMinorUnits(), "totalAccruedFeeMinorUnits"),
        value.getHasLastAccrualDay() ? Long.valueOf(value.getLastAccrualDay()) : null,
        value.getHasLastCloseTick() ? Long.valueOf(value.getLastCloseTick()) : null,
        requireTypedNonNegative(value.getAccrualCount(), "accrualCount"),
        requireTypedNonNegative(value.getCloseRecordCount(), "closeRecordCount"));
  }

  private static sxb.protocol.SxbHandleSubmissionCommandDtoV1T typedSubmissionCommand(
      OrderSubmissionCommandV1 command) {
    sxb.protocol.SxbHandleSubmissionCommandDtoV1T output =
        new sxb.protocol.SxbHandleSubmissionCommandDtoV1T();
    output.setAccountId(command.accountId());
    output.setInstrumentId(command.instrumentId());
    output.setOrderType(command.orderType().name());
    output.setSide(command.side().name());
    output.setRequestedQuantityUnits(command.requestedQuantity().units());
    output.setHasLimitPriceRaw(true);
    output.setLimitPriceRawIsNull(!command.limitPrice().isPresent());
    if (command.limitPrice().isPresent()) {
      output.setLimitPriceRaw(command.limitPrice().get().raw());
    }
    output.setHasTriggerPriceRaw(true);
    output.setTriggerPriceRawIsNull(!command.triggerPrice().isPresent());
    if (command.triggerPrice().isPresent()) {
      output.setTriggerPriceRaw(command.triggerPrice().get().raw());
    }
    output.setHasProtectionBps(true);
    output.setProtectionBpsIsNull(!command.protectionBps().isPresent());
    if (command.protectionBps().isPresent()) {
      output.setProtectionBps(command.protectionBps().get().minorUnits());
    }
    output.setTimeInForce(command.timeInForce().name());
    output.setIdempotencyKey(command.idempotencyKey());
    output.setCreatedMoment(command.createdMoment());
    output.setGlobalSequenceNo(command.globalSequenceNo());
    output.setMarginLeverageHalfUnits(command.marginLeverage().halfUnits());
    output.setFillPolicy(command.fillPolicy().name());
    if (command.advancedSpec().isPresent()) {
      sxb.protocol.SxbHandleAdvancedOrderSpecDtoV1T advanced =
          new sxb.protocol.SxbHandleAdvancedOrderSpecDtoV1T();
      org.sectorbourse.contracts.order.AdvancedOrderSpecV1 source = command.advancedSpec().get();
      advanced.setKind(source.kind() == null ? null : source.kind().name());
      advanced.setHasExpiresAtMoment(source.expiresAtMoment() != null);
      if (source.expiresAtMoment() != null) {
        advanced.setExpiresAtMoment(source.expiresAtMoment().longValue());
      }
      advanced.setOcoGroupId(source.ocoGroupId());
      if (source.trailing() != null) {
        sxb.protocol.SxbHandleTrailingStopParametersDtoV1T trailing =
            new sxb.protocol.SxbHandleTrailingStopParametersDtoV1T();
        trailing.setActivationPriceRaw(source.trailing().activationPrice().raw());
        trailing.setTrailingDistanceBps(source.trailing().trailingDistanceBps().minorUnits());
        trailing.setMinimumStepBps(source.trailing().minimumStepBps().minorUnits());
        advanced.setTrailing(trailing);
      }
      output.setAdvancedSpec(advanced);
    }
    return output;
  }

  private static sxb.protocol.SxbHandleCancelCommandDtoV1T typedCancelCommand(
      OrderCancelCommandV1 command) {
    sxb.protocol.SxbHandleCancelCommandDtoV1T output =
        new sxb.protocol.SxbHandleCancelCommandDtoV1T();
    output.setAccountId(command.accountId());
    output.setOrderId(command.orderId());
    output.setExpectedVersion(command.expectedVersion());
    output.setTargetStatus(command.targetStatus().name());
    output.setReasonCode(command.reasonCode().name());
    output.setTick(command.tick());
    output.setIdempotencyKey(command.idempotencyKey());
    output.setGlobalSequenceNo(command.globalSequenceNo());
    return output;
  }

  private static ReservationV1 typedReservation(sxb.protocol.SxbHandleReservationViewV1T value) {
    if (value == null) {
      throw envelopeFailure("reservation is missing");
    }
    try {
      return new ReservationV1(
          requireTypedText(value.getReservationId(), "reservationId"),
          requireTypedText(value.getAccountId(), "accountId"),
          new GenerationId(requireTypedText(value.getGenerationId(), "generationId")),
          requireTypedText(value.getOrderId(), "orderId"),
          requireTypedText(value.getInstrumentId(), "instrumentId"),
          ReservationKind.valueOf(requireTypedText(value.getKind(), "reservation kind")),
          positiveQuantity(
              requireTypedNonNegative(value.getReservedQuantityUnits(), "reservedQuantityUnits")),
          positivePrice(value.getReferencePriceRaw()),
          Money.ofMinorUnits(
              requireTypedNonNegative(value.getMarginAmountMinorUnits(), "marginAmountMinorUnits")),
          Money.ofMinorUnits(
              requireTypedNonNegative(value.getFeeBufferMinorUnits(), "feeBufferMinorUnits")),
          Money.ofMinorUnits(
              requireTypedNonNegative(value.getImpactBufferMinorUnits(), "impactBufferMinorUnits")),
          Money.ofMinorUnits(
              requireTypedNonNegative(value.getCashBufferMinorUnits(), "cashBufferMinorUnits")),
          MarginLeverageV1.ofHalfUnits(Math.toIntExact(value.getMarginLeverageHalfUnits())),
          requireTypedText(value.getRiskPolicyId(), "riskPolicyId"),
          requireTypedSha256(value.getRiskPolicyHash(), "riskPolicyHash"),
          value.getReservationVersion(),
          requireTypedNonNegative(value.getCreatedMoment(), "createdMoment"),
          ReservationState.valueOf(requireTypedText(value.getState(), "reservation state")));
    } catch (LiveRuntimeClientException failure) {
      throw failure;
    } catch (RuntimeException failure) {
      throw envelopeFailure("typed reservation is invalid", failure);
    }
  }

  private static OrderV2 typedOrder(sxb.protocol.SxbHandleOrderViewV1T value) {
    if (value == null) {
      throw envelopeFailure("committed order is missing");
    }
    try {
      return new OrderV2(
          requireTypedText(value.getAccountId(), "accountId"),
          new GenerationId(requireTypedText(value.getGenerationId(), "generationId")),
          requireTypedText(value.getOrderId(), "orderId"),
          requireTypedText(value.getInstrumentId(), "instrumentId"),
          OrderType.valueOf(requireTypedText(value.getOrderType(), "order type")),
          OrderSide.valueOf(requireTypedText(value.getSide(), "order side")),
          positiveQuantity(
              requireTypedNonNegative(value.getRequestedQuantityUnits(), "requestedQuantityUnits")),
          nonNegativeQuantity(
              requireTypedNonNegative(value.getRemainingQuantityUnits(), "remainingQuantityUnits")),
          value.getHasLimitPriceRaw() ? Price.ofRaw(value.getLimitPriceRaw()) : null,
          value.getHasTriggerPriceRaw() ? Price.ofRaw(value.getTriggerPriceRaw()) : null,
          value.getHasProtectionBps() ? RateBps.ofMinorUnits(value.getProtectionBps()) : null,
          TimeInForce.valueOf(requireTypedText(value.getTimeInForce(), "timeInForce")),
          OrderStatus.valueOf(requireTypedText(value.getStatus(), "order status")),
          value.getReservationId(),
          OrderFillPolicy.valueOf(requireTypedText(value.getFillPolicy(), "fill policy")),
          value.getVersion(),
          requireTypedText(value.getIdempotencyKey(), "idempotencyKey"),
          requireTypedNonNegative(value.getCreatedMoment(), "createdMoment"),
          requireTypedNonNegative(value.getSequenceNo(), "sequenceNo"),
          requireTypedNonNegative(value.getGlobalSequenceNo(), "globalSequenceNo"),
          typedReason(value.getReasonCode()));
    } catch (LiveRuntimeClientException failure) {
      throw failure;
    } catch (RuntimeException failure) {
      throw envelopeFailure("typed committed order is invalid", failure);
    }
  }

  private static OrderEventV1 typedOrderEvent(
      sxb.protocol.SxbHandleOrderEventViewV1T value, String orderId) {
    if (value == null) {
      throw envelopeFailure("order event is missing");
    }
    try {
      return new OrderEventV1(
          requireTypedText(value.getEventId(), "eventId"),
          orderId,
          value.getOrderSequence(),
          value.getFromStatus() == null
              ? null
              : OrderStatus.valueOf(requireTypedText(value.getFromStatus(), "fromStatus")),
          OrderStatus.valueOf(requireTypedText(value.getToStatus(), "toStatus")),
          requireTypedNonNegative(value.getTick(), "tick"),
          value.getAttemptId(),
          Money.ofMinorUnits(value.getReservationDeltaMinorUnits()),
          value.getTradeId(),
          typedReason(value.getReasonCode()),
          requireTypedText(value.getCorrelationId(), "correlationId"),
          value.getSnapshotHash());
    } catch (LiveRuntimeClientException failure) {
      throw failure;
    } catch (RuntimeException failure) {
      throw envelopeFailure("typed order event is invalid", failure);
    }
  }

  private static OrderReasonCode typedReason(String value) {
    if (value == null) {
      return null;
    }
    try {
      return OrderReasonCode.valueOf(value);
    } catch (IllegalArgumentException failure) {
      throw envelopeFailure("typed order reason code is unsupported", failure);
    }
  }

  private static MarginLongPreviewV1 typedMarginLongPreview(
      sxb.protocol.SxbMarginLongPreviewV1T value) {
    if (value == null) {
      return null;
    }
    try {
      return new MarginLongPreviewV1(
          MarginLeverageV1.ofHalfUnits(Math.toIntExact(value.getLeverageHalfUnits())),
          Money.ofMinorUnits(
              requireTypedNonNegative(
                  value.getEstimatedInitialMarginMinorUnits(), "estimatedInitialMarginMinorUnits")),
          Money.ofMinorUnits(
              requireTypedNonNegative(
                  value.getEstimatedMaintenanceMarginMinorUnits(),
                  "estimatedMaintenanceMarginMinorUnits")),
          nonNegativeQuantity(value.getMaxBuyQuantityUnits()),
          value.getHasEstimatedLiquidationPriceRaw()
              ? Price.ofRaw(value.getEstimatedLiquidationPriceRaw())
              : null);
    } catch (LiveRuntimeClientException failure) {
      throw failure;
    } catch (RuntimeException failure) {
      throw envelopeFailure("typed margin-long preview is invalid", failure);
    }
  }

  private static OrderPreviewResultV1 typedPreview(
      sxb.protocol.SxbOrderPreviewResultV1T result,
      OrderSubmissionCommandV1 command,
      ObservationV1 responseObservation,
      ReservationKind expectedReservationKind) {
    if (result == null || result.getReservation() == null) {
      throw envelopeFailure("typed preview payload is incomplete");
    }
    String orderId = requireTypedText(result.getOrderId(), "orderId");
    String accountId = requireTypedText(result.getAccountId(), "accountId");
    String instrumentId = requireTypedText(result.getInstrumentId(), "instrumentId");
    OrderSide side = OrderSide.valueOf(requireTypedText(result.getSide(), "side"));
    OrderType orderType = OrderType.valueOf(requireTypedText(result.getOrderType(), "orderType"));
    Quantity quantity = positiveQuantity(result.getRequestedQuantityUnits());
    Price limitPrice = result.getHasLimitPriceRaw() ? Price.ofRaw(result.getLimitPriceRaw()) : null;
    Price referencePrice = positivePrice(result.getReferencePriceRaw());
    Price expectedFillPrice = positivePrice(result.getExpectedFillPriceRaw());
    ReservationV1 reservation = typedReservation(result.getReservation());
    MarginLongPreviewV1 marginLong = typedMarginLongPreview(result.getMarginLong());
    if (!accountId.equals(command.accountId())
        || !instrumentId.equals(command.instrumentId())
        || side != command.side()
        || orderType != command.orderType()
        || !quantity.equals(command.requestedQuantity())
        || !Objects.equals(limitPrice, command.limitPrice().orElse(null))
        || !reservation.orderId().equals(orderId)
        || !reservation.accountId().equals(accountId)
        || !reservation.instrumentId().equals(instrumentId)
        || !reservation.generationId().equals(command.generationId())
        || reservation.kind()
            != (side == OrderSide.BUY ? expectedReservationKind : ReservationKind.CLOSE_LONG)
        || !reservation.reservedQuantity().equals(quantity)
        || reservation.state() != ReservationState.HELD
        || !reservation
            .marginLeverage()
            .equals(
                expectedReservationKind == ReservationKind.OPEN_MARGIN_LONG
                    ? command.marginLeverage()
                    : MarginLeverageV1.cash())
        || (expectedReservationKind == ReservationKind.OPEN_MARGIN_LONG) != (marginLong != null)
        || (marginLong != null
            && (!marginLong.leverage().equals(command.marginLeverage())
                || !marginLong.estimatedInitialMargin().equals(reservation.marginCapacityAmount())))
        || reservation.totalCashReservation().minorUnits() != result.getReservedCashMinorUnits()) {
      throw envelopeFailure("typed preview reservation does not match its command");
    }
    return new OrderPreviewResultV1(
        responseObservation,
        orderId,
        accountId,
        instrumentId,
        side,
        orderType,
        quantity,
        limitPrice,
        referencePrice,
        expectedFillPrice,
        requireTypedNonNegative(
            result.getEstimatedNotionalMinorUnits(), "estimatedNotionalMinorUnits"),
        requireTypedNonNegative(result.getEstimatedFeeMinorUnits(), "estimatedFeeMinorUnits"),
        result.getReservedCashMinorUnits(),
        result.getLimitSatisfied(),
        reservation,
        marginLong);
  }

  private static StockShortPreviewV1 typedShortPreview(
      sxb.protocol.SxbOp021PreviewOpenShortResultV1T result,
      OrderSubmissionCommandV1 command,
      ObservationV1 responseObservation) {
    if (result == null) {
      throw envelopeFailure("typed short preview payload is missing");
    }
    String generation = requireTypedText(result.getGenerationId(), "generationId");
    String accountId = requireTypedText(result.getAccountId(), "accountId");
    String instrumentId = requireTypedText(result.getInstrumentId(), "instrumentId");
    long dayId = requireTypedNonNegative(result.getDayId(), "dayId");
    long tick = requireTypedNonNegative(result.getTick(), "tick");
    OrderType orderType = OrderType.valueOf(requireTypedText(result.getOrderType(), "orderType"));
    long quantity = result.getRequestedQuantityUnits();
    Long limitPrice = result.getHasLimitPriceRaw() ? Long.valueOf(result.getLimitPriceRaw()) : null;
    if (!generation.equals(responseObservation.generation.value())
        || !generation.equals(command.generationId().value())
        || !accountId.equals(command.accountId())
        || !instrumentId.equals(command.instrumentId())
        || orderType != command.orderType()
        || dayId != responseObservation.dayId
        || tick != responseObservation.tick
        || quantity != command.requestedQuantity().units()
        || !Objects.equals(
            limitPrice,
            command.limitPrice().isPresent()
                ? Long.valueOf(command.limitPrice().get().raw())
                : null)) {
      throw envelopeFailure("short preview does not match its command or observation");
    }
    String poolId = result.getBorrowPoolId();
    String poolHash = result.getBorrowPoolStateHash();
    Long rate =
        result.getHasBorrowDailyFeeRateBps()
            ? Long.valueOf(result.getBorrowDailyFeeRateBps())
            : null;
    if ((poolId == null) != (poolHash == null) || (poolId == null) != (rate == null)) {
      throw envelopeFailure("short preview borrow fields disagree");
    }
    return new StockShortPreviewV1(
        requireTypedText(result.getOrderId(), "orderId"),
        accountId,
        instrumentId,
        generation,
        dayId,
        tick,
        orderType,
        quantity,
        limitPrice,
        result.getReferencePriceRaw(),
        result.getExpectedFillPriceRaw(),
        result.getLimitSatisfied(),
        requireTypedNonNegative(result.getGrossProceedsMinorUnits(), "grossProceedsMinorUnits"),
        requireTypedNonNegative(
            result.getEstimatedOrderFeeMinorUnits(), "estimatedOrderFeeMinorUnits"),
        poolId,
        poolHash,
        rate,
        requireTypedNonNegative(
            result.getEstimatedDailyBorrowFeeMinorUnits(), "estimatedDailyBorrowFeeMinorUnits"),
        requireTypedNonNegative(result.getAvailableBorrowUnits(), "availableBorrowUnits"),
        requireTypedNonNegative(result.getCashFreeMinorUnits(), "cashFreeMinorUnits"),
        requireTypedNonNegative(
            result.getEstimatedInitialMarginMinorUnits(), "estimatedInitialMarginMinorUnits"),
        requireTypedNonNegative(
            result.getEstimatedMaintenanceMarginMinorUnits(),
            "estimatedMaintenanceMarginMinorUnits"),
        requireTypedText(result.getRiskPolicyId(), "riskPolicyId"),
        requireTypedSha256(result.getRiskPolicyHash(), "riskPolicyHash"),
        result.getRiskStatus(),
        result.getRiskReasonCode(),
        result.getCanOpen(),
        result.getReasonCode());
  }

  private static OrderCommandResultV1 typedOrderResult(
      sxb.protocol.SxbOrderCommandResultV1T result, ObservationV1 responseObservation) {
    if (result == null) {
      throw envelopeFailure("typed order command result is missing");
    }
    OrderCommandStatusV1 commandStatus =
        OrderCommandStatusV1.valueOf(requireTypedText(result.getOrderStatus(), "orderStatus"));
    OrderReasonCode reason = typedReason(result.getReasonCode());
    if (commandStatus == OrderCommandStatusV1.REJECTED
        || commandStatus == OrderCommandStatusV1.RECOVERY_REQUIRED) {
      if (reason == null
          || result.getOrder() != null
          || result.getReservation() != null
          || (result.getEvents() != null && result.getEvents().length != 0)) {
        throw envelopeFailure("typed failed order result is not closed");
      }
      return new OrderCommandResultV1(responseObservation, commandStatus, reason, null, null);
    }
    if (result.getOrder() == null || result.getEvents() == null) {
      throw envelopeFailure("typed successful order result is incomplete");
    }
    OrderV2 order = typedOrder(result.getOrder());
    ReservationV1 reservation =
        result.getReservation() == null ? null : typedReservation(result.getReservation());
    List<OrderEventV1> events = new ArrayList<OrderEventV1>(result.getEvents().length);
    for (sxb.protocol.SxbHandleOrderEventViewV1T event : result.getEvents()) {
      events.add(typedOrderEvent(event, order.orderId()));
    }
    OrderReadViewV1 readView;
    try {
      readView = new OrderReadViewV1(order, reservation, events);
    } catch (RuntimeException failure) {
      throw envelopeFailure("typed order read view is inconsistent", failure);
    }
    validateFullOrderReadView(readView, responseObservation);
    return new OrderCommandResultV1(responseObservation, commandStatus, reason, readView, null);
  }

  private void applyTypedOrderCommandObservation(
      sxb.protocol.ResponseEnvelopeV1T response,
      OrderCommandResultV1 result,
      OrderOperation operation,
      OrderSubmissionCommandV1 submission,
      OrderCancelCommandV1 cancellation,
      ObservationV1 before,
      ObservationV1 next) {
    int status = response.getStatus();
    if (status != sxb.protocol.LiveStatus.APPLIED
        && status != sxb.protocol.LiveStatus.REPLAYED
        && status != sxb.protocol.LiveStatus.REJECTED) {
      throw envelopeFailure(operation.label + " returned an unsupported order status");
    }
    if (status == sxb.protocol.LiveStatus.REJECTED) {
      if (result.commandStatus != OrderCommandStatusV1.REJECTED
          && result.commandStatus != OrderCommandStatusV1.RECOVERY_REQUIRED) {
        throw envelopeFailure("rejected envelope requires a failed order result");
      }
      requireSameTypedObservation(before, next, "order rejection");
    } else {
      if (status == sxb.protocol.LiveStatus.REPLAYED
          && result.commandStatus != OrderCommandStatusV1.REPLAYED) {
        throw envelopeFailure("replayed envelope requires a replayed order result");
      }
      if (status == sxb.protocol.LiveStatus.APPLIED) {
        boolean valid =
            operation == OrderOperation.SUBMIT
                ? result.commandStatus == OrderCommandStatusV1.ACCEPTED
                    || result.commandStatus == OrderCommandStatusV1.UPDATED
                : result.commandStatus == OrderCommandStatusV1.CANCELLED
                    || result.commandStatus == OrderCommandStatusV1.EXPIRED
                    || result.commandStatus == OrderCommandStatusV1.UPDATED;
        if (!valid) {
          throw envelopeFailure(operation.label + " result status is invalid");
        }
      }
      if (result.readView != null) {
        if (operation == OrderOperation.SUBMIT) {
          requireSubmittedOrder(result.readView.order(), submission);
        } else {
          requireCancelledOrder(result.readView.order(), cancellation);
        }
      }
      requireMutationObservationBetween(
          before, next, status == sxb.protocol.LiveStatus.APPLIED, false);
    }
    observation = next;
  }

  private static ReadViewResultV1 typedReadView(
      sxb.protocol.SxbOp009ReadViewResultV1T result,
      ObservationV1 responseObservation,
      String accountId,
      String instrumentId,
      String orderId) {
    if (result == null
        || !accountId.equals(result.getAccountId())
        || !Objects.equals(instrumentId, result.getInstrumentId())
        || !Objects.equals(orderId, result.getOrderId())
        || result.getCash() == null
        || result.getPositions() == null
        || result.getOrders() == null
        || result.getRecentFills() == null
        || result.getRealizedPnl() == null) {
      throw envelopeFailure("typed read-view result does not match its request filters");
    }
    CashViewV1 cash = typedCashView(result.getCash());
    List<PositionViewV1> positions = new ArrayList<PositionViewV1>(result.getPositions().length);
    for (sxb.protocol.SxbReadViewPositionViewV1T value : result.getPositions()) {
      if (value == null) {
        throw envelopeFailure("read-view position is missing");
      }
      positions.add(
          new PositionViewV1(
              requireTypedText(value.getInstrumentId(), "instrumentId"),
              positiveQuantity(value.getQuantityUnits()),
              requireTypedNonNegative(value.getCostMinorUnits(), "costMinorUnits"),
              value.getLotCount()));
    }
    OrdersViewV1 orders = typedOrdersView(result.getOrders());
    List<FillSummaryV1> recentFills = new ArrayList<FillSummaryV1>(result.getRecentFills().length);
    for (sxb.protocol.SxbReadViewFillSummaryV1T value : result.getRecentFills()) {
      if (value == null) {
        throw envelopeFailure("read-view fill summary is missing");
      }
      recentFills.add(typedFillSummary(value));
    }
    if (recentFills.size() > 20) {
      throw envelopeFailure("recent fills exceed the protocol limit");
    }
    RealizedPnlViewV1 realizedPnl = typedRealizedPnl(result.getRealizedPnl());
    return new ReadViewResultV1(
        responseObservation,
        accountId,
        instrumentId,
        orderId,
        cash,
        positions,
        orders,
        recentFills,
        realizedPnl);
  }

  private static CashViewV1 typedCashView(sxb.protocol.SxbReadViewCashViewV1T value) {
    long free = requireTypedNonNegative(value.getFreeMinorUnits(), "freeMinorUnits");
    long reserved = requireTypedNonNegative(value.getReservedMinorUnits(), "reservedMinorUnits");
    long total = requireTypedNonNegative(value.getTotalMinorUnits(), "totalMinorUnits");
    long expected;
    try {
      expected = Math.addExact(free, reserved);
    } catch (ArithmeticException failure) {
      throw formatFailure("cash total overflows long", failure);
    }
    if (expected != total) {
      throw envelopeFailure("cash total differs from free plus reserved");
    }
    return new CashViewV1(
        free,
        reserved,
        total,
        requireTypedNonNegative(value.getLedgerVersion(), "ledgerVersion"),
        requireTypedText(value.getLedgerHash(), "ledgerHash"));
  }

  private static OrdersViewV1 typedOrdersView(sxb.protocol.SxbReadViewOrdersViewV1T value) {
    if (value == null || value.getActive() == null || value.getTerminal() == null) {
      throw envelopeFailure("typed orders view is incomplete");
    }
    List<OrderSummaryV1> active = new ArrayList<OrderSummaryV1>(value.getActive().length);
    for (sxb.protocol.SxbReadViewOrderSummaryV1T order : value.getActive()) {
      if (order == null) {
        throw envelopeFailure("active order summary is missing");
      }
      OrderSummaryV1 parsed = typedOrderSummary(order);
      if (parsed.status().isTerminal()) {
        throw envelopeFailure("active order list contains a terminal order");
      }
      active.add(parsed);
    }
    List<OrderSummaryV1> terminal = new ArrayList<OrderSummaryV1>(value.getTerminal().length);
    for (sxb.protocol.SxbReadViewOrderSummaryV1T order : value.getTerminal()) {
      if (order == null) {
        throw envelopeFailure("terminal order summary is missing");
      }
      OrderSummaryV1 parsed = typedOrderSummary(order);
      if (!parsed.status().isTerminal()) {
        throw envelopeFailure("terminal order list contains an active order");
      }
      terminal.add(parsed);
    }
    return new OrdersViewV1(active, terminal);
  }

  private static OrderSummaryV1 typedOrderSummary(sxb.protocol.SxbReadViewOrderSummaryV1T value) {
    OrderType orderType = OrderType.valueOf(requireTypedText(value.getOrderType(), "orderType"));
    Price limitPrice = value.getHasLimitPriceRaw() ? Price.ofRaw(value.getLimitPriceRaw()) : null;
    if ((orderType == OrderType.LIMIT) != (limitPrice != null)) {
      throw envelopeFailure("order summary limit presence does not match order type");
    }
    Quantity requested = positiveQuantity(value.getRequestedQuantityUnits());
    Quantity remaining = nonNegativeQuantity(value.getRemainingQuantityUnits());
    if (remaining.units() > requested.units()) {
      throw envelopeFailure("order summary remaining quantity exceeds requested");
    }
    return new OrderSummaryV1(
        requireTypedText(value.getOrderId(), "orderId"),
        requireTypedText(value.getInstrumentId(), "instrumentId"),
        OrderSide.valueOf(requireTypedText(value.getSide(), "side")),
        orderType,
        OrderStatus.valueOf(requireTypedText(value.getStatus(), "status")),
        requested,
        remaining,
        limitPrice,
        TimeInForce.valueOf(requireTypedText(value.getTimeInForce(), "timeInForce")),
        value.getVersion(),
        requireTypedNonNegative(value.getGlobalSequenceNo(), "globalSequenceNo"),
        typedReason(value.getReasonCode()));
  }

  private static FillSummaryV1 typedFillSummary(sxb.protocol.SxbReadViewFillSummaryV1T value) {
    return new FillSummaryV1(
        requireTypedText(value.getFillId(), "fillId"),
        requireTypedText(value.getOrderId(), "orderId"),
        requireTypedText(value.getInstrumentId(), "instrumentId"),
        OrderSide.valueOf(requireTypedText(value.getSide(), "side")),
        requireTypedNonNegative(value.getGameDay(), "gameDay"),
        requireTypedNonNegative(value.getTransactionTick(), "transactionTick"),
        positiveQuantity(value.getQuantityUnits()),
        positivePrice(value.getFillPriceRaw()),
        Long.valueOf(requireTypedNonNegative(value.getFeeMinorUnits(), "feeMinorUnits")),
        Long.valueOf(value.getRealizedPnlMinorUnits()),
        FillPositionEffectV1.valueOf(
            requireTypedText(value.getPositionEffect(), "positionEffect")));
  }

  private static RealizedPnlViewV1 typedRealizedPnl(
      sxb.protocol.SxbReadViewRealizedPnlViewV1T value) {
    boolean available = value.getAvailable();
    Long amount = value.getHasValueMinorUnits() ? Long.valueOf(value.getValueMinorUnits()) : null;
    String source = requireTypedText(value.getSource(), "source");
    String unavailableReason = value.getUnavailableReason();
    if (available != (amount != null) || available == (unavailableReason != null)) {
      throw envelopeFailure("realized PnL availability and payload disagree");
    }
    return new RealizedPnlViewV1(available, amount, source, unavailableReason);
  }

  private static RiskReadResultV1 typedRiskRead(
      int envelopeStatus,
      sxb.protocol.SxbOp010ReadRiskResultV1T result,
      ObservationV1 responseObservation,
      String accountId,
      String riskPolicyId,
      boolean includeRiskAccountProjection,
      String borrowInstrumentId) {
    if (result == null) {
      throw envelopeFailure("typed risk result is missing");
    }
    RiskEvaluationStatusV1 evaluationStatus =
        RiskEvaluationStatusV1.valueOf(
            requireTypedText(result.getEvaluationStatus(), "evaluationStatus"));
    String responsePolicyId = requireTypedText(result.getRiskPolicyId(), "riskPolicyId");
    if (!riskPolicyId.equals(responsePolicyId)) {
      throw envelopeFailure("risk result policy id does not match the request");
    }
    String responsePolicyHash = requireTypedSha256(result.getRiskPolicyHash(), "riskPolicyHash");
    RiskStatusV1 riskStatus =
        result.getRiskStatus() == null
            ? null
            : RiskStatusV1.valueOf(requireTypedText(result.getRiskStatus(), "riskStatus"));
    RiskReasonCodeV1 reasonCode =
        result.getReasonCode() == null
            ? null
            : RiskReasonCodeV1.valueOf(requireTypedText(result.getReasonCode(), "reasonCode"));
    RiskSnapshotV1 snapshot =
        result.getSnapshot() == null ? null : typedRiskSnapshot(result.getSnapshot());
    RiskAccountProjectionRawV1 projection =
        includeRiskAccountProjection
            ? typedRiskAccountProjection(
                result.getRiskAccountProjection(), accountId, borrowInstrumentId, snapshot)
            : null;
    List<CircuitBreakerEvidenceV1> circuitBreakers =
        typedCircuitBreakers(result.getCircuitBreakers(), responseObservation);
    if ((envelopeStatus == sxb.protocol.LiveStatus.RISK_AVAILABLE)
        != (evaluationStatus == RiskEvaluationStatusV1.AVAILABLE)) {
      throw envelopeFailure("risk envelope status and evaluation status disagree");
    }
    if (evaluationStatus == RiskEvaluationStatusV1.AVAILABLE) {
      if (riskStatus == null || reasonCode != null || snapshot == null) {
        throw envelopeFailure("available risk result payload is inconsistent");
      }
      if (riskStatus == RiskStatusV1.NO_EXPOSURE
          && (!snapshot.positions().isEmpty() || snapshot.marginRatioPpm() != null)) {
        throw envelopeFailure("no-exposure risk snapshot contains exposure");
      }
      if ((riskStatus == RiskStatusV1.LIQUIDATION_REQUIRED) != snapshot.requiresLiquidation()) {
        throw envelopeFailure("risk status and liquidation flag disagree");
      }
    } else if (riskStatus != null || reasonCode == null || snapshot != null) {
      throw envelopeFailure("unavailable risk result payload is inconsistent");
    }
    return new RiskReadResultV1(
        responseObservation,
        evaluationStatus,
        riskStatus,
        reasonCode,
        responsePolicyId,
        responsePolicyHash,
        snapshot,
        projection,
        circuitBreakers);
  }

  private static RiskSnapshotV1 typedRiskSnapshot(sxb.protocol.SxbRiskRiskSnapshotViewV1T value) {
    if (value.getPositions() == null) {
      throw envelopeFailure("risk snapshot positions are missing");
    }
    List<RiskPositionViewV1> positions =
        new ArrayList<RiskPositionViewV1>(value.getPositions().length);
    for (sxb.protocol.SxbRiskRiskPositionViewV1T position : value.getPositions()) {
      if (position == null) {
        throw envelopeFailure("risk position is missing");
      }
      long signedUnits = position.getSignedUnits();
      if (signedUnits == 0L || position.getIsLong() != (signedUnits > 0L)) {
        throw envelopeFailure("risk position direction is inconsistent");
      }
      boolean anyMark =
          position.getHasMarkPriceRaw()
              || position.getHasMarkTick()
              || position.getMarkEvidenceHash() != null;
      boolean completeMark =
          position.getHasMarkPriceRaw()
              && position.getHasMarkTick()
              && position.getMarkEvidenceHash() != null;
      if (anyMark != completeMark
          || (position.getHasMarkPriceRaw() && position.getMarkPriceRaw() <= 0L)
          || (position.getHasMarkTick() && position.getMarkTick() < 0L)
          || (position.getMarkEvidenceHash() != null
              && !position.getMarkEvidenceHash().matches("[0-9a-f]{64}"))) {
        throw envelopeFailure("risk position mark fields are inconsistent");
      }
      positions.add(
          new RiskPositionViewV1(
              requireTypedText(position.getInstrumentId(), "instrumentId"),
              signedUnits,
              position.getIsLong(),
              requireTypedNonNegative(
                  position.getRiskNotionalMinorUnits(), "riskNotionalMinorUnits"),
              requireTypedNonNegative(
                  position.getInitialMarginMinorUnits(), "initialMarginMinorUnits"),
              requireTypedNonNegative(
                  position.getMaintenanceMarginMinorUnits(), "maintenanceMarginMinorUnits"),
              requireTypedNonNegative(
                  position.getWarningMarginMinorUnits(), "warningMarginMinorUnits"),
              requireTypedNonNegative(
                  position.getLiquidationMarginMinorUnits(), "liquidationMarginMinorUnits"),
              position.getHasMarkPriceRaw() ? Price.ofRaw(position.getMarkPriceRaw()) : null,
              position.getHasMarkTick() ? Long.valueOf(position.getMarkTick()) : null,
              position.getMarkEvidenceHash()));
    }
    return new RiskSnapshotV1(
        value.getCashMinorUnits(),
        value.getCashFreeMinorUnits(),
        value.getCashReservedOrderMinorUnits(),
        value.getCashRestrictedShortMinorUnits(),
        value.getCashSettlementHoldbackMinorUnits(),
        value.getCashPayableReserveMinorUnits(),
        value.getLoanMinorUnits(),
        value.getDebtMinorUnits(),
        value.getPayableMinorUnits(),
        value.getLongRiskValueMinorUnits(),
        value.getShortRiskValueMinorUnits(),
        value.getGrossExposureMinorUnits(),
        value.getNetExposureMinorUnits(),
        value.getMarginEquityMinorUnits(),
        value.getInitialMarginMinorUnits(),
        value.getMaintenanceMarginMinorUnits(),
        value.getWarningMarginMinorUnits(),
        value.getLiquidationMarginMinorUnits(),
        value.getExplicitMarginAmounts(),
        value.getReservedMarginCapacityMinorUnits(),
        value.getAvailableMarginMinorUnits(),
        value.getRiskBufferMinorUnits(),
        value.getHasMarginRatioPpm() ? Long.valueOf(value.getMarginRatioPpm()) : null,
        value.getCanOpenRisk(),
        value.getRequiresLiquidation(),
        positions);
  }

  private static RiskAccountProjectionRawV1 typedRiskAccountProjection(
      sxb.protocol.SxbRiskRiskAccountProjectionViewV1T value,
      String accountId,
      String borrowInstrumentId,
      RiskSnapshotV1 snapshot) {
    if (value == null || value.getRiskPositionOrder() == null || value.getBorrow() == null) {
      throw envelopeFailure("typed risk account projection is missing");
    }
    List<String> positionOrder = new ArrayList<String>(value.getRiskPositionOrder().length);
    Set<String> orderedInstruments = new LinkedHashSet<String>();
    for (String instrumentId : value.getRiskPositionOrder()) {
      String checked = requireTypedText(instrumentId, "riskPositionOrder");
      if (!orderedInstruments.add(checked)) {
        throw envelopeFailure("risk position order contains duplicate instruments");
      }
      positionOrder.add(checked);
    }
    Set<String> snapshotInstruments = new LinkedHashSet<String>();
    if (snapshot != null) {
      for (RiskPositionViewV1 position : snapshot.positions()) {
        snapshotInstruments.add(position.instrumentId());
      }
    }
    if (!snapshotInstruments.equals(orderedInstruments)) {
      throw envelopeFailure("risk position order differs from the risk snapshot");
    }
    sxb.protocol.SxbBorrowBorrowRiskViewV1T borrow = value.getBorrow();
    List<StockBorrowPoolViewV1> pools =
        typedBorrowPools(borrow.getPools(), accountId, borrowInstrumentId);
    if (borrow.getContracts() == null) {
      throw envelopeFailure("risk borrow contracts are missing");
    }
    Set<String> poolBorrowIds = new LinkedHashSet<String>();
    for (StockBorrowPoolViewV1 pool : pools) {
      for (StockBorrowContractViewV1 contract : pool.contracts()) {
        if (!poolBorrowIds.add(contract.borrowId())) {
          throw envelopeFailure("borrow pools repeat a contract identity");
        }
      }
    }
    List<StockBorrowContractViewV1> contracts =
        new ArrayList<StockBorrowContractViewV1>(borrow.getContracts().length);
    Set<String> contractIds = new LinkedHashSet<String>();
    for (sxb.protocol.SxbBorrowStockBorrowContractViewV1T encoded : borrow.getContracts()) {
      if (encoded == null) {
        throw envelopeFailure("risk borrow contract is missing");
      }
      StockBorrowContractViewV1 contract = typedBorrowContract(encoded);
      if (!contractIds.add(contract.borrowId())) {
        throw envelopeFailure("risk borrow contracts contain duplicate identities");
      }
      contracts.add(contract);
    }
    if (!poolBorrowIds.equals(contractIds)) {
      throw envelopeFailure("risk borrow contracts differ from their pools");
    }
    return new RiskAccountProjectionRawV1(
        positionOrder,
        pools,
        contracts,
        borrow.getBorrowDataUnavailable(),
        requireTypedNonNegative(value.getActiveRiskOrderCount(), "activeRiskOrderCount"),
        requireTypedNonNegative(borrow.getRecalledContractCount(), "recalledContractCount"),
        requireTypedNonNegative(
            borrow.getBuyInRequiredContractCount(), "buyInRequiredContractCount"));
  }

  private static List<CircuitBreakerEvidenceV1> typedCircuitBreakers(
      sxb.protocol.SxbRiskRiskCircuitBreakerViewV1T[] values, ObservationV1 observation) {
    if (values == null || values.length > 4_096) {
      throw envelopeFailure("circuit breaker evidence exceeds the response limit");
    }
    List<CircuitBreakerEvidenceV1> parsed = new ArrayList<CircuitBreakerEvidenceV1>(values.length);
    String previousInstrumentId = null;
    for (sxb.protocol.SxbRiskRiskCircuitBreakerViewV1T value : values) {
      if (value == null) {
        throw envelopeFailure("circuit breaker evidence is missing");
      }
      CircuitBreakerEvidenceV1 evidence =
          new CircuitBreakerEvidenceV1(
              requireTypedText(value.getInstrumentId(), "instrumentId"),
              requireTypedNonNegative(value.getEvaluationDay(), "evaluationDay"),
              requireTypedNonNegative(value.getEvaluationTick(), "evaluationTick"),
              Math.toIntExact(value.getStateSchemaVersion()),
              requireTypedText(value.getPolicyId(), "policyId"),
              Math.toIntExact(value.getPolicySchemaVersion()),
              value.getAbnormalTickMoveBpsRaw(),
              Math.toIntExact(value.getVolatilityMultiple()),
              Math.toIntExact(value.getVolatilityLookbackTicks()),
              value.getPauseTicks(),
              value.getDailyLimitMoveBpsRaw(),
              value.getMultiDayLimitMoveBpsRaw(),
              value.getCooldownDays(),
              value.getHasLastTick() ? Long.valueOf(value.getLastTick()) : null,
              value.getHasLastDay() ? Long.valueOf(value.getLastDay()) : null,
              value.getHasLastAcceptedTick() ? Long.valueOf(value.getLastAcceptedTick()) : null,
              value.getHasLastAcceptedRiskPriceRaw()
                  ? Long.valueOf(value.getLastAcceptedRiskPriceRaw())
                  : null,
              value.getHasLastAcceptedBidRaw() ? Long.valueOf(value.getLastAcceptedBidRaw()) : null,
              value.getHasLastAcceptedAskRaw() ? Long.valueOf(value.getLastAcceptedAskRaw()) : null,
              value.getHasLastObservedPriceRaw()
                  ? Long.valueOf(value.getLastObservedPriceRaw())
                  : null,
              value.getHasCurrentDayReferencePriceRaw()
                  ? Long.valueOf(value.getCurrentDayReferencePriceRaw())
                  : null,
              Math.toIntExact(value.getRecentMoveSampleCount()),
              value.getRecentNormalVolatilityBpsRaw(),
              value.getHasLatestRecentMoveBpsRaw()
                  ? Long.valueOf(value.getLatestRecentMoveBpsRaw())
                  : null,
              value.getHasPausedUntilTick() ? Long.valueOf(value.getPausedUntilTick()) : null,
              value.getHasDailyLimitDay() ? Long.valueOf(value.getDailyLimitDay()) : null,
              value.getHasCooldownUntilDay() ? Long.valueOf(value.getCooldownUntilDay()) : null,
              value.getCurrentlyPaused(),
              value.getCurrentlyDailyLimited(),
              value.getCurrentlyInCooldown(),
              CircuitBreakerModeV1.valueOf(
                  requireTypedText(value.getCurrentMode(), "currentMode")));
      if (evidence.evaluationDay() != observation.dayId
          || evidence.evaluationTick() != observation.tick) {
        throw envelopeFailure("circuit breaker evidence is outside its observation");
      }
      if (previousInstrumentId != null
          && previousInstrumentId.compareTo(evidence.instrumentId()) >= 0) {
        throw envelopeFailure("circuit breaker evidence must be sorted and unique");
      }
      previousInstrumentId = evidence.instrumentId();
      parsed.add(evidence);
    }
    return Collections.unmodifiableList(parsed);
  }

  private static sxb.protocol.SxbCompanyValuationValuationMetricRequestV1T
      typedValuationMetricRequest(CompanyValuationQueryV1.MetricV1 source) {
    sxb.protocol.SxbCompanyValuationValuationMetricRequestV1T output =
        new sxb.protocol.SxbCompanyValuationValuationMetricRequestV1T();
    output.setKnownSumMinorUnits(source.knownSumMinorUnits());
    output.setSourceCount(source.sourceCount());
    output.setPresentSourceCount(source.presentSourceCount());
    return output;
  }

  private static CompanyValuationReadViewV1 typedCompanyValuation(
      sxb.protocol.SxbOp057ReadCompanyValuationResultV1T result, CompanyValuationQueryV1 query) {
    if (result == null
        || !query.instrumentId().equals(result.getInstrumentId())
        || result.getFinancial() == null
        || result.getValuationGap() == null
        || result.getSignalBalance() == null) {
      throw envelopeFailure("typed company valuation payload is incomplete");
    }
    sxb.protocol.SxbCompanyValuationFinancialProjectionViewV1T financialValue =
        result.getFinancial();
    if (financialValue.getIncome() == null || financialValue.getUpkeep() == null) {
      throw envelopeFailure("company financial projection metrics are missing");
    }
    CompanyFinancialProjectionReadViewV1.MetricV1 income =
        typedCompanyFinancialMetric(financialValue.getIncome());
    CompanyFinancialProjectionReadViewV1.MetricV1 upkeep =
        typedCompanyFinancialMetric(financialValue.getUpkeep());
    CompanyFinancialProjectionReadViewV1 financial;
    try {
      financial =
          new CompanyFinancialProjectionReadViewV1(
              income,
              upkeep,
              financialValue.getHasOperatingResultMinorUnits()
                  ? Long.valueOf(financialValue.getOperatingResultMinorUnits())
                  : null,
              financialValue.getHasMarketCapMinorUnits()
                  ? Long.valueOf(financialValue.getMarketCapMinorUnits())
                  : null,
              financialValue.getHasAssetBaseMinorUnits()
                  ? Long.valueOf(financialValue.getAssetBaseMinorUnits())
                  : null,
              financialValue.getHasSharesOutstandingUnits()
                  ? Long.valueOf(financialValue.getSharesOutstandingUnits())
                  : null,
              financialValue.getMarketCapScaled(),
              financialValue.getHasScaledCurrentRemainingLossMinorUnits()
                  ? Long.valueOf(financialValue.getScaledCurrentRemainingLossMinorUnits())
                  : null,
              financialValue.getHasScaledOneDayIncomeLossMinorUnits()
                  ? Long.valueOf(financialValue.getScaledOneDayIncomeLossMinorUnits())
                  : null,
              financialValue.getHasScaledSixtyDayIncomeLossMinorUnits()
                  ? Long.valueOf(financialValue.getScaledSixtyDayIncomeLossMinorUnits())
                  : null,
              financialValue.getHasScaledOneHundredTwentyDayIncomeLossMinorUnits()
                  ? Long.valueOf(financialValue.getScaledOneHundredTwentyDayIncomeLossMinorUnits())
                  : null,
              financialValue.getHasScaledPermanentDamageMinorUnits()
                  ? Long.valueOf(financialValue.getScaledPermanentDamageMinorUnits())
                  : null,
              financialValue.getHasScaledRestartCostMinorUnits()
                  ? Long.valueOf(financialValue.getScaledRestartCostMinorUnits())
                  : null);
    } catch (IllegalArgumentException failure) {
      throw envelopeFailure("company financial projection is invalid", failure);
    }
    sxb.protocol.SxbCompanyValuationValuationGapViewV1T gapValue = result.getValuationGap();
    Optional<CompanyValuationGapReadViewV1> gap;
    if (gapValue.getAvailable()) {
      if (gapValue.getUnavailableReason() != null
          || !gapValue.getHasFundamentalReferencePriceRaw()
          || !gapValue.getHasValuationGapPpm()
          || !gapValue.getHasOneDayConvergenceMovePpm()
          || gapValue.getFundamentalReferencePriceRaw() <= 0L) {
        throw envelopeFailure("company valuation gap is inconsistent");
      }
      gap =
          Optional.of(
              new CompanyValuationGapReadViewV1(
                  positivePrice(gapValue.getFundamentalReferencePriceRaw()),
                  gapValue.getValuationGapPpm(),
                  gapValue.getOneDayConvergenceMovePpm()));
    } else {
      if (gapValue.getHasFundamentalReferencePriceRaw()
          || gapValue.getHasValuationGapPpm()
          || gapValue.getHasOneDayConvergenceMovePpm()
          || gapValue.getUnavailableReason() == null) {
        throw envelopeFailure("unavailable company valuation gap is inconsistent");
      }
      gap = Optional.empty();
    }
    sxb.protocol.SxbCompanyValuationSignalBalanceViewV1T signalValue = result.getSignalBalance();
    CompanyValuationReadViewV1.SignalBalanceV1 signals;
    try {
      signals =
          new CompanyValuationReadViewV1.SignalBalanceV1(
              signalValue.getBullishWeightRaw(),
              signalValue.getBearishWeightRaw(),
              Math.toIntExact(signalValue.getBullishSignalCount()),
              Math.toIntExact(signalValue.getBearishSignalCount()),
              Math.toIntExact(signalValue.getNeutralSignalCount()),
              Math.toIntExact(signalValue.getActiveSignalCount()),
              signalValue.getValuationAvailable(),
              signalValue.getValuationContributionRaw());
    } catch (ArithmeticException | IllegalArgumentException failure) {
      throw envelopeFailure("company signal balance is invalid", failure);
    }
    return new CompanyValuationReadViewV1(financial, gap, signals);
  }

  private static CompanyFinancialProjectionReadViewV1.MetricV1 typedCompanyFinancialMetric(
      sxb.protocol.SxbCompanyValuationFinancialMetricViewV1T value) {
    try {
      return new CompanyFinancialProjectionReadViewV1.MetricV1(
          value.getKnownSumMinorUnits(),
          Math.toIntExact(value.getSourceCount()),
          Math.toIntExact(value.getPresentSourceCount()),
          value.getHasCompleteSumMinorUnits()
              ? Long.valueOf(value.getCompleteSumMinorUnits())
              : null);
    } catch (ArithmeticException | IllegalArgumentException failure) {
      throw envelopeFailure("company financial metric is invalid", failure);
    }
  }

  private static CashTradingOrderReadViewV1 typedOrderSnapshot(
      sxb.protocol.SxbOp012OrderSnapshotResultV1T result,
      ObservationV1 responseObservation,
      String accountId,
      String instrumentId,
      String orderId,
      CashTradingOrderScopeV1 requestedScope) {
    if (result == null
        || !accountId.equals(result.getAccountId())
        || !Objects.equals(instrumentId, result.getInstrumentId())
        || !Objects.equals(orderId, result.getOrderId())
        || !requestedScope.name().equals(result.getScope())
        || result.getOrders() == null) {
      throw envelopeFailure("typed order snapshot result does not match its request");
    }
    List<OrderReadViewV1> views = new ArrayList<OrderReadViewV1>(result.getOrders().length);
    String previousOrder = null;
    for (sxb.protocol.SxbOrderSnapshotOrderSnapshotItemV1T item : result.getOrders()) {
      if (item == null || item.getOrder() == null || item.getEvents() == null) {
        throw envelopeFailure("typed order snapshot item is incomplete");
      }
      OrderV2 order = typedOrder(item.getOrder());
      ReservationV1 reservation =
          item.getReservation() == null ? null : typedReservation(item.getReservation());
      List<OrderEventV1> events = new ArrayList<OrderEventV1>(item.getEvents().length);
      for (sxb.protocol.SxbHandleOrderEventViewV1T event : item.getEvents()) {
        events.add(typedOrderEvent(event, order.orderId()));
      }
      if (!order.accountId().equals(accountId)
          || (instrumentId != null && !order.instrumentId().equals(instrumentId))
          || (orderId != null && !order.orderId().equals(orderId))
          || !typedOrderScopeIncludes(requestedScope, order.status())) {
        throw envelopeFailure("typed order snapshot item is outside the request scope");
      }
      String sortKey = order.instrumentId() + "\u0000" + order.orderId();
      if (previousOrder != null && previousOrder.compareTo(sortKey) >= 0) {
        throw envelopeFailure("typed order snapshot orders are not strictly sorted");
      }
      previousOrder = sortKey;
      OrderReadViewV1 view;
      try {
        view = new OrderReadViewV1(order, reservation, events);
      } catch (RuntimeException failure) {
        throw envelopeFailure("typed order snapshot item is inconsistent", failure);
      }
      validateFullOrderReadView(view, responseObservation);
      views.add(view);
    }
    try {
      return new CashTradingOrderReadViewV1(
          coreObservation(responseObservation),
          accountId,
          instrumentId,
          orderId,
          requestedScope,
          views);
    } catch (RuntimeException failure) {
      throw envelopeFailure("typed order snapshot is inconsistent", failure);
    }
  }

  private static boolean typedOrderScopeIncludes(
      CashTradingOrderScopeV1 scope, OrderStatus status) {
    return scope == CashTradingOrderScopeV1.ALL
        || (scope == CashTradingOrderScopeV1.ACTIVE && !status.isTerminal())
        || (scope == CashTradingOrderScopeV1.TERMINAL && status.isTerminal());
  }

  private static CashTradingAccountReadViewV1 typedAccountSnapshot(
      sxb.protocol.SxbOp011AccountSnapshotResultV1T result,
      ObservationV1 responseObservation,
      String accountId) {
    if (result == null
        || !accountId.equals(result.getAccountId())
        || result.getCash() == null
        || result.getPositions() == null
        || result.getOpenReservations() == null
        || result.getRecentFills() == null
        || result.getRecentLedgerEvents() == null
        || result.getRealizedPnl() == null
        || result.getUnrealizedPnlSummary() == null
        || result.getLifecycleTerminalStatuses() == null
        || result.getEvidence() == null) {
      throw envelopeFailure("typed account snapshot payload is incomplete");
    }
    sxb.protocol.SxbAccountSnapshotCashBucketsViewV1T cash = result.getCash();
    long free = requireTypedNonNegative(cash.getFreeMinorUnits(), "freeMinorUnits");
    long reserved =
        requireTypedNonNegative(cash.getReservedOrderMinorUnits(), "reservedOrderMinorUnits");
    long restricted =
        requireTypedNonNegative(cash.getRestrictedShortMinorUnits(), "restrictedShortMinorUnits");
    long holdback =
        requireTypedNonNegative(
            cash.getSettlementHoldbackMinorUnits(), "settlementHoldbackMinorUnits");
    long payable =
        requireTypedNonNegative(cash.getPayableReserveMinorUnits(), "payableReserveMinorUnits");
    long total = requireTypedNonNegative(cash.getTotalMinorUnits(), "totalMinorUnits");
    long expected =
        Math.addExact(
            Math.addExact(Math.addExact(free, reserved), Math.addExact(restricted, holdback)),
            payable);
    if (expected != total) {
      throw envelopeFailure("account cash buckets do not equal their total");
    }
    List<CashTradingAccountReadViewV1.PositionV1> positions =
        new ArrayList<CashTradingAccountReadViewV1.PositionV1>(result.getPositions().length);
    String previousInstrument = null;
    for (sxb.protocol.SxbAccountSnapshotAccountPositionViewV1T value : result.getPositions()) {
      if (value == null || value.getLots() == null || value.getLots().length == 0) {
        throw envelopeFailure("account position must materialize its lots");
      }
      String instrumentId = requireTypedText(value.getInstrumentId(), "instrumentId");
      if (previousInstrument != null && previousInstrument.compareTo(instrumentId) >= 0) {
        throw envelopeFailure("account positions are not strictly sorted by instrument");
      }
      previousInstrument = instrumentId;
      List<CashTradingAccountReadViewV1.LotV1> lots =
          new ArrayList<CashTradingAccountReadViewV1.LotV1>(value.getLots().length);
      String previousLot = null;
      for (sxb.protocol.SxbAccountSnapshotLotViewV1T lotValue : value.getLots()) {
        if (lotValue == null) {
          throw envelopeFailure("account position lot is missing");
        }
        CashTradingAccountReadViewV1.LotV1 lot =
            new CashTradingAccountReadViewV1.LotV1(
                requireTypedText(lotValue.getLotId(), "lotId"),
                requireTypedText(lotValue.getInstrumentId(), "lot instrumentId"),
                lotValue.getSignedQuantityUnits(),
                requireTypedNonNegative(lotValue.getOpenedTick(), "openedTick"),
                Money.ofMinorUnits(
                    requireTypedNonNegative(
                        lotValue.getCostPerUnitMinorUnits(), "costPerUnitMinorUnits")),
                requireTypedText(lotValue.getSourceFillId(), "sourceFillId"));
        if (!instrumentId.equals(lot.instrumentId())) {
          throw envelopeFailure("position lot has another instrument");
        }
        String key = lot.openedTick() + "\u0000" + lot.lotId();
        if (previousLot != null && previousLot.compareTo(key) >= 0) {
          throw envelopeFailure("position lots are not strictly sorted");
        }
        previousLot = key;
        lots.add(lot);
      }
      positions.add(
          new CashTradingAccountReadViewV1.PositionV1(
              instrumentId,
              value.getQuantityUnits(),
              Money.ofMinorUnits(value.getCostMinorUnits()),
              value.getLots().length,
              lots));
    }
    List<ReservationV1> reservations = new ArrayList<ReservationV1>();
    String previousReservation = null;
    for (sxb.protocol.SxbHandleReservationViewV1T value : result.getOpenReservations()) {
      ReservationV1 reservation = typedReservation(value);
      if (!accountId.equals(reservation.accountId())
          || reservation.state() != ReservationState.HELD) {
        throw envelopeFailure("account snapshot contains a non-owned or non-held reservation");
      }
      if (previousReservation != null
          && previousReservation.compareTo(reservation.reservationId()) >= 0) {
        throw envelopeFailure("open reservations are not strictly sorted by identity");
      }
      previousReservation = reservation.reservationId();
      reservations.add(reservation);
    }
    List<CashTradingAccountReadViewV1.FillV1> fills =
        new ArrayList<CashTradingAccountReadViewV1.FillV1>(result.getRecentFills().length);
    String previousFill = null;
    long previousFillTick = Long.MAX_VALUE;
    for (sxb.protocol.SxbReadViewFillSummaryV1T value : result.getRecentFills()) {
      if (value == null) {
        throw envelopeFailure("account fill is missing");
      }
      CashTradingAccountReadViewV1.FillV1 fill =
          new CashTradingAccountReadViewV1.FillV1(
              requireTypedText(value.getFillId(), "fillId"),
              requireTypedText(value.getOrderId(), "orderId"),
              requireTypedText(value.getInstrumentId(), "instrumentId"),
              OrderSide.valueOf(requireTypedText(value.getSide(), "side")),
              requireTypedNonNegative(value.getGameDay(), "gameDay"),
              requireTypedNonNegative(value.getTransactionTick(), "transactionTick"),
              positiveQuantity(value.getQuantityUnits()),
              positivePrice(value.getFillPriceRaw()),
              Long.valueOf(requireTypedNonNegative(value.getFeeMinorUnits(), "feeMinorUnits")),
              Long.valueOf(value.getRealizedPnlMinorUnits()),
              FillPositionEffectV1.valueOf(
                  requireTypedText(value.getPositionEffect(), "positionEffect")));
      if (previousFillTick < fill.transactionTick()
          || (previousFillTick == fill.transactionTick()
              && previousFill != null
              && previousFill.compareTo(fill.fillId()) <= 0)) {
        throw envelopeFailure("account recent fills are not in stable reverse order");
      }
      if (fills.size() >= 20) {
        throw envelopeFailure("account snapshot recent fills exceed the protocol limit");
      }
      previousFillTick = fill.transactionTick();
      previousFill = fill.fillId();
      fills.add(fill);
    }
    List<AccountLedgerEventV1> ledgerEvents =
        new ArrayList<AccountLedgerEventV1>(result.getRecentLedgerEvents().length);
    String previousLedgerEvent = null;
    long previousLedgerDay = Long.MAX_VALUE;
    long previousLedgerTick = Long.MAX_VALUE;
    for (sxb.protocol.SxbAccountSnapshotAccountLedgerEventViewV1T value :
        result.getRecentLedgerEvents()) {
      if (value == null) {
        throw envelopeFailure("account ledger event is missing");
      }
      LedgerTransactionKind kind =
          LedgerTransactionKind.valueOf(requireTypedText(value.getKind(), "ledger event kind"));
      AccountLedgerEventV1 event =
          new AccountLedgerEventV1(
              requireTypedText(value.getEventId(), "eventId"),
              kind,
              requireTypedNonNegative(value.getGameDay(), "gameDay"),
              requireTypedNonNegative(value.getTransactionTick(), "transactionTick"),
              value.getInstrumentId(),
              value.getHasQuantityUnits() ? Long.valueOf(value.getQuantityUnits()) : null,
              value.getCashMinorDelta(),
              value.getCashFreeMinorDelta(),
              value.getMarginLoanMinorDelta(),
              value.getDebtMinorDelta(),
              value.getRealizedPnlMinorDelta(),
              value.getDividendIncomeMinorDelta(),
              value.getExpenseMinorDelta());
      if (previousLedgerDay < event.gameDay()
          || (previousLedgerDay == event.gameDay()
              && (previousLedgerTick < event.transactionTick()
                  || (previousLedgerTick == event.transactionTick()
                      && previousLedgerEvent != null
                      && previousLedgerEvent.compareTo(event.eventId()) <= 0)))) {
        throw envelopeFailure("account ledger events are not in stable reverse order");
      }
      if (ledgerEvents.size() >= 40) {
        throw envelopeFailure("account snapshot recent ledger events exceed the protocol limit");
      }
      previousLedgerDay = event.gameDay();
      previousLedgerTick = event.transactionTick();
      previousLedgerEvent = event.eventId();
      ledgerEvents.add(event);
    }
    CashTradingAccountReadViewV1.RealizedPnlV1 realizedPnl =
        typedCoreRealizedPnl(result.getRealizedPnl());
    AccountUnrealizedPnlReadViewV1 unrealized =
        typedUnrealizedPnl(result.getUnrealizedPnlSummary());
    List<CompanyLifecycleTerminalStatusReadViewV1> lifecycleStatuses =
        new ArrayList<CompanyLifecycleTerminalStatusReadViewV1>(
            result.getLifecycleTerminalStatuses().length);
    String previousLifecycle = null;
    for (sxb.protocol.SxbAccountSnapshotLifecycleTerminalStatusViewV1T value :
        result.getLifecycleTerminalStatuses()) {
      if (value == null) {
        throw envelopeFailure("lifecycle terminal status is missing");
      }
      CompanyLifecycleTerminalStatusReadViewV1 status = typedLifecycleTerminalStatus(value);
      if (previousLifecycle != null && previousLifecycle.compareTo(status.instrumentId()) >= 0) {
        throw envelopeFailure("lifecycle terminal statuses are not strictly sorted by instrument");
      }
      previousLifecycle = status.instrumentId();
      lifecycleStatuses.add(status);
    }
    sxb.protocol.SxbAccountSnapshotLiveSnapshotEvidenceV1T evidenceValue = result.getEvidence();
    String evidenceSource = requireTypedText(evidenceValue.getSource(), "evidence source");
    String evidenceHash =
        requireTypedSha256(evidenceValue.getSnapshotStateHash(), "snapshotStateHash");
    if (!"COMMITTED_LIVE_RUNTIME_STATE_HASH".equals(evidenceSource)
        || !evidenceHash.equals(responseObservation.stateHash())) {
      throw envelopeFailure("account evidence identity differs from the response");
    }
    try {
      return new CashTradingAccountReadViewV1(
          coreObservation(responseObservation),
          accountId,
          Money.ofMinorUnits(free),
          Money.ofMinorUnits(reserved),
          Money.ofMinorUnits(restricted),
          Money.ofMinorUnits(holdback),
          Money.ofMinorUnits(payable),
          Money.ofMinorUnits(total),
          positions,
          reservations,
          fills,
          realizedPnl,
          new CashTradingAccountReadViewV1.EvidenceV1(evidenceSource, evidenceHash),
          Long.valueOf(requireTypedNonNegative(cash.getLedgerVersion(), "ledgerVersion")),
          requireTypedText(cash.getLedgerHash(), "ledgerHash"),
          ledgerEvents,
          unrealized,
          lifecycleStatuses);
    } catch (RuntimeException failure) {
      throw envelopeFailure("account snapshot is inconsistent", failure);
    }
  }

  private static CashTradingAccountReadViewV1.RealizedPnlV1 typedCoreRealizedPnl(
      sxb.protocol.SxbReadViewRealizedPnlViewV1T value) {
    if (value == null) {
      throw envelopeFailure("account realized PnL is missing");
    }
    boolean available = value.getAvailable();
    boolean hasValue = value.getHasValueMinorUnits();
    String source = requireTypedText(value.getSource(), "source");
    String unavailableReason = value.getUnavailableReason();
    if (available != hasValue || available == (unavailableReason != null)) {
      throw envelopeFailure("account realized PnL availability and payload disagree");
    }
    try {
      return available
          ? CashTradingAccountReadViewV1.RealizedPnlV1.available(value.getValueMinorUnits(), source)
          : CashTradingAccountReadViewV1.RealizedPnlV1.unavailable(
              source, requireTypedText(unavailableReason, "unavailableReason"));
    } catch (IllegalArgumentException failure) {
      throw envelopeFailure("account realized PnL is invalid", failure);
    }
  }

  private static AccountUnrealizedPnlReadViewV1 typedUnrealizedPnl(
      sxb.protocol.SxbAccountSnapshotUnrealizedPnlSummaryViewV1T value) {
    if (value == null || value.getPositions() == null) {
      throw envelopeFailure("account unrealized PnL summary is missing");
    }
    List<AccountUnrealizedPnlReadViewV1.PositionV1> positions =
        new ArrayList<AccountUnrealizedPnlReadViewV1.PositionV1>(value.getPositions().length);
    String previousInstrument = null;
    for (sxb.protocol.SxbAccountSnapshotUnrealizedPnlPositionViewV1T item : value.getPositions()) {
      if (item == null) {
        throw envelopeFailure("unrealized PnL position is missing");
      }
      String instrumentId = requireTypedText(item.getInstrumentId(), "instrumentId");
      if (previousInstrument != null && previousInstrument.compareTo(instrumentId) >= 0) {
        throw envelopeFailure("unrealized PnL positions are not strictly ordered");
      }
      previousInstrument = instrumentId;
      positions.add(
          new AccountUnrealizedPnlReadViewV1.PositionV1(
              instrumentId,
              item.getHasSignedUnits() ? Long.valueOf(item.getSignedUnits()) : null,
              item.getHasSignedCostMinorUnits()
                  ? Long.valueOf(item.getSignedCostMinorUnits())
                  : null,
              item.getHasLastMarkRaw() ? Long.valueOf(item.getLastMarkRaw()) : null,
              item.getHasMarketValueMinorUnits()
                  ? Long.valueOf(item.getMarketValueMinorUnits())
                  : null,
              item.getHasUnrealizedPnlMinorUnits()
                  ? Long.valueOf(item.getUnrealizedPnlMinorUnits())
                  : null,
              item.getComplete()));
    }
    AccountUnrealizedPnlReadViewV1.DirectionV1 direction =
        AccountUnrealizedPnlReadViewV1.DirectionV1.valueOf(
            requireTypedText(value.getDirection(), "direction"));
    try {
      return new AccountUnrealizedPnlReadViewV1(
          positions,
          value.getHasTotalUnrealizedPnlMinorUnits()
              ? Long.valueOf(value.getTotalUnrealizedPnlMinorUnits())
              : null,
          value.getHasTotalCostBasisMinorUnits()
              ? Long.valueOf(value.getTotalCostBasisMinorUnits())
              : null,
          direction,
          value.getComplete(),
          requireTypedText(value.getReturnPercentText(), "returnPercentText"));
    } catch (IllegalArgumentException failure) {
      throw envelopeFailure("account unrealized PnL summary is invalid", failure);
    }
  }

  private static CompanyLifecycleTerminalStatusReadViewV1 typedLifecycleTerminalStatus(
      sxb.protocol.SxbAccountSnapshotLifecycleTerminalStatusViewV1T value) {
    try {
      return new CompanyLifecycleTerminalStatusReadViewV1(
          requireTypedText(value.getInstrumentId(), "instrumentId"),
          InstrumentStatus.valueOf(
              requireTypedText(value.getInstrumentStatus(), "instrumentStatus")),
          InstrumentAvailability.valueOf(requireTypedText(value.getAvailability(), "availability")),
          value.getHasPositionUnits() ? Long.valueOf(value.getPositionUnits()) : null,
          requireTypedNonNegative(value.getActiveOrderCount(), "activeOrderCount"),
          value.getNormallyTradable(),
          value.getTerminationPending(),
          value.getHasHasResidualPosition()
              ? Boolean.valueOf(value.getHasResidualPosition())
              : null,
          value.getHasBlockedByActiveOrders()
              ? Boolean.valueOf(value.getBlockedByActiveOrders())
              : null,
          value.getHasCashSettlementReady()
              ? Boolean.valueOf(value.getCashSettlementReady())
              : null,
          value.getHasNoResidualPosition() ? Boolean.valueOf(value.getNoResidualPosition()) : null,
          value.getSettled());
    } catch (IllegalArgumentException failure) {
      throw envelopeFailure("lifecycle terminal status is inconsistent", failure);
    }
  }

  /**
   * 将生成 typed 账本交易映射为领域交易。
   *
   * <p>本方法直接从生成 typed 账本交易表映射，不解析 JSON、不重算哈希，平衡、分录与终止围栏由既有值对象校验。
   */
  private static LedgerTransaction typedLedgerTransactionWireV1(
      sxb.protocol.SxbLedgerWireLedgerTransactionWireV1T value, String label) {
    if (value == null) {
      throw formatFailure(label + " is missing");
    }
    try {
      sxb.protocol.SxbLedgerWireLedgerPostingWireV1T[] encodedPostings = value.getPostings();
      if (encodedPostings == null) {
        throw formatFailure(label + " postings are missing");
      }
      List<LedgerPosting> postings = new ArrayList<LedgerPosting>(encodedPostings.length);
      for (sxb.protocol.SxbLedgerWireLedgerPostingWireV1T posting : encodedPostings) {
        if (posting == null) {
          throw formatFailure(label + " posting is missing");
        }
        int postingVersion =
            posting.getHasSettlementCashflowVersion()
                ? Math.toIntExact(posting.getSettlementCashflowVersion())
                : 0;
        postings.add(
            new LedgerPosting(
                enumValue(
                    AccountCode.class,
                    requireTypedText(posting.getAccountCode(), label + " posting accountCode"),
                    label + " posting accountCode"),
                Money.ofMinorUnits(posting.getDebitMinorUnits()),
                Money.ofMinorUnits(posting.getCreditMinorUnits()),
                posting.getInstrumentId(),
                posting.getHasQuantityUnits() ? posting.getQuantityUnits() : 0L,
                posting.getTerminationBatchIdentityHash(),
                postingVersion,
                posting.getMemoKey()));
      }
      int version =
          value.getHasSettlementCashflowVersion()
              ? Math.toIntExact(value.getSettlementCashflowVersion())
              : 0;
      return new LedgerTransaction(
          requireTypedText(value.getTransactionId(), label + " transactionId"),
          requireTypedText(value.getAccountId(), label + " accountId"),
          requireTypedText(value.getIdempotencyKey(), label + " idempotencyKey"),
          requireTypedNonNegative(value.getTick(), label + " tick"),
          enumValue(
              LedgerTransactionKind.class,
              requireTypedText(value.getKind(), label + " kind"),
              label + " kind"),
          enumValue(
              LedgerStatus.class,
              requireTypedText(value.getStatus(), label + " status"),
              label + " status"),
          value.getSourceEventId(),
          value.getSourceBusinessKey(),
          value.getTerminationBatchIdentityHash(),
          version,
          postings);
    } catch (RuntimeException failure) {
      throw formatFailure(label + " is not a valid ledger transaction", failure);
    }
  }

  private static TerminationReceiptViewV1 typedTerminationReceiptView(
      sxb.protocol.SxbTerminationSettlementResultV1T result,
      ObservationV1 responseObservation,
      String expectedAccountId,
      boolean allowReplayed) {
    if (result == null) {
      throw envelopeFailure("termination receipt payload is missing");
    }
    if (!allowReplayed && result.getReplayed()) {
      throw envelopeFailure("persisted termination receipt must not report replay");
    }
    String transactionId = requireTypedText(result.getTransactionId(), "transactionId");
    String auditBatchIdentityHash =
        requireTypedSha256(result.getAuditBatchIdentityHash(), "auditBatchIdentityHash");
    LedgerTransaction transaction =
        typedLedgerTransactionWireV1(
            result.getLedgerTransaction(), "termination receipt ledgerTransaction");
    if (!transaction.transactionId().equals(transactionId)
        || !transaction.accountId().equals(expectedAccountId)
        || transaction.kind() != LedgerTransactionKind.TERMINATION_SETTLEMENT
        || transaction.status() != LedgerStatus.COMMITTED
        || !transaction.terminationBatchIdentityHash().isPresent()
        || !transaction.terminationBatchIdentityHash().get().equals(auditBatchIdentityHash)
        || !transactionId.equals("term-tx-" + auditBatchIdentityHash)
        || !transaction.sourceEventId().orElse("").equals("term-receipt-" + auditBatchIdentityHash)
        || transaction.settlementCashflowVersion().orElse(0) != 1) {
      throw envelopeFailure("termination receipt ledger identity is inconsistent");
    }
    long settledQuantity =
        positiveQuantity(
                requireTypedNonNegative(result.getSettledQuantityUnits(), "settledQuantityUnits"))
            .units();
    Price referencePrice =
        positivePrice(requireTypedPositive(result.getReferencePriceRaw(), "referencePriceRaw"));
    long grossNotional =
        requireTypedNonNegative(result.getGrossNotionalMinorUnits(), "grossNotionalMinorUnits");
    long haircut =
        requireTypedNonNegative(result.getExplicitHaircutMinorUnits(), "explicitHaircutMinorUnits");
    long grossCashflow =
        requireTypedNonNegative(result.getGrossCashflowMinorUnits(), "grossCashflowMinorUnits");
    long carryingAmount =
        requireTypedNonNegative(result.getCarryingAmountMinorUnits(), "carryingAmountMinorUnits");
    long fee =
        requireTypedNonNegative(result.getTerminationFeeMinorUnits(), "terminationFeeMinorUnits");
    long netCashflow = result.getNetCashflowMinorUnits();
    long cashIncrease =
        requireTypedNonNegative(result.getCashIncreaseMinorUnits(), "cashIncreaseMinorUnits");
    long cashDecrease =
        requireTypedNonNegative(result.getCashDecreaseMinorUnits(), "cashDecreaseMinorUnits");
    long debtIncrease =
        requireTypedNonNegative(result.getDebtIncreaseMinorUnits(), "debtIncreaseMinorUnits");
    long realizedPnl = result.getRealizedPnlMinorUnits();
    if (!result.getHasBeforePositionVersion()
        || !result.getHasAfterPositionVersion()
        || result.getBeforePositionHash() == null
        || result.getAfterPositionHash() == null) {
      throw envelopeFailure("termination receipt position evidence is missing");
    }
    long beforeVersion =
        requireTypedPositive(result.getBeforePositionVersion(), "beforePositionVersion");
    long afterVersion =
        requireTypedPositive(result.getAfterPositionVersion(), "afterPositionVersion");
    String beforeHash = requireTypedSha256(result.getBeforePositionHash(), "beforePositionHash");
    String afterHash = requireTypedSha256(result.getAfterPositionHash(), "afterPositionHash");
    try {
      if (afterVersion != Math.addExact(beforeVersion, 1L)
          || grossNotional != Math.multiplyExact(settledQuantity, referencePrice.raw())
          || grossCashflow != Math.subtractExact(grossNotional, haircut)
          || netCashflow != Math.subtractExact(grossCashflow, fee)
          || realizedPnl != Math.subtractExact(grossCashflow, carryingAmount)) {
        throw envelopeFailure("termination receipt economics or position evidence is inconsistent");
      }
      long obligation = netCashflow < 0L ? Math.negateExact(netCashflow) : 0L;
      if (cashIncrease != Math.max(netCashflow, 0L)
          || Math.addExact(cashDecrease, debtIncrease) != obligation) {
        throw envelopeFailure("termination receipt cash waterfall is inconsistent");
      }
    } catch (ArithmeticException overflow) {
      throw envelopeFailure("termination receipt arithmetic overflows", overflow);
    }
    return new TerminationReceiptViewV1(
        responseObservation,
        transactionId,
        auditBatchIdentityHash,
        transaction,
        settledQuantity,
        referencePrice,
        Money.ofMinorUnits(grossNotional),
        Money.ofMinorUnits(haircut),
        Money.ofMinorUnits(grossCashflow),
        Money.ofMinorUnits(carryingAmount),
        Money.ofMinorUnits(fee),
        Money.ofMinorUnits(netCashflow),
        Money.ofMinorUnits(cashIncrease),
        Money.ofMinorUnits(cashDecrease),
        Money.ofMinorUnits(debtIncrease),
        Money.ofMinorUnits(realizedPnl),
        beforeVersion,
        beforeHash,
        afterVersion,
        afterHash);
  }

  private void requireMutationObservation(
      ObservationV1 next, boolean applied, boolean allowClockAdvance) {
    requireMutationObservationBetween(observation, next, applied, allowClockAdvance);
  }

  private static void requireMutationObservationBetween(
      ObservationV1 previous, ObservationV1 next, boolean applied, boolean allowClockAdvance) {
    requireHandleAndObservation(next);
    if (!previous.generation.equals(next.generation)) {
      throw stateFenceFailure("response generation changed");
    }
    if (!allowClockAdvance && (previous.dayId != next.dayId || previous.tick != next.tick)) {
      throw stateFenceFailure("non-advance command changed day or tick");
    }
    if (!allowClockAdvance && previous.ledgerTick != next.ledgerTick) {
      throw stateFenceFailure("non-advance command changed the global ledger tick");
    }
    if (next.ledgerTick < previous.ledgerTick) {
      throw stateFenceFailure("global ledger tick regressed");
    }
    long expectedSequence;
    if (applied) {
      if (previous.sequence == Long.MAX_VALUE) {
        throw stateFenceFailure("sequence exhausted");
      }
      expectedSequence = previous.sequence + 1L;
      if (previous.stateHash.equals(next.stateHash)) {
        throw stateFenceFailure("applied mutation did not change state hash");
      }
    } else {
      expectedSequence = previous.sequence;
      if (!previous.stateHash.equals(next.stateHash)
          || previous.dayId != next.dayId
          || previous.tick != next.tick) {
        throw stateFenceFailure("non-applied command changed authoritative state");
      }
    }
    if (next.sequence != expectedSequence) {
      throw stateFenceFailure("response sequence does not match mutation status");
    }
  }

  private static void requireMarketAdvanceReplayObservationBetween(
      ObservationV1 previous, ObservationV1 next) {
    requireHandleAndObservation(next);
    if (!previous.generation.equals(next.generation)
        || next.sequence < previous.sequence
        || next.ledgerTick < previous.ledgerTick
        || next.dayId < previous.dayId
        || (next.dayId == previous.dayId && next.tick < previous.tick)) {
      throw stateFenceFailure("market advance replay observation regressed or changed generation");
    }
    if (next.sequence == previous.sequence
        && (!previous.stateHash.equals(next.stateHash)
            || previous.dayId != next.dayId
            || previous.tick != next.tick
            || previous.ledgerTick != next.ledgerTick)) {
      throw stateFenceFailure("market advance replay changed state without sequence progress");
    }
    if (next.sequence > previous.sequence && previous.stateHash.equals(next.stateHash)) {
      throw stateFenceFailure("market advance replay advanced sequence without a new state hash");
    }
  }

  private void requireCatalogMutationObservation(
      ObservationV1 next, boolean changed, long expectedSequence) {
    requireHandleAndObservation(next);
    if (changed) {
      if (observation.sequence == Long.MAX_VALUE) {
        throw stateFenceFailure("sequence exhausted");
      }
      if (expectedSequence != observation.sequence || next.sequence != observation.sequence + 1L) {
        throw stateFenceFailure("product catalog mutation sequence is inconsistent");
      }
    } else if (next.sequence > observation.sequence) {
      if (observation.sequence == Long.MAX_VALUE
          || next.sequence != observation.sequence + 1L
          || expectedSequence == Long.MAX_VALUE
          || expectedSequence + 1L != next.sequence) {
        throw stateFenceFailure("product catalog replay sequence is inconsistent");
      }
    } else if (next.sequence < observation.sequence) {
      throw stateFenceFailure("product catalog replay sequence is inconsistent");
    } else if (expectedSequence != observation.sequence
        && (expectedSequence == Long.MAX_VALUE || expectedSequence + 1L != observation.sequence)) {
      throw stateFenceFailure("product catalog replay fence is stale");
    }
    if (!observation.generation.equals(next.generation)
        || observation.dayId != next.dayId
        || observation.tick != next.tick
        || !observation.stateHash.equals(next.stateHash)) {
      throw stateFenceFailure("product catalog mutation changed the runtime observation");
    }
  }

  private static void requireCatalogMutationObservation(
      ObservationV1 before, ObservationV1 next, boolean changed, long expectedSequence) {
    if (before == null || next == null) {
      throw stateFenceFailure("dividend mutation observation is missing");
    }
    if (changed) {
      if (before.sequence == Long.MAX_VALUE
          || expectedSequence != before.sequence
          || next.sequence != before.sequence + 1L) {
        throw stateFenceFailure("dividend mutation sequence is inconsistent");
      }
    } else if (next.sequence > before.sequence) {
      if (before.sequence == Long.MAX_VALUE
          || next.sequence != before.sequence + 1L
          || expectedSequence == Long.MAX_VALUE
          || expectedSequence + 1L != next.sequence) {
        throw stateFenceFailure("dividend replay sequence is inconsistent");
      }
    } else if (next.sequence < before.sequence) {
      throw stateFenceFailure("dividend replay sequence is inconsistent");
    } else if (expectedSequence != before.sequence
        && (expectedSequence == Long.MAX_VALUE || expectedSequence + 1L != before.sequence)) {
      throw stateFenceFailure("dividend replay fence is stale");
    }
    if (!before.generation.equals(next.generation)
        || before.dayId != next.dayId
        || before.tick != next.tick
        || !before.stateHash.equals(next.stateHash)) {
      throw stateFenceFailure("dividend mutation changed the runtime observation");
    }
  }

  private void requireTerminationObservation(
      ObservationV1 next, boolean applied, long expectedSequence) {
    if (applied) {
      if (expectedSequence != observation.sequence) {
        throw stateFenceFailure("applied termination used a stale sequence fence");
      }
      requireMutationObservation(next, true, false);
      return;
    }
    requireHandleAndObservation(next);
    if (!observation.generation.equals(next.generation)
        || expectedSequence > observation.sequence
        || next.sequence < observation.sequence) {
      throw stateFenceFailure("termination replay observation is inconsistent");
    }
    if (next.sequence == observation.sequence
        && (!observation.stateHash.equals(next.stateHash)
            || observation.dayId != next.dayId
            || observation.tick != next.tick)) {
      throw stateFenceFailure("termination replay changed state without sequence progress");
    }
  }

  private static void requireHandleAndObservation(ObservationV1 next) {
    if (next == null) {
      throw envelopeFailure("response observation is missing");
    }
  }

  private static HostRuntimeSnapshotResultV1 typedHostRuntimeSnapshotResult(
      sxb.protocol.SxbOp122ReadHostRuntimeSnapshotResultV1T result,
      ObservationV1 observation,
      String accountId,
      String riskPolicyId) {
    if (result == null) {
      throw envelopeFailure("host runtime snapshot result is missing");
    }
    String revisionKey = requireTypedText(result.getRevisionKey(), "revisionKey");
    byte[] campaignStartConfigurationSnapshot =
        hasSnapshotPayload(result.getCampaignStartConfigurationSnapshot())
            ? wireBytes(
                result.getCampaignStartConfigurationSnapshot(),
                "campaignStartConfigurationSnapshot")
            : null;
    sxb.protocol.SxbHostSnapshotHostMarketSnapshotViewV1T marketView = result.getMarket();
    if (marketView == null) {
      throw envelopeFailure("host runtime market is missing");
    }
    String marketStateHash =
        requireTypedSha256(marketView.getStateHash(), "host runtime market stateHash");
    String primaryInstrumentId =
        requireTypedText(marketView.getPrimaryInstrumentId(), "host runtime primaryInstrumentId");
    sxb.protocol.SxbHostSnapshotHostMarketLaneViewV1T[] laneValues = marketView.getLanes();
    if (laneValues == null) {
      throw envelopeFailure("host runtime market lanes are missing");
    }
    TreeMap<String, FillStagedCommitMarketStateV1> markets =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    for (sxb.protocol.SxbHostSnapshotHostMarketLaneViewV1T laneValue : laneValues) {
      HostMarketLaneV1 lane = typedHostMarketLane(laneValue);
      if (markets.put(lane.instrumentId(), lane.state()) != null) {
        throw envelopeFailure("host runtime market contains a duplicate lane");
      }
    }
    FillStagedCommitMarketStateV1 primary = markets.get(primaryInstrumentId);
    if (primary == null) {
      throw envelopeFailure("host runtime primary instrument is absent from markets");
    }
    Map<String, Price> previousMarks =
        typedPriceMap(result.getPreviousCleanMarks(), "host runtime previousCleanMarks");
    Map<String, List<Price>> recentMarks =
        typedPriceListMap(result.getRecentCleanMarks(), "host runtime recentCleanMarks");
    sxb.protocol.SxbOp011AccountSnapshotResultV1T accountResult =
        asOp011AccountSnapshot(result.getAccount());
    CashTradingAccountReadViewV1 account =
        typedAccountSnapshot(accountResult, observation, accountId);
    sxb.protocol.SxbOp012OrderSnapshotResultV1T orderResult =
        asOp012OrderSnapshot(result.getOrders());
    CashTradingOrderReadViewV1 orders =
        typedOrderSnapshot(
            orderResult, observation, accountId, null, null, CashTradingOrderScopeV1.ALL);
    sxb.protocol.SxbHostSnapshotHostRiskEnvelopeV1T riskView = result.getRisk();
    if (riskView == null) {
      throw envelopeFailure("host runtime risk is missing");
    }
    RiskReadResultV1 risk =
        typedRiskRead(
            riskView.getAvailable()
                ? sxb.protocol.LiveStatus.RISK_AVAILABLE
                : sxb.protocol.LiveStatus.RISK_UNAVAILABLE,
            asOp010RiskResult(riskView.getView()),
            observation,
            accountId,
            riskPolicyId,
            true,
            null);
    sxb.protocol.SxbHostSnapshotHostAccountSummaryV1T summary = result.getAccountSummary();
    if (summary == null) {
      throw envelopeFailure("host runtime account summary is missing");
    }
    long positionValueMinorUnits =
        requireTypedNonNegative(summary.getPositionValueMinorUnits(), "positionValueMinorUnits");
    long availableToWithdrawMinorUnits =
        requireTypedNonNegative(
            summary.getAvailableToWithdrawMinorUnits(), "availableToWithdrawMinorUnits");
    ParsedCompanyProjection companies = typedCompanyProjection(result.getCompanies());
    return new HostRuntimeSnapshotResultV1(
        observation,
        revisionKey,
        campaignStartConfigurationSnapshot,
        marketStateHash,
        markets,
        primary,
        previousMarks,
        recentMarks,
        account,
        orders,
        risk,
        positionValueMinorUnits,
        availableToWithdrawMinorUnits,
        companies.states(),
        companies.byInstrument(),
        companies.newsArchive(),
        companies.industryLedger());
  }

  private static sxb.protocol.SxbOp011AccountSnapshotResultV1T asOp011AccountSnapshot(
      sxb.protocol.SxbAccountSnapshotAccountSnapshotResultV1T source) {
    if (source == null) {
      return null;
    }
    sxb.protocol.SxbOp011AccountSnapshotResultV1T result =
        new sxb.protocol.SxbOp011AccountSnapshotResultV1T();
    result.setAccountId(source.getAccountId());
    result.setCash(source.getCash());
    result.setPositions(source.getPositions());
    result.setOpenReservations(source.getOpenReservations());
    result.setRecentFills(source.getRecentFills());
    result.setRecentLedgerEvents(source.getRecentLedgerEvents());
    result.setRealizedPnl(source.getRealizedPnl());
    result.setUnrealizedPnlSummary(source.getUnrealizedPnlSummary());
    result.setLifecycleTerminalStatuses(source.getLifecycleTerminalStatuses());
    result.setEvidence(source.getEvidence());
    return result;
  }

  private static sxb.protocol.SxbOp012OrderSnapshotResultV1T asOp012OrderSnapshot(
      sxb.protocol.SxbOrderSnapshotOrderSnapshotResultV1T source) {
    if (source == null) {
      return null;
    }
    sxb.protocol.SxbOp012OrderSnapshotResultV1T result =
        new sxb.protocol.SxbOp012OrderSnapshotResultV1T();
    result.setAccountId(source.getAccountId());
    result.setInstrumentId(source.getInstrumentId());
    result.setOrderId(source.getOrderId());
    result.setScope(source.getScope());
    result.setOrders(source.getOrders());
    return result;
  }

  private static sxb.protocol.SxbOp010ReadRiskResultV1T asOp010RiskResult(
      sxb.protocol.SxbRiskRiskReadResultV1T source) {
    if (source == null) {
      return null;
    }
    sxb.protocol.SxbOp010ReadRiskResultV1T result = new sxb.protocol.SxbOp010ReadRiskResultV1T();
    result.setEvaluationStatus(source.getEvaluationStatus());
    result.setRiskStatus(source.getRiskStatus());
    result.setReasonCode(source.getReasonCode());
    result.setRiskPolicyId(source.getRiskPolicyId());
    result.setRiskPolicyHash(source.getRiskPolicyHash());
    result.setSnapshot(source.getSnapshot());
    result.setRiskAccountProjection(source.getRiskAccountProjection());
    result.setCircuitBreakers(source.getCircuitBreakers());
    return result;
  }

  private static HostMarketLaneV1 typedHostMarketLane(
      sxb.protocol.SxbHostSnapshotHostMarketLaneViewV1T value) {
    if (value == null) {
      throw envelopeFailure("host runtime market lane is missing");
    }
    String instrumentId = requireTypedText(value.getInstrumentId(), "instrumentId");
    InstrumentStatus status =
        InstrumentStatus.valueOf(requireTypedText(value.getInstrumentStatus(), "instrumentStatus"));
    InstrumentAvailability availability =
        InstrumentAvailability.valueOf(requireTypedText(value.getAvailability(), "availability"));
    Price executablePrice =
        Price.ofRaw(requireTypedPositive(value.getExecutablePriceRaw(), "executablePriceRaw"));
    LiquiditySnapshot snapshot = typedLiquiditySnapshot(value.getSnapshot());
    LiquidityDayState dayState = typedLiquidityDayState(value.getDayState());
    ImpactState impactState = typedImpactState(value.getImpactState());
    Optional<ParticipantMarketContextV1> participantContext = Optional.empty();
    if (hasSnapshotPayload(value.getParticipantContextSnapshot())) {
      try {
        participantContext =
            Optional.of(
                ParticipantMarketContextBinaryCodecV1.decode(
                    wireBytes(
                        value.getParticipantContextSnapshot(), "participantContextSnapshot")));
      } catch (RuntimeException failure) {
        throw envelopeFailure("participant context binary snapshot is invalid", failure);
      }
    }
    FillStagedCommitMarketStateV1 state =
        new FillStagedCommitMarketStateV1(
            snapshot,
            dayState,
            impactState,
            status,
            availability,
            executablePrice,
            participantContext);
    return new HostMarketLaneV1(instrumentId, state);
  }

  private static LiquiditySnapshot typedLiquiditySnapshot(
      sxb.protocol.SxbHostSnapshotHostLiquiditySnapshotViewV1T value) {
    if (value == null) {
      throw envelopeFailure("host runtime liquidity snapshot is missing");
    }
    return LiquiditySnapshot.create(
        preciseInt(
            requireTypedPositive(value.getSchemaVersion(), "liquidity schemaVersion"),
            "schemaVersion"),
        preciseInt(
            requireTypedPositive(
                value.getCanonicalEncodingVersion(), "liquidity canonicalEncodingVersion"),
            "canonicalEncodingVersion"),
        requireTypedText(value.getInstrumentId(), "liquidity instrumentId"),
        requireTypedNonNegative(value.getTick(), "liquidity tick"),
        requireTypedNonNegative(value.getDayId(), "liquidity dayId"),
        requireTypedText(value.getGenerationId(), "liquidity generationId"),
        Price.ofRaw(requireTypedPositive(value.getCleanMarkRaw(), "cleanMarkRaw")),
        Price.ofRaw(requireTypedPositive(value.getBidRaw(), "bidRaw")),
        Price.ofRaw(requireTypedPositive(value.getAskRaw(), "askRaw")),
        RateBps.ofMinorUnits(requireTypedNonNegative(value.getSpreadBps(), "spreadBps")),
        RateBps.ofMinorUnits(
            requireTypedNonNegative(value.getEffectiveSpreadBps(), "effectiveSpreadBps")),
        Quantity.ofUnits(requireTypedPositive(value.getLotSizeUnits(), "lotSizeUnits")),
        Quantity.ofUnits(
            requireTypedNonNegative(value.getBaseVolumeAtOpenUnits(), "baseVolumeAtOpenUnits")),
        Quantity.ofUnits(requireTypedNonNegative(value.getTickBudgetUnits(), "tickBudgetUnits")),
        Quantity.ofUnits(
            requireTypedNonNegative(value.getDailyPlayerBudgetUnits(), "dailyPlayerBudgetUnits")),
        Quantity.ofUnits(
            requireTypedNonNegative(
                value.getDailyPlayerConsumedUnits(), "dailyPlayerConsumedUnits")),
        RateBps.ofMinorUnits(value.getPermanentImpact()),
        RateBps.ofMinorUnits(
            requireTypedNonNegative(value.getTemporaryImpactCapBps(), "temporaryImpactCapBps")),
        RateBps.ofMinorUnits(
            requireTypedNonNegative(value.getPermanentImpactCapBps(), "permanentImpactCapBps")),
        RateBps.ofMinorUnits(value.getInventoryPressureBps()),
        RateBps.ofMinorUnits(
            requireTypedNonNegative(value.getInventoryPressureCapBps(), "inventoryPressureCapBps")),
        requireTypedNonNegative(value.getImpactStateVersion(), "impactStateVersion"),
        requireTypedText(value.getImpactStateHash(), "impactStateHash"),
        requireTypedNonNegative(value.getLiquidityPolicyVersion(), "liquidityPolicyVersion"),
        requireTypedText(value.getLiquidityPolicyHash(), "liquidityPolicyHash"),
        requireTypedText(value.getMarketBaseSnapshotHash(), "marketBaseSnapshotHash"),
        requireTypedText(value.getParticipantOpenInputId(), "participantOpenInputId"),
        requireTypedText(value.getParticipantOpenInputHash(), "participantOpenInputHash"),
        requireTypedText(value.getParticipantLiquidityInputId(), "participantLiquidityInputId"),
        requireTypedText(value.getParticipantLiquidityInputHash(), "participantLiquidityInputHash"),
        requireTypedNonNegative(value.getStateVersion(), "stateVersion"));
  }

  private static LiquidityDayState typedLiquidityDayState(
      sxb.protocol.SxbHostSnapshotHostLiquidityDayStateViewV1T value) {
    if (value == null) {
      throw envelopeFailure("host runtime liquidity day state is missing");
    }
    return LiquidityDayState.create(
        preciseInt(
            requireTypedPositive(value.getSchemaVersion(), "day state schemaVersion"),
            "schemaVersion"),
        preciseInt(
            requireTypedPositive(
                value.getCanonicalEncodingVersion(), "day state canonicalEncodingVersion"),
            "canonicalEncodingVersion"),
        requireTypedText(value.getInstrumentId(), "day state instrumentId"),
        requireTypedNonNegative(value.getDayId(), "day state dayId"),
        requireTypedText(value.getGenerationId(), "day state generationId"),
        requireTypedNonNegative(value.getLiquidityPolicyVersion(), "liquidityPolicyVersion"),
        requireTypedText(value.getLiquidityPolicyHash(), "liquidityPolicyHash"),
        requireTypedText(value.getParticipantOpenInputId(), "participantOpenInputId"),
        requireTypedText(value.getParticipantOpenInputHash(), "participantOpenInputHash"),
        Quantity.ofUnits(
            requireTypedNonNegative(value.getBaseVolumeAtOpenUnits(), "baseVolumeAtOpenUnits")),
        preciseInt(requireTypedPositive(value.getTicksPerDay(), "ticksPerDay"), "ticksPerDay"),
        requireTypedNonNegative(
            value.getTickAllocationPolicyVersion(), "tickAllocationPolicyVersion"),
        requireTypedText(value.getTickAllocationPolicyHash(), "tickAllocationPolicyHash"),
        typedQuantities(value.getTickCumulativeBudgetUnits(), "tickCumulativeBudgetUnits"),
        typedQuantities(value.getTickBudgetUnits(), "tickBudgetUnits"),
        requireTypedText(value.getTickAllocationCurveHash(), "tickAllocationCurveHash"),
        RatePpm.ofUnitInterval(
            requireTypedNonNegative(
                value.getEffectivePlayerParticipationPpm(), "effectivePlayerParticipationPpm")),
        Quantity.ofUnits(
            requireTypedNonNegative(value.getDailyPlayerBudgetUnits(), "dailyPlayerBudgetUnits")),
        Quantity.ofUnits(
            requireTypedNonNegative(
                value.getDailyPlayerConsumedUnits(), "dailyPlayerConsumedUnits")),
        typedQuantities(value.getTickConsumedUnits(), "tickConsumedUnits"),
        requireTypedNonNegative(value.getTickCursor(), "tickCursor"),
        requireTypedNonNegative(value.getLastCommittedFillSeq(), "lastCommittedFillSeq"),
        requireTypedNonNegative(value.getStateVersion(), "stateVersion"));
  }

  private static ImpactState typedImpactState(
      sxb.protocol.SxbHostSnapshotHostImpactStateViewV1T value) {
    if (value == null) {
      throw envelopeFailure("host runtime impact state is missing");
    }
    return ImpactState.create(
        preciseInt(
            requireTypedPositive(value.getSchemaVersion(), "impact schemaVersion"),
            "schemaVersion"),
        preciseInt(
            requireTypedPositive(
                value.getCanonicalEncodingVersion(), "impact canonicalEncodingVersion"),
            "canonicalEncodingVersion"),
        requireTypedText(value.getInstrumentId(), "impact instrumentId"),
        RateBps.ofMinorUnits(value.getPermanentImpact()),
        RateBps.ofMinorUnits(
            requireTypedNonNegative(value.getPermanentImpactCapBps(), "permanentImpactCapBps")),
        RateBps.ofMinorUnits(value.getInventoryPressureBps()),
        RateBps.ofMinorUnits(
            requireTypedNonNegative(value.getInventoryPressureCapBps(), "inventoryPressureCapBps")),
        Optional.ofNullable(
            nullableTypedNonBlank(value.getLastPressureInputHash(), "lastPressureInputHash")),
        Optional.ofNullable(
            nullableTypedNonBlank(value.getLastPressureFillId(), "lastPressureFillId")),
        requireTypedNonNegative(value.getLastDecayTick(), "lastDecayTick"),
        requireTypedNonNegative(value.getLastFillSeq(), "lastFillSeq"),
        requireTypedText(value.getMathAlgorithmVersion(), "mathAlgorithmVersion"),
        requireTypedNonNegative(value.getStateVersion(), "stateVersion"));
  }

  private static List<Quantity> typedQuantities(long[] values, String label) {
    if (values == null) {
      throw envelopeFailure(label + " are missing");
    }
    List<Quantity> result = new ArrayList<Quantity>(values.length);
    for (long value : values) {
      result.add(Quantity.ofUnits(requireTypedNonNegative(value, label)));
    }
    return result;
  }

  private static Map<String, Price> typedPriceMap(
      sxb.protocol.SxbMapEntryLongV1T[] entries, String label) {
    if (entries == null) {
      throw envelopeFailure(label + " is missing");
    }
    TreeMap<String, Price> result = new TreeMap<String, Price>();
    for (sxb.protocol.SxbMapEntryLongV1T entry : entries) {
      if (entry == null) {
        throw envelopeFailure(label + " contains a null entry");
      }
      String key = requireTypedText(entry.getKey(), label + " key");
      Price price = Price.ofRaw(requireTypedPositive(entry.getValue(), label + " value"));
      if (result.put(key, price) != null) {
        throw envelopeFailure(label + " contains a duplicate key");
      }
    }
    return Collections.unmodifiableMap(result);
  }

  private static Map<String, List<Price>> typedPriceListMap(
      sxb.protocol.SxbMapEntryArrayLongV1T[] entries, String label) {
    if (entries == null) {
      throw envelopeFailure(label + " is missing");
    }
    TreeMap<String, List<Price>> result = new TreeMap<String, List<Price>>();
    for (sxb.protocol.SxbMapEntryArrayLongV1T entry : entries) {
      if (entry == null || entry.getValue() == null) {
        throw envelopeFailure(label + " contains an incomplete entry");
      }
      String key = requireTypedText(entry.getKey(), label + " key");
      List<Price> prices = new ArrayList<Price>(entry.getValue().length);
      for (long value : entry.getValue()) {
        prices.add(Price.ofRaw(requireTypedPositive(value, label + " value")));
      }
      if (result.put(key, Collections.unmodifiableList(prices)) != null) {
        throw envelopeFailure(label + " contains a duplicate key");
      }
    }
    return Collections.unmodifiableMap(result);
  }

  private static ParsedCompanyProjection typedCompanyProjection(
      sxb.protocol.SxbHostSnapshotHostCompaniesViewV1T value) {
    if (value == null || value.getStates() == null || value.getNewsEntries() == null) {
      throw envelopeFailure("host runtime companies view is incomplete");
    }
    List<CompanyLifecycleStateV1> states =
        new ArrayList<CompanyLifecycleStateV1>(value.getStates().length);
    TreeMap<String, CompanyLifecycleStateV1> byInstrument =
        new TreeMap<String, CompanyLifecycleStateV1>();
    for (sxb.protocol.SxbHostSnapshotHostCompanyLifecycleStateViewV1T stateValue :
        value.getStates()) {
      ParsedCompanyState parsed = typedCompanyLifecycleState(stateValue);
      states.add(parsed.state());
      if (byInstrument.put(parsed.instrumentId(), parsed.state()) != null) {
        throw envelopeFailure("host runtime companies contain a duplicate instrument");
      }
    }
    List<CompanyNewsArchiveEntryV1> news =
        new ArrayList<CompanyNewsArchiveEntryV1>(value.getNewsEntries().length);
    for (sxb.protocol.SxbHostSnapshotHostCompanyNewsEntryViewV1T newsValue :
        value.getNewsEntries()) {
      news.add(typedCompanyNewsEntry(newsValue));
    }
    Optional<IndustryDisruptionLedgerSnapshotV1> ledger =
        value.getIndustryDisruption() == null
            ? Optional.<IndustryDisruptionLedgerSnapshotV1>empty()
            : Optional.of(typedIndustryDisruptionLedger(value.getIndustryDisruption()));
    return new ParsedCompanyProjection(
        Collections.unmodifiableList(states),
        Collections.unmodifiableMap(byInstrument),
        value.getBound()
            ? Optional.of(new CompanyNewsArchiveSnapshotV1(news))
            : Optional.<CompanyNewsArchiveSnapshotV1>empty(),
        ledger);
  }

  private static ParsedCompanyState typedCompanyLifecycleState(
      sxb.protocol.SxbHostSnapshotHostCompanyLifecycleStateViewV1T value) {
    if (value == null || value.getIdentity() == null) {
      throw envelopeFailure("host runtime company lifecycle state is incomplete");
    }
    sxb.protocol.SxbHostSnapshotHostCompanyIdentityViewV1T identityValue = value.getIdentity();
    Optional<CompanyCatalogOriginV1> origin = Optional.empty();
    if (identityValue.getCatalogOrigin() != null) {
      sxb.protocol.SxbHostSnapshotHostCompanyCatalogOriginViewV1T source =
          identityValue.getCatalogOrigin();
      origin =
          Optional.of(
              new CompanyCatalogOriginV1(
                  requireTypedText(source.getSourceModId(), "sourceModId"),
                  requireTypedText(source.getFactionId(), "factionId"),
                  requireTypedText(source.getCategoryId(), "categoryId"),
                  requireTypedText(source.getProfileId(), "profileId")));
    }
    CompanyIdentityV1 identity =
        CompanyIdentityV1.fromCanonicalFields(
            requireTypedText(identityValue.getCompanyId(), "companyId"),
            enumFromSchemaCode(
                CompanyAggregationKindV1.class,
                sxb.protocol.SxbEnumCoreCompanyAggregationKindV1.names,
                identityValue.getAggregationKind(),
                "company aggregationKind"),
            requireTypedText(identityValue.getFactionId(), "factionId"),
            requireTypedText(identityValue.getNormalizedSector(), "normalizedSector"),
            Optional.ofNullable(
                nullableTypedNonBlank(
                    identityValue.getIndependentMarketId(), "independentMarketId")),
            requireTypedNonNegative(identityValue.getGeneration(), "generation"),
            requireTypedText(identityValue.getDisplayNameKey(), "displayNameKey"),
            origin);
    List<String> coveredMarketIds =
        typedStringList(value.getCoveredMarketIds(), "coveredMarketIds");
    List<String> missingMarketIds =
        typedStringList(value.getMissingMarketIds(), "missingMarketIds");
    if (value.getMarketObservations() == null || value.getBlockers() == null) {
      throw envelopeFailure("host runtime company collections are missing");
    }
    List<CompanyMarketObservationV1> observations =
        new ArrayList<CompanyMarketObservationV1>(value.getMarketObservations().length);
    for (sxb.protocol.SxbHostSnapshotHostCompanyMarketObservationViewV1T item :
        value.getMarketObservations()) {
      if (item == null) {
        throw envelopeFailure("host runtime company market observation is missing");
      }
      observations.add(
          new CompanyMarketObservationV1(
              requireTypedText(item.getMarketId(), "marketId"),
              requireTypedText(item.getMarketInstanceId(), "marketInstanceId"),
              requireTypedText(item.getMarketFingerprintHash(), "marketFingerprintHash"),
              Optional.ofNullable(
                  nullableTypedNonBlank(item.getOwnerFactionId(), "ownerFactionId")),
              enumFromSchemaCode(
                  CompanyMarketOwnership.class,
                  sxb.protocol.SxbEnumCoreCompanyMarketOwnershipV1.names,
                  item.getOwnership(),
                  "company market ownership"),
              enumFromSchemaCode(
                  CompanyMarketVisibility.class,
                  sxb.protocol.SxbEnumCoreCompanyMarketVisibilityV1.names,
                  item.getVisibility(),
                  "company market visibility"),
              requireTypedText(item.getNormalizedSector(), "normalizedSector"),
              item.getSectorClassified(),
              RatePpm.ofUnitInterval(requireTypedNonNegative(item.getCoveragePpm(), "coveragePpm")),
              requireTypedNonNegative(item.getEconomicFlowProxy(), "economicFlowProxy"),
              requireTypedNonNegative(item.getAssetProxy(), "assetProxy"),
              item.getReadable(),
              item.getActiveEconomy(),
              requireTypedNonNegative(item.getMarketGeneration(), "marketGeneration"),
              item.getReplacementEvidence()));
    }
    Set<CompanyLifecycleBlockerV1> blockers = new LinkedHashSet<CompanyLifecycleBlockerV1>();
    for (int code : value.getBlockers()) {
      blockers.add(
          enumFromSchemaCode(
              CompanyLifecycleBlockerV1.class,
              sxb.protocol.SxbEnumCoreCompanyLifecycleBlockerV1.names,
              code,
              "company lifecycle blocker"));
    }
    CompanyLifecycleStateV1 state =
        new CompanyLifecycleStateV1(
            identity,
            enumFromSchemaCode(
                MarketExistence.class,
                sxb.protocol.SxbEnumCoreMarketExistenceV1.names,
                value.getMarketExistence(),
                "company market existence"),
            enumFromSchemaCode(
                ObservationQuality.class,
                sxb.protocol.SxbEnumCoreObservationQualityV1.names,
                value.getObservationQuality(),
                "company observation quality"),
            enumFromSchemaCode(
                HistoryMaturity.class,
                sxb.protocol.SxbEnumCoreHistoryMaturityV1.names,
                value.getHistoryMaturity(),
                "company history maturity"),
            enumFromSchemaCode(
                OwnershipReview.class,
                sxb.protocol.SxbEnumCoreOwnershipReviewV1.names,
                value.getOwnershipReview(),
                "company ownership review"),
            enumFromSchemaCode(
                InstrumentLifecycle.class,
                sxb.protocol.SxbEnumCoreInstrumentLifecycleV1.names,
                value.getInstrumentLifecycle(),
                "company instrument lifecycle"),
            value.getListed(),
            requireTypedNonNegative(value.getLifecycleVersion(), "lifecycleVersion"),
            preciseInt(value.getValidObservationWindows(), "validObservationWindows"),
            preciseInt(
                value.getConsecutiveCompletePresentScans(), "consecutiveCompletePresentScans"),
            preciseInt(
                value.getConsecutiveCompleteMissingScans(), "consecutiveCompleteMissingScans"),
            preciseInt(value.getConsecutiveRebirthScans(), "consecutiveRebirthScans"),
            preciseInt(
                value.getConsecutiveOwnershipStableScans(), "consecutiveOwnershipStableScans"),
            preciseInt(value.getConsecutiveBelowDelistScans(), "consecutiveBelowDelistScans"),
            value.getLastValidObservationGameDay(),
            Optional.ofNullable(
                nullableTypedNonBlank(
                    value.getLastSourceObservationHash(), "lastSourceObservationHash")),
            requireTypedText(value.getMarketFingerprintSetHash(), "marketFingerprintSetHash"),
            requireTypedText(value.getOwnershipEvidenceHash(), "ownershipEvidenceHash"),
            RatePpm.ofUnitInterval(requireTypedNonNegative(value.getCoveragePpm(), "coveragePpm")),
            requireTypedNonNegative(value.getEconomicFlowProxy(), "economicFlowProxy"),
            requireTypedNonNegative(value.getAssetProxy(), "assetProxy"),
            coveredMarketIds,
            observations,
            new TreeSet<String>(missingMarketIds),
            blockers,
            requireTypedText(value.getPolicyHash(), "policyHash"));
    return new ParsedCompanyState(requireTypedText(value.getInstrumentId(), "instrumentId"), state);
  }

  private static CompanyNewsArchiveEntryV1 typedCompanyNewsEntry(
      sxb.protocol.SxbHostSnapshotHostCompanyNewsEntryViewV1T value) {
    if (value == null) {
      throw envelopeFailure("host runtime company news entry is missing");
    }
    String signalKind = nullableTypedNonBlank(value.getSignalKind(), "signalKind");
    String lifecycleReason = nullableTypedNonBlank(value.getLifecycleReason(), "lifecycleReason");
    PublicMarketSignalKindV1 kind =
        signalKind == null ? null : PublicMarketSignalKindV1.valueOf(signalKind);
    org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1 reason =
        lifecycleReason == null
            ? null
            : org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1.valueOf(
                lifecycleReason);
    OptionalLong pressure =
        value.getHasEffectivePressureDeltaBps()
            ? OptionalLong.of(value.getEffectivePressureDeltaBps())
            : OptionalLong.empty();
    return CompanyNewsArchiveEntryV1.restore(
        requireTypedText(value.getCompanyId(), "companyId"),
        Optional.ofNullable(nullableTypedNonBlank(value.getMarketId(), "marketId")),
        requireTypedNonNegative(value.getGameDay(), "gameDay"),
        requireTypedNonNegative(value.getTick(), "tick"),
        CompanyNewsArchiveEntryV1.KindV1.valueOf(
            requireTypedText(value.getKind(), "company news kind")),
        requireTypedText(value.getSourceId(), "sourceId"),
        requireTypedText(value.getSourceHash(), "sourceHash"),
        Optional.ofNullable(kind),
        pressure,
        Optional.ofNullable(reason));
  }

  private static IndustryDisruptionLedgerSnapshotV1 typedIndustryDisruptionLedger(
      sxb.protocol.SxbHostSnapshotHostIndustryDisruptionLedgerViewV1T value) {
    if (value == null || value.getFacilities() == null) {
      throw envelopeFailure("host runtime industry disruption ledger is incomplete");
    }
    List<IndustryDisruptionFacilityEvidenceV1> facilities =
        new ArrayList<IndustryDisruptionFacilityEvidenceV1>(value.getFacilities().length);
    for (sxb.protocol.SxbHostSnapshotHostIndustryDisruptionFacilityViewV1T facility :
        value.getFacilities()) {
      if (facility == null) {
        throw envelopeFailure("host runtime disruption facility is missing");
      }
      facilities.add(
          IndustryDisruptionFacilityEvidenceV1.of(
              requireTypedText(facility.getFacilityId(), "facilityId"),
              facility.getHasMonthlyIncomeMinorUnits()
                  ? OptionalLong.of(facility.getMonthlyIncomeMinorUnits())
                  : OptionalLong.empty(),
              facility.getHasRemainingDisruptedDaysMilli()
                  ? OptionalLong.of(facility.getRemainingDisruptedDaysMilli())
                  : OptionalLong.empty(),
              facility.getHasPermanentDamageMinorUnits()
                  ? OptionalLong.of(facility.getPermanentDamageMinorUnits())
                  : OptionalLong.empty(),
              facility.getHasRestartCostMinorUnits()
                  ? OptionalLong.of(facility.getRestartCostMinorUnits())
                  : OptionalLong.empty(),
              facility.getFunctional(),
              facility.getDisrupted()));
    }
    return new IndustryDisruptionLedgerSnapshotV1(value.getLastGameDay(), facilities);
  }

  private static String nullableTypedNonBlank(String value, String label) {
    if (value == null) {
      return null;
    }
    if (value.trim().isEmpty()) {
      throw envelopeFailure(label + " must not be blank");
    }
    return value;
  }

  private static <E extends Enum<E>> E enumFromSchemaCode(
      Class<E> type, String[] names, int code, String label) {
    if (names == null || code < 0 || code >= names.length) {
      throw envelopeFailure(label + " code is unsupported: " + code);
    }
    String generated = names[code];
    StringBuilder javaName = new StringBuilder(generated.length() + 4);
    for (int index = 0; index < generated.length(); index++) {
      char current = generated.charAt(index);
      if (index > 0 && Character.isUpperCase(current)) {
        javaName.append('_');
      }
      javaName.append(Character.toUpperCase(current));
    }
    try {
      return Enum.valueOf(type, javaName.toString());
    } catch (IllegalArgumentException failure) {
      throw envelopeFailure(label + " code is unsupported: " + generated, failure);
    }
  }

  private static HostRuntimePriceHistoryResultV1 typedHostRuntimePriceHistoryResult(
      sxb.protocol.SxbOp124ReadHostRuntimePriceHistoryResultV1T result,
      ObservationV1 observation,
      String instrumentId,
      int maximumSamples) {
    if (result == null) {
      throw envelopeFailure("host runtime price history result is missing");
    }
    if (!instrumentId.equals(requireTypedText(result.getInstrumentId(), "instrumentId"))) {
      throw envelopeFailure("host runtime price history instrument differs from request");
    }
    sxb.protocol.SxbHostSnapshotHostPriceSampleViewV1T[] values = result.getSamples();
    if (values == null) {
      throw envelopeFailure("host runtime price history samples are missing");
    }
    List<CommittedPriceSampleV1> samples = new ArrayList<CommittedPriceSampleV1>();
    for (sxb.protocol.SxbHostSnapshotHostPriceSampleViewV1T value : values) {
      if (value == null) {
        throw envelopeFailure("host runtime price sample is missing");
      }
      long dayId = requireTypedNonNegative(value.getDayId(), "dayId");
      long tick = requireTypedNonNegative(value.getTick(), "tick");
      long priceRaw = requireTypedPositive(value.getPriceRaw(), "priceRaw");
      long volume =
          requireTypedNonNegative(
              value.getMarketActivityVolumeUnits(), "marketActivityVolumeUnits");
      boolean hasHigh = value.getHasSessionHighRaw();
      boolean hasLow = value.getHasSessionLowRaw();
      if (hasHigh != hasLow) {
        throw envelopeFailure(
            "host runtime price sample session high and low must be provided together");
      }
      long sessionHigh = 0L;
      long sessionLow = 0L;
      if (hasHigh) {
        sessionHigh = requireTypedPositive(value.getSessionHighRaw(), "sessionHighRaw");
        sessionLow = requireTypedPositive(value.getSessionLowRaw(), "sessionLowRaw");
      }
      samples.add(
          new CommittedPriceSampleV1(
              dayId, tick, Price.ofRaw(priceRaw), volume, sessionHigh, sessionLow));
    }
    if (samples.size() > maximumSamples) {
      throw envelopeFailure("host runtime price history returned more than requested");
    }
    return new HostRuntimePriceHistoryResultV1(observation, Collections.unmodifiableList(samples));
  }

  private static TerminationSettlementResultV1 typedNpcTerminationReceipt(
      sxb.protocol.SxbOp123ExecuteNpcTerminationResultV1T payload,
      int status,
      String accountId,
      String instrumentId,
      String idempotencyKey) {
    if (payload == null) {
      throw envelopeFailure("NPC termination result is missing");
    }
    if (!accountId.equals(requireTypedText(payload.getAccountId(), "accountId"))
        || !instrumentId.equals(requireTypedText(payload.getInstrumentId(), "instrumentId"))
        || !idempotencyKey.equals(
            requireTypedText(payload.getIdempotencyKey(), "idempotencyKey"))) {
      throw envelopeFailure("NPC termination receipt differs from its request");
    }
    boolean applied = status == sxb.protocol.LiveStatus.APPLIED;
    boolean replayed = status == sxb.protocol.LiveStatus.REPLAYED;
    if (applied || replayed) {
      if (!hasSnapshotPayload(payload.getPriceRecordSnapshot())
          || !hasSnapshotPayload(payload.getPlanSnapshot())
          || !hasSnapshotPayload(payload.getQuoteSnapshot())
          || !hasSnapshotPayload(payload.getBatchSnapshot())
          || !hasSnapshotPayload(payload.getCashflowSnapshot())
          || !hasSnapshotPayload(payload.getQueueSnapshot())
          || !hasSnapshotPayload(payload.getLedgerTransactionSnapshot())) {
        throw envelopeFailure("NPC termination success snapshots are incomplete");
      }
      final TerminationPriceRecordV1 record;
      final TerminationExecutionPlanV1 plan;
      final TerminationLiquidityQuoteV1 quote;
      final TerminationExecutionBatchV1 batch;
      final SettlementCashflowV1 cashflow;
      final TerminationExecutionQueueV1 queue;
      final LedgerTransaction ledgerTransaction;
      try {
        record = TerminationBinarySnapshotsV1.decodePriceRecord(payload.getPriceRecordSnapshot());
        plan = TerminationBinarySnapshotsV1.decodeExecutionPlan(payload.getPlanSnapshot(), record);
        quote = TerminationBinarySnapshotsV1.decodeLiquidityQuote(payload.getQuoteSnapshot());
        batch =
            TerminationBinarySnapshotsV1.decodeExecutionBatch(
                payload.getBatchSnapshot(), plan, quote);
        cashflow =
            TerminationBinarySnapshotsV1.decodeSettlementCashflow(
                payload.getCashflowSnapshot(), plan, record, quote);
        queue =
            TerminationBinarySnapshotsV1.decodeExecutionQueue(
                payload.getQueueSnapshot(), plan, record);
        ledgerTransaction =
            TerminationBinarySnapshotsV1.decodeLedgerTransaction(
                wireBytes(payload.getLedgerTransactionSnapshot(), "ledgerTransactionSnapshot"));
      } catch (RuntimeException failure) {
        throw envelopeFailure("NPC termination binary snapshot is invalid", failure);
      }
      if (!record.instrumentId().equals(instrumentId)
          || !batch.accountId().equals(accountId)
          || !cashflow.accountId().equals(accountId)
          || !queue.accountId().equals(accountId)
          || !batch.settlementCashflowId().equals(cashflow.cashflowId())
          || !batch.cashflowPayloadHash().equals(cashflow.cashflowPayloadHash())
          || !batch.ledgerTransactionId().equals(ledgerTransaction.transactionId())
          || !cashflow.ledgerTransaction().equals(ledgerTransaction)
          || !cashflow
              .terminationBatchIdentityHash()
              .equals(batch.terminationBatchIdentityHash())) {
        throw envelopeFailure("NPC termination snapshot references do not close");
      }
      sxb.protocol.SxbTerminationTerminationCompanySettlementViewV1T companySettlement =
          payload.getCompanySettlement();
      if (companySettlement != null) {
        if (!cashflow
                .cashflowId()
                .equals(requireTypedText(companySettlement.getCashflowId(), "cashflowId"))
            || !cashflow
                .cashflowPayloadHash()
                .equals(
                    requireTypedSha256(
                        companySettlement.getCashflowPayloadHash(), "cashflowPayloadHash"))
            || cashflow.settlementGameDay() != companySettlement.getSettlementGameDay()
            || !isLowerHex64(
                requireTypedSha256(
                    companySettlement.getExpectedCompanyStateHash(), "expectedCompanyStateHash"))) {
          throw envelopeFailure("NPC termination company settlement is inconsistent");
        }
      }
      validateOptionalTypedSha256(
          payload.getTerminationEventsStateHash(), "terminationEventsStateHash");
      validateOptionalTypedSha256(
          payload.getTerminationStoreStateHash(), "terminationStoreStateHash");
      validateOptionalTypedSha256(payload.getCompanyDayStateHash(), "companyDayStateHash");
      return applied
          ? TerminationSettlementResultV1.applied(batch, cashflow, queue)
          : TerminationSettlementResultV1.replayed(batch, cashflow, queue);
    }
    if (hasSnapshotPayload(payload.getPriceRecordSnapshot())
        || hasSnapshotPayload(payload.getPlanSnapshot())
        || hasSnapshotPayload(payload.getQuoteSnapshot())
        || hasSnapshotPayload(payload.getBatchSnapshot())
        || hasSnapshotPayload(payload.getCashflowSnapshot())
        || hasSnapshotPayload(payload.getQueueSnapshot())
        || hasSnapshotPayload(payload.getLedgerTransactionSnapshot())) {
      throw envelopeFailure("NPC termination failure response contains success snapshots");
    }
    if (status == sxb.protocol.LiveStatus.CONFLICT) {
      return TerminationSettlementResultV1.conflict();
    }
    if (status == sxb.protocol.LiveStatus.RECOVERY_REQUIRED) {
      return TerminationSettlementResultV1.recoveryRequired(
          requireTypedText(payload.getRecoveryEvidence(), "recoveryEvidence"));
    }
    org.sectorbourse.contracts.settlement.TerminationSettlementReasonCodeV1 reason =
        org.sectorbourse.contracts.settlement.TerminationSettlementReasonCodeV1.valueOf(
            requireTypedText(payload.getReasonCode(), "reasonCode"));
    return status == sxb.protocol.LiveStatus.DEFERRED
        ? TerminationSettlementResultV1.deferred(reason)
        : TerminationSettlementResultV1.rejected(reason);
  }

  private static boolean hasSnapshotPayload(int[] value) {
    return value != null && value.length > 0;
  }

  private static void validateOptionalTypedSha256(String value, String label) {
    if (value != null) {
      requireTypedSha256(value, label);
    }
  }

  private static int preciseInt(long value, String field) {
    try {
      return Math.toIntExact(value);
    } catch (ArithmeticException overflow) {
      throw formatFailure(field + " exceeds int", overflow);
    }
  }

  private static PublicEventRecordResultV1 typedPublicEventRecordResult(
      sxb.protocol.SxbOp132RecordPublicEventResultV1T result,
      ObservationV1 observation,
      boolean recorded) {
    if (result == null) {
      throw envelopeFailure("public event record result is missing");
    }
    String outcome = requireTypedText(result.getOutcome(), "outcome");
    boolean changedOutcome =
        "ADDED".equals(outcome) || "UPDATED_FIRST_OBSERVED_DAY".equals(outcome);
    boolean unchangedOutcome = "IGNORED_DIAGNOSTIC".equals(outcome) || "DUPLICATE".equals(outcome);
    if ((!changedOutcome && !unchangedOutcome) || recorded != changedOutcome) {
      throw formatFailure("public event record outcome conflicts with envelope status");
    }
    String sourceHash = requireTypedSha256(result.getSourceHash(), "sourceHash");
    long eventCount = result.getEventCount();
    if (eventCount < 0L || eventCount > 4_294_967_295L) {
      throw envelopeFailure("eventCount exceeds unsigned 32-bit range");
    }
    if ((changedOutcome || "DUPLICATE".equals(outcome)) && eventCount == 0L) {
      throw formatFailure("public event record count is inconsistent with outcome");
    }
    String stateHash =
        requireTypedSha256(result.getPublicEventsStateHash(), "publicEventsStateHash");
    return new PublicEventRecordResultV1(observation, outcome, sourceHash, eventCount, stateHash);
  }

  private static PublicEventsReadResultV1 typedPublicEventsReadResult(
      sxb.protocol.SxbOp133ReadPendingPublicEventsResultV1T result,
      ObservationV1 observation,
      long requestedDay) {
    if (result == null) {
      throw envelopeFailure("public events read result is missing");
    }
    long currentDay = requireTypedNonNegative(result.getCurrentDay(), "currentDay");
    if (currentDay != requestedDay) {
      throw formatFailure("public events read currentDay differs from the request");
    }
    long eventCount = result.getEventCount();
    if (eventCount < 0L || eventCount > 4_294_967_295L) {
      throw envelopeFailure("eventCount exceeds unsigned 32-bit range");
    }
    String stateHash =
        requireTypedSha256(result.getPublicEventsStateHash(), "publicEventsStateHash");
    sxb.protocol.SxbPublicEventsPublicEventFactViewV1T[] rawEvents = result.getEvents();
    if (rawEvents == null) {
      throw envelopeFailure("public event facts are missing");
    }
    if ((long) rawEvents.length > eventCount) {
      throw formatFailure("public event result exceeds total stored eventCount");
    }
    List<PublicEventFactV1> events = new ArrayList<PublicEventFactV1>(rawEvents.length);
    Set<String> sourceHashes = new LinkedHashSet<String>();
    long earliestDay = Math.max(0L, requestedDay - 1L);
    for (sxb.protocol.SxbPublicEventsPublicEventFactViewV1T rawEvent : rawEvents) {
      PublicEventFactV1 event = typedPublicEventFact(rawEvent, currentDay, earliestDay);
      if (!sourceHashes.add(event.sourceHash())) {
        throw formatFailure("public event result contains duplicate sourceHash");
      }
      events.add(event);
    }
    return new PublicEventsReadResultV1(
        observation, currentDay, Collections.unmodifiableList(events), eventCount, stateHash);
  }

  private static PublicEventFactV1 typedPublicEventFact(
      sxb.protocol.SxbPublicEventsPublicEventFactViewV1T value, long currentDay, long earliestDay) {
    if (value == null) {
      throw envelopeFailure("public event fact is missing");
    }
    String sourceHash = requireTypedSha256(value.getSourceHash(), "public event sourceHash");
    long gameDay = requireTypedNonNegative(value.getGameDay(), "gameDay");
    if (gameDay < earliestDay || gameDay > currentDay) {
      throw formatFailure("public event gameDay is outside the requested signal window");
    }
    if (!value.getSignalEligible()) {
      throw formatFailure("persisted public event fact must be signal eligible");
    }
    String eventType = requireTypedText(value.getEventType(), "eventType");
    String eventId = requireTypedText(value.getEventId(), "eventId");
    String stage = value.getStage();
    String marketId = value.getMarketId();
    String factionId = value.getFactionId();
    if (stage == null || marketId == null || factionId == null) {
      throw formatFailure("public event identity fields must be explicit strings");
    }
    String[] rawRelatedIds = value.getRelatedCommodityIds();
    if (rawRelatedIds == null) {
      throw envelopeFailure("relatedCommodityIds is missing");
    }
    List<String> relatedCommodityIds = new ArrayList<String>(rawRelatedIds.length);
    for (String relatedId : rawRelatedIds) {
      relatedCommodityIds.add(requireTypedText(relatedId, "relatedCommodityId"));
    }
    sxb.protocol.SxbPublicEventsPublicPriceUpdateFactViewV1T[] rawPriceUpdates =
        value.getPriceUpdates();
    if (rawPriceUpdates == null) {
      throw envelopeFailure("public event priceUpdates is missing");
    }
    List<PublicPriceUpdateFactV1> priceUpdates =
        new ArrayList<PublicPriceUpdateFactV1>(rawPriceUpdates.length);
    for (sxb.protocol.SxbPublicEventsPublicPriceUpdateFactViewV1T rawPriceUpdate :
        rawPriceUpdates) {
      priceUpdates.add(typedPublicPriceUpdateFact(rawPriceUpdate));
    }
    return new PublicEventFactV1(
        sourceHash,
        gameDay,
        eventType,
        eventId,
        stage,
        marketId,
        factionId,
        relatedCommodityIds,
        priceUpdates);
  }

  private static PublicPriceUpdateFactV1 typedPublicPriceUpdateFact(
      sxb.protocol.SxbPublicEventsPublicPriceUpdateFactViewV1T value) {
    if (value == null) {
      throw envelopeFailure("public price update fact is missing");
    }
    String sourceHash = requireTypedSha256(value.getSourceHash(), "public price update sourceHash");
    String marketId = requireTypedText(value.getMarketId(), "marketId");
    String commodityId = requireTypedText(value.getCommodityId(), "commodityId");
    String state = requireTypedText(value.getState(), "state");
    if (!"CHEAP".equals(state)
        && !"EXPENSIVE".equals(state)
        && !"NORMAL".equals(state)
        && !"UNKNOWN".equals(state)) {
      throw formatFailure("public price update state is unsupported");
    }
    return new PublicPriceUpdateFactV1(
        sourceHash,
        marketId,
        commodityId,
        state,
        value.getHasSupplyPriceRaw()
            ? OptionalLong.of(requireTypedNonNegative(value.getSupplyPriceRaw(), "supplyPriceRaw"))
            : OptionalLong.empty(),
        value.getHasDemandPriceRaw()
            ? OptionalLong.of(requireTypedNonNegative(value.getDemandPriceRaw(), "demandPriceRaw"))
            : OptionalLong.empty(),
        value.getHasDemandRaw()
            ? OptionalLong.of(requireTypedNonNegative(value.getDemandRaw(), "demandRaw"))
            : OptionalLong.empty(),
        value.getHasAvailableRaw()
            ? OptionalLong.of(requireTypedNonNegative(value.getAvailableRaw(), "availableRaw"))
            : OptionalLong.empty(),
        requireTypedNonNegative(value.getTimestamp(), "timestamp"));
  }

  private long currentSequence() {
    requireOwnerThread();
    requireOpen();
    return observation.sequence;
  }

  private void requireOwnerThread() {
    if (Thread.currentThread() != ownerThread) {
      throw new LiveRuntimeClientException(
          THREAD_DIAGNOSTIC,
          "",
          "live-runtime client used off its owner thread",
          null,
          null,
          LiveRuntimeErrorContractV1.hostLifecycleFailure());
    }
  }

  private void requireOpen() {
    if (closed) {
      throw new LiveRuntimeClientException(
          CLOSED_DIAGNOSTIC,
          "",
          "live-runtime client is closed",
          null,
          null,
          LiveRuntimeErrorContractV1.hostLifecycleFailure());
    }
  }

  /**
   * 以显式不可变上下文执行一次 live 请求；该上下文只消费一次。
   *
   * <p>调用方应从失败异常取得 operationContext，并用 {@link LiveRuntimeOperationContextV1#retry()} 为原样重试递增
   * attempt。
   */
  public <T> T withOperationContext(
      LiveRuntimeOperationContextV1 context, java.util.function.Supplier<T> action) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(action, "action");
    return typedCore.withOperationContext(context, action);
  }

  private static Price positivePrice(long raw) {
    try {
      return Price.ofRaw(raw);
    } catch (IllegalArgumentException exception) {
      throw formatFailure("price is outside the domain range", exception);
    }
  }

  private static long terminationHaircut(long notional, long haircutMinorUnits) {
    if (haircutMinorUnits < 0L) {
      throw envelopeFailure("termination haircut must be non-negative");
    }
    BigInteger product =
        BigInteger.valueOf(notional).multiply(BigInteger.valueOf(haircutMinorUnits));
    BigInteger divisor = BigInteger.valueOf(100_000_000L);
    BigInteger quotient = product.divide(divisor);
    if (product.remainder(divisor).shiftLeft(1).compareTo(divisor) >= 0) {
      quotient = quotient.add(BigInteger.ONE);
    }
    return exactLong(quotient, "termination haircut");
  }

  private static long terminationFee(long gross, RatePpm feeRate, Money fixedFee) {
    if (feeRate.ppm() < 0L || fixedFee.isNegative()) {
      throw envelopeFailure("termination fee terms must be non-negative");
    }
    BigInteger product = BigInteger.valueOf(gross).multiply(BigInteger.valueOf(feeRate.ppm()));
    BigInteger divisor = BigInteger.valueOf(RatePpm.RATIO_DENOMINATOR);
    BigInteger proportional =
        product.signum() == 0
            ? BigInteger.ZERO
            : product.add(divisor).subtract(BigInteger.ONE).divide(divisor);
    return exactLong(
        proportional.add(BigInteger.valueOf(fixedFee.minorUnits())), "termination fee");
  }

  private static long exactLong(BigInteger value, String label) {
    if (value.bitLength() > 63) {
      throw envelopeFailure(label + " exceeds the signed Java long range");
    }
    return value.longValue();
  }

  private static Quantity positiveQuantity(long units) {
    try {
      Quantity result = Quantity.ofUnits(units);
      if (result.units() <= 0L) {
        throw new IllegalArgumentException("quantity must be positive");
      }
      return result;
    } catch (IllegalArgumentException exception) {
      throw formatFailure("quantity is outside the domain range", exception);
    }
  }

  private static Quantity nonNegativeQuantity(long units) {
    try {
      return Quantity.ofUnits(units);
    } catch (IllegalArgumentException exception) {
      throw formatFailure("quantity is outside the domain range", exception);
    }
  }

  /** 未知原因码保留可读快照，不让单个扩展字段打断整页订单读取。 */
  static OrderReasonCode parseOrderReasonOrRecovery(String value) {
    try {
      return OrderReasonCode.valueOf(Objects.requireNonNull(value, "value").trim());
    } catch (IllegalArgumentException unknownReason) {
      return OrderReasonCode.RECOVERY_REQUIRED;
    }
  }

  private static <T extends Enum<T>> T enumValue(Class<T> type, String value, String label) {
    try {
      return Enum.valueOf(type, value);
    } catch (IllegalArgumentException exception) {
      throw formatFailure(label + " has unknown value " + value, exception);
    }
  }

  private static void requireNonNegative(long value, String label) {
    if (value < 0L) {
      throw new LiveRuntimeClientException(
          FORMAT_DIAGNOSTIC,
          "",
          label + " must be non-negative",
          null,
          null,
          LiveRuntimeErrorContractV1.hostProtocolFailure());
    }
  }

  private static String requireText(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.trim().isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return value;
  }

  private static String requireVisibleIdentifierValue(
      String value, String label, int maximumLength, String owner) {
    String checked = requireText(value, label);
    if (checked.length() > maximumLength) {
      throw formatFailure(owner + " " + label + " exceeds its character limit");
    }
    for (int index = 0; index < checked.length(); index++) {
      char character = checked.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        throw formatFailure(owner + " " + label + " must be visible ASCII without spaces");
      }
    }
    return checked;
  }

  private static String requireVisibleText(String value, String label, int maximumLength) {
    return requireVisibleIdentifierValue(value, label, maximumLength, "commodity request");
  }

  private static long requirePositive(long value, String label) {
    if (value <= 0L) {
      throw formatFailure(label + " must be positive");
    }
    return value;
  }

  private void resynchronizeCommodityMutation(RuntimeException failure) {
    try {
      resynchronizeObservationAfterUncertainMutation();
    } catch (RuntimeException resyncFailure) {
      failure.addSuppressed(resyncFailure);
    }
  }

  /** 将本地 observation 收敛到 typed 核心已经验证的响应状态，只允许同一状态哈希内前进一步。 */
  private void resynchronizeObservationAfterUncertainMutation() {
    ObservationV1 next = typedCore.observation();
    long maximumSequence =
        observation.sequence == Long.MAX_VALUE ? Long.MAX_VALUE : observation.sequence + 1L;
    if (!observation.generation.equals(next.generation)
        || observation.dayId != next.dayId
        || observation.tick != next.tick
        || !observation.stateHash.equals(next.stateHash)
        || next.sequence < observation.sequence
        || next.sequence > maximumSequence) {
      throw stateFenceFailure("observation resync changed runtime state");
    }
    observation = next;
  }

  private static String requireSha256Text(String value, String label) {
    String checked = requireText(value, label);
    if (checked.length() != 64 || !checked.matches("[0-9a-f]{64}")) {
      throw new IllegalArgumentException(label + " must be a lower-case SHA-256");
    }
    return checked;
  }

  private static void requireOptionalText(String value, String label) {
    if (value != null && value.trim().isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank when present");
    }
  }

  private static LiveRuntimeClientException formatFailure(String message) {
    return new LiveRuntimeClientException(
        FORMAT_DIAGNOSTIC,
        "",
        message,
        null,
        null,
        LiveRuntimeErrorContractV1.hostProtocolFailure());
  }

  private static LiveRuntimeClientException formatFailure(String message, RuntimeException cause) {
    return new LiveRuntimeClientException(
        FORMAT_DIAGNOSTIC,
        "",
        message,
        null,
        cause,
        LiveRuntimeErrorContractV1.hostProtocolFailure());
  }

  private static LiveRuntimeClientException envelopeFailure(String message) {
    return new LiveRuntimeClientException(
        ENVELOPE_DIAGNOSTIC,
        "",
        message,
        null,
        null,
        LiveRuntimeErrorContractV1.hostProtocolFailure());
  }

  private static LiveRuntimeClientException envelopeFailure(
      String message, RuntimeException cause) {
    return new LiveRuntimeClientException(
        ENVELOPE_DIAGNOSTIC,
        "",
        message,
        null,
        cause,
        LiveRuntimeErrorContractV1.hostProtocolFailure());
  }

  private static LiveRuntimeClientException stateFenceFailure(String message) {
    return new LiveRuntimeClientException(
        STATE_FENCE_DIAGNOSTIC,
        "",
        message,
        null,
        null,
        LiveRuntimeErrorContractV1.hostStateFence());
  }

  /** 用于校验结果语义的订单操作类别。 */
  private enum OrderOperation {
    SUBMIT("submit"),
    CANCEL("cancel");

    private final String label;

    OrderOperation(String label) {
      this.label = label;
    }
  }

  /** 订单票据使用的现金或保证金多头融资口径。 */
  private enum OrderFinancing {
    CASH,
    MARGIN_LONG,
    CLOSE_SHORT
  }

  /** 一个已完整校验的不可变 observation。 */
  public static final class ObservationV1 {
    private final long sequence;
    private final GenerationId generation;
    private final long dayId;
    private final long tick;
    private final long ledgerTick;
    private final String stateHash;
    private final LiveRuntimeOperationContextV1 operationContext;

    ObservationV1(
        long sequence,
        GenerationId generation,
        long dayId,
        long tick,
        long ledgerTick,
        String stateHash) {
      this(sequence, generation, dayId, tick, ledgerTick, stateHash, null);
    }

    ObservationV1(
        long sequence,
        GenerationId generation,
        long dayId,
        long tick,
        long ledgerTick,
        String stateHash,
        LiveRuntimeOperationContextV1 operationContext) {
      if (sequence < 0L || dayId < 0L || tick < 0L || ledgerTick < 0L) {
        throw new IllegalArgumentException("observation counters must be non-negative");
      }
      this.sequence = sequence;
      this.generation = Objects.requireNonNull(generation, "generation");
      this.dayId = dayId;
      this.tick = tick;
      this.ledgerTick = ledgerTick;
      if (!isLowerHex64(stateHash)) {
        throw new IllegalArgumentException("stateHash must be 64 lowercase hexadecimal digits");
      }
      this.stateHash = stateHash;
      this.operationContext = operationContext;
    }

    /** 返回 handle 当前权威 sequence。 范围：大于等于 0。 fence 不一致时客户端不得把响应 observation 写回本地状态。 */
    public long sequence() {
      return sequence;
    }

    /**
     * 返回 observation 绑定的存档 generation。 不变量：必须与 handle 当前 generation fence 一致。 跨代响应一律 fail closed。
     */
    public GenerationId generation() {
      return generation;
    }

    /** 返回 observation 中的游戏日。 范围：大于等于 0。 用途：对齐市场 tick 和持久化 generation 内时间。 */
    public long dayId() {
      return dayId;
    }

    /** 返回 observation 中的游戏 tick。 范围：大于等于 0。 只读查询不得推进该值。 */
    public long tick() {
      return tick;
    }

    /** 返回运行时会话内全局单调的账本 tick。 */
    public long ledgerTick() {
      return ledgerTick;
    }

    /**
     * 返回 observation 的 canonical state hash。 格式：64 位小写十六进制。 不变量：同一 sequence/generation 的只读结果必须保持相同。
     */
    public String stateHash() {
      return stateHash;
    }

    /** 返回产生该 observation 的请求级操作上下文；旧兼容响应为空。 */
    public Optional<LiveRuntimeOperationContextV1> operationContext() {
      return Optional.ofNullable(operationContext);
    }

    /** 返回请求 operationId；旧兼容响应为空。 */
    public Optional<String> operationId() {
      return operationContext == null
          ? Optional.<String>empty()
          : Optional.of(operationContext.operationId());
    }

    /** 返回单次 attemptId；旧兼容响应为空。 */
    public Optional<String> attemptId() {
      return operationContext == null
          ? Optional.<String>empty()
          : Optional.of(operationContext.attemptId());
    }

    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof ObservationV1)) {
        return false;
      }
      ObservationV1 that = (ObservationV1) other;
      return sequence == that.sequence
          && dayId == that.dayId
          && tick == that.tick
          && ledgerTick == that.ledgerTick
          && generation.equals(that.generation)
          && stateHash.equals(that.stateHash);
    }

    @Override
    public int hashCode() {
      return Objects.hash(sequence, generation, dayId, tick, ledgerTick, stateHash);
    }
  }

  /** 带精确计划预占的完整强类型预检结果。 */
  public static final class OrderPreviewResultV1 {
    private final ObservationV1 observation;
    private final String orderId;
    private final String accountId;
    private final String instrumentId;
    private final OrderSide side;
    private final OrderType orderType;
    private final Quantity requestedQuantity;
    private final Price limitPrice;
    private final Price referencePrice;
    private final Price expectedFillPrice;
    private final long estimatedNotionalMinorUnits;
    private final long estimatedFeeMinorUnits;
    private final long reservedCashMinorUnits;
    private final boolean limitSatisfied;
    private final ReservationV1 reservation;
    private final MarginLongPreviewV1 marginLong;

    private OrderPreviewResultV1(
        ObservationV1 observation,
        String orderId,
        String accountId,
        String instrumentId,
        OrderSide side,
        OrderType orderType,
        Quantity requestedQuantity,
        Price limitPrice,
        Price referencePrice,
        Price expectedFillPrice,
        long estimatedNotionalMinorUnits,
        long estimatedFeeMinorUnits,
        long reservedCashMinorUnits,
        boolean limitSatisfied,
        ReservationV1 reservation,
        MarginLongPreviewV1 marginLong) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.orderId = requireText(orderId, "orderId");
      this.accountId = requireText(accountId, "accountId");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.side = Objects.requireNonNull(side, "side");
      this.orderType = Objects.requireNonNull(orderType, "orderType");
      this.requestedQuantity = Objects.requireNonNull(requestedQuantity, "requestedQuantity");
      this.limitPrice = limitPrice;
      this.referencePrice = Objects.requireNonNull(referencePrice, "referencePrice");
      this.expectedFillPrice = Objects.requireNonNull(expectedFillPrice, "expectedFillPrice");
      if (estimatedNotionalMinorUnits < 0L
          || estimatedFeeMinorUnits < 0L
          || reservedCashMinorUnits < 0L) {
        throw new IllegalArgumentException("preview money fields must be non-negative");
      }
      if ((orderType == OrderType.LIMIT) != (limitPrice != null)) {
        throw new IllegalArgumentException("preview limit presence does not match order type");
      }
      this.estimatedNotionalMinorUnits = estimatedNotionalMinorUnits;
      this.estimatedFeeMinorUnits = estimatedFeeMinorUnits;
      this.reservedCashMinorUnits = reservedCashMinorUnits;
      this.limitSatisfied = limitSatisfied;
      this.reservation = Objects.requireNonNull(reservation, "reservation");
      this.marginLong = marginLong;
    }

    /**
     * 返回该预检结果绑定的权威 observation。 不变量：preview 不改变 sequence 或 state hash。 后续提交必须显式携带对应 sequence fence。
     */
    /**
     * 返回 snapshot 对应的权威 observation。 只读快照不得推进 generation、sequence 或 state hash。 不变量：snapshot
     * 文本必须与同一 observation 闭包。
     */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 native 生成的确定性订单身份。 不变量：相同命令和 fence 必须得到同一身份。 用途：preview 与 submit 关联，不表示订单已提交。 */
    public String orderId() {
      return orderId;
    }

    /** 返回订单所属账户。 最大长度由账户领域契约约束。 不变量：必须与请求 accountId 完全一致。 */
    public String accountId() {
      return accountId;
    }

    /** 返回订单工具标识。 不变量：必须与请求工具完全一致。 用途：阻断跨市场 reservation 或订单映射。 */
    /** 返回风险估值工具。 不变量：必须与账户已提交持仓工具一致。 不得把其他工具 exposure 聚合进来。 */
    public String instrumentId() {
      return instrumentId;
    }

    /** 返回订单方向。 不变量：必须与提交命令 side 一致。 不得由结果字段自行推导或覆盖。 */
    public OrderSide side() {
      return side;
    }

    /** 返回订单类型。 不变量：market/limit/basic-stop 语义必须与命令一致。 limitPrice 存在性还必须与类型闭合。 */
    public OrderType orderType() {
      return orderType;
    }

    /** 返回请求数量。 单位：Quantity units，范围为严格正数。 不变量：不得把 remaining 或 fill 数量映射回该字段。 */
    public Quantity requestedQuantity() {
      return requestedQuantity;
    }

    /** 返回可选限定价格。 单位：Price raw。 仅 LIMIT 订单非空；其他类型出现价格时构造失败。 */
    public Price limitPrice() {
      return limitPrice;
    }

    /** 返回预占使用的参考价。 单位：Price raw，范围严格为正。 不变量：由 Rust preview 返回，不由 UI 另行估算。 */
    public Price referencePrice() {
      return referencePrice;
    }

    /** 返回预计成交价格。 单位：Price raw，范围严格为正。 用途：reservation 计算证据，不保证最终成交价。 */
    public Price expectedFillPrice() {
      return expectedFillPrice;
    }

    /** 返回预计 notional。 单位：ledger minor units，范围为大于等于 0。 Java 映射不得做浮点换算或静默截断。 */
    public long estimatedNotionalMinorUnits() {
      return estimatedNotionalMinorUnits;
    }

    /** 返回预计费用。 单位：ledger minor units，范围为大于等于 0。 不变量：与同一 preview reservation 保持闭合。 */
    public long estimatedFeeMinorUnits() {
      return estimatedFeeMinorUnits;
    }

    /** 返回计划预占现金。 单位：ledger minor units，范围为大于等于 0。 preview 不扣减账户现金，只返回计划证据。 */
    public long reservedCashMinorUnits() {
      return reservedCashMinorUnits;
    }

    /** 返回当前报价是否满足限价。 不变量：仅对 limit 语义有意义；false 不得被映射为已成交。 用途：终端预检提示，不形成第二订单状态。 */
    public boolean limitSatisfied() {
      return limitSatisfied;
    }

    /** 返回完整计划预占。 不变量：reservation 身份、账户、工具和金额必须与 preview 字段闭合。 该对象只读，不发布到 StateStore。 */
    public ReservationV1 reservation() {
      return reservation;
    }

    /** 返回可选保证金多头经济预览。 */
    public Optional<MarginLongPreviewV1> marginLong() {
      return Optional.ofNullable(marginLong);
    }

    /** 以 Optional 暴露可选限价。 null 表示非 limit 订单没有限价。 不变量：不得把缺失字段转换为 0 价格。 */
    public Optional<Price> limitPriceOptional() {
      return Optional.ofNullable(limitPrice);
    }

    /** 将完整原生预检结果映射为现有 Java 领域预检，不生成替代状态。 */
    public OrderPreviewV1 toDomainPreviewOrThrow() {
      return new OrderPreviewV1(true, reservation, null, marginLong);
    }
  }

  /** 完整的强类型订单命令结果。 */
  public static final class OrderCommandResultV1 {
    private final ObservationV1 observation;
    private final OrderCommandStatusV1 commandStatus;
    private final OrderReasonCode reasonCode;
    private final OrderReadViewV1 readView;
    private final String recoveryEvidence;

    private OrderCommandResultV1(
        ObservationV1 observation,
        OrderCommandStatusV1 commandStatus,
        OrderReasonCode reasonCode,
        OrderReadViewV1 readView,
        String recoveryEvidence) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.commandStatus = Objects.requireNonNull(commandStatus, "commandStatus");
      if (commandStatus == OrderCommandStatusV1.REJECTED
          || commandStatus == OrderCommandStatusV1.RECOVERY_REQUIRED) {
        if (readView != null || reasonCode == null) {
          throw new IllegalArgumentException("failed result requires only a reason");
        }
      } else if (readView == null) {
        throw new IllegalArgumentException("successful result requires a full order read view");
      }
      if (commandStatus == OrderCommandStatusV1.RECOVERY_REQUIRED) {
        if (recoveryEvidence != null && recoveryEvidence.trim().isEmpty()) {
          throw new IllegalArgumentException("recovery evidence must be non-blank");
        }
      } else if (recoveryEvidence != null) {
        throw new IllegalArgumentException("recovery evidence is only valid for recovery");
      }
      this.reasonCode = reasonCode;
      this.readView = readView;
      this.recoveryEvidence = recoveryEvidence;
    }

    /** 返回订单命令结果绑定的 observation。 失败响应不得推进本地 observation。 不变量：命令结果与 sequence/generation fence 一致。 */
    public ObservationV1 observation() {
      return observation;
    }

    /**
     * 返回订单命令的稳定状态。 映射：accepted/replayed/updated/cancelled/expired/rejected/recovery-required。
     * 未识别状态必须在解析阶段 fail closed。
     */
    public OrderCommandStatusV1 commandStatus() {
      return commandStatus;
    }

    /** 返回可选原因码。 成功路径允许 null；拒绝或恢复路径必须由有效原因描述。 不得用 diagnostic 字符串替代稳定 reason code。 */
    public OrderReasonCode reasonCode() {
      return reasonCode;
    }

    /** 返回完整已提交订单读视图。 成功状态必须非空；拒绝或 recovery-required 必须为空。 order、reservation 和 event 身份必须互相闭合。 */
    public OrderReadViewV1 readView() {
      return readView;
    }

    /** 返回 recovery-required 的稳定恢复证据。 非 recovery 状态必须为 null。 不变量：结果不能声称恢复却不提供任何证据。 */
    public String recoveryEvidence() {
      return recoveryEvidence;
    }

    /** 以 Optional 暴露可选原因码。 empty 表示成功且不需要拒绝原因。 不得把空字符串当作有效原因。 */
    public Optional<OrderReasonCode> reasonCodeOptional() {
      return Optional.ofNullable(reasonCode);
    }

    /** 以 Optional 暴露成功订单读视图。 empty 只允许拒绝或 recovery-required 结果。 调用方必须保留状态与视图存在性的闭合检查。 */
    public Optional<OrderReadViewV1> readViewOptional() {
      return Optional.ofNullable(readView);
    }

    /** 以 Optional 暴露 recovery 证据。 empty 不允许出现在 recovery-required 成功映射路径。 用途：避免用空证据伪造可恢复状态。 */
    public Optional<String> recoveryEvidenceOptional() {
      return Optional.ofNullable(recoveryEvidence);
    }

    /**
     * 将完整原生载荷映射为现有领域结果。
     *
     * @return 无损领域结果
     * @throws LiveRuntimeClientException recovery 缺少稳定证据时抛出
     */
    public OrderResultV1 toDomainResultOrThrow() {
      if (commandStatus == OrderCommandStatusV1.REJECTED) {
        return OrderResultV1.rejected(reasonCode);
      }
      if (commandStatus == OrderCommandStatusV1.RECOVERY_REQUIRED) {
        if (recoveryEvidence == null) {
          throw new LiveRuntimeClientException(
              DOMAIN_MAPPING_DIAGNOSTIC,
              "",
              "recovery-required result omits recovery evidence",
              observation,
              null,
              LiveRuntimeErrorContractV1.hostDomainMappingFailure());
        }
        return OrderResultV1.recoveryRequired(reasonCode, recoveryEvidence);
      }
      return new OrderResultV1(commandStatus, readView, reasonCode);
    }
  }

  /** 非订单修改的 applied、unchanged 或 replayed 状态。 */
  public enum MutationStatusV1 {
    APPLIED,
    UNCHANGED,
    REPLAYED
  }

  /** 借券召回结果。 */
  public static final class BorrowRecallResultV1 {
    private final ObservationV1 observation;
    private final MutationStatusV1 status;
    private final long recallTick;
    private final long buyInDeadlineTick;

    private BorrowRecallResultV1(
        ObservationV1 observation,
        MutationStatusV1 status,
        long recallTick,
        long buyInDeadlineTick) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.status = Objects.requireNonNull(status, "status");
      if (status == MutationStatusV1.UNCHANGED
          || recallTick < 0L
          || buyInDeadlineTick < recallTick) {
        throw new IllegalArgumentException("borrow recall result is invalid");
      }
      this.recallTick = recallTick;
      this.buyInDeadlineTick = buyInDeadlineTick;
    }

    /** 返回权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 APPLIED 或 REPLAYED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回召回 tick。 */
    public long recallTick() {
      return recallTick;
    }

    /** 返回强制买券截止 tick。 */
    public long buyInDeadlineTick() {
      return buyInDeadlineTick;
    }
  }

  /** 强制买券结果。 */
  public static final class BuyInResultV1 {
    private final ObservationV1 observation;
    private final String transactionId;

    private BuyInResultV1(ObservationV1 observation, String transactionId) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.transactionId = requireText(transactionId, "transactionId");
    }

    /** 返回权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回强制买券账本交易身份。 */
    public String transactionId() {
      return transactionId;
    }
  }

  /** 借券费日计提结果。 */
  public static final class BorrowFeeAccrualResultV1 {
    private final ObservationV1 observation;
    private final MutationStatusV1 status;
    private final String accountId;
    private final String borrowId;
    private final long gameDay;
    private final long quantityUnits;
    private final long riskMarkRaw;
    private final long dailyFeeRateBps;
    private final long feeMinorUnits;
    private final long totalAccruedFeeMinorUnits;

    private BorrowFeeAccrualResultV1(
        ObservationV1 observation,
        MutationStatusV1 status,
        String accountId,
        String borrowId,
        long gameDay,
        long quantityUnits,
        long riskMarkRaw,
        long dailyFeeRateBps,
        long feeMinorUnits,
        long totalAccruedFeeMinorUnits) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.status = Objects.requireNonNull(status, "status");
      this.accountId = requireText(accountId, "accountId");
      this.borrowId = requireText(borrowId, "borrowId");
      if (status == MutationStatusV1.UNCHANGED
          || gameDay < 0L
          || quantityUnits <= 0L
          || riskMarkRaw <= 0L
          || dailyFeeRateBps < 0L
          || feeMinorUnits < 0L
          || totalAccruedFeeMinorUnits < feeMinorUnits) {
        throw new IllegalArgumentException("borrow fee accrual result is invalid");
      }
      this.gameDay = gameDay;
      this.quantityUnits = quantityUnits;
      this.riskMarkRaw = riskMarkRaw;
      this.dailyFeeRateBps = dailyFeeRateBps;
      this.feeMinorUnits = feeMinorUnits;
      this.totalAccruedFeeMinorUnits = totalAccruedFeeMinorUnits;
    }

    /** 返回权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 APPLIED 或 REPLAYED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回账户身份。 */
    public String accountId() {
      return accountId;
    }

    /** 返回借券合同身份。 */
    public String borrowId() {
      return borrowId;
    }

    /** 返回计提游戏日。 */
    public long gameDay() {
      return gameDay;
    }

    /** 返回计提数量。 */
    public long quantityUnits() {
      return quantityUnits;
    }

    /** 返回风险标记价 raw。 */
    public long riskMarkRaw() {
      return riskMarkRaw;
    }

    /** 返回合同日费率 bps。 */
    public long dailyFeeRateBps() {
      return dailyFeeRateBps;
    }

    /** 返回本日费用 minor units。 */
    public long feeMinorUnits() {
      return feeMinorUnits;
    }

    /** 返回合同累计未结算费用 minor units。 */
    public long totalAccruedFeeMinorUnits() {
      return totalAccruedFeeMinorUnits;
    }
  }

  /** 无担保债务偿还结果。 */
  public static final class DebtRepaymentResultV1 {
    private final ObservationV1 observation;
    private final MutationStatusV1 status;
    private final String transactionId;
    private final Money amount;
    private final Money outstandingDebt;
    private final Money cashFree;

    private DebtRepaymentResultV1(
        ObservationV1 observation,
        MutationStatusV1 status,
        String transactionId,
        Money amount,
        Money outstandingDebt,
        Money cashFree) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.status = Objects.requireNonNull(status, "status");
      this.transactionId = requireText(transactionId, "transactionId");
      this.amount = Objects.requireNonNull(amount, "amount");
      this.outstandingDebt = Objects.requireNonNull(outstandingDebt, "outstandingDebt");
      this.cashFree = Objects.requireNonNull(cashFree, "cashFree");
      if (status == MutationStatusV1.UNCHANGED
          || amount.isNegative()
          || amount.isZero()
          || outstandingDebt.isNegative()
          || cashFree.isNegative()) {
        throw new IllegalArgumentException("debt repayment result is invalid");
      }
    }

    /** 返回权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 APPLIED 或 REPLAYED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回账本交易身份。 */
    public String transactionId() {
      return transactionId;
    }

    /** 返回本次偿还金额。 */
    public Money amount() {
      return amount;
    }

    /** 返回剩余债务。 */
    public Money outstandingDebt() {
      return outstandingDebt;
    }

    /** 返回偿还后的自由现金。 */
    public Money cashFree() {
      return cashFree;
    }
  }

  /** 分红公告状态。 */
  public enum DividendActionStatusV1 {
    ANNOUNCED,
    RECORDED,
    PAYABLE,
    PAID,
    CANCELLED
  }

  /** 分红权益方向。 */
  public enum DividendDirectionV1 {
    RECEIVABLE,
    PAYABLE
  }

  /** 分红支付回执状态。 */
  public enum DividendPaymentStatusV1 {
    FAILED,
    PARTIALLY_PAID,
    PAID
  }

  /** 分红 runtime 操作结果类别。 */
  public enum DividendOutcomeV1 {
    APPLIED,
    REPLAYED
  }

  /** 分红支付对应的外部账本结果。 */
  public enum DividendLedgerStatusV1 {
    COMMITTED,
    REPLAYED
  }

  /** 记录日按 instrument/account 分组的不可变有符号持仓。 */
  public static final class DividendPositionSnapshotV1 {
    private final Map<String, Map<String, Long>> positions;

    /**
     * 创建记录日持仓快照。
     *
     * @param positions instrumentId 到 accountId 到 signedUnits 的映射
     */
    public DividendPositionSnapshotV1(Map<String, Map<String, Long>> positions) {
      Objects.requireNonNull(positions, "positions");
      TreeMap<String, Map<String, Long>> copied = new TreeMap<String, Map<String, Long>>();
      for (Map.Entry<String, Map<String, Long>> instrument : positions.entrySet()) {
        String instrumentId =
            requireVisibleIdentifierValue(
                instrument.getKey(), "instrumentId", 128, "dividend positions");
        Objects.requireNonNull(instrument.getValue(), "dividend account positions");
        TreeMap<String, Long> accounts = new TreeMap<String, Long>();
        for (Map.Entry<String, Long> account : instrument.getValue().entrySet()) {
          String accountId =
              requireVisibleIdentifierValue(
                  account.getKey(), "accountId", 160, "dividend positions");
          if (accounts.put(accountId, Objects.requireNonNull(account.getValue(), "signedUnits"))
              != null) {
            throw new IllegalArgumentException("dividend account position is duplicated");
          }
        }
        copied.put(instrumentId, Collections.unmodifiableMap(accounts));
      }
      this.positions = Collections.unmodifiableMap(copied);
    }

    /** 返回不可变的记录日持仓映射。 */
    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The nested maps are copied and wrapped with Collections.unmodifiableMap.")
    public Map<String, Map<String, Long>> positions() {
      return positions;
    }
  }

  /** 分红 runtime 安装或初始化结果。 */
  public static final class DividendRuntimeMutationV1 {
    private final MutationStatusV1 status;
    private final ObservationV1 observation;
    private final String runtimeStateHash;
    private final OptionalLong serviceDay;

    private DividendRuntimeMutationV1(
        MutationStatusV1 status,
        ObservationV1 observation,
        String runtimeStateHash,
        OptionalLong serviceDay) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.runtimeStateHash = requireSha256Text(runtimeStateHash, "runtimeStateHash");
      this.serviceDay = Objects.requireNonNull(serviceDay, "serviceDay");
    }

    /** 返回 APPLIED 或 UNCHANGED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回独立 runtime 状态哈希，不用于玩家展示。 */
    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    /** 返回可选服务日。 */
    public OptionalLong serviceDay() {
      return serviceDay;
    }
  }

  /** 分红公告注册或取消结果。 */
  public static final class DividendActionMutationV1 {
    private final MutationStatusV1 status;
    private final ObservationV1 observation;
    private final String actionId;
    private final DividendActionStatusV1 actionStatus;
    private final DividendOutcomeV1 outcome;
    private final String runtimeStateHash;
    private final OptionalLong serviceDay;

    private DividendActionMutationV1(
        MutationStatusV1 status,
        ObservationV1 observation,
        String actionId,
        DividendActionStatusV1 actionStatus,
        DividendOutcomeV1 outcome,
        String runtimeStateHash,
        OptionalLong serviceDay) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.actionId = requireText(actionId, "actionId");
      this.actionStatus = Objects.requireNonNull(actionStatus, "actionStatus");
      this.outcome = Objects.requireNonNull(outcome, "outcome");
      this.runtimeStateHash = requireSha256Text(runtimeStateHash, "runtimeStateHash");
      this.serviceDay = Objects.requireNonNull(serviceDay, "serviceDay");
    }

    /** 返回 APPLIED 或 UNCHANGED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回公告身份；仅用于内部状态关联。 */
    public String actionId() {
      return actionId;
    }

    /** 返回公告状态。 */
    public DividendActionStatusV1 actionStatus() {
      return actionStatus;
    }

    /** 返回 APPLIED 或 REPLAYED。 */
    public DividendOutcomeV1 outcome() {
      return outcome;
    }

    /** 返回独立 runtime 状态哈希。 */
    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    /** 返回可选服务日。 */
    public OptionalLong serviceDay() {
      return serviceDay;
    }
  }

  /** 分红服务日推进结果。 */
  public static final class DividendAdvanceResultV1 {
    private final MutationStatusV1 status;
    private final ObservationV1 observation;
    private final long previousDay;
    private final long currentDay;
    private final List<String> newlyPayableActionIds;
    private final String runtimeStateHash;
    private final OptionalLong serviceDay;

    private DividendAdvanceResultV1(
        MutationStatusV1 status,
        ObservationV1 observation,
        long previousDay,
        long currentDay,
        List<String> newlyPayableActionIds,
        String runtimeStateHash,
        OptionalLong serviceDay) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.previousDay = previousDay;
      this.currentDay = currentDay;
      this.newlyPayableActionIds =
          Collections.unmodifiableList(
              new ArrayList<String>(
                  Objects.requireNonNull(newlyPayableActionIds, "newlyPayableActionIds")));
      this.runtimeStateHash = requireSha256Text(runtimeStateHash, "runtimeStateHash");
      this.serviceDay = Objects.requireNonNull(serviceDay, "serviceDay");
    }

    public MutationStatusV1 status() {
      return status;
    }

    public ObservationV1 observation() {
      return observation;
    }

    public long previousDay() {
      return previousDay;
    }

    public long currentDay() {
      return currentDay;
    }

    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is copied and wrapped with Collections.unmodifiableList.")
    public List<String> newlyPayableActionIds() {
      return newlyPayableActionIds;
    }

    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    public OptionalLong serviceDay() {
      return serviceDay;
    }
  }

  /** 记录日冻结结果。 */
  public static final class DividendFreezeResultV1 {
    private final MutationStatusV1 status;
    private final ObservationV1 observation;
    private final List<String> claimIds;
    private final DividendOutcomeV1 outcome;
    private final String runtimeStateHash;
    private final OptionalLong serviceDay;

    private DividendFreezeResultV1(
        MutationStatusV1 status,
        ObservationV1 observation,
        List<String> claimIds,
        DividendOutcomeV1 outcome,
        String runtimeStateHash,
        OptionalLong serviceDay) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.claimIds =
          Collections.unmodifiableList(
              new ArrayList<String>(Objects.requireNonNull(claimIds, "claimIds")));
      this.outcome = Objects.requireNonNull(outcome, "outcome");
      this.runtimeStateHash = requireSha256Text(runtimeStateHash, "runtimeStateHash");
      this.serviceDay = Objects.requireNonNull(serviceDay, "serviceDay");
    }

    public MutationStatusV1 status() {
      return status;
    }

    public ObservationV1 observation() {
      return observation;
    }

    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is copied and wrapped with Collections.unmodifiableList.")
    public List<String> claimIds() {
      return claimIds;
    }

    public DividendOutcomeV1 outcome() {
      return outcome;
    }

    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    public OptionalLong serviceDay() {
      return serviceDay;
    }
  }

  /** canonical 分红 runtime 快照。 */
  public static final class DividendSnapshotViewV1 {
    private final ObservationV1 observation;
    private final byte[] runtimeSnapshot;
    private final String runtimeStateHash;
    private final OptionalLong serviceDay;
    private final long runtimeSchemaVersion;

    private DividendSnapshotViewV1(
        ObservationV1 observation,
        byte[] runtimeSnapshot,
        String runtimeStateHash,
        OptionalLong serviceDay,
        long runtimeSchemaVersion) {
      this.observation = Objects.requireNonNull(observation, "observation");
      Objects.requireNonNull(runtimeSnapshot, "runtimeSnapshot");
      if (runtimeSnapshot.length == 0) {
        throw new IllegalArgumentException("runtimeSnapshot must not be empty");
      }
      this.runtimeSnapshot = runtimeSnapshot.clone();
      this.runtimeStateHash = requireSha256Text(runtimeStateHash, "runtimeStateHash");
      this.serviceDay = Objects.requireNonNull(serviceDay, "serviceDay");
      if (runtimeSchemaVersion != 2L) {
        throw new IllegalArgumentException("dividend runtime schema is unsupported");
      }
      this.runtimeSchemaVersion = runtimeSchemaVersion;
    }

    public ObservationV1 observation() {
      return observation;
    }

    public byte[] runtimeSnapshot() {
      return runtimeSnapshot.clone();
    }

    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    public OptionalLong serviceDay() {
      return serviceDay;
    }

    public long runtimeSchemaVersion() {
      return runtimeSchemaVersion;
    }
  }

  /** 分红公告只读视图。 */
  public static final class DividendActionViewV1 {
    private final String actionId;
    private final String companyId;
    private final String instrumentId;
    private final long announceDay;
    private final long recordDay;
    private final long exDay;
    private final long payDay;
    private final long amountPerShareMinorUnits;
    private final DividendActionStatusV1 status;

    private DividendActionViewV1(
        String actionId,
        String companyId,
        String instrumentId,
        long announceDay,
        long recordDay,
        long exDay,
        long payDay,
        long amountPerShareMinorUnits,
        DividendActionStatusV1 status) {
      this.actionId = requireText(actionId, "actionId");
      this.companyId = requireText(companyId, "companyId");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.announceDay = announceDay;
      this.recordDay = recordDay;
      this.exDay = exDay;
      this.payDay = payDay;
      this.amountPerShareMinorUnits = amountPerShareMinorUnits;
      this.status = Objects.requireNonNull(status, "status");
    }

    public String actionId() {
      return actionId;
    }

    public String companyId() {
      return companyId;
    }

    public String instrumentId() {
      return instrumentId;
    }

    public long announceDay() {
      return announceDay;
    }

    public long recordDay() {
      return recordDay;
    }

    public long exDay() {
      return exDay;
    }

    public long payDay() {
      return payDay;
    }

    public long amountPerShareMinorUnits() {
      return amountPerShareMinorUnits;
    }

    public DividendActionStatusV1 status() {
      return status;
    }
  }

  /** 分红 claim 只读视图。 */
  public static final class DividendClaimViewV1 {
    private final String claimId;
    private final String actionId;
    private final String accountId;
    private final String instrumentId;
    private final long quantityUnits;
    private final DividendDirectionV1 direction;
    private final long amountMinorUnits;
    private final long recordDay;

    private DividendClaimViewV1(
        String claimId,
        String actionId,
        String accountId,
        String instrumentId,
        long quantityUnits,
        DividendDirectionV1 direction,
        long amountMinorUnits,
        long recordDay) {
      this.claimId = requireText(claimId, "claimId");
      this.actionId = requireText(actionId, "actionId");
      this.accountId = requireText(accountId, "accountId");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.quantityUnits = quantityUnits;
      this.direction = Objects.requireNonNull(direction, "direction");
      this.amountMinorUnits = amountMinorUnits;
      this.recordDay = recordDay;
    }

    public String claimId() {
      return claimId;
    }

    public String actionId() {
      return actionId;
    }

    public String accountId() {
      return accountId;
    }

    public String instrumentId() {
      return instrumentId;
    }

    public long quantityUnits() {
      return quantityUnits;
    }

    public DividendDirectionV1 direction() {
      return direction;
    }

    public long amountMinorUnits() {
      return amountMinorUnits;
    }

    public long recordDay() {
      return recordDay;
    }
  }

  /** 分红支付回执只读视图。 */
  public static final class DividendPaymentReceiptViewV1 {
    private final String claimId;
    private final String actionId;
    private final String ledgerTransactionId;
    private final DividendPaymentStatusV1 status;
    private final long previousCumulativePaidMinorUnits;
    private final long paymentAmountMinorUnits;
    private final long cumulativePaidMinorUnits;
    private final long remainingAmountMinorUnits;
    private final long observedDay;

    private DividendPaymentReceiptViewV1(
        String claimId,
        String actionId,
        String ledgerTransactionId,
        DividendPaymentStatusV1 status,
        long previousCumulativePaidMinorUnits,
        long paymentAmountMinorUnits,
        long cumulativePaidMinorUnits,
        long remainingAmountMinorUnits,
        long observedDay) {
      this.claimId = requireText(claimId, "claimId");
      this.actionId = requireText(actionId, "actionId");
      this.ledgerTransactionId = ledgerTransactionId;
      this.status = Objects.requireNonNull(status, "status");
      this.previousCumulativePaidMinorUnits = previousCumulativePaidMinorUnits;
      this.paymentAmountMinorUnits = paymentAmountMinorUnits;
      this.cumulativePaidMinorUnits = cumulativePaidMinorUnits;
      this.remainingAmountMinorUnits = remainingAmountMinorUnits;
      this.observedDay = observedDay;
    }

    private void requireClosedFor(DividendClaimViewV1 claim) {
      long reconstructedClaimAmount;
      try {
        reconstructedClaimAmount =
            Math.addExact(cumulativePaidMinorUnits, remainingAmountMinorUnits);
      } catch (ArithmeticException overflow) {
        throw formatFailure("dividend payment receipt amount overflows Java long");
      }
      if (previousCumulativePaidMinorUnits > cumulativePaidMinorUnits
          || reconstructedClaimAmount != claim.amountMinorUnits()
          || paymentAmountMinorUnits
              != cumulativePaidMinorUnits - previousCumulativePaidMinorUnits) {
        throw formatFailure("dividend payment receipt arithmetic is inconsistent");
      }
      switch (status) {
        case FAILED:
          if (paymentAmountMinorUnits != 0L
              || cumulativePaidMinorUnits != previousCumulativePaidMinorUnits) {
            throw formatFailure("failed dividend receipt reports a payment");
          }
          break;
        case PARTIALLY_PAID:
          if (paymentAmountMinorUnits <= 0L || remainingAmountMinorUnits <= 0L) {
            throw formatFailure("partial dividend receipt is not partial");
          }
          break;
        case PAID:
          if (paymentAmountMinorUnits <= 0L || remainingAmountMinorUnits != 0L) {
            throw formatFailure("paid dividend receipt does not close");
          }
          break;
        default:
          throw new AssertionError("unreachable dividend payment status");
      }
      if ((status == DividendPaymentStatusV1.PARTIALLY_PAID
              || status == DividendPaymentStatusV1.PAID)
          && ledgerTransactionId == null) {
        throw formatFailure("settled dividend receipt has no ledger transaction");
      }
    }

    public String claimId() {
      return claimId;
    }

    public String actionId() {
      return actionId;
    }

    public Optional<String> ledgerTransactionId() {
      return Optional.ofNullable(ledgerTransactionId);
    }

    public DividendPaymentStatusV1 status() {
      return status;
    }

    public long previousCumulativePaidMinorUnits() {
      return previousCumulativePaidMinorUnits;
    }

    public long paymentAmountMinorUnits() {
      return paymentAmountMinorUnits;
    }

    public long cumulativePaidMinorUnits() {
      return cumulativePaidMinorUnits;
    }

    public long remainingAmountMinorUnits() {
      return remainingAmountMinorUnits;
    }

    public long observedDay() {
      return observedDay;
    }
  }

  /** 当前支付批次中的单项。 */
  public static final class DividendPaymentItemViewV1 {
    private final String claimId;
    private final String actionId;
    private final String accountId;
    private final String instrumentId;
    private final DividendDirectionV1 direction;
    private final long claimAmountMinorUnits;
    private final long cumulativePaidMinorUnits;
    private final long remainingAmountMinorUnits;

    private DividendPaymentItemViewV1(
        String claimId,
        String actionId,
        String accountId,
        String instrumentId,
        DividendDirectionV1 direction,
        long claimAmountMinorUnits,
        long cumulativePaidMinorUnits,
        long remainingAmountMinorUnits) {
      this.claimId = requireText(claimId, "claimId");
      this.actionId = requireText(actionId, "actionId");
      this.accountId = requireText(accountId, "accountId");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.direction = Objects.requireNonNull(direction, "direction");
      this.claimAmountMinorUnits = claimAmountMinorUnits;
      this.cumulativePaidMinorUnits = cumulativePaidMinorUnits;
      this.remainingAmountMinorUnits = remainingAmountMinorUnits;
    }

    private void requireClosedFor(DividendClaimViewV1 claim, DividendPaymentReceiptViewV1 receipt) {
      long receiptCumulative = receipt == null ? 0L : receipt.cumulativePaidMinorUnits();
      long reconstructedClaimAmount;
      try {
        reconstructedClaimAmount =
            Math.addExact(cumulativePaidMinorUnits, remainingAmountMinorUnits);
      } catch (ArithmeticException overflow) {
        throw formatFailure("dividend payment item amount overflows Java long");
      }
      if (!claim.actionId().equals(actionId)
          || !claim.accountId().equals(accountId)
          || !claim.instrumentId().equals(instrumentId)
          || claim.direction() != direction
          || claim.amountMinorUnits() != claimAmountMinorUnits
          || cumulativePaidMinorUnits != receiptCumulative
          || reconstructedClaimAmount != claimAmountMinorUnits) {
        throw formatFailure("dividend payment item does not close with its claim and receipt");
      }
    }

    public String claimId() {
      return claimId;
    }

    public String actionId() {
      return actionId;
    }

    public String accountId() {
      return accountId;
    }

    public String instrumentId() {
      return instrumentId;
    }

    public DividendDirectionV1 direction() {
      return direction;
    }

    public long claimAmountMinorUnits() {
      return claimAmountMinorUnits;
    }

    public long cumulativePaidMinorUnits() {
      return cumulativePaidMinorUnits;
    }

    public long remainingAmountMinorUnits() {
      return remainingAmountMinorUnits;
    }
  }

  /** 当前分红支付批次。 */
  public static final class DividendPaymentBatchV1 {
    private final MutationStatusV1 status;
    private final ObservationV1 observation;
    private final String batchId;
    private final String actionId;
    private final List<DividendPaymentItemViewV1> items;
    private final String runtimeStateHash;
    private final OptionalLong serviceDay;

    private DividendPaymentBatchV1(
        MutationStatusV1 status,
        ObservationV1 observation,
        String batchId,
        String actionId,
        List<DividendPaymentItemViewV1> items,
        String runtimeStateHash,
        OptionalLong serviceDay) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.batchId = requireText(batchId, "batchId");
      this.actionId = requireText(actionId, "actionId");
      this.items =
          Collections.unmodifiableList(
              new ArrayList<DividendPaymentItemViewV1>(Objects.requireNonNull(items, "items")));
      this.runtimeStateHash = requireSha256Text(runtimeStateHash, "runtimeStateHash");
      this.serviceDay = Objects.requireNonNull(serviceDay, "serviceDay");
    }

    public MutationStatusV1 status() {
      return status;
    }

    public ObservationV1 observation() {
      return observation;
    }

    public String batchId() {
      return batchId;
    }

    public String actionId() {
      return actionId;
    }

    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is copied and wrapped with Collections.unmodifiableList.")
    public List<DividendPaymentItemViewV1> items() {
      return items;
    }

    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    public OptionalLong serviceDay() {
      return serviceDay;
    }
  }

  /** 分红支付账本结算结果。 */
  public static final class DividendPaymentSettlementV1 {
    private final ObservationV1 observation;
    private final DividendLedgerStatusV1 ledgerStatus;
    private final String claimId;
    private final long paymentAmountMinorUnits;
    private final String runtimeStateHash;
    private final OptionalLong serviceDay;

    private DividendPaymentSettlementV1(
        ObservationV1 observation,
        DividendLedgerStatusV1 ledgerStatus,
        String claimId,
        long paymentAmountMinorUnits,
        String runtimeStateHash,
        OptionalLong serviceDay) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.ledgerStatus = Objects.requireNonNull(ledgerStatus, "ledgerStatus");
      this.claimId = requireText(claimId, "claimId");
      this.paymentAmountMinorUnits = paymentAmountMinorUnits;
      this.runtimeStateHash = requireSha256Text(runtimeStateHash, "runtimeStateHash");
      this.serviceDay = Objects.requireNonNull(serviceDay, "serviceDay");
    }

    public ObservationV1 observation() {
      return observation;
    }

    public DividendLedgerStatusV1 ledgerStatus() {
      return ledgerStatus;
    }

    public String claimId() {
      return claimId;
    }

    public long paymentAmountMinorUnits() {
      return paymentAmountMinorUnits;
    }

    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    public OptionalLong serviceDay() {
      return serviceDay;
    }
  }

  /** 公告、claim、支付回执和 current payment item 的只读视图。 */
  public static final class DividendViewV1 {
    private final ObservationV1 observation;
    private final String runtimeStateHash;
    private final long serviceDay;
    private final String activeScenario;
    private final List<DividendActionViewV1> actions;
    private final List<DividendClaimViewV1> claims;
    private final List<DividendPaymentReceiptViewV1> paymentReceipts;
    private final List<DividendPaymentItemViewV1> paymentItems;

    private DividendViewV1(
        ObservationV1 observation,
        String runtimeStateHash,
        long serviceDay,
        String activeScenario,
        List<DividendActionViewV1> actions,
        List<DividendClaimViewV1> claims,
        List<DividendPaymentReceiptViewV1> paymentReceipts,
        List<DividendPaymentItemViewV1> paymentItems) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.runtimeStateHash = requireSha256Text(runtimeStateHash, "runtimeStateHash");
      this.serviceDay = serviceDay;
      this.activeScenario = activeScenario;
      this.actions =
          Collections.unmodifiableList(
              new ArrayList<DividendActionViewV1>(Objects.requireNonNull(actions, "actions")));
      this.claims =
          Collections.unmodifiableList(
              new ArrayList<DividendClaimViewV1>(Objects.requireNonNull(claims, "claims")));
      this.paymentReceipts =
          Collections.unmodifiableList(
              new ArrayList<DividendPaymentReceiptViewV1>(
                  Objects.requireNonNull(paymentReceipts, "paymentReceipts")));
      this.paymentItems =
          Collections.unmodifiableList(
              new ArrayList<DividendPaymentItemViewV1>(
                  Objects.requireNonNull(paymentItems, "paymentItems")));
    }

    public ObservationV1 observation() {
      return observation;
    }

    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    public long serviceDay() {
      return serviceDay;
    }

    public Optional<String> activeScenario() {
      return Optional.ofNullable(activeScenario);
    }

    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is copied and wrapped with Collections.unmodifiableList.")
    public List<DividendActionViewV1> actions() {
      return actions;
    }

    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is copied and wrapped with Collections.unmodifiableList.")
    public List<DividendClaimViewV1> claims() {
      return claims;
    }

    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is copied and wrapped with Collections.unmodifiableList.")
    public List<DividendPaymentReceiptViewV1> paymentReceipts() {
      return paymentReceipts;
    }

    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is copied and wrapped with Collections.unmodifiableList.")
    public List<DividendPaymentItemViewV1> paymentItems() {
      return paymentItems;
    }
  }

  /** 基金命令执行结果。 */
  public static final class FundCommandResultV1 {
    private final MutationStatusV1 status;
    private final ObservationV1 observation;
    private final String bookStateHash;
    private final String runtimeStateHash;
    private final long runtimeSchemaVersion;
    private final long serviceTick;
    private final long serviceDay;

    private FundCommandResultV1(
        MutationStatusV1 status,
        ObservationV1 observation,
        String bookStateHash,
        String runtimeStateHash,
        long runtimeSchemaVersion,
        long serviceTick,
        long serviceDay) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.bookStateHash = requireSha256Text(bookStateHash, "bookStateHash");
      this.runtimeStateHash = runtimeStateHash;
      this.runtimeSchemaVersion = runtimeSchemaVersion;
      this.serviceTick = serviceTick;
      this.serviceDay = serviceDay;
    }

    /** 返回 APPLIED 或 UNCHANGED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回基金书状态哈希。 */
    public String bookStateHash() {
      return bookStateHash;
    }

    /** 返回 runtime 状态哈希。 */
    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    /** 返回 runtime schema。 */
    public long runtimeSchemaVersion() {
      return runtimeSchemaVersion;
    }

    /** 返回基金服务 tick。 */
    public long serviceTick() {
      return serviceTick;
    }

    /** 返回基金服务日。 */
    public long serviceDay() {
      return serviceDay;
    }
  }

  /** canonical 基金 runtime 快照。 */
  public static final class FundSnapshotViewV1 {
    private final ObservationV1 observation;
    private final byte[] runtimeSnapshot;
    private final String runtimeStateHash;
    private final String bookStateHash;
    private final long runtimeSchemaVersion;
    private final long serviceTick;
    private final long serviceDay;

    private FundSnapshotViewV1(
        ObservationV1 observation,
        byte[] runtimeSnapshot,
        String runtimeStateHash,
        String bookStateHash,
        long runtimeSchemaVersion,
        long serviceTick,
        long serviceDay) {
      this.observation = Objects.requireNonNull(observation, "observation");
      Objects.requireNonNull(runtimeSnapshot, "runtimeSnapshot");
      if (runtimeSnapshot.length == 0) {
        throw new IllegalArgumentException("runtimeSnapshot must not be empty");
      }
      this.runtimeSnapshot = runtimeSnapshot.clone();
      this.runtimeStateHash = requireSha256Text(runtimeStateHash, "runtimeStateHash");
      this.bookStateHash = requireSha256Text(bookStateHash, "bookStateHash");
      this.runtimeSchemaVersion = runtimeSchemaVersion;
      this.serviceTick = serviceTick;
      this.serviceDay = serviceDay;
    }

    /** 返回读取时绑定的 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 Rust 版本化二进制基金 runtime 快照。 */
    public byte[] runtimeSnapshot() {
      return runtimeSnapshot.clone();
    }

    /** 返回基金 runtime 状态哈希。 */
    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    /** 返回基金书状态哈希。 */
    public String bookStateHash() {
      return bookStateHash;
    }

    /** 返回 runtime schema。 */
    public long runtimeSchemaVersion() {
      return runtimeSchemaVersion;
    }

    /** 返回 runtime 服务 tick。 */
    public long serviceTick() {
      return serviceTick;
    }

    /** 返回 runtime 服务日。 */
    public long serviceDay() {
      return serviceDay;
    }
  }

  /** 基金定义、订单和生命周期只读视图。 */
  public static final class FundViewV1 {
    private final ObservationV1 observation;
    private final String bookStateHash;
    private final String runtimeStateHash;
    private final long runtimeSchemaVersion;
    private final long serviceTick;
    private final long serviceDay;

    private FundViewV1(
        ObservationV1 observation,
        String bookStateHash,
        String runtimeStateHash,
        long runtimeSchemaVersion,
        long serviceTick,
        long serviceDay) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.bookStateHash = requireSha256Text(bookStateHash, "bookStateHash");
      this.runtimeStateHash = runtimeStateHash;
      this.runtimeSchemaVersion = runtimeSchemaVersion;
      this.serviceTick = serviceTick;
      this.serviceDay = serviceDay;
    }

    /** 返回读取时绑定的 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回基金书状态哈希。 */
    public String bookStateHash() {
      return bookStateHash;
    }

    /** 返回 runtime 状态哈希。 */
    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    /** 返回 runtime schema。 */
    public long runtimeSchemaVersion() {
      return runtimeSchemaVersion;
    }

    /** 返回基金服务 tick。 */
    public long serviceTick() {
      return serviceTick;
    }

    /** 返回基金服务日。 */
    public long serviceDay() {
      return serviceDay;
    }
  }

  /** 商品报价安装或观测结果。 */
  public static final class ProductQuoteMutationResultV1 {
    private final MutationStatusV1 status;
    private final ObservationV1 observation;
    private final String quoteStateHash;
    private final int changedCount;
    private final int matchedCount;
    private final List<CommodityQuoteViewV1> quotes;

    private ProductQuoteMutationResultV1(
        MutationStatusV1 status,
        ObservationV1 observation,
        String quoteStateHash,
        int changedCount,
        int matchedCount,
        List<CommodityQuoteViewV1> quotes) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.quoteStateHash = requireSha256Text(quoteStateHash, "quoteStateHash");
      if (changedCount < 0 || matchedCount < 0 || changedCount > matchedCount) {
        throw new IllegalArgumentException("product quote mutation counts are invalid");
      }
      this.changedCount = changedCount;
      this.matchedCount = matchedCount;
      this.quotes =
          Collections.unmodifiableList(
              new ArrayList<CommodityQuoteViewV1>(Objects.requireNonNull(quotes, "quotes")));
      if (this.quotes.size() != matchedCount) {
        throw new IllegalArgumentException("product quote mutation list count differs");
      }
    }

    /** 返回 APPLIED 或 UNCHANGED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回权威 handle observation；运行时状态哈希保持不变。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回商品报价状态独立哈希。 */
    public String quoteStateHash() {
      return quoteStateHash;
    }

    /** 返回实际推进报价状态的商品数量。 */
    public int changedCount() {
      return changedCount;
    }

    /** 返回本批匹配的商品数量。 */
    public int matchedCount() {
      return matchedCount;
    }

    /** 返回本批聚合后的最新商品报价。 */
    public List<CommodityQuoteViewV1> quotes() {
      return quotes;
    }

    /** 返回是否实际推进报价状态。 */
    public boolean changed() {
      return status == MutationStatusV1.APPLIED;
    }
  }

  /** 商品最新报价和有界日线视图。 */
  public static final class ProductQuotesViewV1 {
    private final ObservationV1 observation;
    private final String quoteStateHash;
    private final List<CommodityQuoteViewV1> quotes;
    private final List<CommodityDailyBarViewV1> history;

    private ProductQuotesViewV1(
        ObservationV1 observation,
        String quoteStateHash,
        List<CommodityQuoteViewV1> quotes,
        List<CommodityDailyBarViewV1> history) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.quoteStateHash = requireSha256Text(quoteStateHash, "quoteStateHash");
      this.quotes =
          Collections.unmodifiableList(
              new ArrayList<CommodityQuoteViewV1>(Objects.requireNonNull(quotes, "quotes")));
      this.history =
          Collections.unmodifiableList(
              new ArrayList<CommodityDailyBarViewV1>(Objects.requireNonNull(history, "history")));
    }

    /** 返回读取时绑定的权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回报价状态哈希。 */
    public String quoteStateHash() {
      return quoteStateHash;
    }

    /** 返回最新商品报价。 */
    public List<CommodityQuoteViewV1> quotes() {
      return quotes;
    }

    /** 返回请求商品的最近日线，未请求历史时为空。 */
    public List<CommodityDailyBarViewV1> history() {
      return history;
    }
  }

  /** 完整 canonical 商品报价快照视图。 */
  public static final class ProductQuoteSnapshotViewV1 {
    private final ObservationV1 observation;
    private final byte[] quoteSnapshot;
    private final String quoteStateHash;

    private ProductQuoteSnapshotViewV1(
        ObservationV1 observation, byte[] quoteSnapshot, String quoteStateHash) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.quoteSnapshot = Objects.requireNonNull(quoteSnapshot, "quoteSnapshot").clone();
      this.quoteStateHash = requireSha256Text(quoteStateHash, "quoteStateHash");
    }

    /** 返回读取时绑定的权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 Rust 生成的版本化二进制商品报价快照。 */
    public byte[] quoteSnapshot() {
      return quoteSnapshot.clone();
    }

    /** 返回报价状态独立哈希。 */
    public String quoteStateHash() {
      return quoteStateHash;
    }
  }

  /** 产品目录指数水平只读视图。 */
  public static final class ProductIndexLevelsViewV1 {
    private final ObservationV1 observation;
    private final String catalogStateHash;
    private final long gameDay;
    private final List<ProductIndexLevelViewV1> indices;

    private ProductIndexLevelsViewV1(
        ObservationV1 observation,
        String catalogStateHash,
        long gameDay,
        List<ProductIndexLevelViewV1> indices) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.catalogStateHash = requireSha256Text(catalogStateHash, "catalogStateHash");
      if (gameDay < 0L) {
        throw new IllegalArgumentException("gameDay must be non-negative");
      }
      this.gameDay = gameDay;
      this.indices =
          Collections.unmodifiableList(
              new ArrayList<ProductIndexLevelViewV1>(Objects.requireNonNull(indices, "indices")));
    }

    /** 返回读取时绑定的权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回产品目录哈希。 */
    public String catalogStateHash() {
      return catalogStateHash;
    }

    /** 返回指数水平计算游戏日。 */
    public long gameDay() {
      return gameDay;
    }

    /** 返回按指数身份排序的指数水平。 */
    public List<ProductIndexLevelViewV1> indices() {
      return indices;
    }
  }

  /** 单个指数水平或明确的成分缺失结果。 */
  public static final class ProductIndexLevelViewV1 {
    private final String indexId;
    private final String kind;
    private final String definitionHash;
    private final String status;
    private final Long levelRaw;
    private final List<String> missingComponentIds;

    private ProductIndexLevelViewV1(
        String indexId,
        String kind,
        String definitionHash,
        String status,
        Long levelRaw,
        List<String> missingComponentIds) {
      this.indexId = requireText(indexId, "indexId");
      this.kind = requireText(kind, "kind");
      this.definitionHash = requireSha256Text(definitionHash, "definitionHash");
      this.status = requireText(status, "status");
      this.levelRaw = levelRaw;
      this.missingComponentIds =
          Collections.unmodifiableList(
              new ArrayList<String>(
                  Objects.requireNonNull(missingComponentIds, "missingComponentIds")));
    }

    /** 返回指数身份。 */
    public String indexId() {
      return indexId;
    }

    /** 返回指数类别。 */
    public String kind() {
      return kind;
    }

    /** 返回定义哈希。 */
    public String definitionHash() {
      return definitionHash;
    }

    /** 返回 AVAILABLE 或 UNAVAILABLE。 */
    public String status() {
      return status;
    }

    /** 返回可选指数水平原始价格。 */
    public Long levelRaw() {
      return levelRaw;
    }

    /** 返回缺失成分身份。 */
    public List<String> missingComponentIds() {
      return missingComponentIds;
    }
  }

  /** 官方日收盘认证的只读历史视图。 */
  public static final class OfficialCloseHistoryViewV1 {
    private final ObservationV1 observation;
    private final String instrumentId;
    private final long throughGameDay;
    private final int targetWindowDays;
    private final List<OfficialCloseSnapshotViewV1> snapshots;

    private OfficialCloseHistoryViewV1(
        ObservationV1 observation,
        String instrumentId,
        long throughGameDay,
        int targetWindowDays,
        List<OfficialCloseSnapshotViewV1> snapshots) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      if (throughGameDay < 0L || targetWindowDays < 1) {
        throw new IllegalArgumentException("official close history window is invalid");
      }
      this.throughGameDay = throughGameDay;
      this.targetWindowDays = targetWindowDays;
      if (snapshots.size() > targetWindowDays) {
        throw new IllegalArgumentException("official close history exceeds its requested window");
      }
      this.snapshots =
          Collections.unmodifiableList(
              new ArrayList<OfficialCloseSnapshotViewV1>(
                  Objects.requireNonNull(snapshots, "snapshots")));
    }

    /** 返回读取时绑定的 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回标的身份。 */
    public String instrumentId() {
      return instrumentId;
    }

    /** 返回截止游戏日。 */
    public long throughGameDay() {
      return throughGameDay;
    }

    /** 返回请求窗口大小。 */
    public int targetWindowDays() {
      return targetWindowDays;
    }

    /** 返回按游戏日升序的认证快照。 */
    public List<OfficialCloseSnapshotViewV1> snapshots() {
      return snapshots;
    }
  }

  /** 单个官方日收盘认证快照。 */
  public static final class OfficialCloseSnapshotViewV1 {
    private final String snapshotId;
    private final long gameDay;
    private final Price officialClose;
    private final int observationCount;
    private final long capturedTick;
    private final long sourceStateVersion;
    private final String sourceHash;

    private OfficialCloseSnapshotViewV1(
        String snapshotId,
        long gameDay,
        Price officialClose,
        int observationCount,
        long capturedTick,
        long sourceStateVersion,
        String sourceHash) {
      this.snapshotId =
          requireVisibleIdentifierValue(snapshotId, "snapshotId", 160, "official close snapshot");
      if (gameDay < 0L
          || observationCount <= 0
          || observationCount > MAX_OFFICIAL_CLOSE_TICKS_PER_DAY
          || capturedTick < 0L
          || capturedTick != (long) observationCount - 1L
          || sourceStateVersion < 0L) {
        throw new IllegalArgumentException("official close snapshot counters are invalid");
      }
      this.gameDay = gameDay;
      this.officialClose = Objects.requireNonNull(officialClose, "officialClose");
      this.observationCount = observationCount;
      this.capturedTick = capturedTick;
      this.sourceStateVersion = sourceStateVersion;
      this.sourceHash = requireSha256Text(sourceHash, "sourceHash");
    }

    /** 返回稳定快照身份。 */
    public String snapshotId() {
      return snapshotId;
    }

    /** 返回游戏日。 */
    public long gameDay() {
      return gameDay;
    }

    /** 返回认证收盘价。 */
    public Price officialClose() {
      return officialClose;
    }

    /** 返回入选 tick 数。 */
    public int observationCount() {
      return observationCount;
    }

    /** 返回最后入选 tick。 */
    public long capturedTick() {
      return capturedTick;
    }

    /** 返回来源报价状态版本。 */
    public long sourceStateVersion() {
      return sourceStateVersion;
    }

    /** 返回来源证据哈希。 */
    public String sourceHash() {
      return sourceHash;
    }
  }

  /** 单个商品最新聚合报价。 */
  public static final class CommodityQuoteViewV1 {
    private final String sourceModId;
    private final String commodityId;
    private final long gameDay;
    private final long tick;
    private final Long bidRaw;
    private final Long askRaw;
    private final long midRaw;
    private final long supplyUnits;
    private final long demandUnits;
    private final int marketCount;
    private final String sourceHash;

    private CommodityQuoteViewV1(
        String sourceModId,
        String commodityId,
        long gameDay,
        long tick,
        Long bidRaw,
        Long askRaw,
        long midRaw,
        long supplyUnits,
        long demandUnits,
        int marketCount,
        String sourceHash) {
      this.sourceModId = requireText(sourceModId, "sourceModId");
      this.commodityId = requireText(commodityId, "commodityId");
      if (gameDay < 0L
          || tick < 0L
          || midRaw <= 0L
          || supplyUnits < 0L
          || demandUnits < 0L
          || marketCount <= 0) {
        throw new IllegalArgumentException("commodity quote view contains invalid values");
      }
      this.gameDay = gameDay;
      this.tick = tick;
      this.bidRaw = bidRaw;
      this.askRaw = askRaw;
      this.midRaw = midRaw;
      this.supplyUnits = supplyUnits;
      this.demandUnits = demandUnits;
      this.marketCount = marketCount;
      this.sourceHash = requireSha256Text(sourceHash, "sourceHash");
    }

    /** 返回来源 Mod。 */
    public String sourceModId() {
      return sourceModId;
    }

    /** 返回来源内商品 ID。 */
    public String commodityId() {
      return commodityId;
    }

    /** 返回观测游戏日。 */
    public long gameDay() {
      return gameDay;
    }

    /** 返回观测 tick。 */
    public long tick() {
      return tick;
    }

    /** 返回可选 bid 原始价格。 */
    public Long bidRaw() {
      return bidRaw;
    }

    /** 返回可选 ask 原始价格。 */
    public Long askRaw() {
      return askRaw;
    }

    /** 返回 mid 原始价格。 */
    public long midRaw() {
      return midRaw;
    }

    /** 返回聚合供给单位。 */
    public long supplyUnits() {
      return supplyUnits;
    }

    /** 返回聚合需求单位。 */
    public long demandUnits() {
      return demandUnits;
    }

    /** 返回参与市场数量。 */
    public int marketCount() {
      return marketCount;
    }

    /** 返回逐市场来源摘要。 */
    public String sourceHash() {
      return sourceHash;
    }
  }

  /** 商品真实报价观测派生的单日日线。 */
  public static final class CommodityDailyBarViewV1 {
    private final long gameDay;
    private final long openRaw;
    private final long highRaw;
    private final long lowRaw;
    private final long closeRaw;
    private final long firstTick;
    private final long lastTick;
    private final int observationCount;

    private CommodityDailyBarViewV1(
        long gameDay,
        long openRaw,
        long highRaw,
        long lowRaw,
        long closeRaw,
        long firstTick,
        long lastTick,
        int observationCount) {
      if (gameDay < 0L
          || openRaw <= 0L
          || highRaw <= 0L
          || lowRaw <= 0L
          || closeRaw <= 0L
          || firstTick < 0L
          || lastTick < firstTick
          || observationCount <= 0) {
        throw new IllegalArgumentException("commodity daily bar contains invalid values");
      }
      this.gameDay = gameDay;
      this.openRaw = openRaw;
      this.highRaw = highRaw;
      this.lowRaw = lowRaw;
      this.closeRaw = closeRaw;
      this.firstTick = firstTick;
      this.lastTick = lastTick;
      this.observationCount = observationCount;
    }

    /** 返回游戏日。 */
    public long gameDay() {
      return gameDay;
    }

    /** 返回开盘 mid 原始价格。 */
    public long openRaw() {
      return openRaw;
    }

    /** 返回最高 mid 原始价格。 */
    public long highRaw() {
      return highRaw;
    }

    /** 返回最低 mid 原始价格。 */
    public long lowRaw() {
      return lowRaw;
    }

    /** 返回收盘 mid 原始价格。 */
    public long closeRaw() {
      return closeRaw;
    }

    /** 返回当日首个报价 tick。 */
    public long firstTick() {
      return firstTick;
    }

    /** 返回当日最后报价 tick。 */
    public long lastTick() {
      return lastTick;
    }

    /** 返回当日真实报价更新次数。 */
    public int observationCount() {
      return observationCount;
    }
  }

  /** 产品目录安装结果。 */
  public static final class ProductCatalogMutationResultV1 {
    private final MutationStatusV1 status;
    private final ObservationV1 observation;
    private final String catalogStateHash;

    private ProductCatalogMutationResultV1(
        MutationStatusV1 status, ObservationV1 observation, String catalogStateHash) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.catalogStateHash = requireSha256Text(catalogStateHash, "catalogStateHash");
      if (status == MutationStatusV1.REPLAYED) {
        throw new IllegalArgumentException("product catalog install cannot be replayed");
      }
    }

    /** 返回 APPLIED 或 UNCHANGED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回安装后的权威 handle observation；运行时状态哈希保持不变。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回独立于运行时状态的产品目录哈希。 */
    public String catalogStateHash() {
      return catalogStateHash;
    }

    /** 返回本次安装是否实际替换了目录。 */
    public boolean changed() {
      return status == MutationStatusV1.APPLIED;
    }
  }

  /** 只读产品目录视图。 */
  public static final class ProductCatalogViewV1 {
    private final ObservationV1 observation;
    private final byte[] catalogSnapshot;
    private final String catalogStateHash;

    private ProductCatalogViewV1(
        ObservationV1 observation, byte[] catalogSnapshot, String catalogStateHash) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.catalogSnapshot = Objects.requireNonNull(catalogSnapshot, "catalogSnapshot").clone();
      this.catalogStateHash = requireSha256Text(catalogStateHash, "catalogStateHash");
    }

    /** 返回读取时绑定的权威 handle observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 Rust 生成的版本化二进制产品目录快照。 */
    public byte[] catalogSnapshot() {
      return catalogSnapshot.clone();
    }

    /** 返回独立产品目录状态哈希。 */
    public String catalogStateHash() {
      return catalogStateHash;
    }
  }

  /** 当前商品主力合约只读视图。 */
  public static final class CurrentCommodityContractsViewV1 {
    private final ObservationV1 observation;
    private final String catalogStateHash;
    private final List<CommodityContractViewV1> contracts;

    private CurrentCommodityContractsViewV1(
        ObservationV1 observation,
        String catalogStateHash,
        List<CommodityContractViewV1> contracts) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.catalogStateHash = requireSha256Text(catalogStateHash, "catalogStateHash");
      this.contracts =
          Collections.unmodifiableList(
              new ArrayList<CommodityContractViewV1>(
                  Objects.requireNonNull(contracts, "contracts")));
    }

    /** 返回读取时绑定的权威 handle observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回当前产品目录状态哈希。 */
    public String catalogStateHash() {
      return catalogStateHash;
    }

    /** 返回按商品身份排序的当前主力合约。 */
    public List<CommodityContractViewV1> contracts() {
      return contracts;
    }
  }

  /** 单个当前商品主力合约的只读投影。 */
  public static final class CommodityContractViewV1 {
    private final String sourceModId;
    private final String commodityId;
    private final String seriesId;
    private final String contractInstrumentId;
    private final long lastTradeGameDay;
    private final long expiryGameDay;
    private final Quantity multiplierUnits;
    private final String marginPolicyId;

    private CommodityContractViewV1(
        String sourceModId,
        String commodityId,
        String seriesId,
        String contractInstrumentId,
        long lastTradeGameDay,
        long expiryGameDay,
        Quantity multiplierUnits,
        String marginPolicyId) {
      this.sourceModId = requireText(sourceModId, "sourceModId");
      this.commodityId = requireText(commodityId, "commodityId");
      this.seriesId = requireText(seriesId, "seriesId");
      this.contractInstrumentId = requireText(contractInstrumentId, "contractInstrumentId");
      if (lastTradeGameDay < 0L
          || expiryGameDay <= lastTradeGameDay
          || multiplierUnits.units() <= 0L) {
        throw new IllegalArgumentException("commodity contract dates or multiplier are invalid");
      }
      this.lastTradeGameDay = lastTradeGameDay;
      this.expiryGameDay = expiryGameDay;
      this.multiplierUnits = Objects.requireNonNull(multiplierUnits, "multiplierUnits");
      this.marginPolicyId = requireText(marginPolicyId, "marginPolicyId");
    }

    /** 返回来源 Mod 身份。 */
    public String sourceModId() {
      return sourceModId;
    }

    /** 返回来源内商品身份。 */
    public String commodityId() {
      return commodityId;
    }

    /** 返回合约系列身份。 */
    public String seriesId() {
      return seriesId;
    }

    /** 返回运行时合约工具身份。 */
    public String contractInstrumentId() {
      return contractInstrumentId;
    }

    /** 返回最后交易日。 */
    public long lastTradeGameDay() {
      return lastTradeGameDay;
    }

    /** 返回到期游戏日。 */
    public long expiryGameDay() {
      return expiryGameDay;
    }

    /** 返回每张合约数量乘数。 */
    public Quantity multiplierUnits() {
      return multiplierUnits;
    }

    /** 返回保证金策略身份。 */
    public String marginPolicyId() {
      return marginPolicyId;
    }
  }

  /** 商品命令所绑定的同代 catalog/quote 状态引用；只供 authority 构造请求。 */
  public static final class CommodityMarketReferenceV1 {
    private final ObservationV1 observation;
    private final String catalogStateHash;
    private final String quoteStateHash;

    private CommodityMarketReferenceV1(
        ObservationV1 observation, String catalogStateHash, String quoteStateHash) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.catalogStateHash = requireSha256Text(catalogStateHash, "catalogStateHash");
      this.quoteStateHash = requireSha256Text(quoteStateHash, "quoteStateHash");
    }

    /** 返回该引用绑定的权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 catalog 审计哈希。 */
    public String catalogStateHash() {
      return catalogStateHash;
    }

    /** 返回 quote 审计哈希。 */
    public String quoteStateHash() {
      return quoteStateHash;
    }
  }

  /** 商品现金流的显示类型。 */
  public enum CommodityCashflowKindV1 {
    OPEN,
    CLOSE
  }

  /** 商品仓位方向；新开仓只允许 LONG，SHORT 仅用于读取旧 book。 */
  public enum CommodityPositionSideV1 {
    LONG,
    SHORT
  }

  /** 商品 ABI 响应中的公开合约投影，不包含 policy/source hash。 */
  public static final class CommodityCashContractViewV1 {
    private final String sourceModId;
    private final String commodityId;
    private final String contractInstrumentId;
    private final long lastTradeGameDay;
    private final long expiryGameDay;
    private final Quantity multiplierUnits;

    private CommodityCashContractViewV1(
        String sourceModId,
        String commodityId,
        String contractInstrumentId,
        long lastTradeGameDay,
        long expiryGameDay,
        Quantity multiplierUnits) {
      this.sourceModId =
          requireVisibleIdentifierValue(sourceModId, "sourceModId", 128, "commodity cash contract");
      this.commodityId =
          requireVisibleIdentifierValue(commodityId, "commodityId", 160, "commodity cash contract");
      this.contractInstrumentId =
          requireVisibleIdentifierValue(
              contractInstrumentId, "contractInstrumentId", 160, "commodity cash contract");
      this.lastTradeGameDay = lastTradeGameDay;
      this.expiryGameDay = expiryGameDay;
      if (lastTradeGameDay < 0L
          || expiryGameDay <= lastTradeGameDay
          || multiplierUnits.units() <= 0L) {
        throw new IllegalArgumentException("commodity cash contract values are invalid");
      }
      this.multiplierUnits = Objects.requireNonNull(multiplierUnits, "multiplierUnits");
    }

    /** 返回商品来源 Mod。 */
    public String sourceModId() {
      return sourceModId;
    }

    /** 返回来源内商品 ID。 */
    public String commodityId() {
      return commodityId;
    }

    /** 返回冻结合约工具身份。 */
    public String contractInstrumentId() {
      return contractInstrumentId;
    }

    /** 返回最后交易日。 */
    public long lastTradeGameDay() {
      return lastTradeGameDay;
    }

    /** 返回到期游戏日。 */
    public long expiryGameDay() {
      return expiryGameDay;
    }

    /** 返回数量乘数。 */
    public Quantity multiplierUnits() {
      return multiplierUnits;
    }
  }

  /** 商品预览的只读经济结果。 */
  public static final class CommodityTradePreviewV1 {
    private final ObservationV1 observation;
    private final CommodityCashflowKindV1 kind;
    private final String accountId;
    private final CommodityCashContractViewV1 contract;
    private final Quantity quantity;
    private final Price price;
    private final Money notional;
    private final Money fee;
    private final Money marginDelta;
    private final Money realizedPnl;
    private final Money cashDelta;
    private final Money availableCash;
    private final Money requiredCash;
    private final boolean sufficientCash;

    private CommodityTradePreviewV1(
        ObservationV1 observation,
        CommodityCashflowKindV1 kind,
        String accountId,
        CommodityCashContractViewV1 contract,
        Quantity quantity,
        Price price,
        Money notional,
        Money fee,
        Money marginDelta,
        Money realizedPnl,
        Money cashDelta,
        Money availableCash,
        Money requiredCash,
        boolean sufficientCash) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.kind = Objects.requireNonNull(kind, "kind");
      this.accountId = requireText(accountId, "accountId");
      this.contract = Objects.requireNonNull(contract, "contract");
      this.quantity = Objects.requireNonNull(quantity, "quantity");
      this.price = Objects.requireNonNull(price, "price");
      this.notional = Objects.requireNonNull(notional, "notional");
      this.fee = Objects.requireNonNull(fee, "fee");
      this.marginDelta = Objects.requireNonNull(marginDelta, "marginDelta");
      this.realizedPnl = Objects.requireNonNull(realizedPnl, "realizedPnl");
      this.cashDelta = Objects.requireNonNull(cashDelta, "cashDelta");
      this.availableCash = Objects.requireNonNull(availableCash, "availableCash");
      this.requiredCash = Objects.requireNonNull(requiredCash, "requiredCash");
      this.sufficientCash = sufficientCash;
    }

    /** 返回预览时绑定的 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 OPEN 或 CLOSE。 */
    public CommodityCashflowKindV1 kind() {
      return kind;
    }

    /** 返回账户。 */
    public String accountId() {
      return accountId;
    }

    /** 返回冻结合约。 */
    public CommodityCashContractViewV1 contract() {
      return contract;
    }

    /** 返回数量。 */
    public Quantity quantity() {
      return quantity;
    }

    /** 返回预计价格。 */
    public Price price() {
      return price;
    }

    /** 返回名义价值。 */
    public Money notional() {
      return notional;
    }

    /** 返回费用。 */
    public Money fee() {
      return fee;
    }

    /** 返回保证金变化。 */
    public Money marginDelta() {
      return marginDelta;
    }

    /** 返回预计已实现盈亏。 */
    public Money realizedPnl() {
      return realizedPnl;
    }

    /** 返回现金流。 */
    public Money cashDelta() {
      return cashDelta;
    }

    /** 返回可用现金。 */
    public Money availableCash() {
      return availableCash;
    }

    /** 返回所需现金。 */
    public Money requiredCash() {
      return requiredCash;
    }

    /** 返回现金是否充足。 */
    public boolean sufficientCash() {
      return sufficientCash;
    }
  }

  /** 商品开仓或平仓的已提交结果。 */
  public static final class CommodityTradeResultV1 {
    private final ObservationV1 observation;
    private final MutationStatusV1 status;
    private final CommodityCashflowKindV1 kind;
    private final String accountId;
    private final CommodityCashContractViewV1 contract;
    private final Quantity quantity;
    private final Price price;
    private final Money notional;
    private final Money fee;
    private final Money marginDelta;
    private final Money realizedPnl;
    private final Money cashDelta;

    private CommodityTradeResultV1(
        ObservationV1 observation,
        MutationStatusV1 status,
        CommodityCashflowKindV1 kind,
        String accountId,
        CommodityCashContractViewV1 contract,
        Quantity quantity,
        Price price,
        Money notional,
        Money fee,
        Money marginDelta,
        Money realizedPnl,
        Money cashDelta) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.status = Objects.requireNonNull(status, "status");
      this.kind = Objects.requireNonNull(kind, "kind");
      this.accountId = requireText(accountId, "accountId");
      this.contract = Objects.requireNonNull(contract, "contract");
      this.quantity = Objects.requireNonNull(quantity, "quantity");
      this.price = Objects.requireNonNull(price, "price");
      this.notional = Objects.requireNonNull(notional, "notional");
      this.fee = Objects.requireNonNull(fee, "fee");
      this.marginDelta = Objects.requireNonNull(marginDelta, "marginDelta");
      this.realizedPnl = Objects.requireNonNull(realizedPnl, "realizedPnl");
      this.cashDelta = Objects.requireNonNull(cashDelta, "cashDelta");
    }

    /** 返回提交时绑定 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 APPLIED 或 REPLAYED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回 OPEN 或 CLOSE。 */
    public CommodityCashflowKindV1 kind() {
      return kind;
    }

    /** 返回账户。 */
    public String accountId() {
      return accountId;
    }

    /** 返回冻结合约。 */
    public CommodityCashContractViewV1 contract() {
      return contract;
    }

    /** 返回数量。 */
    public Quantity quantity() {
      return quantity;
    }

    /** 返回成交价格。 */
    public Price price() {
      return price;
    }

    /** 返回名义价值。 */
    public Money notional() {
      return notional;
    }

    /** 返回费用。 */
    public Money fee() {
      return fee;
    }

    /** 返回保证金变化。 */
    public Money marginDelta() {
      return marginDelta;
    }

    /** 返回已实现盈亏。 */
    public Money realizedPnl() {
      return realizedPnl;
    }

    /** 返回现金流。 */
    public Money cashDelta() {
      return cashDelta;
    }
  }

  /** 商品多合约记价结果。 */
  public static final class CommodityMarkResultV1 {
    private final ObservationV1 observation;
    private final MutationStatusV1 status;
    private final List<String> contractInstrumentIds;

    private CommodityMarkResultV1(
        ObservationV1 observation, MutationStatusV1 status, List<String> contractInstrumentIds) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.status = Objects.requireNonNull(status, "status");
      this.contractInstrumentIds =
          Collections.unmodifiableList(
              new ArrayList<String>(
                  Objects.requireNonNull(contractInstrumentIds, "contractInstrumentIds")));
    }

    /** 返回结果 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 APPLIED 或 REPLAYED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回已标记合约。 */
    public List<String> contractInstrumentIds() {
      return contractInstrumentIds;
    }
  }

  /** 商品到期多账户原子结算结果。 */
  public static final class CommodityExpiryResultV1 {
    private final ObservationV1 observation;
    private final MutationStatusV1 status;
    private final List<CommodityExpirySettlementV1> settlements;

    private CommodityExpiryResultV1(
        ObservationV1 observation,
        MutationStatusV1 status,
        List<CommodityExpirySettlementV1> settlements) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.status = Objects.requireNonNull(status, "status");
      this.settlements =
          Collections.unmodifiableList(
              new ArrayList<CommodityExpirySettlementV1>(
                  Objects.requireNonNull(settlements, "settlements")));
    }

    /** 返回结果 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 APPLIED 或 REPLAYED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回按账户排序的结算记录。 */
    public List<CommodityExpirySettlementV1> settlements() {
      return settlements;
    }
  }

  /** 单个商品到期最终 mark。 */
  public static final class CommodityFinalMarkV1 {
    private final long gameDay;
    private final Price price;
    private final long certifiedAtTick;

    private CommodityFinalMarkV1(long gameDay, Price price, long certifiedAtTick) {
      if (gameDay < 0L || certifiedAtTick < 0L) {
        throw new IllegalArgumentException("commodity final mark time is invalid");
      }
      this.gameDay = gameDay;
      this.price = Objects.requireNonNull(price, "price");
      this.certifiedAtTick = certifiedAtTick;
    }

    /** 返回 mark 游戏日。 */
    public long gameDay() {
      return gameDay;
    }

    /** 返回最终价格。 */
    public Price price() {
      return price;
    }

    /** 返回认证 tick。 */
    public long certifiedAtTick() {
      return certifiedAtTick;
    }
  }

  /** 一个账户的商品到期现金结算。 */
  public static final class CommodityExpirySettlementV1 {
    private final String accountId;
    private final CommodityCashContractViewV1 contract;
    private final long gameDay;
    private final Quantity longQuantity;
    private final Quantity shortQuantity;
    private final Money cashDelta;
    private final Money marginRelease;
    private final Money realizedPnl;
    private final CommodityFinalMarkV1 finalMark;

    private CommodityExpirySettlementV1(
        String accountId,
        CommodityCashContractViewV1 contract,
        long gameDay,
        Quantity longQuantity,
        Quantity shortQuantity,
        Money cashDelta,
        Money marginRelease,
        Money realizedPnl,
        CommodityFinalMarkV1 finalMark) {
      this.accountId = requireText(accountId, "accountId");
      this.contract = Objects.requireNonNull(contract, "contract");
      if (gameDay < 0L || marginRelease.isNegative()) {
        throw new IllegalArgumentException("commodity expiry settlement values are invalid");
      }
      this.gameDay = gameDay;
      this.longQuantity = Objects.requireNonNull(longQuantity, "longQuantity");
      this.shortQuantity = Objects.requireNonNull(shortQuantity, "shortQuantity");
      if (longQuantity.units() == 0L && shortQuantity.units() == 0L) {
        throw new IllegalArgumentException("commodity expiry settlement has no quantity");
      }
      this.cashDelta = Objects.requireNonNull(cashDelta, "cashDelta");
      this.marginRelease = Objects.requireNonNull(marginRelease, "marginRelease");
      this.realizedPnl = Objects.requireNonNull(realizedPnl, "realizedPnl");
      this.finalMark = Objects.requireNonNull(finalMark, "finalMark");
    }

    /** 返回账户。 */
    public String accountId() {
      return accountId;
    }

    /** 返回冻结合约。 */
    public CommodityCashContractViewV1 contract() {
      return contract;
    }

    /** 返回结算日。 */
    public long gameDay() {
      return gameDay;
    }

    /** 返回结算多头数量。 */
    public Quantity longQuantity() {
      return longQuantity;
    }

    /** 返回结算空头数量。 */
    public Quantity shortQuantity() {
      return shortQuantity;
    }

    /** 返回现金变化。 */
    public Money cashDelta() {
      return cashDelta;
    }

    /** 返回释放保证金。 */
    public Money marginRelease() {
      return marginRelease;
    }

    /** 返回已实现盈亏。 */
    public Money realizedPnl() {
      return realizedPnl;
    }

    /** 返回最终 mark。 */
    public CommodityFinalMarkV1 finalMark() {
      return finalMark;
    }
  }

  /** 商品持仓的最近一次 mark。 */
  public static final class CommodityBookPositionMarkV1 {
    private final long gameDay;
    private final Price price;
    private final Money unrealizedPnl;

    private CommodityBookPositionMarkV1(long gameDay, Price price, Money unrealizedPnl) {
      if (gameDay < 0L) {
        throw new IllegalArgumentException("commodity position mark day is invalid");
      }
      this.gameDay = gameDay;
      this.price = Objects.requireNonNull(price, "price");
      this.unrealizedPnl = Objects.requireNonNull(unrealizedPnl, "unrealizedPnl");
    }

    /** 返回 mark 日。 */
    public long gameDay() {
      return gameDay;
    }

    /** 返回 mark 价格。 */
    public Price price() {
      return price;
    }

    /** 返回浮动盈亏。 */
    public Money unrealizedPnl() {
      return unrealizedPnl;
    }
  }

  /** 商品 book 中的公开持仓投影。 */
  public static final class CommodityBookPositionV1 {
    private final String accountId;
    private final CommodityCashContractViewV1 contract;
    private final CommodityPositionSideV1 side;
    private final Quantity quantity;
    private final Price entryPrice;
    private final long openedGameDay;
    private final Money initialMargin;
    private final Money maintenanceMargin;
    private final CommodityBookPositionMarkV1 lastMark;

    private CommodityBookPositionV1(
        String accountId,
        CommodityCashContractViewV1 contract,
        CommodityPositionSideV1 side,
        Quantity quantity,
        Price entryPrice,
        long openedGameDay,
        Money initialMargin,
        Money maintenanceMargin,
        CommodityBookPositionMarkV1 lastMark) {
      this.accountId = requireText(accountId, "accountId");
      this.contract = Objects.requireNonNull(contract, "contract");
      this.side = Objects.requireNonNull(side, "side");
      this.quantity = Objects.requireNonNull(quantity, "quantity");
      this.entryPrice = Objects.requireNonNull(entryPrice, "entryPrice");
      if (openedGameDay < 0L
          || initialMargin.isNegative()
          || maintenanceMargin.isNegative()
          || maintenanceMargin.compareTo(initialMargin) > 0) {
        throw new IllegalArgumentException("commodity book position values are invalid");
      }
      this.openedGameDay = openedGameDay;
      this.initialMargin = initialMargin;
      this.maintenanceMargin = maintenanceMargin;
      this.lastMark = lastMark;
    }

    /** 返回账户。 */
    public String accountId() {
      return accountId;
    }

    /** 返回合约。 */
    public CommodityCashContractViewV1 contract() {
      return contract;
    }

    /** 返回方向。 */
    public CommodityPositionSideV1 side() {
      return side;
    }

    /** 返回剩余数量。 */
    public Quantity quantity() {
      return quantity;
    }

    /** 返回开仓价格。 */
    public Price entryPrice() {
      return entryPrice;
    }

    /** 返回开仓日。 */
    public long openedGameDay() {
      return openedGameDay;
    }

    /** 返回初始保证金。 */
    public Money initialMargin() {
      return initialMargin;
    }

    /** 返回维持保证金。 */
    public Money maintenanceMargin() {
      return maintenanceMargin;
    }

    /** 返回最近 mark。 */
    public Optional<CommodityBookPositionMarkV1> lastMark() {
      return Optional.ofNullable(lastMark);
    }
  }

  /** 商品 book 中的公开 mark 投影。 */
  public static final class CommodityBookMarkV1 {
    private final String contractInstrumentId;
    private final long gameDay;
    private final Price price;

    private CommodityBookMarkV1(String contractInstrumentId, long gameDay, Price price) {
      this.contractInstrumentId =
          requireVisibleIdentifierValue(
              contractInstrumentId, "contractInstrumentId", 160, "commodity book mark");
      if (gameDay < 0L) {
        throw new IllegalArgumentException("commodity book mark day is invalid");
      }
      this.gameDay = gameDay;
      this.price = Objects.requireNonNull(price, "price");
    }

    /** 返回合约身份。 */
    public String contractInstrumentId() {
      return contractInstrumentId;
    }

    /** 返回 mark 日。 */
    public long gameDay() {
      return gameDay;
    }

    /** 返回 mark 价格。 */
    public Price price() {
      return price;
    }
  }

  /** 商品 book 的只读公开视图，不包含内部 intent/command/policy/source hash。 */
  public static final class CommodityBookViewV1 {
    private final ObservationV1 observation;
    private final List<CommodityBookPositionV1> positions;
    private final List<CommodityExpirySettlementV1> expiries;
    private final List<CommodityBookMarkV1> marks;

    private CommodityBookViewV1(
        ObservationV1 observation,
        List<CommodityBookPositionV1> positions,
        List<CommodityExpirySettlementV1> expiries,
        List<CommodityBookMarkV1> marks) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.positions =
          Collections.unmodifiableList(
              new ArrayList<CommodityBookPositionV1>(
                  Objects.requireNonNull(positions, "positions")));
      this.expiries =
          Collections.unmodifiableList(
              new ArrayList<CommodityExpirySettlementV1>(
                  Objects.requireNonNull(expiries, "expiries")));
      this.marks =
          Collections.unmodifiableList(
              new ArrayList<CommodityBookMarkV1>(Objects.requireNonNull(marks, "marks")));
    }

    /** 返回读取时绑定 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回公开持仓。 */
    public List<CommodityBookPositionV1> positions() {
      return positions;
    }

    /** 返回到期记录。 */
    public List<CommodityExpirySettlementV1> expiries() {
      return expiries;
    }

    /** 返回公开 mark。 */
    public List<CommodityBookMarkV1> marks() {
      return marks;
    }
  }

  /** 保证金容量命令的稳定结果状态。 */
  public enum MarginCapacityMutationStatusV1 {
    RESERVED,
    RELEASED,
    CONSUMED,
    REPLAYED
  }

  /** 强类型影子保证金容量修改结果。 */
  public static final class MarginCapacityMutationResultV1 {
    private final MutationStatusV1 status;
    private final ObservationV1 observation;
    private final String accountId;
    private final MarginCapacityMutationStatusV1 resultStatus;
    private final MarginCapacityEntryV1 entry;
    private final Money totalHeld;
    private final String journalStateHash;

    private MarginCapacityMutationResultV1(
        MutationStatusV1 status,
        ObservationV1 observation,
        String accountId,
        MarginCapacityMutationStatusV1 resultStatus,
        MarginCapacityEntryV1 entry,
        Money totalHeld,
        String journalStateHash) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.accountId = requireText(accountId, "accountId");
      this.resultStatus = Objects.requireNonNull(resultStatus, "resultStatus");
      this.entry = Objects.requireNonNull(entry, "entry");
      this.totalHeld = Objects.requireNonNull(totalHeld, "totalHeld");
      if (totalHeld.isNegative()) {
        throw new IllegalArgumentException("totalHeld must be non-negative");
      }
      if (!isLowerHex64(journalStateHash)) {
        throw new IllegalArgumentException("journalStateHash must be lower-case SHA-256");
      }
      if ((status == MutationStatusV1.REPLAYED)
          != (resultStatus == MarginCapacityMutationStatusV1.REPLAYED)) {
        throw new IllegalArgumentException("margin capacity status and replay state disagree");
      }
      this.journalStateHash = journalStateHash;
    }

    /** 返回 envelope mutation 状态。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回命令绑定的权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回容量 registry 所属账户。 */
    public String accountId() {
      return accountId;
    }

    /** 返回 RESERVED、RELEASED、CONSUMED 或 REPLAYED。 */
    public MarginCapacityMutationStatusV1 resultStatus() {
      return resultStatus;
    }

    /** 返回命令对应的不可变容量条目。 */
    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification =
            "MarginCapacityEntryV1 is deeply immutable; sharing avoids a per-read copy.")
    public MarginCapacityEntryV1 entry() {
      return entry;
    }

    /** 返回命令完成后该账户的 held 总容量。 */
    public Money totalHeld() {
      return totalHeld;
    }

    /** 返回命令完成后的 journal 规范哈希。 */
    public String journalStateHash() {
      return journalStateHash;
    }
  }

  /** 一笔外部钱包账本交易的强类型提交结果。 */
  public static final class LedgerCommitResultV1 {
    private final MutationStatusV1 status;
    private final ObservationV1 observation;
    private final String transactionId;
    private final boolean replayed;
    private final long cashMinorUnits;

    private LedgerCommitResultV1(
        MutationStatusV1 status,
        ObservationV1 observation,
        String transactionId,
        boolean replayed,
        long cashMinorUnits) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.transactionId = requireText(transactionId, "transactionId");
      this.replayed = replayed;
      this.cashMinorUnits = cashMinorUnits;
      if ((status == MutationStatusV1.REPLAYED) != replayed
          || status == MutationStatusV1.UNCHANGED) {
        throw new IllegalArgumentException("ledger commit status and replay flag disagree");
      }
    }

    /** 返回提交状态。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回提交后的 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回已提交或重放的交易身份。 */
    public String transactionId() {
      return transactionId;
    }

    /** 返回是否发生精确幂等重放。 */
    public boolean replayed() {
      return replayed;
    }

    /** 返回提交后 CASH_FREE 的 minor units。 */
    public long cashMinorUnits() {
      return cashMinorUnits;
    }
  }

  /** 不依赖原命令内存的持久化终止回执只读视图；账本交易为 Rust ABI 输出的 typed 值。 */
  public static final class TerminationReceiptViewV1 {
    private final ObservationV1 observation;
    private final String transactionId;
    private final String auditBatchIdentityHash;
    private final LedgerTransaction ledgerTransaction;
    private final long settledQuantity;
    private final Price referencePrice;
    private final Money grossNotional;
    private final Money explicitHaircut;
    private final Money grossCashflow;
    private final Money carryingAmount;
    private final Money terminationFee;
    private final Money netCashflow;
    private final Money cashIncrease;
    private final Money cashDecrease;
    private final Money debtIncrease;
    private final Money realizedPnl;
    private final long beforePositionVersion;
    private final String beforePositionHash;
    private final long afterPositionVersion;
    private final String afterPositionHash;

    private TerminationReceiptViewV1(
        ObservationV1 observation,
        String transactionId,
        String auditBatchIdentityHash,
        LedgerTransaction ledgerTransaction,
        long settledQuantity,
        Price referencePrice,
        Money grossNotional,
        Money explicitHaircut,
        Money grossCashflow,
        Money carryingAmount,
        Money terminationFee,
        Money netCashflow,
        Money cashIncrease,
        Money cashDecrease,
        Money debtIncrease,
        Money realizedPnl,
        long beforePositionVersion,
        String beforePositionHash,
        long afterPositionVersion,
        String afterPositionHash) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.transactionId = Objects.requireNonNull(transactionId, "transactionId");
      this.auditBatchIdentityHash =
          Objects.requireNonNull(auditBatchIdentityHash, "auditBatchIdentityHash");
      this.ledgerTransaction = Objects.requireNonNull(ledgerTransaction, "ledgerTransaction");
      this.settledQuantity = settledQuantity;
      this.referencePrice = Objects.requireNonNull(referencePrice, "referencePrice");
      this.grossNotional = Objects.requireNonNull(grossNotional, "grossNotional");
      this.explicitHaircut = Objects.requireNonNull(explicitHaircut, "explicitHaircut");
      this.grossCashflow = Objects.requireNonNull(grossCashflow, "grossCashflow");
      this.carryingAmount = Objects.requireNonNull(carryingAmount, "carryingAmount");
      this.terminationFee = Objects.requireNonNull(terminationFee, "terminationFee");
      this.netCashflow = Objects.requireNonNull(netCashflow, "netCashflow");
      this.cashIncrease = Objects.requireNonNull(cashIncrease, "cashIncrease");
      this.cashDecrease = Objects.requireNonNull(cashDecrease, "cashDecrease");
      this.debtIncrease = Objects.requireNonNull(debtIncrease, "debtIncrease");
      this.realizedPnl = Objects.requireNonNull(realizedPnl, "realizedPnl");
      this.beforePositionVersion = beforePositionVersion;
      this.beforePositionHash = Objects.requireNonNull(beforePositionHash, "beforePositionHash");
      this.afterPositionVersion = afterPositionVersion;
      this.afterPositionHash = Objects.requireNonNull(afterPositionHash, "afterPositionHash");
    }

    public ObservationV1 observation() {
      return observation;
    }

    public String transactionId() {
      return transactionId;
    }

    public String auditBatchIdentityHash() {
      return auditBatchIdentityHash;
    }

    /** 返回 Rust 权威交易的不可变副本，金额保持 minor units、数量保持 units。 */
    public LedgerTransaction ledgerTransaction() {
      return ledgerTransaction.copy();
    }

    public long settledQuantity() {
      return settledQuantity;
    }

    public Price referencePrice() {
      return referencePrice;
    }

    public Money grossNotional() {
      return grossNotional;
    }

    public Money explicitHaircut() {
      return explicitHaircut;
    }

    public Money grossCashflow() {
      return grossCashflow;
    }

    public Money carryingAmount() {
      return carryingAmount;
    }

    public Money terminationFee() {
      return terminationFee;
    }

    public Money netCashflow() {
      return netCashflow;
    }

    public Money cashIncrease() {
      return cashIncrease;
    }

    public Money cashDecrease() {
      return cashDecrease;
    }

    public Money debtIncrease() {
      return debtIncrease;
    }

    public Money realizedPnl() {
      return realizedPnl;
    }

    public long beforePositionVersion() {
      return beforePositionVersion;
    }

    public String beforePositionHash() {
      return beforePositionHash;
    }

    public long afterPositionVersion() {
      return afterPositionVersion;
    }

    public String afterPositionHash() {
      return afterPositionHash;
    }
  }

  /** 一笔 NPC 现金终止结算的强类型回执；账本交易直接来自 Rust typed 投影。 */
  public static final class TerminationSettlementReceiptV1 {
    private final MutationStatusV1 status;
    private final ObservationV1 observation;
    private final String transactionId;
    private final LedgerTransaction ledgerTransaction;
    private final boolean replayed;
    private final long settledQuantity;
    private final Price referencePrice;
    private final Money grossNotional;
    private final Money explicitHaircut;
    private final Money grossCashflow;
    private final Money carryingAmount;
    private final Money terminationFee;
    private final Money netCashflow;
    private final Money cashIncrease;
    private final Money cashDecrease;
    private final Money debtIncrease;
    private final Money realizedPnl;
    private final Long beforePositionVersion;
    private final String beforePositionHash;
    private final Long afterPositionVersion;
    private final String afterPositionHash;

    private TerminationSettlementReceiptV1(
        MutationStatusV1 status,
        ObservationV1 observation,
        String transactionId,
        LedgerTransaction ledgerTransaction,
        boolean replayed,
        long settledQuantity,
        Price referencePrice,
        Money grossNotional,
        Money explicitHaircut,
        Money grossCashflow,
        Money carryingAmount,
        Money terminationFee,
        Money netCashflow,
        Money cashIncrease,
        Money cashDecrease,
        Money debtIncrease,
        Money realizedPnl,
        Long beforePositionVersion,
        String beforePositionHash,
        Long afterPositionVersion,
        String afterPositionHash) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.transactionId = requireText(transactionId, "transactionId");
      this.ledgerTransaction = Objects.requireNonNull(ledgerTransaction, "ledgerTransaction");
      this.replayed = replayed;
      boolean beforePresent = beforePositionVersion != null;
      boolean afterPresent = afterPositionVersion != null;
      if (settledQuantity <= 0L
          || (status == MutationStatusV1.REPLAYED) != replayed
          || status == MutationStatusV1.UNCHANGED
          || ((beforePositionVersion == null) != (beforePositionHash == null))
          || ((afterPositionVersion == null) != (afterPositionHash == null))
          || beforePresent != afterPresent
          || (afterPositionVersion != null && afterPositionVersion.longValue() <= 0L)
          || (status == MutationStatusV1.APPLIED
              && (beforePositionVersion == null || afterPositionVersion == null))) {
        throw new IllegalArgumentException("termination receipt state is inconsistent");
      }
      this.settledQuantity = settledQuantity;
      this.referencePrice = Objects.requireNonNull(referencePrice, "referencePrice");
      this.grossNotional = Objects.requireNonNull(grossNotional, "grossNotional");
      this.explicitHaircut = Objects.requireNonNull(explicitHaircut, "explicitHaircut");
      this.grossCashflow = Objects.requireNonNull(grossCashflow, "grossCashflow");
      this.carryingAmount = Objects.requireNonNull(carryingAmount, "carryingAmount");
      this.terminationFee = Objects.requireNonNull(terminationFee, "terminationFee");
      this.netCashflow = Objects.requireNonNull(netCashflow, "netCashflow");
      this.cashIncrease = Objects.requireNonNull(cashIncrease, "cashIncrease");
      this.cashDecrease = Objects.requireNonNull(cashDecrease, "cashDecrease");
      this.debtIncrease = Objects.requireNonNull(debtIncrease, "debtIncrease");
      this.realizedPnl = Objects.requireNonNull(realizedPnl, "realizedPnl");
      this.beforePositionVersion = beforePositionVersion;
      this.beforePositionHash = beforePositionHash;
      this.afterPositionVersion = afterPositionVersion;
      this.afterPositionHash = afterPositionHash;
    }

    /** 返回 APPLIED 或 REPLAYED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回结算后的权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回终止账本交易身份。 */
    public String transactionId() {
      return transactionId;
    }

    /** 返回 Rust 终止账本交易的不可变值副本。 */
    public LedgerTransaction ledgerTransaction() {
      return ledgerTransaction.copy();
    }

    /** 判断本次调用是否精确重放既有账本交易。 */
    public boolean replayed() {
      return replayed;
    }

    /** 返回已结算多头数量。 */
    public long settledQuantity() {
      return settledQuantity;
    }

    /** 返回已认证终止参考价。 */
    public Price referencePrice() {
      return referencePrice;
    }

    /** 返回终止前名义金额。 */
    public Money grossNotional() {
      return grossNotional;
    }

    /** 返回显式终止折价。 */
    public Money explicitHaircut() {
      return explicitHaircut;
    }

    /** 返回扣除显式折价后的金额。 */
    public Money grossCashflow() {
      return grossCashflow;
    }

    /** 返回已结算持仓成本。 */
    public Money carryingAmount() {
      return carryingAmount;
    }

    /** 返回终止费用。 */
    public Money terminationFee() {
      return terminationFee;
    }

    /** 返回有符号净现金流。 */
    public Money netCashflow() {
      return netCashflow;
    }

    /** 返回自由现金增加额。 */
    public Money cashIncrease() {
      return cashIncrease;
    }

    /** 返回自由现金扣除额。 */
    public Money cashDecrease() {
      return cashDecrease;
    }

    /** 返回转为债务的金额。 */
    public Money debtIncrease() {
      return debtIncrease;
    }

    /** 返回相对持仓成本的已实现盈亏。 */
    public Money realizedPnl() {
      return realizedPnl;
    }

    /** 返回结算前持仓版本；重放无法恢复临时证据时为空。 */
    public Optional<Long> beforePositionVersion() {
      return Optional.ofNullable(beforePositionVersion);
    }

    /** 返回结算前持仓哈希；重放无法恢复临时证据时为空。 */
    public Optional<String> beforePositionHash() {
      return Optional.ofNullable(beforePositionHash);
    }

    /** 返回结算后持仓版本；账本重放无法恢复临时证据时为空。 */
    public Optional<Long> afterPositionVersion() {
      return Optional.ofNullable(afterPositionVersion);
    }

    /** 返回结算后持仓哈希；账本重放无法恢复临时证据时为空。 */
    public Optional<String> afterPositionHash() {
      return Optional.ofNullable(afterPositionHash);
    }
  }

  /** ABI132 公开事件事实写入结果。 */
  public static final class PublicEventRecordResultV1 {
    private final ObservationV1 observation;
    private final String outcome;
    private final String sourceHash;
    private final long eventCount;
    private final String publicEventsStateHash;

    private PublicEventRecordResultV1(
        ObservationV1 observation,
        String outcome,
        String sourceHash,
        long eventCount,
        String publicEventsStateHash) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.outcome = requireText(outcome, "outcome");
      this.sourceHash = requireText(sourceHash, "sourceHash");
      if (eventCount < 0L || eventCount > 4_294_967_295L) {
        throw new IllegalArgumentException("eventCount exceeds the unsigned 32-bit range");
      }
      this.eventCount = eventCount;
      this.publicEventsStateHash = requireText(publicEventsStateHash, "publicEventsStateHash");
    }

    public ObservationV1 observation() {
      return observation;
    }

    public String outcome() {
      return outcome;
    }

    public String sourceHash() {
      return sourceHash;
    }

    public long eventCount() {
      return eventCount;
    }

    public String publicEventsStateHash() {
      return publicEventsStateHash;
    }
  }

  /** ABI133 当前与前一游戏日公开事件窗口。 */
  public static final class PublicEventsReadResultV1 {
    private final ObservationV1 observation;
    private final long currentDay;
    private final List<PublicEventFactV1> events;
    private final long eventCount;
    private final String publicEventsStateHash;

    private PublicEventsReadResultV1(
        ObservationV1 observation,
        long currentDay,
        List<PublicEventFactV1> events,
        long eventCount,
        String publicEventsStateHash) {
      this.observation = Objects.requireNonNull(observation, "observation");
      if (currentDay < 0L || eventCount < 0L || eventCount > 4_294_967_295L) {
        throw new IllegalArgumentException("public event window counters are invalid");
      }
      this.currentDay = currentDay;
      this.events =
          Collections.unmodifiableList(
              new ArrayList<PublicEventFactV1>(Objects.requireNonNull(events, "events")));
      this.eventCount = eventCount;
      this.publicEventsStateHash = requireText(publicEventsStateHash, "publicEventsStateHash");
    }

    public ObservationV1 observation() {
      return observation;
    }

    public long currentDay() {
      return currentDay;
    }

    public List<PublicEventFactV1> events() {
      return events;
    }

    public long eventCount() {
      return eventCount;
    }

    public String publicEventsStateHash() {
      return publicEventsStateHash;
    }
  }

  /** 已从 Rust committed 状态还原的一条公开事件事实。 */
  public static final class PublicEventFactV1 {
    private final String sourceHash;
    private final long gameDay;
    private final String eventType;
    private final String eventId;
    private final String stage;
    private final String marketId;
    private final String factionId;
    private final List<String> relatedCommodityIds;
    private final List<PublicPriceUpdateFactV1> priceUpdates;

    private PublicEventFactV1(
        String sourceHash,
        long gameDay,
        String eventType,
        String eventId,
        String stage,
        String marketId,
        String factionId,
        List<String> relatedCommodityIds,
        List<PublicPriceUpdateFactV1> priceUpdates) {
      this.sourceHash = requireText(sourceHash, "sourceHash");
      if (gameDay < 0L) {
        throw new IllegalArgumentException("gameDay must be non-negative");
      }
      this.gameDay = gameDay;
      this.eventType = requireText(eventType, "eventType");
      this.eventId = requireText(eventId, "eventId");
      this.stage = Objects.requireNonNull(stage, "stage");
      this.marketId = Objects.requireNonNull(marketId, "marketId");
      this.factionId = Objects.requireNonNull(factionId, "factionId");
      this.relatedCommodityIds =
          Collections.unmodifiableList(
              new ArrayList<String>(
                  Objects.requireNonNull(relatedCommodityIds, "relatedCommodityIds")));
      this.priceUpdates =
          Collections.unmodifiableList(
              new ArrayList<PublicPriceUpdateFactV1>(
                  Objects.requireNonNull(priceUpdates, "priceUpdates")));
    }

    public String sourceHash() {
      return sourceHash;
    }

    public long gameDay() {
      return gameDay;
    }

    public String eventType() {
      return eventType;
    }

    public String eventId() {
      return eventId;
    }

    public String stage() {
      return stage;
    }

    public String marketId() {
      return marketId;
    }

    public String factionId() {
      return factionId;
    }

    public List<String> relatedCommodityIds() {
      return relatedCommodityIds;
    }

    public List<PublicPriceUpdateFactV1> priceUpdates() {
      return priceUpdates;
    }
  }

  /** 公开事件中持久化的单条价格更新事实。 */
  public static final class PublicPriceUpdateFactV1 {
    private final String sourceHash;
    private final String marketId;
    private final String commodityId;
    private final String state;
    private final OptionalLong supplyPriceRaw;
    private final OptionalLong demandPriceRaw;
    private final OptionalLong demandRaw;
    private final OptionalLong availableRaw;
    private final long timestamp;

    private PublicPriceUpdateFactV1(
        String sourceHash,
        String marketId,
        String commodityId,
        String state,
        OptionalLong supplyPriceRaw,
        OptionalLong demandPriceRaw,
        OptionalLong demandRaw,
        OptionalLong availableRaw,
        long timestamp) {
      this.sourceHash = requireText(sourceHash, "sourceHash");
      this.marketId = requireText(marketId, "marketId");
      this.commodityId = requireText(commodityId, "commodityId");
      this.state = requireText(state, "state");
      this.supplyPriceRaw = Objects.requireNonNull(supplyPriceRaw, "supplyPriceRaw");
      this.demandPriceRaw = Objects.requireNonNull(demandPriceRaw, "demandPriceRaw");
      this.demandRaw = Objects.requireNonNull(demandRaw, "demandRaw");
      this.availableRaw = Objects.requireNonNull(availableRaw, "availableRaw");
      if (timestamp < 0L) {
        throw new IllegalArgumentException("timestamp must be non-negative");
      }
      this.timestamp = timestamp;
    }

    public String sourceHash() {
      return sourceHash;
    }

    public String marketId() {
      return marketId;
    }

    public String commodityId() {
      return commodityId;
    }

    public String state() {
      return state;
    }

    public OptionalLong supplyPriceRaw() {
      return supplyPriceRaw;
    }

    public OptionalLong demandPriceRaw() {
      return demandPriceRaw;
    }

    public OptionalLong demandRaw() {
      return demandRaw;
    }

    public OptionalLong availableRaw() {
      return availableRaw;
    }

    public long timestamp() {
      return timestamp;
    }
  }

  /** ABI117 市场会话原子推进结果。 */
  public static final class AdvanceMarketSessionResultV1 {
    /** 推进结果状态。 */
    public enum StatusV1 {
      APPLIED,
      REPLAYED,
      REJECTED
    }

    /** 推进前后的市场游标。 */
    public static final class PositionV1 {
      private final long dayId;
      private final long localTick;
      private final long ledgerTick;
      private final boolean closed;

      private PositionV1(long dayId, long localTick, long ledgerTick, boolean closed) {
        if (dayId < 0L || localTick < 0L || ledgerTick < 0L) {
          throw new IllegalArgumentException("market position counters must be non-negative");
        }
        this.dayId = dayId;
        this.localTick = localTick;
        this.ledgerTick = ledgerTick;
        this.closed = closed;
      }

      public long dayId() {
        return dayId;
      }

      public long localTick() {
        return localTick;
      }

      public long ledgerTick() {
        return ledgerTick;
      }

      public boolean closed() {
        return closed;
      }
    }

    /** 单个已执行市场 tick 的成交与过期回执。 */
    public static final class TickV1 {
      private final long dayId;
      private final long localTick;
      private final long ledgerTick;
      private final List<String> fillIds;
      private final List<String> expiredOrderIds;

      private TickV1(
          long dayId,
          long localTick,
          long ledgerTick,
          List<String> fillIds,
          List<String> expiredOrderIds) {
        this.dayId = dayId;
        this.localTick = localTick;
        this.ledgerTick = ledgerTick;
        this.fillIds =
            Collections.unmodifiableList(
                new ArrayList<String>(Objects.requireNonNull(fillIds, "fillIds")));
        this.expiredOrderIds =
            Collections.unmodifiableList(
                new ArrayList<String>(Objects.requireNonNull(expiredOrderIds, "expiredOrderIds")));
      }

      public long dayId() {
        return dayId;
      }

      public long localTick() {
        return localTick;
      }

      public long ledgerTick() {
        return ledgerTick;
      }

      public List<String> fillIds() {
        return fillIds;
      }

      public List<String> expiredOrderIds() {
        return expiredOrderIds;
      }
    }

    private final ObservationV1 observation;
    private final StatusV1 status;
    private final String requestId;
    private final PositionV1 from;
    private final PositionV1 to;
    private final List<TickV1> ticks;
    private final List<Long> closedDays;
    private final Long fundServiceAfterTick;
    private final Long fundServiceAfterDay;
    private final Long dividendServiceAfterDay;
    private final String rejectionReasonCode;
    private final String rejectionDiagnosticCode;
    private final String rejectionDiagnostic;

    private AdvanceMarketSessionResultV1(
        ObservationV1 observation,
        StatusV1 status,
        String requestId,
        PositionV1 from,
        PositionV1 to,
        List<TickV1> ticks,
        List<Long> closedDays,
        Long fundServiceAfterTick,
        Long fundServiceAfterDay,
        Long dividendServiceAfterDay,
        String rejectionReasonCode,
        String rejectionDiagnosticCode,
        String rejectionDiagnostic) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.status = Objects.requireNonNull(status, "status");
      this.requestId = requireText(requestId, "requestId");
      this.from = from;
      this.to = to;
      this.ticks =
          Collections.unmodifiableList(
              new ArrayList<TickV1>(Objects.requireNonNull(ticks, "ticks")));
      this.closedDays =
          Collections.unmodifiableList(
              new ArrayList<Long>(Objects.requireNonNull(closedDays, "closedDays")));
      this.fundServiceAfterTick = fundServiceAfterTick;
      this.fundServiceAfterDay = fundServiceAfterDay;
      this.dividendServiceAfterDay = dividendServiceAfterDay;
      this.rejectionReasonCode = rejectionReasonCode;
      this.rejectionDiagnosticCode = rejectionDiagnosticCode;
      this.rejectionDiagnostic = rejectionDiagnostic;
    }

    private static AdvanceMarketSessionResultV1 rejected(
        ObservationV1 observation,
        String requestId,
        String reasonCode,
        String diagnosticCode,
        String diagnostic) {
      return new AdvanceMarketSessionResultV1(
          observation,
          StatusV1.REJECTED,
          requestId,
          null,
          null,
          Collections.<TickV1>emptyList(),
          Collections.<Long>emptyList(),
          null,
          null,
          null,
          reasonCode,
          diagnosticCode,
          diagnostic);
    }

    public ObservationV1 observation() {
      return observation;
    }

    public StatusV1 status() {
      return status;
    }

    public boolean applied() {
      return status == StatusV1.APPLIED;
    }

    public boolean replayed() {
      return status == StatusV1.REPLAYED;
    }

    public boolean rejected() {
      return status == StatusV1.REJECTED;
    }

    public String requestId() {
      return requestId;
    }

    public PositionV1 from() {
      return from;
    }

    public PositionV1 to() {
      return to;
    }

    public List<TickV1> ticks() {
      return ticks;
    }

    public List<Long> closedDays() {
      return closedDays;
    }

    public OptionalLong fundServiceAfterTick() {
      return fundServiceAfterTick == null
          ? OptionalLong.empty()
          : OptionalLong.of(fundServiceAfterTick.longValue());
    }

    public OptionalLong fundServiceAfterDay() {
      return fundServiceAfterDay == null
          ? OptionalLong.empty()
          : OptionalLong.of(fundServiceAfterDay.longValue());
    }

    public OptionalLong dividendServiceAfterDay() {
      return dividendServiceAfterDay == null
          ? OptionalLong.empty()
          : OptionalLong.of(dividendServiceAfterDay.longValue());
    }

    public Optional<String> rejectionReasonCode() {
      return Optional.ofNullable(rejectionReasonCode);
    }

    public Optional<String> rejectionDiagnosticCode() {
      return Optional.ofNullable(rejectionDiagnosticCode);
    }

    public Optional<String> rejectionDiagnostic() {
      return Optional.ofNullable(rejectionDiagnostic);
    }
  }

  /** ABI118 终止工作流的信封级变更状态。 */
  public static final class HostRuntimeSnapshotResultV1 {
    private final ObservationV1 observation;
    private final String revisionKey;
    private final byte[] campaignStartConfigurationSnapshot;
    private final String marketStateHash;
    private final Map<String, FillStagedCommitMarketStateV1> markets;
    private final FillStagedCommitMarketStateV1 primary;
    private final Map<String, Price> previousCleanMarks;
    private final Map<String, List<Price>> recentCleanMarks;
    private final CashTradingAccountReadViewV1 account;
    private final CashTradingOrderReadViewV1 orders;
    private final RiskReadResultV1 risk;
    private final long positionValueMinorUnits;
    private final long availableToWithdrawMinorUnits;
    private final List<CompanyLifecycleStateV1> companyStates;
    private final Map<String, CompanyLifecycleStateV1> companiesByInstrument;
    private final Optional<CompanyNewsArchiveSnapshotV1> companyNewsArchive;
    private final Optional<IndustryDisruptionLedgerSnapshotV1> industryDisruptionLedger;

    private HostRuntimeSnapshotResultV1(
        ObservationV1 observation,
        String revisionKey,
        byte[] campaignStartConfigurationSnapshot,
        String marketStateHash,
        Map<String, FillStagedCommitMarketStateV1> markets,
        FillStagedCommitMarketStateV1 primary,
        Map<String, Price> previousCleanMarks,
        Map<String, List<Price>> recentCleanMarks,
        CashTradingAccountReadViewV1 account,
        CashTradingOrderReadViewV1 orders,
        RiskReadResultV1 risk,
        long positionValueMinorUnits,
        long availableToWithdrawMinorUnits,
        List<CompanyLifecycleStateV1> companyStates,
        Map<String, CompanyLifecycleStateV1> companiesByInstrument,
        Optional<CompanyNewsArchiveSnapshotV1> companyNewsArchive,
        Optional<IndustryDisruptionLedgerSnapshotV1> industryDisruptionLedger) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.revisionKey = requireText(revisionKey, "revisionKey");
      this.campaignStartConfigurationSnapshot =
          campaignStartConfigurationSnapshot == null
              ? null
              : campaignStartConfigurationSnapshot.clone();
      this.marketStateHash = requireSha256Text(marketStateHash, "marketStateHash");
      this.markets =
          Collections.unmodifiableMap(
              new TreeMap<String, FillStagedCommitMarketStateV1>(
                  Objects.requireNonNull(markets, "markets")));
      this.primary = Objects.requireNonNull(primary, "primary");
      this.previousCleanMarks =
          Collections.unmodifiableMap(
              new TreeMap<String, Price>(
                  Objects.requireNonNull(previousCleanMarks, "previousCleanMarks")));
      this.recentCleanMarks =
          Collections.unmodifiableMap(
              new TreeMap<String, List<Price>>(
                  Objects.requireNonNull(recentCleanMarks, "recentCleanMarks")));
      this.account = Objects.requireNonNull(account, "account");
      this.orders = Objects.requireNonNull(orders, "orders");
      this.risk = Objects.requireNonNull(risk, "risk");
      this.positionValueMinorUnits = positionValueMinorUnits;
      this.availableToWithdrawMinorUnits = availableToWithdrawMinorUnits;
      this.companyStates =
          Collections.unmodifiableList(
              new ArrayList<CompanyLifecycleStateV1>(
                  Objects.requireNonNull(companyStates, "companyStates")));
      this.companiesByInstrument =
          Collections.unmodifiableMap(
              new TreeMap<String, CompanyLifecycleStateV1>(
                  Objects.requireNonNull(companiesByInstrument, "companiesByInstrument")));
      this.companyNewsArchive = Objects.requireNonNull(companyNewsArchive, "companyNewsArchive");
      this.industryDisruptionLedger =
          Objects.requireNonNull(industryDisruptionLedger, "industryDisruptionLedger");
    }

    public ObservationV1 observation() {
      return observation;
    }

    public String revisionKey() {
      return revisionKey;
    }

    public Optional<byte[]> campaignStartConfigurationSnapshot() {
      return campaignStartConfigurationSnapshot == null
          ? Optional.empty()
          : Optional.of(campaignStartConfigurationSnapshot.clone());
    }

    public String marketStateHash() {
      return marketStateHash;
    }

    public Map<String, FillStagedCommitMarketStateV1> markets() {
      return markets;
    }

    public FillStagedCommitMarketStateV1 primary() {
      return primary;
    }

    public Map<String, Price> previousCleanMarks() {
      return previousCleanMarks;
    }

    public Map<String, List<Price>> recentCleanMarks() {
      return recentCleanMarks;
    }

    public CashTradingAccountReadViewV1 account() {
      return account;
    }

    public CashTradingOrderReadViewV1 orders() {
      return orders;
    }

    public RiskReadResultV1 risk() {
      return risk;
    }

    public long positionValueMinorUnits() {
      return positionValueMinorUnits;
    }

    public long availableToWithdrawMinorUnits() {
      return availableToWithdrawMinorUnits;
    }

    public List<CompanyLifecycleStateV1> companyStates() {
      return companyStates;
    }

    public Optional<CompanyLifecycleStateV1> companyForInstrument(String instrumentId) {
      return Optional.ofNullable(companiesByInstrument.get(instrumentId));
    }

    public Optional<CompanyNewsArchiveSnapshotV1> companyNewsArchive() {
      return companyNewsArchive;
    }

    public Optional<IndustryDisruptionLedgerSnapshotV1> industryDisruptionLedger() {
      return industryDisruptionLedger;
    }
  }

  /** ABI124 单页价格历史结果。 */
  public static final class HostRuntimePriceHistoryResultV1 {
    private final ObservationV1 observation;
    private final List<CommittedPriceSampleV1> samples;

    private HostRuntimePriceHistoryResultV1(
        ObservationV1 observation, List<CommittedPriceSampleV1> samples) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.samples =
          Collections.unmodifiableList(
              new ArrayList<CommittedPriceSampleV1>(Objects.requireNonNull(samples, "samples")));
    }

    public ObservationV1 observation() {
      return observation;
    }

    public List<CommittedPriceSampleV1> samples() {
      return samples;
    }
  }

  private static final class HostMarketLaneV1 {
    private final String instrumentId;
    private final FillStagedCommitMarketStateV1 state;

    private HostMarketLaneV1(String instrumentId, FillStagedCommitMarketStateV1 state) {
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.state = Objects.requireNonNull(state, "state");
    }

    private String instrumentId() {
      return instrumentId;
    }

    private FillStagedCommitMarketStateV1 state() {
      return state;
    }
  }

  private static final class ParsedCompanyProjection {
    private final List<CompanyLifecycleStateV1> states;
    private final Map<String, CompanyLifecycleStateV1> byInstrument;
    private final Optional<CompanyNewsArchiveSnapshotV1> newsArchive;
    private final Optional<IndustryDisruptionLedgerSnapshotV1> industryLedger;

    private ParsedCompanyProjection(
        List<CompanyLifecycleStateV1> states,
        Map<String, CompanyLifecycleStateV1> byInstrument,
        Optional<CompanyNewsArchiveSnapshotV1> newsArchive,
        Optional<IndustryDisruptionLedgerSnapshotV1> industryLedger) {
      this.states = states;
      this.byInstrument = byInstrument;
      this.newsArchive = newsArchive;
      this.industryLedger = industryLedger;
    }

    private List<CompanyLifecycleStateV1> states() {
      return states;
    }

    private Map<String, CompanyLifecycleStateV1> byInstrument() {
      return byInstrument;
    }

    private Optional<CompanyNewsArchiveSnapshotV1> newsArchive() {
      return newsArchive;
    }

    private Optional<IndustryDisruptionLedgerSnapshotV1> industryLedger() {
      return industryLedger;
    }
  }

  private static final class ParsedCompanyState {
    private final String instrumentId;
    private final CompanyLifecycleStateV1 state;

    private ParsedCompanyState(String instrumentId, CompanyLifecycleStateV1 state) {
      this.instrumentId = instrumentId;
      this.state = state;
    }

    private String instrumentId() {
      return instrumentId;
    }

    private CompanyLifecycleStateV1 state() {
      return state;
    }
  }

  /** 公司生命周期命令结果；快照字段由生成 typed 表直接映射，不保留动态 JSON。 */
  public static final class CompanyLifecycleCommandResultV1 {
    private final ObservationV1 observation;
    private final String status;
    private final String reasonCode;
    private final List<String> eventKeys;
    private final CompanyLifecycleSnapshotV1 snapshot;
    private final String snapshotStateHash;
    private final Long candidateId;

    private CompanyLifecycleCommandResultV1(
        ObservationV1 observation,
        String status,
        String reasonCode,
        List<String> eventKeys,
        CompanyLifecycleSnapshotV1 snapshot,
        String snapshotStateHash,
        Long candidateId) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.status = requireText(status, "status");
      this.reasonCode = reasonCode;
      this.eventKeys = Collections.unmodifiableList(new ArrayList<String>(eventKeys));
      this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
      this.snapshotStateHash = requireText(snapshotStateHash, "snapshotStateHash");
      this.candidateId = candidateId;
    }

    public ObservationV1 observation() {
      return observation;
    }

    public String status() {
      return status;
    }

    public String reasonCode() {
      return reasonCode;
    }

    public List<String> eventKeys() {
      return Collections.unmodifiableList(new ArrayList<String>(eventKeys));
    }

    /** 返回 Rust 已校验并已核对顶层 stateHash 的不可变快照。 */
    public CompanyLifecycleSnapshotV1 snapshot() {
      return snapshot;
    }

    public String snapshotStateHash() {
      return snapshotStateHash;
    }

    public Long candidateId() {
      return candidateId;
    }
  }

  /** 公司生命周期 typed 快照读取结果；snapshot 与 stateHash 来自同一 Rust 响应。 */
  public static final class CompanyLifecycleSnapshotResultV1 {
    private final ObservationV1 observation;
    private final CompanyLifecycleSnapshotV1 snapshot;
    private final String stateHash;

    private CompanyLifecycleSnapshotResultV1(
        ObservationV1 observation, CompanyLifecycleSnapshotV1 snapshot, String stateHash) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
      this.stateHash = requireText(stateHash, "stateHash");
    }

    public ObservationV1 observation() {
      return observation;
    }

    /** 返回保留 Rust 内部哈希与顺序的不可变快照。 */
    public CompanyLifecycleSnapshotV1 snapshot() {
      return snapshot;
    }

    public String stateHash() {
      return stateHash;
    }
  }

  /** ABI120 单 key committed snapshot 导出结果。 */
  public static final class CommittedSnapshotExportResultV1 {
    private final ObservationV1 observation;
    private final byte[] snapshotEnvelope;
    private final CommittedSnapshotMetadataV1 metadata;

    private CommittedSnapshotExportResultV1(
        ObservationV1 observation, byte[] snapshotEnvelope, CommittedSnapshotMetadataV1 metadata) {
      this.observation = Objects.requireNonNull(observation, "observation");
      Objects.requireNonNull(snapshotEnvelope, "snapshotEnvelope");
      if (snapshotEnvelope.length == 0) {
        throw new IllegalArgumentException("snapshotEnvelope must not be empty");
      }
      this.snapshotEnvelope = snapshotEnvelope.clone();
      this.metadata = Objects.requireNonNull(metadata, "metadata");
    }

    public ObservationV1 observation() {
      return observation;
    }

    public byte[] snapshotEnvelope() {
      return snapshotEnvelope.clone();
    }

    public String snapshotKey() {
      return metadata.snapshotKey;
    }

    public String buildId() {
      return metadata.buildId;
    }

    public int stateSchemaVersion() {
      return metadata.stateSchemaVersion;
    }

    public int envelopeSchemaVersion() {
      return metadata.envelopeSchemaVersion;
    }

    public String committedStateHash() {
      return metadata.committedStateHash;
    }

    public long sequence() {
      return metadata.sequence;
    }

    public long stateLen() {
      return metadata.stateLen;
    }

    public long compressedLen() {
      return metadata.compressedLen;
    }

    public long envelopeLen() {
      return metadata.envelopeLen;
    }

    public String stateSha256() {
      return metadata.stateSha256;
    }

    public String compressedSha256() {
      return metadata.compressedSha256;
    }
  }

  private static final class CommittedSnapshotMetadataV1 {
    private final String snapshotKey;
    private final String buildId;
    private final int stateSchemaVersion;
    private final int envelopeSchemaVersion;
    private final String committedStateHash;
    private final long sequence;
    private final long stateLen;
    private final long compressedLen;
    private final long envelopeLen;
    private final String stateSha256;
    private final String compressedSha256;

    private CommittedSnapshotMetadataV1(
        String snapshotKey,
        String buildId,
        int stateSchemaVersion,
        int envelopeSchemaVersion,
        String committedStateHash,
        long sequence,
        long stateLen,
        long compressedLen,
        long envelopeLen,
        String stateSha256,
        String compressedSha256) {
      this.snapshotKey = snapshotKey;
      this.buildId = buildId;
      this.stateSchemaVersion = stateSchemaVersion;
      this.envelopeSchemaVersion = envelopeSchemaVersion;
      this.committedStateHash = committedStateHash;
      this.sequence = sequence;
      this.stateLen = stateLen;
      this.compressedLen = compressedLen;
      this.envelopeLen = envelopeLen;
      this.stateSha256 = stateSha256;
      this.compressedSha256 = compressedSha256;
    }
  }

  /** 单个账户的不可变现金投影。 */
  public static final class CashViewV1 {
    private final long freeMinorUnits;
    private final long reservedMinorUnits;
    private final long totalMinorUnits;
    private final long ledgerVersion;
    private final String ledgerHash;

    private CashViewV1(
        long freeMinorUnits,
        long reservedMinorUnits,
        long totalMinorUnits,
        long ledgerVersion,
        String ledgerHash) {
      this.freeMinorUnits = freeMinorUnits;
      this.reservedMinorUnits = reservedMinorUnits;
      this.totalMinorUnits = totalMinorUnits;
      this.ledgerVersion = ledgerVersion;
      this.ledgerHash = requireText(ledgerHash, "ledgerHash");
    }

    /** 返回账户可用现金。 单位：ledger minor units。 只读 projection 不得据此修改账户状态。 */
    public long freeMinorUnits() {
      return freeMinorUnits;
    }

    /** 返回订单预占现金。 单位：ledger minor units。 不变量：与账户已提交 reservation 汇总一致。 */
    public long reservedMinorUnits() {
      return reservedMinorUnits;
    }

    /** 返回含预占的账户现金总额。 单位：ledger minor units。 供只读展示，不替代 ledger 余额哈希。 */
    public long totalMinorUnits() {
      return totalMinorUnits;
    }

    /** 返回已提交账本分区版本。 */
    public long ledgerVersion() {
      return ledgerVersion;
    }

    /** 返回已提交账本分区 SHA-256。 */
    public String ledgerHash() {
      return ledgerHash;
    }
  }

  /** 不可变聚合持仓视图。 */
  public static final class PositionViewV1 {
    private final String instrumentId;
    private final Quantity quantity;
    private final long costMinorUnits;
    private final long lotCount;

    private PositionViewV1(
        String instrumentId, Quantity quantity, long costMinorUnits, long lotCount) {
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.quantity = Objects.requireNonNull(quantity, "quantity");
      this.costMinorUnits = costMinorUnits;
      this.lotCount = lotCount;
    }

    /** 返回聚合持仓工具。 不变量：必须与账户和 market filter 一致。 不得把其他工具 lot 聚合进来。 */
    public String instrumentId() {
      return instrumentId;
    }

    /** 返回已聚合持仓数量。 单位：Quantity units。 不变量：由同账户全部已提交 lot 汇总。 */
    public Quantity quantity() {
      return quantity;
    }

    /** 返回持仓 carrying cost。 单位：ledger minor units。 只读摘要不得替代逐 lot 成本证据。 */
    public long costMinorUnits() {
      return costMinorUnits;
    }

    /** 返回参与聚合的 lot 数。 范围：严格为正。 不变量：不能为零，也不能在无 lot 时伪造聚合持仓。 */
    public long lotCount() {
      return lotCount;
    }
  }

  /** 不可变窄订单摘要。 */
  public static final class OrderSummaryV1 {
    private final String orderId;
    private final String instrumentId;
    private final OrderSide side;
    private final OrderType orderType;
    private final OrderStatus status;
    private final Quantity requestedQuantity;
    private final Quantity remainingQuantity;
    private final Price limitPrice;
    private final org.sectorbourse.contracts.order.TimeInForce timeInForce;
    private final long version;
    private final long globalSequenceNo;
    private final OrderReasonCode reasonCode;

    private OrderSummaryV1(
        String orderId,
        String instrumentId,
        OrderSide side,
        OrderType orderType,
        OrderStatus status,
        Quantity requestedQuantity,
        Quantity remainingQuantity,
        Price limitPrice,
        org.sectorbourse.contracts.order.TimeInForce timeInForce,
        long version,
        long globalSequenceNo,
        OrderReasonCode reasonCode) {
      this.orderId = requireText(orderId, "orderId");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.side = Objects.requireNonNull(side, "side");
      this.orderType = Objects.requireNonNull(orderType, "orderType");
      this.status = Objects.requireNonNull(status, "status");
      this.requestedQuantity = Objects.requireNonNull(requestedQuantity, "requestedQuantity");
      this.remainingQuantity = Objects.requireNonNull(remainingQuantity, "remainingQuantity");
      this.limitPrice = limitPrice;
      this.timeInForce = Objects.requireNonNull(timeInForce, "timeInForce");
      this.version = version;
      this.globalSequenceNo = globalSequenceNo;
      this.reasonCode = reasonCode;
    }

    /** 返回订单标识。 不变量：在账户范围内稳定且与 read view 一致。 不得以 reservation id 代替。 */
    public String orderId() {
      return orderId;
    }

    /** 返回订单工具。 不变量：与订单所属市场和 read filter 一致。 跨工具引用必须视为 envelope 失败。 */
    public String instrumentId() {
      return instrumentId;
    }

    /** 返回订单方向。 映射来源只允许权威 enum。 不得由正负数量反推。 */
    public OrderSide side() {
      return side;
    }

    /** 返回订单类型。 不变量：limitPrice 存在性与类型闭合。 未知枚举必须 fail closed。 */
    public OrderType orderType() {
      return orderType;
    }

    /** 返回订单生命周期状态。 不变量：active/terminal 分类与 OrdersView 集合一致。 未知状态不得降级为 active。 */
    public OrderStatus status() {
      return status;
    }

    /** 返回原始请求数量。 单位：Quantity units，范围严格为正。 不变量：不得改变为剩余数量。 */
    public Quantity requestedQuantity() {
      return requestedQuantity;
    }

    /** 返回订单剩余数量。 单位：Quantity units，范围大于等于 0。 不变量：不得大于 requestedQuantity。 */
    public Quantity remainingQuantity() {
      return remainingQuantity;
    }

    /** 返回可选限价。 单位：Price raw。 非 limit 订单必须为 null；不得用 0 表示缺失。 */
    public Price limitPrice() {
      return limitPrice;
    }

    /** 返回订单有效期。 映射：DAY、GTC 等权威枚举。 未知 TIF 必须拒绝，不得默认为 GTC。 */
    public org.sectorbourse.contracts.order.TimeInForce timeInForce() {
      return timeInForce;
    }

    /** 返回订单乐观并发版本。 范围：严格为正。 不变量：更新/撤销必须匹配对应版本 fence。 */
    public long version() {
      return version;
    }

    /** 返回订单全局命令 sequence。 范围：大于等于 0。 用途：稳定排序与诊断，不等同于 handle sequence。 */
    public long globalSequenceNo() {
      return globalSequenceNo;
    }

    /** 返回可选终止原因。 活动订单通常为 null；终止订单必须携带一致原因。 不得把自由文本 diagnostic 映射为 reason enum。 */
    public OrderReasonCode reasonCode() {
      return reasonCode;
    }
  }

  /** 不可变活动订单与终止订单摘要。 */
  public static final class OrdersViewV1 {
    private final List<OrderSummaryV1> active;
    private final List<OrderSummaryV1> terminal;

    private OrdersViewV1(List<OrderSummaryV1> active, List<OrderSummaryV1> terminal) {
      this.active =
          Collections.unmodifiableList(
              new ArrayList<OrderSummaryV1>(Objects.requireNonNull(active, "active")));
      this.terminal =
          Collections.unmodifiableList(
              new ArrayList<OrderSummaryV1>(Objects.requireNonNull(terminal, "terminal")));
    }

    /** 返回活动订单列表。 不变量：列表不可变且每项状态非 terminal。 不得包含其他账户或市场过滤外订单。 */
    public List<OrderSummaryV1> active() {
      return active;
    }

    /** 返回终止订单列表。 不变量：列表不可变且每项状态为 terminal。 同一身份不得同时出现在 active 与 terminal。 */
    public List<OrderSummaryV1> terminal() {
      return terminal;
    }
  }

  /** 不可变近期成交摘要。 */
  public static final class FillSummaryV1 {
    private final String fillId;
    private final String orderId;
    private final String instrumentId;
    private final OrderSide side;
    private final long gameDay;
    private final long transactionTick;
    private final Quantity quantity;
    private final Price fillPrice;
    private final Long feeMinorUnits;
    private final Long realizedPnlMinorUnits;
    private final FillPositionEffectV1 positionEffect;

    private FillSummaryV1(
        String fillId,
        String orderId,
        String instrumentId,
        OrderSide side,
        long gameDay,
        long transactionTick,
        Quantity quantity,
        Price fillPrice,
        Long feeMinorUnits,
        Long realizedPnlMinorUnits,
        FillPositionEffectV1 positionEffect) {
      this.fillId = requireText(fillId, "fillId");
      this.orderId = requireText(orderId, "orderId");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.side = Objects.requireNonNull(side, "side");
      this.gameDay = gameDay;
      this.transactionTick = transactionTick;
      this.quantity = Objects.requireNonNull(quantity, "quantity");
      this.fillPrice = Objects.requireNonNull(fillPrice, "fillPrice");
      this.feeMinorUnits = feeMinorUnits;
      this.realizedPnlMinorUnits = realizedPnlMinorUnits;
      this.positionEffect = Objects.requireNonNull(positionEffect, "positionEffect");
    }

    /** 返回成交标识。 不变量：在账户和 generation 内唯一。 不得使用 journal key 冒充 fill id。 */
    public String fillId() {
      return fillId;
    }

    /** 返回成交对应订单。 不变量：订单必须属于同一账户和市场。 不得引用已不可见的其他工具订单。 */
    public String orderId() {
      return orderId;
    }

    /** 返回成交工具。 不变量：与订单和账户持仓工具一致。 只读摘要不得改变持仓归属。 */
    public String instrumentId() {
      return instrumentId;
    }

    /** 返回成交方向。 映射：BUY 或 SELL。 不变量：必须与来源订单方向语义一致。 */
    public OrderSide side() {
      return side;
    }

    /** 返回成交发生的游戏日。 */
    public long gameDay() {
      return gameDay;
    }

    /** 返回成交发生的市场 tick。 范围：大于等于 0。 用途：成交时间排序，不得推进当前 tick。 */
    public long transactionTick() {
      return transactionTick;
    }

    /** 返回成交数量。 单位：Quantity units，范围严格为正。 不变量：不得超过来源订单的剩余数量。 */
    public Quantity quantity() {
      return quantity;
    }

    /** 返回成交价格。 单位：Price raw，范围严格为正。 不变量：必须来自已提交成交证据，不是 UI 报价。 */
    public Price fillPrice() {
      return fillPrice;
    }

    /** 返回可选费用。 */
    public OptionalLong feeMinorUnits() {
      return feeMinorUnits == null
          ? OptionalLong.empty()
          : OptionalLong.of(feeMinorUnits.longValue());
    }

    /** 返回可选已实现盈亏。 */
    public OptionalLong realizedPnlMinorUnits() {
      return realizedPnlMinorUnits == null
          ? OptionalLong.empty()
          : OptionalLong.of(realizedPnlMinorUnits.longValue());
    }

    /** 返回显式开平仓效果。 */
    public FillPositionEffectV1 positionEffect() {
      return positionEffect;
    }
  }

  /** 不可变已实现 PnL 投影。 */
  public static final class RealizedPnlViewV1 {
    private final boolean available;
    private final Long valueMinorUnits;
    private final String source;
    private final String unavailableReason;

    private RealizedPnlViewV1(
        boolean available, Long valueMinorUnits, String source, String unavailableReason) {
      this.available = available;
      this.valueMinorUnits = valueMinorUnits;
      this.source = requireText(source, "source");
      this.unavailableReason = unavailableReason;
    }

    /** 返回已实现 PnL 是否可用。 false 时 value 必须为 null 并提供 unavailable reason。 不得把缺失账本数据当作零 PnL。 */
    public boolean available() {
      return available;
    }

    /** 返回可选已实现 PnL。 单位：ledger minor units，允许正负。 不变量：available=false 时必须为 null。 */
    public Long valueMinorUnits() {
      return valueMinorUnits;
    }

    /** 返回 PnL 来源身份。 不变量：非空并指向产生该值的已提交账本/结算证据。 不得用调用方标签替代来源。 */
    public String source() {
      return source;
    }

    /** 返回可选不可用原因。 available=false 时必须非空；可用时为 null。 不得把部分聚合结果伪装为零 PnL。 */
    public String unavailableReason() {
      return unavailableReason;
    }
  }

  /** 完整且不可变的只读账户视图。 */
  public static final class ReadViewResultV1 {
    private final ObservationV1 observation;
    private final String accountId;
    private final String instrumentId;
    private final String orderId;
    private final CashViewV1 cash;
    private final List<PositionViewV1> positions;
    private final OrdersViewV1 orders;
    private final List<FillSummaryV1> recentFills;
    private final RealizedPnlViewV1 realizedPnl;

    private ReadViewResultV1(
        ObservationV1 observation,
        String accountId,
        String instrumentId,
        String orderId,
        CashViewV1 cash,
        List<PositionViewV1> positions,
        OrdersViewV1 orders,
        List<FillSummaryV1> recentFills,
        RealizedPnlViewV1 realizedPnl) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.accountId = requireText(accountId, "accountId");
      this.instrumentId = instrumentId;
      this.orderId = orderId;
      this.cash = Objects.requireNonNull(cash, "cash");
      this.positions =
          Collections.unmodifiableList(
              new ArrayList<PositionViewV1>(Objects.requireNonNull(positions, "positions")));
      this.orders = Objects.requireNonNull(orders, "orders");
      this.recentFills =
          Collections.unmodifiableList(
              new ArrayList<FillSummaryV1>(Objects.requireNonNull(recentFills, "recentFills")));
      this.realizedPnl = Objects.requireNonNull(realizedPnl, "realizedPnl");
    }

    /** 返回只读账户视图绑定的 observation。 不变量：与 handle 缓存 observation 完全相同。 读取不得推进 sequence 或 state hash。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回账户标识。 不变量：与 readView 请求完全一致。 空响应或跨账户数据必须拒绝。 */
    public String accountId() {
      return accountId;
    }

    /** 返回可选工具过滤条件。 null 表示查询跨工具视图。 非空时必须与返回 positions/orders/fills 的工具一致。 */
    public String instrumentId() {
      return instrumentId;
    }

    /** 返回可选订单过滤条件。 null 表示未按订单过滤。 非空时不得返回其他订单数据。 */
    public String orderId() {
      return orderId;
    }

    /** 返回账户现金只读投影。 不变量：free、reserved、total 关系由解析器校验。 不得据此直接修改 ledger。 */
    public CashViewV1 cash() {
      return cash;
    }

    /** 返回不可变聚合持仓列表。 不变量：工具唯一且与 filter 一致。 空列表表示无持仓，不得伪造零数量 position。 */
    public List<PositionViewV1> positions() {
      return positions;
    }

    /** 返回活动与终止订单摘要。 不变量：active/terminal 互斥且身份不重复。 视图仅供只读展示。 */
    public OrdersViewV1 orders() {
      return orders;
    }

    /** 返回不可变近期成交列表。 不变量：账户和 generation 与 read view 一致。 不得缓存为新的 mutating observation。 */
    public List<FillSummaryV1> recentFills() {
      return recentFills;
    }

    /** 返回已实现 PnL 只读投影。 不变量：可用性和缺失原因必须闭合。 无账本证据时不得生成第二计算路径。 */
    public RealizedPnlViewV1 realizedPnl() {
      return realizedPnl;
    }
  }

  /** 股票风险评估是否可用。 */
  public enum RiskEvaluationStatusV1 {
    AVAILABLE,
    UNAVAILABLE
  }

  /** 稳定的股票风险状态。 */
  public enum RiskStatusV1 {
    NO_EXPOSURE,
    HEALTHY,
    WARNING,
    MARGIN_CALL,
    LIQUIDATION_REQUIRED
  }

  /** 股票风险评估不可用的稳定原因。 */
  public enum RiskReasonCodeV1 {
    MISSING_MARK,
    STALE_MARK,
    INCONSISTENT_MARK,
    OVERFLOW
  }

  /** 单个工具的不可变风险估值。 */
  public static final class RiskPositionViewV1 {
    private final String instrumentId;
    private final long signedUnits;
    private final boolean isLong;
    private final long riskNotionalMinorUnits;
    private final long initialMarginMinorUnits;
    private final long maintenanceMarginMinorUnits;
    private final long warningMarginMinorUnits;
    private final long liquidationMarginMinorUnits;
    private final Price markPrice;
    private final Long markTick;
    private final String markEvidenceHash;

    private RiskPositionViewV1(
        String instrumentId,
        long signedUnits,
        boolean isLong,
        long riskNotionalMinorUnits,
        long initialMarginMinorUnits,
        long maintenanceMarginMinorUnits,
        long warningMarginMinorUnits,
        long liquidationMarginMinorUnits,
        Price markPrice,
        Long markTick,
        String markEvidenceHash) {
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.signedUnits = signedUnits;
      this.isLong = isLong;
      this.riskNotionalMinorUnits = riskNotionalMinorUnits;
      this.initialMarginMinorUnits = initialMarginMinorUnits;
      this.maintenanceMarginMinorUnits = maintenanceMarginMinorUnits;
      this.warningMarginMinorUnits = warningMarginMinorUnits;
      this.liquidationMarginMinorUnits = liquidationMarginMinorUnits;
      this.markPrice = markPrice;
      this.markTick = markTick;
      this.markEvidenceHash = markEvidenceHash;
    }

    public String instrumentId() {
      return instrumentId;
    }

    /** 返回带符号持仓单位数。 单位：Quantity units，范围非零。 正数表示多头，负数表示空头。 */
    public long signedUnits() {
      return signedUnits;
    }

    /** 返回持仓是否按多头处理。 不变量：必须与 signedUnits 符号一致。 零数量无效，不得同时视为 long 和 short。 */
    public boolean isLong() {
      return isLong;
    }

    /** 返回风险名义金额。单位：账本最小单位（ledger minor units）。范围与计算策略由 Rust 风险 owner 决定并校验。 */
    public long riskNotionalMinorUnits() {
      return riskNotionalMinorUnits;
    }

    /** 返回初始保证金。单位：账本最小单位（ledger minor units）。不变量：与同一风险策略和标记证据闭合。 */
    public long initialMarginMinorUnits() {
      return initialMarginMinorUnits;
    }

    /** 返回维持保证金。 单位：ledger minor units。 不变量：不得高于对应初始保证金，除非策略明确允许。 */
    public long maintenanceMarginMinorUnits() {
      return maintenanceMarginMinorUnits;
    }

    /** 返回持仓预警保证金。单位：ledger minor units。 */
    public long warningMarginMinorUnits() {
      return warningMarginMinorUnits;
    }

    /** 返回持仓强平保证金。单位：ledger minor units。 */
    public long liquidationMarginMinorUnits() {
      return liquidationMarginMinorUnits;
    }

    /** 返回可选 mark price。 单位：Price raw。 缺失表示没有可认证 mark，不得用 0 或 UI 报价替代。 */
    public Price markPrice() {
      return markPrice;
    }

    /** 返回可选 mark tick。 范围：大于等于 0。 不变量：与 mark price 和 evidence hash 同时存在或同时缺失。 */
    public Long markTick() {
      return markTick;
    }

    /** 返回可选 mark evidence hash。 格式：64 位小写 SHA-256。 缺失时风险结果必须显式 unavailable，不得伪造证据。 */
    public String markEvidenceHash() {
      return markEvidenceHash;
    }
  }

  /** 不可变股票风险快照。 */
  public static final class RiskSnapshotV1 {
    private final long cashMinorUnits;
    private final long cashFreeMinorUnits;
    private final long cashReservedOrderMinorUnits;
    private final long cashRestrictedShortMinorUnits;
    private final long cashSettlementHoldbackMinorUnits;
    private final long cashPayableReserveMinorUnits;
    private final long loanMinorUnits;
    private final long debtMinorUnits;
    private final long payableMinorUnits;
    private final long longRiskValueMinorUnits;
    private final long shortRiskValueMinorUnits;
    private final long grossExposureMinorUnits;
    private final long netExposureMinorUnits;
    private final long marginEquityMinorUnits;
    private final long initialMarginMinorUnits;
    private final long maintenanceMarginMinorUnits;
    private final long warningMarginMinorUnits;
    private final long liquidationMarginMinorUnits;
    private final boolean explicitMarginAmounts;
    private final long reservedMarginCapacityMinorUnits;
    private final long availableMarginMinorUnits;
    private final long riskBufferMinorUnits;
    private final Long marginRatioPpm;
    private final boolean canOpenRisk;
    private final boolean requiresLiquidation;
    private final List<RiskPositionViewV1> positions;

    private RiskSnapshotV1(
        long cashMinorUnits,
        long cashFreeMinorUnits,
        long cashReservedOrderMinorUnits,
        long cashRestrictedShortMinorUnits,
        long cashSettlementHoldbackMinorUnits,
        long cashPayableReserveMinorUnits,
        long loanMinorUnits,
        long debtMinorUnits,
        long payableMinorUnits,
        long longRiskValueMinorUnits,
        long shortRiskValueMinorUnits,
        long grossExposureMinorUnits,
        long netExposureMinorUnits,
        long marginEquityMinorUnits,
        long initialMarginMinorUnits,
        long maintenanceMarginMinorUnits,
        long warningMarginMinorUnits,
        long liquidationMarginMinorUnits,
        boolean explicitMarginAmounts,
        long reservedMarginCapacityMinorUnits,
        long availableMarginMinorUnits,
        long riskBufferMinorUnits,
        Long marginRatioPpm,
        boolean canOpenRisk,
        boolean requiresLiquidation,
        List<RiskPositionViewV1> positions) {
      this.cashMinorUnits = cashMinorUnits;
      this.cashFreeMinorUnits = cashFreeMinorUnits;
      this.cashReservedOrderMinorUnits = cashReservedOrderMinorUnits;
      this.cashRestrictedShortMinorUnits = cashRestrictedShortMinorUnits;
      this.cashSettlementHoldbackMinorUnits = cashSettlementHoldbackMinorUnits;
      this.cashPayableReserveMinorUnits = cashPayableReserveMinorUnits;
      this.loanMinorUnits = loanMinorUnits;
      this.debtMinorUnits = debtMinorUnits;
      this.payableMinorUnits = payableMinorUnits;
      this.longRiskValueMinorUnits = longRiskValueMinorUnits;
      this.shortRiskValueMinorUnits = shortRiskValueMinorUnits;
      this.grossExposureMinorUnits = grossExposureMinorUnits;
      this.netExposureMinorUnits = netExposureMinorUnits;
      this.marginEquityMinorUnits = marginEquityMinorUnits;
      this.initialMarginMinorUnits = initialMarginMinorUnits;
      this.maintenanceMarginMinorUnits = maintenanceMarginMinorUnits;
      this.warningMarginMinorUnits = warningMarginMinorUnits;
      this.liquidationMarginMinorUnits = liquidationMarginMinorUnits;
      this.explicitMarginAmounts = explicitMarginAmounts;
      this.reservedMarginCapacityMinorUnits = reservedMarginCapacityMinorUnits;
      this.availableMarginMinorUnits = availableMarginMinorUnits;
      this.riskBufferMinorUnits = riskBufferMinorUnits;
      this.marginRatioPpm = marginRatioPpm;
      this.canOpenRisk = canOpenRisk;
      this.requiresLiquidation = requiresLiquidation;
      this.positions =
          Collections.unmodifiableList(
              new ArrayList<RiskPositionViewV1>(Objects.requireNonNull(positions, "positions")));
    }

    /** 返回账户现金总额。 单位：ledger minor units。 不变量：与风险快照其他 cash bucket 使用同一提交点。 */
    public long cashMinorUnits() {
      return cashMinorUnits;
    }

    /** 返回账户可用现金。 单位：ledger minor units。 不得把预占、冻结或 holdback 计为 free。 */
    public long cashFreeMinorUnits() {
      return cashFreeMinorUnits;
    }

    /** 返回订单预占现金。 单位：ledger minor units。 不变量：与活动 reservation 汇总闭合。 */
    public long cashReservedOrderMinorUnits() {
      return cashReservedOrderMinorUnits;
    }

    /** 返回空头限制现金。 单位：ledger minor units。 该 bucket 不得回算为 available margin。 */
    public long cashRestrictedShortMinorUnits() {
      return cashRestrictedShortMinorUnits;
    }

    /** 返回结算 holdback。 单位：ledger minor units。 不变量：与待结算交易证据一致。 */
    public long cashSettlementHoldbackMinorUnits() {
      return cashSettlementHoldbackMinorUnits;
    }

    /** 返回应付预留。 单位：ledger minor units。 不得与 payable 总量或 debt 重复计数。 */
    public long cashPayableReserveMinorUnits() {
      return cashPayableReserveMinorUnits;
    }

    /** 返回贷款金额。 单位：ledger minor units。 不变量：与账户账本负债证据闭合并保持符号语义。 */
    public long loanMinorUnits() {
      return loanMinorUnits;
    }

    /** 返回债务金额。 单位：ledger minor units。 不得把 loan 与 debt 混为同一字段。 */
    public long debtMinorUnits() {
      return debtMinorUnits;
    }

    /** 返回应付金额。 单位：ledger minor units。 不变量：与 payable reserve 的来源和结算状态一致。 */
    public long payableMinorUnits() {
      return payableMinorUnits;
    }

    /** 返回多头风险价值。 单位：ledger minor units。 不变量：由全部 long position mark 汇总。 */
    public long longRiskValueMinorUnits() {
      return longRiskValueMinorUnits;
    }

    /** 返回空头风险价值。 单位：ledger minor units。 不变量：由全部 short position mark 汇总。 */
    public long shortRiskValueMinorUnits() {
      return shortRiskValueMinorUnits;
    }

    /** 返回总敞口。单位：账本最小单位（ledger minor units）。不变量：与多头和空头风险价值的绝对口径一致。 */
    public long grossExposureMinorUnits() {
      return grossExposureMinorUnits;
    }

    /** 返回净 exposure。 单位：ledger minor units，允许正负。 不变量：等于多空风险价值按符号合并。 */
    public long netExposureMinorUnits() {
      return netExposureMinorUnits;
    }

    /** 返回 margin equity。 单位：ledger minor units。 不变量：与 cash、PnL 和负债风险口径闭合。 */
    public long marginEquityMinorUnits() {
      return marginEquityMinorUnits;
    }

    /** 返回账户初始保证金总额。 单位：ledger minor units。 必须与 risk positions 明细一致。 */
    public long initialMarginMinorUnits() {
      return initialMarginMinorUnits;
    }

    /** 返回账户维持保证金总额。 单位：ledger minor units。 必须与 risk positions 明细一致。 */
    public long maintenanceMarginMinorUnits() {
      return maintenanceMarginMinorUnits;
    }

    /** 返回预警保证金合计。 */
    public long warningMarginMinorUnits() {
      return warningMarginMinorUnits;
    }

    /** 返回强平保证金合计。 */
    public long liquidationMarginMinorUnits() {
      return liquidationMarginMinorUnits;
    }

    /** 返回是否按显式保证金金额判定风险状态。 */
    public boolean explicitMarginAmounts() {
      return explicitMarginAmounts;
    }

    /** 返回预留保证金容量。 单位：ledger minor units。 不得重复计入 available margin。 */
    public long reservedMarginCapacityMinorUnits() {
      return reservedMarginCapacityMinorUnits;
    }

    /** 返回可用保证金。 单位：ledger minor units。 不变量：不得低于策略定义的下限，否则触发风险状态。 */
    public long availableMarginMinorUnits() {
      return availableMarginMinorUnits;
    }

    /** 返回风险缓冲。 单位：ledger minor units。 用途：判断 warning/margin-call/liquidation 分级。 */
    public long riskBufferMinorUnits() {
      return riskBufferMinorUnits;
    }

    /** 返回可选保证金率。 单位：ppm。 null 表示不可计算，不得用 0 表示缺失。 */
    public Long marginRatioPpm() {
      return marginRatioPpm;
    }

    /** 返回策略是否允许新开风险。 不变量：为 false 时不得接受新订单风险。 用途：终端只读风险门禁。 */
    public boolean canOpenRisk() {
      return canOpenRisk;
    }

    /** 返回是否要求强制清算。 不变量：为 true 时订单命令和 UI 都不得把风险视为可用。 不表示清算已执行。 */
    public boolean requiresLiquidation() {
      return requiresLiquidation;
    }

    /** 返回不可变风险持仓明细。 不变量：工具唯一且与账户持仓和风险聚合一致。 列表不得在解析后继续变化。 */
    public List<RiskPositionViewV1> positions() {
      return positions;
    }
  }

  /** 由 Rust READ_RISK 返回的账户风险投影原始字段。 */
  public static final class RiskAccountProjectionRawV1 {
    private final List<String> riskPositionOrder;
    private final List<StockBorrowPoolViewV1> borrowPools;
    private final List<StockBorrowContractViewV1> borrowContracts;
    private final boolean borrowDataUnavailable;
    private final long activeRiskOrderCount;
    private final long recalledContractCount;
    private final long buyInRequiredContractCount;

    private RiskAccountProjectionRawV1(
        List<String> riskPositionOrder,
        List<StockBorrowPoolViewV1> borrowPools,
        List<StockBorrowContractViewV1> borrowContracts,
        boolean borrowDataUnavailable,
        long activeRiskOrderCount,
        long recalledContractCount,
        long buyInRequiredContractCount) {
      this.riskPositionOrder =
          Collections.unmodifiableList(new ArrayList<String>(riskPositionOrder));
      this.borrowPools =
          Collections.unmodifiableList(new ArrayList<StockBorrowPoolViewV1>(borrowPools));
      this.borrowContracts =
          Collections.unmodifiableList(new ArrayList<StockBorrowContractViewV1>(borrowContracts));
      this.borrowDataUnavailable = borrowDataUnavailable;
      this.activeRiskOrderCount = activeRiskOrderCount;
      this.recalledContractCount = recalledContractCount;
      this.buyInRequiredContractCount = buyInRequiredContractCount;
    }

    public List<String> riskPositionOrder() {
      return riskPositionOrder;
    }

    public List<StockBorrowPoolViewV1> borrowPools() {
      return borrowPools;
    }

    public List<StockBorrowContractViewV1> borrowContracts() {
      return borrowContracts;
    }

    public boolean borrowDataUnavailable() {
      return borrowDataUnavailable;
    }

    public long activeRiskOrderCount() {
      return activeRiskOrderCount;
    }

    public long recalledContractCount() {
      return recalledContractCount;
    }

    public long buyInRequiredContractCount() {
      return buyInRequiredContractCount;
    }
  }

  /** 完整且不可变的风险读取结果。 */
  public static final class RiskReadResultV1 {
    private final ObservationV1 observation;
    private final RiskEvaluationStatusV1 evaluationStatus;
    private final RiskStatusV1 riskStatus;
    private final RiskReasonCodeV1 reasonCode;
    private final String riskPolicyId;
    private final String riskPolicyHash;
    private final RiskSnapshotV1 snapshot;
    private final RiskAccountProjectionRawV1 riskAccountProjection;
    private final List<CircuitBreakerEvidenceV1> circuitBreakers;

    private RiskReadResultV1(
        ObservationV1 observation,
        RiskEvaluationStatusV1 evaluationStatus,
        RiskStatusV1 riskStatus,
        RiskReasonCodeV1 reasonCode,
        String riskPolicyId,
        String riskPolicyHash,
        RiskSnapshotV1 snapshot,
        RiskAccountProjectionRawV1 riskAccountProjection,
        List<CircuitBreakerEvidenceV1> circuitBreakers) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.evaluationStatus = Objects.requireNonNull(evaluationStatus, "evaluationStatus");
      this.riskStatus = riskStatus;
      this.reasonCode = reasonCode;
      this.riskPolicyId = requireText(riskPolicyId, "riskPolicyId");
      requireLowerHex64(riskPolicyHash, "riskPolicyHash");
      this.riskPolicyHash = riskPolicyHash;
      this.snapshot = snapshot;
      this.riskAccountProjection = riskAccountProjection;
      Objects.requireNonNull(circuitBreakers, "circuitBreakers");
      this.circuitBreakers =
          Collections.unmodifiableList(new ArrayList<CircuitBreakerEvidenceV1>(circuitBreakers));
    }

    /**
     * 返回只读风险结果绑定的 observation。 不变量：与 handle 缓存完全一致，读取不得推进状态。 错误 generation/sequence 必须 fail closed。
     */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回风险评估可用性。 AVAILABLE 必须携带完整 snapshot；UNAVAILABLE 必须携带原因。 不得返回部分风险字段并宣称 available。 */
    public RiskEvaluationStatusV1 evaluationStatus() {
      return evaluationStatus;
    }

    /** 返回可选风险等级。 不变量：available 时非空，unavailable 时为空。 等级映射必须来自稳定 enum。 */
    public RiskStatusV1 riskStatus() {
      return riskStatus;
    }

    /** 返回可选风险不可用原因。 与 evaluationStatus 和 riskStatus 闭合。 未知原因码必须拒绝，不得归入默认状态。 */
    public RiskReasonCodeV1 reasonCode() {
      return reasonCode;
    }

    /** 返回风险策略标识。 不变量：必须与 readRisk 请求完全一致。 策略不一致时不得返回快照。 */
    public String riskPolicyId() {
      return riskPolicyId;
    }

    /**
     * 返回冻结风险策略全部阈值字段的规范哈希。
     *
     * @return 64 位小写 SHA-256
     */
    public String riskPolicyHash() {
      return riskPolicyHash;
    }

    /** 返回可选完整风险快照。 available 时非空；unavailable 时为空。 不变量：snapshot 与 observation、账户和策略同属一个 fence。 */
    public RiskSnapshotV1 snapshot() {
      return snapshot;
    }

    /** 返回请求显式要求时由 Rust 计算的账户风险投影。 */
    public RiskAccountProjectionRawV1 riskAccountProjection() {
      return riskAccountProjection;
    }

    /** 返回按交易标的排序且与 READ_RISK observation 同属一个 fence 的熔断证据。 */
    public List<CircuitBreakerEvidenceV1> circuitBreakers() {
      return circuitBreakers;
    }
  }

  private static boolean isLowerHex64(String value) {
    if (value == null || value.length() != 64) {
      return false;
    }
    for (int index = 0; index < value.length(); index++) {
      char current = value.charAt(index);
      if (!((current >= '0' && current <= '9') || (current >= 'a' && current <= 'f'))) {
        return false;
      }
    }
    return true;
  }

  private static void requireLowerHex64(String value, String label) {
    if (!isLowerHex64(value)) {
      throw new IllegalArgumentException(label + " must contain 64 lower-case hexadecimal digits");
    }
  }
}
