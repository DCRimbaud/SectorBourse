/*
 * 文件职责：ABI 40 live cash-stock handle 的 Java 17 owner-thread 强类型客户端。
 * 关键契约：严格 JSON 编解码、有界缓冲、generation/sequence/state-hash fence 和完整领域映射；
 * 市场推进只通过 ABI117 进入 Rust committed 市场 owner，Java 不再构造或安装外部报价。
 * 快照兼容：旧 v1-v11 只读校验保留；新执行快照不携带市场字段，由独立 v3 市场元数据绑定。
 * 统一快照：SNAPSHOT 结果同时校验核心运行时摘要、市场唯一权威摘要与跨域提交摘要。
 * 单信封恢复：RESTORE 将核心与全部可选侧域原样嵌入同一请求，由 Rust 一次重建并校验后创建 handle。
 * 宿主薄协议：ABI114-119 严格解析 bootstrap、committed 视图、公司日、市场推进、终止工作流命令与 committed 终止状态。
 * 只读语义：READ_VIEW、READ_RISK、READ_PRODUCT_CATALOG、READ_CURRENT_COMMODITY_CONTRACTS、
 * 产品报价读取、产品报价快照读取、日消耗读取、账户快照读取和订单快照读取均不推进观察；
 * termination-receipt lookup、ABI119 终止状态查询与 snapshot 同样不推进观察；
 * COMMIT_LEDGER 在 Rust owner 校验 generation/sequence、tick 与平衡后推进 sequence。
 * Rust ABI 以 camelCase typed `ledgerTransaction`/`ledgerTransactions` 回传账本交易；金额单位为
 * minor units、数量单位为 units，可选字段显式为 null，Java 只做 DTO 映射，不解析或重算规范交易 JSON/哈希。
 * 公司生命周期命令、只读读取与迁移以同一 camelCase typed 快照对象传输；Java 只映射既有 DTO，
 * 保留 Rust 返回的内部哈希与顺序，并核对随响应返回的顶层 state hash，不重新计算规范哈希。
 * 月报股息命令只发原始持仓、洁净价与游戏日，由 Rust 判定月末周期并登记唯一入账域 claim。
 * 失败语义：未知/重复/缺失字段、类型错误或 long 越界均 fail closed，失败不更新本地 observation。
 * 边界：只传值型 JSON 与 handle id，不持有原生对象，也不拥有生产写权威或持久化。
 * 风险结果同时绑定 policyId 与 policyHash，并严格解析逐标的熔断证据，任一漂移均拒绝。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.ACCOUNT_EVIDENCE_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.ACCOUNT_LEDGER_EVENT_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.ACCOUNT_LOT_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.ACCOUNT_POSITION_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.ACCOUNT_SNAPSHOT_RESULT_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.BORROW_RISK_VIEW_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.CASH_BUCKETS_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.CASH_VIEW_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.COMPANY_FINANCIAL_METRIC_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.COMPANY_FINANCIAL_PROJECTION_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.COMPANY_SIGNAL_BALANCE_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.COMPANY_VALUATION_GAP_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.COMPANY_VALUATION_RESULT_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.FILL_SUMMARY_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.LIFECYCLE_TERMINAL_STATUS_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.ORDERS_VIEW_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.ORDER_SNAPSHOT_ITEM_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.ORDER_SNAPSHOT_RESULT_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.ORDER_SUMMARY_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.READ_POSITION_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.READ_VIEW_RESULT_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.REALIZED_PNL_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.RISK_ACCOUNT_PROJECTION_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.RISK_CIRCUIT_BREAKER_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.RISK_POSITION_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.RISK_RESULT_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.RISK_RESULT_WITH_PROJECTION_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.RISK_SNAPSHOT_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.UNREALIZED_PNL_POSITION_FIELDS;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeReadSchemaV1.UNREALIZED_PNL_SUMMARY_FIELDS;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogOriginV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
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
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.CircuitBreakerEvidenceV1;
import org.sectorbourse.contracts.risk.CircuitBreakerModeV1;
import org.sectorbourse.contracts.risk.MarginCapacityEntryStatusV1;
import org.sectorbourse.contracts.risk.MarginCapacityEntryV1;
import org.sectorbourse.contracts.risk.MarginCapacityReserveCommandV1;
import org.sectorbourse.contracts.risk.MarginCapacitySettleCommandV1;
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
import org.sectorbourse.contracts.settlement.TerminationFeePolicyV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordV1;
import org.sectorbourse.contracts.settlement.TerminationPriceSampleV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementCommandV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;

/**
 * 面向一个 ABI40 live cash-stock handle 的 owner 线程强类型客户端。
 *
 * <p>本客户端只持有 owner-thread handle 引用，并在 Rust 权威结果上做严格 wire 映射。
 *
 * <p>不拥有生产权威或持久化；任何字段、fence 或响应形状漂移都在提交前 fail closed。
 */
public final class LiveRuntimeClientV1 implements CashTradingKernelCommandPortV1, AutoCloseable {
  /** 格式错误或类型错误的稳定 JSON 诊断。 */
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

  private static final String COMMITTED_SNAPSHOT_BUILD_ID =
      "sector-bourse-core-0.1.0-committed-snapshot-v1";

  private static final long COMMITTED_SNAPSHOT_ENVELOPE_OVERHEAD_BYTES = 102L + 32L;

  private static final Set<String> ENVELOPE_FIELDS =
      keys(
          "status",
          "diagnosticCode",
          "diagnostic",
          "handleId",
          "sequence",
          "generation",
          "dayId",
          "tick",
          "ledgerTick",
          "stateHash",
          "result",
          "snapshotJson");

  private static final Set<String> ERROR_CONTRACT_FIELDS =
      keys(
          "severity",
          "recoverability",
          "retryable",
          "playerMessageKey",
          "operationId",
          "domainReasonCode");

  private static final Set<String> ENVELOPE_ALL_FIELDS =
      keys(
          "status",
          "diagnosticCode",
          "diagnostic",
          "handleId",
          "sequence",
          "generation",
          "dayId",
          "tick",
          "ledgerTick",
          "stateHash",
          "result",
          "snapshotJson",
          "severity",
          "recoverability",
          "retryable",
          "playerMessageKey",
          "operationId",
          "domainReasonCode");

  private static final Set<String> PREVIEW_FIELDS =
      keys(
          "orderId",
          "accountId",
          "instrumentId",
          "side",
          "orderType",
          "requestedQuantityUnits",
          "limitPriceRaw",
          "referencePriceRaw",
          "expectedFillPriceRaw",
          "estimatedNotionalMinorUnits",
          "estimatedFeeMinorUnits",
          "reservedCashMinorUnits",
          "limitSatisfied",
          "marginLong",
          "reservation");

  private static final Set<String> MARGIN_LONG_PREVIEW_FIELDS =
      keys(
          "leverageHalfUnits",
          "estimatedInitialMarginMinorUnits",
          "estimatedMaintenanceMarginMinorUnits",
          "maxBuyQuantityUnits",
          "estimatedLiquidationPriceRaw");

  private static final Set<String> RESERVATION_FIELDS =
      keys(
          "reservationId",
          "accountId",
          "generationId",
          "orderId",
          "instrumentId",
          "kind",
          "reservedQuantityUnits",
          "referencePriceRaw",
          "marginAmountMinorUnits",
          "feeBufferMinorUnits",
          "impactBufferMinorUnits",
          "cashBufferMinorUnits",
          "marginLeverageHalfUnits",
          "riskPolicyId",
          "riskPolicyHash",
          "reservationVersion",
          "createdMoment",
          "state");

  private static final Set<String> ORDER_VIEW_FIELDS =
      keys(
          "accountId",
          "generationId",
          "orderId",
          "instrumentId",
          "orderType",
          "side",
          "requestedQuantityUnits",
          "remainingQuantityUnits",
          "limitPriceRaw",
          "triggerPriceRaw",
          "protectionBps",
          "timeInForce",
          "status",
          "reservationId",
          "fillPolicy",
          "version",
          "idempotencyKey",
          "createdMoment",
          "sequenceNo",
          "globalSequenceNo",
          "reasonCode");

  private static final Set<String> ORDER_EVENT_FIELDS =
      keys(
          "eventId",
          "orderSequence",
          "fromStatus",
          "toStatus",
          "tick",
          "attemptId",
          "reservationDeltaMinorUnits",
          "tradeId",
          "reasonCode",
          "correlationId",
          "snapshotHash");

  private static final Set<String> FULL_ORDER_RESULT_FIELDS =
      keys("orderStatus", "reasonCode", "order", "reservation", "events");

  private static final Set<String> REJECTED_ORDER_RESULT_FIELDS = keys("orderStatus", "reasonCode");

  private static final Set<String> RECOVERY_ORDER_RESULT_FIELDS =
      keys("orderStatus", "reasonCode", "recoveryEvidence");

  private static final Set<String> MARKET_ADVANCE_REQUEST_REQUIRED_FIELDS =
      keys("schemaVersion", "expectedGeneration", "expectedSequence", "target", "dayOpenFacts");

  private static final Set<String> MARKET_ADVANCE_REQUEST_ALLOWED_FIELDS =
      keys(
          "schemaVersion",
          "requestId",
          "expectedGeneration",
          "expectedSequence",
          "target",
          "dayOpenFacts",
          "companyDayObservations");

  private static final Set<String> MARKET_ADVANCE_RESULT_FIELDS =
      keys(
          "status",
          "requestId",
          "from",
          "to",
          "ticks",
          "closedDays",
          "openedDays",
          "companyDays",
          "fundService",
          "dividendService");

  private static final Set<String> MARKET_ADVANCE_REJECTION_FIELDS =
      keys("status", "requestId", "reasonCode", "diagnosticCode", "diagnostic");

  private static final Set<String> MARKET_ADVANCE_POSITION_FIELDS =
      keys("dayId", "localTick", "ledgerTick", "closed");

  private static final Set<String> MARKET_ADVANCE_TICK_FIELDS =
      keys("dayId", "localTick", "ledgerTick", "fillIds", "expiredOrderIds");

  private static final Set<String> MARKET_ADVANCE_OPENED_DAY_FIELDS =
      keys("dayId", "factsHash", "bundleHash");

  private static final Set<String> MARKET_ADVANCE_COMPANY_DAY_FIELDS =
      keys(
          "gameDay",
          "status",
          "reasonCode",
          "lifecycleStatus",
          "lifecycleReasonCode",
          "shutdownBaseline",
          "stateHash");

  private static final Set<String> MARKET_ADVANCE_FUND_SERVICE_FIELDS =
      keys("beforeTick", "beforeDay", "afterTick", "afterDay");

  private static final Set<String> MARKET_ADVANCE_DIVIDEND_SERVICE_FIELDS =
      keys("beforeDay", "afterDay");

  private static final Set<String> TERMINATION_RECORD_EVENT_REQUEST_FIELDS =
      keys(
          "schemaVersion",
          "expectedGeneration",
          "expectedSequence",
          "action",
          "eventId",
          "idempotencyKey",
          "companyId",
          "instrumentId",
          "kind",
          "gameDay",
          "companyStateHash",
          "sourceEvidenceHash",
          "feePolicyHash",
          "terminationFeeMinorUnits");

  private static final Set<String> TERMINATION_EVALUATE_PRICE_REQUEST_FIELDS =
      keys(
          "schemaVersion",
          "expectedGeneration",
          "expectedSequence",
          "action",
          "request",
          "policy",
          "history");

  private static final Set<String> TERMINATION_EVALUATE_PRICE_BODY_FIELDS =
      keys(
          "terminationEventId",
          "instrumentId",
          "gameDay",
          "collectionEndGameDay",
          "recordStateGeneration",
          "createdTick");

  private static final Set<String> TERMINATION_PRICE_POLICY_FIELDS =
      keys(
          "policyId",
          "policyVersion",
          "terminationKind",
          "valueKind",
          "targetWindowDays",
          "minimumCertifiedDays",
          "maxLatestSnapshotAgeDays",
          "maxDeferredCollectionDays",
          "medianRule",
          "priceQuantumRaw",
          "fallback",
          "algorithmVersion");

  private static final Set<String> TERMINATION_CLOSING_HISTORY_FIELDS =
      keys("instrumentId", "throughGameDay", "status", "samples");

  private static final Set<String> TERMINATION_CLOSING_SAMPLE_FIELDS =
      keys(
          "snapshotId",
          "gameDay",
          "officialCloseRaw",
          "committedTick",
          "stateVersion",
          "sourceHash",
          "certified");

  private static final Set<String> TERMINATION_ISSUE_PLAN_REQUEST_FIELDS =
      keys("schemaVersion", "expectedGeneration", "expectedSequence", "action", "request");

  private static final Set<String> TERMINATION_PLAN_BODY_FIELDS =
      keys(
          "terminationEventId",
          "priceRecordId",
          "planPolicyVersion",
          "feePolicy",
          "budgetPolicyId",
          "budgetPolicyVersion",
          "budgetPolicyHash",
          "issuedTick",
          "stateGeneration");

  private static final Set<String> TERMINATION_FEE_POLICY_FIELDS =
      keys(
          "feePolicyId",
          "feePolicyVersion",
          "settlementFeeRatePpm",
          "fixedFeeMinorUnits",
          "explicitTerminationHaircutMinorUnits");

  private static final Set<String> TERMINATION_REGISTER_QUOTE_REQUEST_FIELDS =
      keys("schemaVersion", "expectedGeneration", "expectedSequence", "action", "quoteJson");

  private static final Set<String> TERMINATION_SETTLE_REQUEST_FIELDS =
      keys("schemaVersion", "expectedGeneration", "expectedSequence", "action", "commandJson");

  private static final Set<String> TERMINATION_READ_STATE_REQUIRED_FIELDS =
      keys("schemaVersion", "expectedGeneration", "expectedSequence");

  private static final Set<String> TERMINATION_READ_STATE_ALLOWED_FIELDS =
      keys(
          "schemaVersion",
          "expectedGeneration",
          "expectedSequence",
          "eventId",
          "priceRecordId",
          "planId",
          "quoteId",
          "accountId",
          "settlementIdempotencyKey",
          "includeSnapshots");

  private static final Set<String> TERMINATION_RECORD_EVENT_RESULT_FIELDS =
      keys("action", "outcome", "event", "terminationEventsStateHash", "terminationStoreStateHash");

  private static final Set<String> TERMINATION_EVALUATE_PRICE_RESULT_FIELDS =
      keys(
          "action",
          "outcome",
          "reasonCode",
          "recordId",
          "recordHash",
          "recordVersion",
          "recordStatus",
          "exactCandidateKey",
          "priceRecordJson",
          "terminationStoreStateHash");

  private static final Set<String> TERMINATION_ISSUE_PLAN_RESULT_FIELDS =
      keys(
          "action",
          "outcome",
          "planId",
          "planHash",
          "planJson",
          "priceRecordJson",
          "terminationStoreStateHash");

  private static final Set<String> TERMINATION_REGISTER_QUOTE_RESULT_FIELDS =
      keys(
          "action",
          "outcome",
          "quoteId",
          "quoteHash",
          "planId",
          "quoteJson",
          "terminationStoreStateHash");

  private static final Set<String> TERMINATION_SETTLE_RESULT_FIELDS =
      keys(
          "action",
          "status",
          "reasonCode",
          "recoveryEvidence",
          "commandIdempotencyKey",
          "settlementCommandJson",
          "settlementResultJson",
          "batchId",
          "cashflowId",
          "queueId",
          "ledgerTransactionId",
          "ledgerTransaction",
          "batchJson",
          "cashflowJson",
          "queueJson",
          "companySettlement",
          "companyDayStateHash",
          "terminationStoreStateHash");

  private static final Set<String> TERMINATION_COMPANY_SETTLEMENT_FIELDS =
      keys(
          "companyId",
          "expectedCompanyStateHash",
          "cashflowId",
          "cashflowPayloadHash",
          "settlementGameDay");

  private static final Set<String> TERMINATION_EVENT_FIELDS =
      keys(
          "eventId",
          "idempotencyKey",
          "companyId",
          "instrumentId",
          "kind",
          "gameDay",
          "companyStateHash",
          "sourceEvidenceHash",
          "feePolicyHash",
          "terminationFeeMinorUnits",
          "eventHash");

  private static final Set<String> TERMINATION_EVENT_SNAPSHOT_ITEM_FIELDS =
      keys(
          "event_id",
          "idempotency_key",
          "company_id",
          "instrument_id",
          "kind",
          "game_day",
          "company_state_hash",
          "source_evidence_hash",
          "fee_policy_hash",
          "termination_fee_minor_units",
          "event_hash");

  private static final Set<String> TERMINATION_PRICE_SAMPLE_FIELDS =
      keys(
          "snapshot_id",
          "game_day",
          "raw_value",
          "adjusted_value",
          "effective_weight_ppm",
          "source_hash",
          "certification_status");

  private static final Set<String> TERMINATION_PRICE_RECORD_FIELDS =
      keys(
          "record_series_id",
          "record_version",
          "record_id",
          "idempotency_key",
          "instrument_id",
          "termination_event_id",
          "termination_kind",
          "value_kind",
          "game_day",
          "collection_end_game_day",
          "target_window_days",
          "minimum_certified_days",
          "max_latest_snapshot_age_days",
          "max_deferred_collection_days",
          "price_quantum_raw",
          "policy_id",
          "policy_version",
          "policy_hash",
          "algorithm_version",
          "median_rule",
          "samples",
          "sample_window_hash",
          "certified_median_raw",
          "reference_basis",
          "state_generation",
          "status",
          "reason_code",
          "supersedes_record_id",
          "created_tick",
          "certified_tick",
          "record_hash");

  private static final Set<String> TERMINATION_EXECUTION_PLAN_FIELDS =
      keys(
          "plan_id",
          "idempotency_key",
          "plan_policy_version",
          "termination_price_record_id",
          "fee_policy_id",
          "fee_policy_version",
          "fee_policy_hash",
          "settlement_fee_rate_ppm",
          "fixed_fee_minor_units",
          "explicit_haircut_minor_units",
          "settlement_budget_policy_id",
          "settlement_queue_policy_version",
          "settlement_budget_policy_hash",
          "issued_tick",
          "state_generation",
          "plan_hash");

  private static final Set<String> TERMINATION_LIQUIDITY_QUOTE_FIELDS =
      keys(
          "quote_id",
          "idempotency_key",
          "plan_id",
          "plan_hash",
          "account_id",
          "instrument_id",
          "termination_event_id",
          "termination_event_hash",
          "termination_price_record_id",
          "record_series_id",
          "record_version",
          "record_hash",
          "game_day",
          "collection_end_game_day",
          "sample_window_hash",
          "record_state_generation",
          "settlement_game_day",
          "state_generation",
          "market_evidence_hash",
          "notional_budget_minor_units",
          "remaining_daily_notional_minor_units",
          "fee_policy_hash",
          "fee_policy_version",
          "settlement_fee_rate_ppm",
          "fixed_fee_minor_units",
          "explicit_haircut_minor_units",
          "settlement_mode",
          "budget_policy_version",
          "budget_policy_hash",
          "liquidity_policy_version",
          "liquidity_policy_hash",
          "expires_at_tick",
          "status",
          "reason_code",
          "quote_hash");

  private static final Set<String> TERMINATION_SETTLEMENT_COMMAND_FIELDS =
      keys(
          "idempotency_key",
          "account_id",
          "company_id",
          "instrument_id",
          "plan_id",
          "quote_id",
          "quote_hash",
          "expected_company_state_hash",
          "expected_market_evidence_hash",
          "expected_generation_id",
          "settlement_game_day",
          "state_generation",
          "command_hash");

  private static final Set<String> TERMINATION_SETTLEMENT_WIRE_RESULT_FIELDS =
      keys("status", "batch_id", "cashflow_id", "queue_id", "reason_code", "recovery_evidence");

  private static final Set<String> TERMINATION_EXECUTION_QUEUE_FIELDS =
      keys(
          "queue_id",
          "plan_id",
          "account_id",
          "price_record_id",
          "last_quote_state_generation",
          "last_committed_state_generation",
          "pre_settlement_remaining_units",
          "settled_quantity_units",
          "remaining_quantity_units",
          "next_batch_sequence",
          "last_committed_batch_sequence",
          "last_quote_id",
          "status",
          "queue_hash");

  private static final Set<String> TERMINATION_EXECUTION_BATCH_FIELDS =
      keys(
          "batch_id",
          "plan_id",
          "quote_id",
          "quote_hash",
          "account_id",
          "batch_sequence",
          "settlement_game_day",
          "state_generation",
          "market_evidence_hash",
          "termination_batch_identity_hash",
          "batch_quantity_units",
          "batch_notional_minor_units",
          "reference_price_raw",
          "cashflow_version",
          "cashflow_payload_hash",
          "settlement_cashflow_id",
          "ledger_transaction_id",
          "idempotency_key",
          "status",
          "batch_hash");

  private static final Set<String> TERMINATION_SETTLEMENT_CASHFLOW_FIELDS =
      keys(
          "cashflow_id",
          "idempotency_key",
          "plan_id",
          "quote_id",
          "account_id",
          "termination_price_record_id",
          "plan_hash",
          "quote_hash",
          "termination_batch_identity_hash",
          "batch_sequence",
          "cashflow_version",
          "settlement_game_day",
          "state_generation",
          "settled_quantity_units",
          "reference_price_raw",
          "gross_notional_minor_units",
          "explicit_haircut_minor_units",
          "gross_cashflow_minor_units",
          "carrying_amount_minor_units",
          "termination_fee_minor_units",
          "cash_decrease_minor_units",
          "debt_increase_minor_units",
          "before_position_version",
          "before_position_hash",
          "after_position_version",
          "after_position_hash",
          "ledger_transaction",
          "cashflow_payload_hash");

  private static final Set<String> TERMINATION_EVENT_SNAPSHOT_FIELDS =
      keys("schema_version", "canonical_encoding_version", "events", "state_hash");

  private static final Set<String> TERMINATION_STORE_SNAPSHOT_FIELDS =
      keys(
          "schema_version",
          "canonical_encoding_version",
          "quotes",
          "price_records",
          "plans",
          "queues",
          "batches",
          "cashflows",
          "settlement_entries",
          "state_hash");

  private static final Set<String> TERMINATION_SETTLEMENT_ENTRY_FIELDS = keys("command", "result");

  private static final Set<String> TERMINATION_STATE_RESULT_FIELDS =
      keys(
          "schemaVersion", "terminationEvents", "terminationStore", "companyDayStateHash", "query");

  private static final Set<String> TERMINATION_EVENT_STATE_FIELDS =
      keys("status", "stateHash", "count", "snapshotJson");

  private static final Set<String> TERMINATION_STORE_STATE_FIELDS =
      keys("status", "stateHash", "counts", "snapshotJson", "ledgerTransactions");

  private static final Set<String> TERMINATION_STORE_COUNT_FIELDS =
      keys(
          "priceRecords", "plans", "settlementEntries", "queues", "batches", "cashflows", "quotes");

  private static final Set<String> TERMINATION_STATE_QUERY_ALLOWED_FIELDS =
      keys(
          "event",
          "priceRecordJson",
          "planJson",
          "quoteJson",
          "settlement",
          "queueJson",
          "batchJson",
          "cashflowJson",
          "ledgerTransactions");

  private static final Set<String> TERMINATION_SETTLEMENT_QUERY_FIELDS =
      keys("found", "commandJson", "resultJson");

  private static final Set<String> LEDGER_COMMIT_RESULT_FIELDS =
      keys("transactionId", "replayed", "cashMinorUnits");

  /** Rust ABI typed 账本交易的闭合字段集；金额为 minor units、数量为 units，可选字段必须显式为 null。 */
  private static final Set<String> LEDGER_TRANSACTION_WIRE_FIELDS =
      keys(
          "transactionId",
          "accountId",
          "idempotencyKey",
          "tick",
          "kind",
          "status",
          "sourceEventId",
          "sourceBusinessKey",
          "terminationBatchIdentityHash",
          "settlementCashflowVersion",
          "postings");

  /** Rust ABI typed 账本分录的闭合字段集；借贷金额为 minor units、数量为 units，任一未知或缺失字段都拒绝。 */
  private static final Set<String> LEDGER_POSTING_WIRE_FIELDS =
      keys(
          "accountCode",
          "debitMinorUnits",
          "creditMinorUnits",
          "instrumentId",
          "quantityUnits",
          "terminationBatchIdentityHash",
          "settlementCashflowVersion",
          "memoKey");

  private static final Set<String> TERMINATION_SETTLEMENT_RESULT_FIELDS =
      keys(
          "transactionId",
          "auditBatchIdentityHash",
          "ledgerTransaction",
          "replayed",
          "settledQuantityUnits",
          "referencePriceRaw",
          "grossNotionalMinorUnits",
          "explicitHaircutMinorUnits",
          "grossCashflowMinorUnits",
          "carryingAmountMinorUnits",
          "terminationFeeMinorUnits",
          "netCashflowMinorUnits",
          "cashIncreaseMinorUnits",
          "cashDecreaseMinorUnits",
          "debtIncreaseMinorUnits",
          "realizedPnlMinorUnits",
          "beforePositionVersion",
          "beforePositionHash",
          "afterPositionVersion",
          "afterPositionHash");

  private static final Set<String> MARGIN_CAPACITY_RESULT_FIELDS =
      keys("accountId", "status", "entry", "totalHeldMinorUnits", "journalStateHash");

  private static final Set<String> MARGIN_CAPACITY_ENTRY_FIELDS =
      keys(
          "reservationId",
          "orderId",
          "instrumentId",
          "amountMinorUnits",
          "accountLedgerVersion",
          "createdTick",
          "status",
          "consumedAmountMinorUnits",
          "releasedAmountMinorUnits",
          "settlementTick",
          "version",
          "reserveCommandId",
          "settleCommandId");

  private static final Set<String> BORROW_POOL_READ_RESULT_FIELDS = keys("pools");

  private static final Set<String> BORROW_POOL_VIEW_FIELDS =
      keys(
          "poolId",
          "instrumentId",
          "dailyFeeRateBps",
          "totalSupplyUnits",
          "unencumberedQuantityUnits",
          "reservedQuantityUnits",
          "borrowedQuantityUnits",
          "reservationCount",
          "releasedRequestCount",
          "committedRequestCount",
          "visibleContractCount",
          "releaseRecordCount",
          "poolStateHash",
          "contracts");

  private static final Set<String> BORROW_CONTRACT_VIEW_FIELDS =
      keys(
          "borrowId",
          "accountId",
          "instrumentId",
          "lenderPoolId",
          "originalQuantityUnits",
          "remainingQuantityUnits",
          "dailyFeeRateBps",
          "openedTick",
          "recallEligibleTick",
          "status",
          "recallTick",
          "buyInDeadlineTick",
          "buyInTick",
          "buyInEvidenceHash",
          "totalAccruedFeeMinorUnits",
          "lastAccrualDay",
          "lastCloseTick",
          "accrualCount",
          "closeRecordCount");

  private static final Set<String> BORROW_FEE_ACCRUAL_RESULT_FIELDS =
      keys(
          "accountId",
          "borrowId",
          "gameDay",
          "quantityUnits",
          "riskMarkRaw",
          "dailyFeeRateBps",
          "feeMinorUnits",
          "totalAccruedFeeMinorUnits");

  private static final Set<String> DEBT_REPAYMENT_RESULT_FIELDS =
      keys("transactionId", "amountMinorUnits", "outstandingDebtMinorUnits", "cashFreeMinorUnits");

  private static final Set<String> PRODUCT_CATALOG_FIELDS =
      keys(
          "schemaVersion",
          "jsonSchemaVersion",
          "policy",
          "venue",
          "commodities",
          "indices",
          "stateHash");

  private static final Set<String> COMMODITY_CONTRACT_POLICY_SNAPSHOT_FIELDS =
      keys(
          "policy_id",
          "cycle_game_days",
          "settlement_window_game_days",
          "multiplier_units",
          "margin_policy_id",
          "policy_hash");

  private static final Set<String> COMMODITY_MARGIN_POLICY_SNAPSHOT_FIELDS =
      keys("policy_id", "initial_margin_ppm", "maintenance_margin_ppm", "policy_hash");

  private static final Set<String> COMMODITY_CONTRACT_BOOK_SNAPSHOT_FIELDS =
      keys(
          "schema_version",
          "canonical_encoding_version",
          "positions",
          "intents",
          "receipts",
          "marks",
          "expiries",
          "next_open_sequence",
          "current_game_day",
          "state_hash");

  private static final List<String> PRODUCT_CATALOG_FIELD_ORDER =
      Arrays.asList(
          "schemaVersion",
          "jsonSchemaVersion",
          "policy",
          "venue",
          "commodities",
          "indices",
          "stateHash");

  private static final List<String> PRODUCT_POLICY_FIELD_ORDER =
      Arrays.asList(
          "policyId",
          "minimumHistoryGameDays",
          "minimumActiveTradeDays",
          "minimumProductionMarkets",
          "minimumDemandMarkets",
          "minimumEconomicScale");

  private static final List<String> PRODUCT_VENUE_FIELD_ORDER =
      Arrays.asList("venueId", "jurisdictionId", "prohibitedCommodities", "policyHash");

  private static final List<String> PRODUCT_KEY_FIELD_ORDER =
      Arrays.asList("sourceModId", "commodityId");

  /** Rust serde_json 默认按字典序输出对象键；只用于原生响应视图校验。 */
  private static final List<String> RUST_PRODUCT_KEY_FIELD_ORDER =
      Arrays.asList("commodityId", "sourceModId");

  private static final List<String> PRODUCT_COMMODITY_FIELD_ORDER =
      Arrays.asList(
          "schemaVersion",
          "key",
          "state",
          "firstSeenGameDay",
          "lastEvaluatedGameDay",
          "activeTradeGameDays",
          "reasons");

  private static final List<String> PRODUCT_COMMODITY_FIELD_ORDER_V1 =
      Arrays.asList(
          "schemaVersion", "key", "state", "firstSeenGameDay", "lastEvaluatedGameDay", "reasons");

  private static final List<String> PRODUCT_INDEX_FIELD_ORDER =
      Arrays.asList(
          "schemaVersion", "indexId", "displayNameKey", "kind", "components", "definitionHash");

  private static final List<String> PRODUCT_INDEX_COMPONENT_FIELD_ORDER =
      Arrays.asList("instrumentId", "weightPpm");

  private static final List<String> PRODUCT_INDEX_INPUT_FIELD_ORDER =
      Arrays.asList("indexId", "displayNameKey", "kind", "components");

  private static final List<String> PRODUCT_CONTRACT_POLICY_FIELDS =
      Arrays.asList(
          "policyId",
          "cycleGameDays",
          "settlementWindowGameDays",
          "multiplierUnits",
          "marginPolicyId");

  private static final Set<String> PRODUCT_CONTRACT_RESULT_FIELDS =
      keys("catalogStateHash", "contracts");

  private static final Set<String> PRODUCT_COMMODITY_STATES =
      keys("DISCOVERED", "SAMPLE_ONLY", "CANDIDATE", "LISTED", "SUSPENDED", "DELISTED");

  private static final List<String> PRODUCT_COMMODITY_REASON_ORDER =
      Arrays.asList(
          "QUALIFIED",
          "UNSTABLE_IDENTITY",
          "NON_ECONOMIC",
          "META",
          "PERSONNEL",
          "STORY_ONLY_MARKET",
          "MISSING_POSITIVE_REFERENCE_PRICE",
          "MISSING_ECONOMIC_SAMPLE",
          "HISTORY_PENDING",
          "ACTIVE_TRADE_DAYS_PENDING",
          "PRODUCTION_COVERAGE_PENDING",
          "DEMAND_COVERAGE_PENDING",
          "ECONOMIC_SCALE_PENDING",
          "VENUE_PROHIBITED",
          "SOURCE_MISSING");

  private static final Set<String> PRODUCT_INDEX_KINDS =
      keys("COMPOSITE", "INDUSTRY", "FACTION_READ_ONLY");

  private static final Set<String> PRODUCT_CATALOG_INSTALL_RESULT_FIELDS =
      keys("catalogJson", "catalogStateHash", "changed");

  private static final Set<String> PRODUCT_CATALOG_READ_RESULT_FIELDS =
      keys("catalogJson", "catalogStateHash");

  private static final Set<String> DAY_CONSUMED_RESULT_FIELDS = keys("dayConsumed");

  private static final Set<String> DAY_CONSUMED_VALUE_FIELDS =
      keys("instrumentId", "consumedUnits");

  private static final Set<String> TRANSACTION_STATUS_RESULT_FIELDS =
      keys("accountId", "transactionId", "committed");

  private static final Set<String> PRODUCT_INDEX_REPLACEMENT_BODY_FIELDS = keys("indices");

  private static final List<String> PRODUCT_INDEX_REPLACEMENT_BODY_FIELD_ORDER =
      Arrays.asList("indices");

  private static final Set<String> PRODUCT_CATALOG_OBSERVATION_BODY_FIELDS =
      keys(
          "policy",
          "venue",
          "observations",
          "sourceMissingCommodityKeys",
          "sourceMissingAsOfGameDay");

  private static final List<String> PRODUCT_CATALOG_OBSERVATION_BODY_FIELD_ORDER =
      Arrays.asList(
          "policy",
          "venue",
          "observations",
          "sourceMissingCommodityKeys",
          "sourceMissingAsOfGameDay");

  private static final List<String> PRODUCT_VENUE_INPUT_FIELD_ORDER =
      Arrays.asList("venueId", "jurisdictionId", "prohibitedCommodities");

  private static final List<String> PRODUCT_CATALOG_OBSERVATION_FIELD_ORDER =
      Arrays.asList(
          "key",
          "asOfGameDay",
          "productionMarketCount",
          "demandMarketCount",
          "economicScale",
          "hasEconomicSample",
          "positiveReferencePrice",
          "stableIdentity",
          "nonEconomic",
          "meta",
          "personnel",
          "storyOnlyMarket");

  private static final Set<String> PRODUCT_QUOTE_OBSERVATION_BODY_FIELDS =
      keys("catalogStateHash", "observations");

  private static final List<String> PRODUCT_QUOTE_OBSERVATION_BODY_FIELD_ORDER =
      Arrays.asList("catalogStateHash", "observations");

  private static final List<String> PRODUCT_MARKET_QUOTE_FIELD_ORDER =
      Arrays.asList(
          "marketId",
          "key",
          "gameDay",
          "tick",
          "supplyPriceRaw",
          "demandPriceRaw",
          "supplyUnits",
          "demandUnits");

  private static final Set<String> PRODUCT_QUOTE_MUTATION_RESULT_FIELDS =
      keys("changedCount", "matchedCount", "quotes", "quoteJson", "quoteStateHash", "changed");

  private static final Set<String> PRODUCT_QUOTE_READ_RESULT_FIELDS =
      keys("quoteStateHash", "quotes", "history");

  private static final Set<String> PRODUCT_QUOTE_SNAPSHOT_RESULT_FIELDS =
      keys("quoteJson", "quoteStateHash");

  private static final Set<String> PRODUCT_INDEX_LEVELS_RESULT_FIELDS =
      keys("catalogStateHash", "gameDay", "indices");

  private static final List<String> PRODUCT_INDEX_LEVEL_VIEW_FIELD_ORDER =
      Arrays.asList(
          "definitionHash", "indexId", "kind", "levelRaw", "missingComponentIds", "status");

  private static final int MAX_OFFICIAL_CLOSE_WINDOW_DAYS = 64;
  private static final int MAX_OFFICIAL_CLOSE_TICKS_PER_DAY = 4_096;
  private static final int MAX_OFFICIAL_CLOSE_OBSERVATIONS = 1_048_576;
  private static final int MAX_OFFICIAL_CLOSE_SNAPSHOTS = 65_536;
  private static final String OFFICIAL_CLOSE_POLICY_ID = "sxb-official-close-tick-median-v1";
  private static final long OFFICIAL_CLOSE_POLICY_VERSION = 1L;
  private static final List<String> OFFICIAL_CLOSE_HISTORY_RESULT_FIELD_ORDER =
      Arrays.asList(
          "policyId",
          "policyVersion",
          "instrumentId",
          "throughGameDay",
          "targetWindowDays",
          "availability",
          "availableCount",
          "snapshots");
  private static final Set<String> OFFICIAL_CLOSE_HISTORY_RESULT_FIELDS =
      new java.util.LinkedHashSet<String>(OFFICIAL_CLOSE_HISTORY_RESULT_FIELD_ORDER);
  private static final List<String> OFFICIAL_CLOSE_SNAPSHOT_FIELD_ORDER =
      Arrays.asList(
          "snapshotId",
          "gameDay",
          "officialCloseRaw",
          "rawObservationCount",
          "eligibleObservationCount",
          "sourceStateVersion",
          "capturedTick",
          "sourceHash");

  private static final List<String> COMMODITY_QUOTE_VIEW_FIELD_ORDER =
      Arrays.asList(
          "askRaw",
          "bidRaw",
          "commodityKey",
          "demandUnits",
          "gameDay",
          "marketCount",
          "midRaw",
          "sourceHash",
          "supplyUnits",
          "tick");

  private static final List<String> COMMODITY_DAILY_BAR_VIEW_FIELD_ORDER =
      Arrays.asList(
          "closeRaw",
          "firstTick",
          "gameDay",
          "highRaw",
          "lastTick",
          "lowRaw",
          "observationCount",
          "openRaw");

  private static final int COMMODITY_ABI_SCHEMA_VERSION = 1;

  private static final Set<String> COMMODITY_CASH_CONTRACT_FIELDS =
      keys(
          "contractInstrumentId",
          "commodity",
          "lastTradeGameDay",
          "expiryGameDay",
          "multiplierUnits");

  private static final Set<String> COMMODITY_KEY_VIEW_FIELDS = keys("sourceModId", "commodityId");

  private static final Set<String> COMMODITY_TRADE_PREVIEW_FIELDS =
      keys(
          "schemaVersion",
          "kind",
          "accountId",
          "contract",
          "side",
          "quantityUnits",
          "priceRaw",
          "notionalMinorUnits",
          "feeMinorUnits",
          "marginDeltaMinorUnits",
          "realizedPnlMinorUnits",
          "cashDeltaMinorUnits",
          "availableCashMinorUnits",
          "requiredCashMinorUnits",
          "sufficientCash");

  private static final Set<String> COMMODITY_TRADE_RESULT_FIELDS =
      keys(
          "schemaVersion",
          "status",
          "kind",
          "accountId",
          "contract",
          "side",
          "quantityUnits",
          "priceRaw",
          "notionalMinorUnits",
          "feeMinorUnits",
          "marginDeltaMinorUnits",
          "realizedPnlMinorUnits",
          "cashDeltaMinorUnits");

  private static final Set<String> COMMODITY_MARK_RESULT_FIELDS =
      keys("schemaVersion", "status", "contractInstrumentIds");

  private static final Set<String> COMMODITY_EXPIRY_RESULT_FIELDS =
      keys("schemaVersion", "status", "settlements");

  private static final Set<String> COMMODITY_EXPIRY_SETTLEMENT_FIELDS =
      keys(
          "accountId",
          "contract",
          "gameDay",
          "longQuantityUnits",
          "shortQuantityUnits",
          "cashDeltaMinorUnits",
          "marginReleaseMinorUnits",
          "realizedPnlMinorUnits",
          "finalMark");

  private static final Set<String> COMMODITY_FINAL_MARK_FIELDS =
      keys("gameDay", "priceRaw", "certifiedAtTick");

  private static final Set<String> COMMODITY_BOOK_RESULT_FIELDS =
      keys("schemaVersion", "positionCount", "expiryCount", "positions", "expiries", "marks");

  private static final Set<String> COMMODITY_BOOK_POSITION_FIELDS =
      keys(
          "accountId",
          "contract",
          "side",
          "quantityUnits",
          "entryPriceRaw",
          "openedGameDay",
          "initialMarginMinorUnits",
          "maintenanceMarginMinorUnits",
          "lastMark");

  private static final Set<String> COMMODITY_BOOK_POSITION_MARK_FIELDS =
      keys("gameDay", "priceRaw", "unrealizedPnlMinorUnits");

  private static final Set<String> COMMODITY_BOOK_MARK_FIELDS =
      keys("contractInstrumentId", "gameDay", "priceRaw");

  private static final int MAX_COMMODITY_POSITIONS = 65_536;
  private static final int MAX_COMMODITY_EXPIRIES = 4_096;
  private static final int MAX_COMMODITY_MARKS = 4_096;

  private static final Set<String> FUND_COMMAND_BODY_FIELDS =
      keys(
          "kind",
          "runtimeJson",
          "runtimeId",
          "indexId",
          "moneyMarketPolicyId",
          "serviceTick",
          "serviceDay",
          "fundId",
          "cutoffTick",
          "publishedTick",
          "navRaw",
          "sourceKind",
          "sourceIndexId",
          "certifiedSnapshotId",
          "sourcePolicyId",
          "valuationId",
          "sourceTerminationId",
          "recordSeriesId",
          "recordVersion",
          "sourceVersion",
          "accountId",
          "clientRequestId",
          "amountMinorUnits",
          "units",
          "submittedTick",
          "orderId",
          "reasonCode",
          "currentTick",
          "ledgerTransactionId",
          "terminationId",
          "finalNavSnapshotId");

  private static final Set<String> FUND_RUNTIME_SNAPSHOT_RESULT_FIELDS =
      keys(
          "runtimeJson",
          "runtimeStateHash",
          "bookStateHash",
          "runtimeSchemaVersion",
          "serviceTick",
          "serviceDay");

  private static final Set<String> FUND_VIEW_RESULT_FIELDS =
      keys(
          "bookStateHash",
          "runtimeStateHash",
          "runtimeSchemaVersion",
          "serviceTick",
          "serviceDay",
          "navCursors",
          "definitions",
          "orders",
          "runtime");

  private static final Set<String> FUND_NAV_CURSOR_FIELDS =
      keys(
          "fundId",
          "lastCutoffTick",
          "lastPublishedTick",
          "lastSnapshotId",
          "lastSnapshotHash",
          "cursorHash");

  private static final Set<String> FUND_MUTATION_RESULT_FIELDS =
      keys(
          "bookStateHash",
          "runtimeStateHash",
          "runtimeSchemaVersion",
          "serviceTick",
          "serviceDay",
          "compositeIndexFund",
          "moneyMarketFund",
          "fundId",
          "navSnapshotId",
          "navRaw",
          "order",
          "previousTick",
          "currentTick",
          "waitingNav",
          "queued",
          "confirmed",
          "pendingSettlement",
          "settled",
          "cancelled",
          "rejected",
          "newlyConfirmed",
          "newlyPendingSettlement",
          "confirmedOrderIds",
          "carriedOrderIds",
          "rejectedOrderIds",
          "intentId",
          "intentHash",
          "orderId",
          "accountId",
          "cashDeltaMinorUnits",
          "unitDelta",
          "terminationId",
          "finalNavSnapshotId",
          "status",
          "mutationOutcome");

  private static final Set<String> DIVIDEND_RUNTIME_MUTATION_RESULT_FIELDS =
      keys("runtimeStateHash", "serviceDay");

  private static final Set<String> DIVIDEND_ACTION_MUTATION_RESULT_FIELDS =
      keys("actionId", "status", "outcome", "runtimeStateHash", "serviceDay");

  private static final Set<String> DIVIDEND_ADVANCE_RESULT_FIELDS =
      keys("previousDay", "currentDay", "newlyPayableActionIds", "runtimeStateHash", "serviceDay");

  private static final Set<String> DIVIDEND_FREEZE_RESULT_FIELDS =
      keys("receiptHash", "claimIds", "outcome", "claimCount", "runtimeStateHash", "serviceDay");

  private static final Set<String> DIVIDEND_MONTHLY_REPORT_RESULT_FIELDS =
      keys(
          "reportingDay",
          "period",
          "writeReport",
          "outcome",
          "policyVersion",
          "monthlyYieldPpm",
          "lines",
          "totalIncomeMinorUnits",
          "totalUpkeepMinorUnits",
          "netMinorUnits",
          "runtimeStateHash",
          "serviceDay");

  private static final Set<String> DIVIDEND_MONTHLY_REPORT_LINE_FIELDS =
      keys("instrumentId", "signedUnits", "cleanMarkRaw", "amountMinorUnits", "payable");

  private static final Set<String> DIVIDEND_BATCH_RESULT_FIELDS =
      keys("batchId", "batchHash", "actionId", "items", "runtimeStateHash", "serviceDay");

  private static final Set<String> DIVIDEND_SETTLEMENT_RESULT_FIELDS =
      keys("ledgerStatus", "claimId", "paymentAmountMinorUnits", "runtimeStateHash", "serviceDay");

  private static final Set<String> DIVIDEND_SNAPSHOT_RESULT_FIELDS =
      keys("runtimeJson", "runtimeStateHash", "serviceDay", "runtimeSchemaVersion");

  private static final Set<String> DIVIDEND_VIEW_RESULT_FIELDS =
      keys(
          "runtimeStateHash",
          "serviceDay",
          "actions",
          "claims",
          "paymentReceipts",
          "paymentItems",
          "activeScenario");

  private static final Set<String> DIVIDEND_ACTION_VIEW_FIELDS =
      keys(
          "actionId",
          "companyId",
          "instrumentId",
          "announceDay",
          "recordDay",
          "exDay",
          "payDay",
          "amountPerShareMinorUnits",
          "status",
          "actionHash");

  private static final Set<String> DIVIDEND_CLAIM_VIEW_FIELDS =
      keys(
          "claimId",
          "actionId",
          "accountId",
          "instrumentId",
          "quantityUnits",
          "direction",
          "amountMinorUnits",
          "recordDay",
          "claimHash");

  private static final Set<String> DIVIDEND_PAYMENT_RECEIPT_VIEW_FIELDS =
      keys(
          "claimId",
          "actionId",
          "ledgerTransactionId",
          "status",
          "previousCumulativePaidMinorUnits",
          "paymentAmountMinorUnits",
          "cumulativePaidMinorUnits",
          "remainingAmountMinorUnits",
          "observedDay",
          "receiptHash");

  private static final Set<String> DIVIDEND_PAYMENT_ITEM_VIEW_FIELDS =
      keys(
          "claimId",
          "actionId",
          "accountId",
          "instrumentId",
          "direction",
          "claimAmountMinorUnits",
          "cumulativePaidMinorUnits",
          "remainingAmountMinorUnits",
          "ledgerSource",
          "claimHash");

  private static final int MAX_DIVIDEND_ACTIONS = 4_096;
  private static final int MAX_DIVIDEND_CLAIMS = 100_000;
  private static final int MAX_DIVIDEND_RECEIPTS = 100_000;
  private static final int MAX_DIVIDEND_PAYMENT_ITEMS = 100_000;

  private static final DividendResponseParser<DividendRuntimeMutationV1> DIVIDEND_RUNTIME_PARSER =
      LiveRuntimeClientV1::parseDividendRuntimeMutation;
  private static final DividendResponseParser<DividendActionMutationV1> DIVIDEND_ACTION_PARSER =
      LiveRuntimeClientV1::parseDividendActionMutation;
  private static final DividendResponseParser<DividendAdvanceResultV1> DIVIDEND_ADVANCE_PARSER =
      LiveRuntimeClientV1::parseDividendAdvanceResult;
  private static final DividendResponseParser<DividendFreezeResultV1> DIVIDEND_FREEZE_PARSER =
      LiveRuntimeClientV1::parseDividendFreezeResult;
  private static final DividendResponseParser<MonthlyReportDividendClaimV1>
      DIVIDEND_MONTHLY_REPORT_PARSER = LiveRuntimeClientV1::parseMonthlyReportDividendClaim;
  private static final DividendResponseParser<DividendPaymentBatchV1> DIVIDEND_BATCH_PARSER =
      LiveRuntimeClientV1::parseDividendPaymentBatch;
  private static final DividendResponseParser<DividendPaymentSettlementV1>
      DIVIDEND_SETTLEMENT_PARSER = LiveRuntimeClientV1::parseDividendPaymentSettlement;

  private static final Set<String> SHORT_PREVIEW_FIELDS =
      keys(
          "orderId",
          "accountId",
          "instrumentId",
          "generationId",
          "dayId",
          "tick",
          "orderType",
          "requestedQuantityUnits",
          "limitPriceRaw",
          "referencePriceRaw",
          "expectedFillPriceRaw",
          "limitSatisfied",
          "grossProceedsMinorUnits",
          "estimatedOrderFeeMinorUnits",
          "borrowPoolId",
          "borrowPoolStateHash",
          "borrowDailyFeeRateBps",
          "estimatedDailyBorrowFeeMinorUnits",
          "availableBorrowUnits",
          "cashFreeMinorUnits",
          "estimatedInitialMarginMinorUnits",
          "estimatedMaintenanceMarginMinorUnits",
          "riskPolicyId",
          "riskPolicyHash",
          "riskStatus",
          "riskReasonCode",
          "canOpen",
          "reasonCode");

  /** 单一市场 owner 化后的执行快照必填字段；时钟、报价与消耗位于 marketStateJson。 */
  private static final Set<String> SNAPSHOT_FIELDS_MARKET_OWNER_REQUIRED =
      keys(
          "schema_version",
          "canonical_encoding_version",
          "generation_id",
          "max_active_orders",
          "reservation_policy",
          "account_ids",
          "ledger",
          "positions",
          "orders",
          "state_hash");

  /** 执行快照允许出现的可选 side-domain 字段。 */
  private static final Set<String> SNAPSHOT_FIELDS_MARKET_OWNER_ALLOWED =
      keys(
          "schema_version",
          "canonical_encoding_version",
          "generation_id",
          "max_active_orders",
          "reservation_policy",
          "account_ids",
          "ledger",
          "positions",
          "orders",
          "margin_capacity",
          "stock_borrow_pools",
          "short_position_books",
          "risk_confirmation_states",
          "circuit_breaker_states",
          "liquidation_plans",
          "commodity_contract_policy",
          "commodity_margin_policy",
          "commodity_contract_book",
          "commodity_contract_book_state_hash",
          "termination_receipts",
          "state_hash");

  /** 旧版统一 committed snapshot 七字段元数据。 */
  private static final Set<String> SNAPSHOT_METADATA_FIELDS_V1 =
      keys(
          "runtimeStateHash",
          "committedStateHash",
          "productCatalogJson",
          "productQuoteJson",
          "fundRuntimeJson",
          "dividendRuntimeJson",
          "companyLifecycleJson");

  /** 多域组合 committed snapshot 十三字段元数据。 */
  private static final Set<String> SNAPSHOT_METADATA_FIELDS_V2 =
      keys(
          "runtimeStateHash",
          "committedStateHash",
          "primaryInstrumentId",
          "bootstrapHash",
          "productCatalogJson",
          "productQuoteJson",
          "fundRuntimeJson",
          "dividendRuntimeJson",
          "companyDayJson",
          "companyLifecycleJson",
          "companyCatalogJson",
          "terminationEventsJson",
          "terminationStoreJson");

  /** 绑定单一市场会话 owner 的 committed snapshot 十五字段元数据。 */
  private static final Set<String> SNAPSHOT_METADATA_FIELDS_V3 =
      keys(
          "runtimeStateHash",
          "marketStateHash",
          "marketStateJson",
          "committedStateHash",
          "primaryInstrumentId",
          "bootstrapHash",
          "productCatalogJson",
          "productQuoteJson",
          "fundRuntimeJson",
          "dividendRuntimeJson",
          "companyDayJson",
          "companyLifecycleJson",
          "companyCatalogJson",
          "terminationEventsJson",
          "terminationStoreJson");

  /** 绑定冻结开局配置的 committed snapshot 十六字段元数据。 */
  private static final Set<String> SNAPSHOT_METADATA_FIELDS_V4 =
      keys(
          "runtimeStateHash",
          "marketStateHash",
          "marketStateJson",
          "committedStateHash",
          "primaryInstrumentId",
          "bootstrapHash",
          "productCatalogJson",
          "productQuoteJson",
          "fundRuntimeJson",
          "dividendRuntimeJson",
          "campaignStartConfigurationJson",
          "companyDayJson",
          "companyLifecycleJson",
          "companyCatalogJson",
          "terminationEventsJson",
          "terminationStoreJson");

  private static final Set<String> COMMITTED_SNAPSHOT_RESTORE_RESULT_FIELDS =
      keys(
          "snapshotKey",
          "buildId",
          "stateSchemaVersion",
          "envelopeSchemaVersion",
          "committedStateHash",
          "sequence",
          "stateLen",
          "compressedLen",
          "envelopeLen",
          "stateSha256",
          "compressedSha256");

  private static final Set<String> COMMITTED_SNAPSHOT_EXPORT_RESULT_FIELDS =
      keys(
          "singleKeySnapshot",
          "snapshotKey",
          "buildId",
          "stateSchemaVersion",
          "envelopeSchemaVersion",
          "committedStateHash",
          "sequence",
          "stateLen",
          "compressedLen",
          "envelopeLen",
          "stateSha256",
          "compressedSha256");

  private static final Set<String> MARKET_STATE_DOCUMENT_FIELDS =
      keys(
          "codecVersion",
          "clockJson",
          "impactPolicyJson",
          "ledgerTick",
          "receipts",
          "officialCloseHistoryJson",
          "stateHash");

  private static final Set<String> MARKET_STATE_DOCUMENT_FIELDS_V2 =
      keys(
          "codecVersion",
          "clockJson",
          "impactPolicyJson",
          "ledgerTick",
          "receipts",
          "officialCloseHistoryJson",
          "priceHistoryJson",
          "stateHash");

  private static final Set<String> BOOTSTRAP_HOST_RUNTIME_RESULT_FIELDS =
      keys(
          "bootstrapVersion",
          "primaryInstrumentId",
          "marketCount",
          "accountCount",
          "configurationHash",
          "compositionHash",
          "bootstrapHash");

  private static final Set<String> COMMITTED_HOST_VIEW_RESULT_FIELDS =
      keys("schemaVersion", "observation", "market", "account", "orders", "risk", "sideDomains");

  private static final Set<String> HOST_VIEW_REQUEST_FIELDS =
      keys("schemaVersion", "accountId", "expectedGeneration", "expectedSequence");

  private static final Set<String> HOST_VIEW_REQUEST_REQUIRED_FIELDS =
      keys("schemaVersion", "accountId");

  private static final Set<String> HOST_OBSERVATION_VIEW_FIELDS =
      keys(
          "sequence", "generation", "dayId", "tick", "ledgerTick", "stateHash", "runtimeStateHash");

  private static final Set<String> HOST_MARKET_VIEW_FIELDS =
      keys(
          "primaryInstrumentId",
          "dayId",
          "tick",
          "ledgerTick",
          "quotes",
          "tickConsumed",
          "dayConsumed");

  private static final Set<String> HOST_QUOTE_VIEW_FIELDS =
      keys(
          "schemaVersion",
          "canonicalEncodingVersion",
          "instrumentId",
          "tick",
          "dayId",
          "generationId",
          "cleanMarkRaw",
          "bidRaw",
          "askRaw",
          "spreadBps",
          "effectiveSpreadBps",
          "lotSizeUnits",
          "baseVolumeAtOpenUnits",
          "tickBudgetUnits",
          "dailyPlayerBudgetUnits",
          "dailyPlayerConsumedUnits",
          "permanentImpact",
          "temporaryImpactCapBps",
          "permanentImpactCapBps",
          "inventoryPressureBps",
          "inventoryPressureCapBps",
          "impactStateVersion",
          "impactStateHash",
          "liquidityPolicyVersion",
          "liquidityPolicyHash",
          "marketBaseSnapshotHash",
          "participantOpenInputId",
          "participantOpenInputHash",
          "participantLiquidityInputId",
          "participantLiquidityInputHash",
          "stateVersion",
          "snapshotHash");

  private static final Set<String> HOST_RISK_VIEW_FIELDS = keys("available", "view");

  private static final Set<String> HOST_SIDE_DOMAINS_FIELDS =
      keys(
          "productCatalog",
          "productQuotes",
          "fundRuntime",
          "dividendRuntime",
          "campaignStartConfiguration",
          "companyLifecycle",
          "companyDay",
          "industryDisruption",
          "terminationEvents",
          "terminationStore");

  private static final Set<String> HOST_SIDE_DOMAIN_FIELDS =
      keys("status", "stateHash", "snapshotJson", "itemCount", "reasonCode");

  private static final Set<String> COMPANY_DAY_RESULT_FIELDS =
      keys(
          "status",
          "reasonCode",
          "lifecycleStatus",
          "lifecycleReasonCode",
          "shutdownBaseline",
          "eventKeys",
          "snapshotJson",
          "snapshotStateHash",
          "lifecycleSnapshotJson",
          "lifecycleStateHash",
          "shutdownBaselineJson",
          "shutdownBaselineStateHash",
          "shutdownLastGameDay",
          "shutdownFacilityCount");

  private static final Set<String> COMPANY_LIFECYCLE_COMMAND_RESULT_FIELDS =
      keys("status", "reasonCode", "eventKeys", "snapshot", "snapshotStateHash", "candidateId");

  private static final Set<String> COMPANY_LIFECYCLE_SNAPSHOT_RESULT_FIELDS =
      keys("snapshot", "stateHash");

  private static final List<String> OFFICIAL_CLOSE_HISTORY_SNAPSHOT_FIELD_ORDER =
      Arrays.asList(
          "schemaVersion", "policyId", "policyVersion", "observations", "snapshots", "stateHash");
  private static final Set<String> OFFICIAL_CLOSE_HISTORY_SNAPSHOT_FIELDS =
      new java.util.LinkedHashSet<String>(OFFICIAL_CLOSE_HISTORY_SNAPSHOT_FIELD_ORDER);
  private static final Set<String> OFFICIAL_CLOSE_OBSERVATION_SNAPSHOT_FIELDS =
      keys(
          "instrumentId",
          "gameDay",
          "tick",
          "cleanMarkRaw",
          "quoteStateVersion",
          "quoteSnapshotHash");
  private static final Set<String> OFFICIAL_CLOSE_DAY_SNAPSHOT_FIELDS =
      keys(
          "snapshotId",
          "instrumentId",
          "gameDay",
          "closePhase",
          "rawObservationCount",
          "eligibleObservationCount",
          "weightRule",
          "medianRule",
          "officialCloseRaw",
          "policyId",
          "policyVersion",
          "sourceHash",
          "sourceStateVersion",
          "capturedTick",
          "selectedTicks");
  private static final Set<String> OFFICIAL_CLOSE_TICK_SNAPSHOT_FIELDS =
      keys("tick", "cleanMarkRaw", "quoteStateVersion", "quoteSnapshotHash");

  private static final Set<String> TERMINATION_RECEIPT_SNAPSHOT_FIELDS_V3 =
      keys(
          "idempotency_key",
          "account_id",
          "company_id",
          "instrument_id",
          "plan_id",
          "quote_id",
          "quote_hash",
          "expected_company_state_hash",
          "expected_market_evidence_hash",
          "expected_generation_id",
          "settlement_game_day",
          "state_generation",
          "reference_price_raw",
          "fee_rate_ppm",
          "fixed_fee_minor_units",
          "explicit_haircut_bps",
          "audit_batch_identity_hash",
          "terms_hash",
          "transaction_id",
          "ledger_transaction_json",
          "settled_quantity_units",
          "gross_notional_minor_units",
          "explicit_haircut_minor_units",
          "gross_cashflow_minor_units",
          "carrying_amount_minor_units",
          "termination_fee_minor_units",
          "net_cashflow_minor_units",
          "cash_increase_minor_units",
          "cash_decrease_minor_units",
          "debt_increase_minor_units",
          "realized_pnl_minor_units",
          "before_position_version",
          "before_position_hash",
          "after_position_version",
          "after_position_hash");

  private static final Transport NATIVE_TRANSPORT = new LiveRuntimeNativeTransportV1();

  private final long handleId;
  private final Thread ownerThread;
  private final Transport transport;
  private ObservationV1 observation;
  private volatile boolean closed;

  private LiveRuntimeClientV1(
      long handleId, Transport transport, ObservationV1 observation, Thread ownerThread) {
    if (handleId <= 0L) {
      throw new IllegalArgumentException("handleId must be positive");
    }
    this.handleId = handleId;
    this.transport = Objects.requireNonNull(transport, "transport");
    this.observation = Objects.requireNonNull(observation, "observation");
    this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
  }

  /**
   * 使用严格初始化配置创建一个 owner 线程客户端。
   *
   * @param configJson canonical 初始化对象
   * @return owner 线程客户端
   */
  public static LiveRuntimeClientV1 initialize(String configJson) {
    return initialize(configJson, NATIVE_TRANSPORT);
  }

  /**
   * 从 canonical 快照恢复一个 owner 线程客户端。
   *
   * @param snapshotJson canonical 快照
   * @return owner 线程客户端
   */
  public static LiveRuntimeClientV1 restore(String snapshotJson) {
    return restore(snapshotJson, NATIVE_TRANSPORT);
  }

  /**
   * 使用 ABI121 从 ABI120 导出的原始 SXB1 文本恢复新的 owner 线程客户端。
   *
   * @param singleKeySnapshot 未做 JSON 包装的 SXB1 快照文本
   * @return 已校验 RESTORED 元数据的新客户端
   */
  public static LiveRuntimeClientV1 restoreCommittedSnapshot(String singleKeySnapshot) {
    return restoreCommittedSnapshot(singleKeySnapshot, NATIVE_TRANSPORT);
  }

  static LiveRuntimeClientV1 restoreCommittedSnapshot(
      String singleKeySnapshot, Transport injectedTransport) {
    Objects.requireNonNull(singleKeySnapshot, "singleKeySnapshot");
    Objects.requireNonNull(injectedTransport, "injectedTransport");
    long decodedEnvelopeLen = validateSingleKeySnapshotText(singleKeySnapshot, "singleKeySnapshot");
    LiveRuntimeEnvelopeV1 response =
        invokeTransport(
            () -> injectedTransport.restoreCommittedSnapshot(0L, singleKeySnapshot),
            "restoreCommittedSnapshot");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.RESTORED);
    if (response.snapshotJson != null) {
      throw envelopeFailure("committed snapshot restore response must not carry snapshotJson");
    }
    validateCommittedSnapshotMetadata(
        requireResult(response),
        response.observation,
        COMMITTED_SNAPSHOT_RESTORE_RESULT_FIELDS,
        decodedEnvelopeLen,
        "committed snapshot restore result");
    return new LiveRuntimeClientV1(
        response.handleId.longValue(),
        injectedTransport,
        response.observation,
        Thread.currentThread());
  }

  /**
   * 以宿主原始输入创建一个 committed live handle，并验证 BOOTSTRAPPED 元数据。
   *
   * @param requestJson 严格 JSON 的宿主 bootstrap 请求
   * @return 已校验的 bootstrap 结果，含新 handle 身份与 observation
   */
  public static BootstrapHostRuntimeResultV1 bootstrapHostRuntime(String requestJson) {
    return bootstrapHostRuntime(requestJson, NATIVE_TRANSPORT);
  }

  static BootstrapHostRuntimeResultV1 bootstrapHostRuntime(
      String requestJson, Transport injectedTransport) {
    Objects.requireNonNull(injectedTransport, "injectedTransport");
    String request = requireStrictJsonObjectText(requestJson, "bootstrapHostRuntime request");
    HostEnvelopeV1 response =
        invokeHostTransport(
            () -> injectedTransport.bootstrapHostRuntime(request), "bootstrapHostRuntime");
    requireHostStatus(response, HostStatusV1.BOOTSTRAPPED);
    return parseBootstrapHostRuntimeResult(response);
  }

  /**
   * 以宿主原始输入创建可直接读取 committed view 的 owner 线程客户端。
   *
   * @param requestJson 严格 JSON 的宿主 bootstrap 请求
   * @return 绑定新 handle 的客户端
   */
  public static LiveRuntimeClientV1 bootstrapHostRuntimeClient(String requestJson) {
    return bootstrapHostRuntimeClient(requestJson, NATIVE_TRANSPORT);
  }

  static LiveRuntimeClientV1 bootstrapHostRuntimeClient(
      String requestJson, Transport injectedTransport) {
    Objects.requireNonNull(injectedTransport, "injectedTransport");
    BootstrapHostRuntimeResultV1 result = bootstrapHostRuntime(requestJson, injectedTransport);
    return new LiveRuntimeClientV1(
        result.handleId(), injectedTransport, result.observation(), Thread.currentThread());
  }

  /**
   * 用一个 committed 请求恢复核心和全部可选侧域，避免逐域安装产生多个 sequence。
   *
   * @param snapshotJson 核心 runtime canonical JSON
   * @param productCatalogJson 可选产品目录 canonical JSON
   * @param productQuoteJson 可选商品报价 canonical JSON
   * @param fundRuntimeJson 可选基金 runtime canonical JSON
   * @param dividendRuntimeJson 可选分红 runtime canonical JSON
   * @return owner 线程客户端
   */
  public static LiveRuntimeClientV1 restoreCommitted(
      String snapshotJson,
      String productCatalogJson,
      String productQuoteJson,
      String fundRuntimeJson,
      String dividendRuntimeJson) {
    return restoreCommitted(
        snapshotJson,
        productCatalogJson,
        productQuoteJson,
        fundRuntimeJson,
        dividendRuntimeJson,
        null,
        null);
  }

  /**
   * 在一次恢复事务中同时重建公司生命周期状态。
   *
   * @param snapshotJson 核心 runtime canonical JSON
   * @param productCatalogJson 可选产品目录 canonical JSON
   * @param productQuoteJson 可选商品报价 canonical JSON
   * @param fundRuntimeJson 可选基金 runtime canonical JSON
   * @param dividendRuntimeJson 可选分红 runtime canonical JSON
   * @param companyLifecycleJson 可选公司生命周期 canonical JSON
   * @param companyCatalogJson 可选公司目录 canonical JSON
   * @return owner 线程客户端
   */
  public static LiveRuntimeClientV1 restoreCommitted(
      String snapshotJson,
      String productCatalogJson,
      String productQuoteJson,
      String fundRuntimeJson,
      String dividendRuntimeJson,
      String companyLifecycleJson,
      String companyCatalogJson) {
    return restoreCommitted(
        snapshotJson,
        productCatalogJson,
        productQuoteJson,
        fundRuntimeJson,
        dividendRuntimeJson,
        companyLifecycleJson,
        companyCatalogJson,
        NATIVE_TRANSPORT);
  }

  static LiveRuntimeClientV1 initialize(String configJson, Transport injectedTransport) {
    Objects.requireNonNull(configJson, "configJson");
    LiveRuntimeEnvelopeV1 response =
        invokeTransport(() -> injectedTransport.initialize(configJson), "initialize");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.INITIALIZED);
    return new LiveRuntimeClientV1(
        response.handleId, injectedTransport, response.observation, Thread.currentThread());
  }

  static LiveRuntimeClientV1 restore(String snapshotJson, Transport injectedTransport) {
    Objects.requireNonNull(snapshotJson, "snapshotJson");
    LiveRuntimeEnvelopeV1 response =
        invokeTransport(() -> injectedTransport.restore(snapshotJson), "restore");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.RESTORED);
    return new LiveRuntimeClientV1(
        response.handleId, injectedTransport, response.observation, Thread.currentThread());
  }

  static LiveRuntimeClientV1 restoreCommitted(
      String snapshotJson,
      String productCatalogJson,
      String productQuoteJson,
      String fundRuntimeJson,
      String dividendRuntimeJson,
      Transport injectedTransport) {
    return restoreCommitted(
        snapshotJson,
        productCatalogJson,
        productQuoteJson,
        fundRuntimeJson,
        dividendRuntimeJson,
        null,
        null,
        injectedTransport);
  }

  static LiveRuntimeClientV1 restoreCommitted(
      String snapshotJson,
      String productCatalogJson,
      String productQuoteJson,
      String fundRuntimeJson,
      String dividendRuntimeJson,
      String companyLifecycleJson,
      String companyCatalogJson,
      Transport injectedTransport) {
    String request =
        committedRestoreRequest(
            snapshotJson,
            productCatalogJson,
            productQuoteJson,
            fundRuntimeJson,
            dividendRuntimeJson,
            companyLifecycleJson,
            companyCatalogJson);
    LiveRuntimeEnvelopeV1 response =
        invokeTransport(() -> injectedTransport.restore(request), "restoreCommitted");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.RESTORED);
    if (response.result != null || response.snapshotJson != null) {
      throw envelopeFailure("committed restore response payload is invalid");
    }
    return new LiveRuntimeClientV1(
        response.handleId, injectedTransport, response.observation, Thread.currentThread());
  }

  /**
   * 从已校验的 SnapshotResultV1 恢复完整 committed 状态，无损保留新十三字段元数据。
   *
   * @param snapshot 已校验的 snapshot 结果
   * @return 恢复后的 owner 线程客户端
   */
  public static LiveRuntimeClientV1 restoreCommitted(SnapshotResultV1 snapshot) {
    return restoreCommitted(snapshot, NATIVE_TRANSPORT);
  }

  static LiveRuntimeClientV1 restoreCommitted(
      SnapshotResultV1 snapshot, Transport injectedTransport) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(injectedTransport, "injectedTransport");
    String request = committedRestoreRequest(snapshot);
    LiveRuntimeEnvelopeV1 response =
        invokeTransport(() -> injectedTransport.restore(request), "restoreCommitted");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.RESTORED);
    if (response.result != null || response.snapshotJson != null) {
      throw envelopeFailure("committed restore response payload is invalid");
    }
    return new LiveRuntimeClientV1(
        response.handleId, injectedTransport, response.observation, Thread.currentThread());
  }

  /** 把原始 canonical JSON 对象嵌入单个恢复信封，绝不在 Java 重新序列化领域载荷。 */
  private static String committedRestoreRequest(
      String snapshotJson,
      String productCatalogJson,
      String productQuoteJson,
      String fundRuntimeJson,
      String dividendRuntimeJson,
      String companyLifecycleJson,
      String companyCatalogJson) {
    String snapshot = requireRawJsonObject(snapshotJson, "snapshotJson");
    if ((productQuoteJson != null || fundRuntimeJson != null) && productCatalogJson == null) {
      throw new IllegalArgumentException(
          "product quotes or fund runtime require a product catalog");
    }
    if (fundRuntimeJson != null && productQuoteJson == null) {
      throw new IllegalArgumentException("fund runtime requires product quotes");
    }
    if ((companyLifecycleJson == null) != (companyCatalogJson == null)) {
      throw new IllegalArgumentException(
          "company lifecycle snapshot and company catalog require each other");
    }
    StringBuilder request =
        new StringBuilder(256)
            .append("{\"committedSnapshotVersion\":1,\"runtimeSnapshotJson\":")
            .append(snapshot)
            .append(",\"productCatalogJson\":")
            .append(rawJsonOrNull(productCatalogJson, "productCatalogJson"))
            .append(",\"productQuoteJson\":")
            .append(rawJsonOrNull(productQuoteJson, "productQuoteJson"))
            .append(",\"fundRuntimeJson\":")
            .append(rawJsonOrNull(fundRuntimeJson, "fundRuntimeJson"))
            .append(",\"dividendRuntimeJson\":")
            .append(rawJsonOrNull(dividendRuntimeJson, "dividendRuntimeJson"));
    if (companyLifecycleJson != null) {
      request
          .append(",\"companyLifecycleJson\":")
          .append(jsonStringOrNull(companyLifecycleJson, "companyLifecycleJson"))
          .append(",\"companyCatalogJson\":")
          .append(jsonStringOrNull(companyCatalogJson, "companyCatalogJson"));
    }
    request.append('}');
    return request.toString();
  }

  /** 从已校验 snapshot 结果构造 committed restore 信封；旧元数据保留旧请求形状，带市场 owner 的元数据使用 v2。 */
  private static String committedRestoreRequest(SnapshotResultV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    String productCatalogJson = snapshot.productCatalogJson().orElse(null);
    String productQuoteJson = snapshot.productQuoteJson().orElse(null);
    String fundRuntimeJson = snapshot.fundRuntimeJson().orElse(null);
    String dividendRuntimeJson = snapshot.dividendRuntimeJson().orElse(null);
    String campaignStartConfigurationJson = snapshot.campaignStartConfigurationJson().orElse(null);
    if (!snapshot.hasExtendedMetadata()) {
      if (snapshot.companyLifecycleJson().isPresent()) {
        throw new IllegalArgumentException(
            "legacy snapshot company lifecycle requires a company catalog");
      }
      return committedRestoreRequest(
          snapshot.snapshotJson(),
          productCatalogJson,
          productQuoteJson,
          fundRuntimeJson,
          dividendRuntimeJson,
          null,
          null);
    }
    String companyDayJson = snapshot.companyDayJson().orElse(null);
    String companyLifecycleJson = snapshot.companyLifecycleJson().orElse(null);
    String companyCatalogJson = snapshot.companyCatalogJson().orElse(null);
    String terminationEventsJson = snapshot.terminationEventsJson().orElse(null);
    String terminationStoreJson = snapshot.terminationStoreJson().orElse(null);
    String marketStateJson = snapshot.marketStateJson().orElse(null);
    if ((productQuoteJson != null || fundRuntimeJson != null) && productCatalogJson == null) {
      throw new IllegalArgumentException(
          "product quotes or fund runtime require a product catalog");
    }
    if (fundRuntimeJson != null && productQuoteJson == null) {
      throw new IllegalArgumentException("fund runtime requires product quotes");
    }
    if ((companyDayJson == null) != (companyLifecycleJson == null)
        || (companyDayJson == null) != (companyCatalogJson == null)) {
      throw new IllegalArgumentException(
          "company day, company lifecycle and company catalog require each other");
    }
    if ((terminationEventsJson == null) != (terminationStoreJson == null)
        || (terminationEventsJson != null && companyDayJson == null)) {
      throw new IllegalArgumentException(
          "termination events and store require each other and company day");
    }
    StringBuilder request =
        new StringBuilder(1024)
            .append("{\"committedSnapshotVersion\":")
            .append(marketStateJson == null ? 1 : 2)
            .append(",\"runtimeSnapshotJson\":")
            .append(requireRawJsonObject(snapshot.snapshotJson(), "snapshotJson"));
    if (marketStateJson != null) {
      request
          .append(",\"marketStateJson\":")
          .append(jsonStringOrNull(marketStateJson, "marketStateJson"));
    }
    request
        .append(",\"primaryInstrumentId\":")
        .append(
            jsonStringOrNull(snapshot.primaryInstrumentId().orElse(null), "primaryInstrumentId"))
        .append(",\"bootstrapHash\":")
        .append(jsonStringOrNull(snapshot.bootstrapHash().orElse(null), "bootstrapHash"))
        .append(",\"committedStateHash\":")
        .append(jsonStringOrNull(snapshot.committedStateHash(), "committedStateHash"))
        .append(",\"productCatalogJson\":")
        .append(rawJsonOrNull(productCatalogJson, "productCatalogJson"))
        .append(",\"productQuoteJson\":")
        .append(rawJsonOrNull(productQuoteJson, "productQuoteJson"))
        .append(",\"fundRuntimeJson\":")
        .append(rawJsonOrNull(fundRuntimeJson, "fundRuntimeJson"))
        .append(",\"dividendRuntimeJson\":")
        .append(rawJsonOrNull(dividendRuntimeJson, "dividendRuntimeJson"))
        .append(",\"campaignStartConfigurationJson\":")
        .append(rawJsonOrNull(campaignStartConfigurationJson, "campaignStartConfigurationJson"))
        .append(",\"companyDayJson\":")
        .append(jsonStringOrNull(companyDayJson, "companyDayJson"))
        .append(",\"companyLifecycleJson\":")
        .append(jsonStringOrNull(companyLifecycleJson, "companyLifecycleJson"))
        .append(",\"companyCatalogJson\":")
        .append(jsonStringOrNull(companyCatalogJson, "companyCatalogJson"))
        .append(",\"terminationEventsJson\":")
        .append(jsonStringOrNull(terminationEventsJson, "terminationEventsJson"))
        .append(",\"terminationStoreJson\":")
        .append(jsonStringOrNull(terminationStoreJson, "terminationStoreJson"));
    request.append('}');
    return request.toString();
  }

  private static String jsonStringOrNull(String value, String label) {
    return value == null ? "null" : JsonWrite.write(requireText(value, label));
  }

  private static String rawJsonOrNull(String value, String label) {
    return value == null ? "null" : requireRawJsonObject(value, label);
  }

  private static String requireRawJsonObject(String value, String label) {
    String checked = requireText(value, label);
    if (checked.charAt(0) != '{'
        || checked.charAt(checked.length() - 1) != '}'
        || checked.indexOf('\n') >= 0
        || checked.indexOf('\r') >= 0) {
      throw new IllegalArgumentException(label + " must be one raw canonical JSON object");
    }
    return checked;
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

  /**
   * 在 owner 线程上调用 ABI125 钱包短事务，不在此层解释阶段载荷。
   *
   * @param requestJson 严格规范化阶段请求
   * @return 已通过 wire envelope 校验的响应
   */
  LiveRuntimeEnvelopeV1 invokeWalletShortTransaction(String requestJson) {
    requireOwnerThread();
    requireOpen();
    return invoke(
        () -> transport.walletShortTransaction(handleId, Objects.requireNonNull(requestJson)),
        "walletShortTransaction");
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
    return closed;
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
    String request = submissionRequest(command, expectedSequence);
    LiveRuntimeEnvelopeV1 response =
        invoke(() -> transport.previewOpenShort(handleId, request), "previewOpenShort");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.SHORT_PREVIEWED);
    StockShortPreviewV1 preview =
        parseShortPreview(requireResult(response), command, response.observation);
    requireUnchangedObservation(response.observation);
    observation = response.observation;
    return preview;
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
    String request = submissionRequest(command, expectedSequence);
    LiveRuntimeEnvelopeV1 response =
        invoke(() -> transport.submitOpenShort(handleId, request), "submitOpenShort");
    return parseAndApplyOrderResult(response, OrderOperation.SUBMIT, command, null);
  }

  private OrderPreviewResultV1 previewWithFinancing(
      OrderSubmissionCommandV1 command, long expectedSequence, OrderFinancing financing) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(command, "command");
    Objects.requireNonNull(financing, "financing");
    requireNonNegative(expectedSequence, "expectedSequence");
    String request = submissionRequest(command, expectedSequence);
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> {
              switch (financing) {
                case CASH:
                  return transport.preview(handleId, request);
                case MARGIN_LONG:
                  return transport.previewMarginLong(handleId, request);
                case CLOSE_SHORT:
                  return transport.previewCloseShort(handleId, request);
                default:
                  throw new IllegalStateException("unsupported preview financing");
              }
            },
            financing == OrderFinancing.CASH
                ? "preview"
                : financing == OrderFinancing.MARGIN_LONG
                    ? "previewMarginLong"
                    : "previewCloseShort");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.PREVIEWED);
    OrderPreviewResultV1 preview =
        parsePreview(
            requireResult(response),
            command,
            response.observation,
            financing == OrderFinancing.CASH
                ? ReservationKind.OPEN_CASH_BUY
                : financing == OrderFinancing.MARGIN_LONG
                    ? ReservationKind.OPEN_MARGIN_LONG
                    : ReservationKind.CLOSE_SHORT);
    requireUnchangedObservation(response.observation);
    observation = response.observation;
    return preview;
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
    String request = submissionRequest(command, expectedSequence);
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> {
              switch (financing) {
                case CASH:
                  return transport.submit(handleId, request);
                case MARGIN_LONG:
                  return transport.submitMarginLong(handleId, request);
                case CLOSE_SHORT:
                  return transport.submitCloseShort(handleId, request);
                default:
                  throw new IllegalStateException("unsupported submit financing");
              }
            },
            financing == OrderFinancing.CASH
                ? "submit"
                : financing == OrderFinancing.MARGIN_LONG
                    ? "submitMarginLong"
                    : "submitCloseShort");
    return parseAndApplyOrderResult(response, OrderOperation.SUBMIT, command, null);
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
    String request = cancellationRequest(command, expectedSequence);
    LiveRuntimeEnvelopeV1 response = invoke(() -> transport.cancel(handleId, request), "cancel");
    return parseAndApplyOrderResult(response, OrderOperation.CANCEL, null, command);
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.put("accountId", account);
    request.put("borrowId", borrow);
    request.put("recallTick", Long.valueOf(recallTick));
    request.put("buyInWindowTicks", Long.valueOf(buyInWindowTicks));
    LiveRuntimeEnvelopeV1 response =
        invoke(() -> transport.recallBorrow(handleId, JsonWrite.write(request)), "recallBorrow");
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.APPLIED
        && response.status != LiveRuntimeEnvelopeV1.StatusV1.REPLAYED) {
      throw unexpectedStatus(response, "recallBorrow");
    }
    Map<String, Object> result = requireResult(response);
    requireExactKeys(result, keys("recallTick", "buyInDeadlineTick"), "borrow recall result");
    long returnedRecallTick = requiredNonNegativeLong(result, "recallTick");
    long deadline = requiredNonNegativeLong(result, "buyInDeadlineTick");
    if (returnedRecallTick != recallTick || deadline < recallTick) {
      throw envelopeFailure("borrow recall result does not match its request");
    }
    requireMutationObservation(
        response.observation, response.status == LiveRuntimeEnvelopeV1.StatusV1.APPLIED, false);
    observation = response.observation;
    return new BorrowRecallResultV1(
        response.observation,
        response.status == LiveRuntimeEnvelopeV1.StatusV1.APPLIED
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.put("accountId", account);
    request.put("borrowId", borrow);
    request.put("evidenceHash", evidence);
    request.put("executionTick", Long.valueOf(executionTick));
    LiveRuntimeEnvelopeV1 response =
        invoke(() -> transport.executeBuyIn(handleId, JsonWrite.write(request)), "executeBuyIn");
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.APPLIED) {
      throw unexpectedStatus(response, "executeBuyIn");
    }
    Map<String, Object> result = requireResult(response);
    requireExactKeys(result, keys("transactionId"), "buy-in result");
    String transactionId = requiredText(result, "transactionId");
    requireMutationObservation(response.observation, true, false);
    observation = response.observation;
    return new BuyInResultV1(response.observation, transactionId);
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.put("accountId", account);
    request.put("borrowId", borrow);
    request.put("gameDay", Long.valueOf(gameDay));
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.accrueBorrowFee(handleId, JsonWrite.write(request)), "accrueBorrowFee");
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.APPLIED
        && response.status != LiveRuntimeEnvelopeV1.StatusV1.REPLAYED) {
      throw unexpectedStatus(response, "accrueBorrowFee");
    }
    Map<String, Object> result = requireResult(response);
    requireExactKeys(result, BORROW_FEE_ACCRUAL_RESULT_FIELDS, "borrow fee accrual result");
    String returnedAccount = requiredText(result, "accountId");
    String returnedBorrow = requiredText(result, "borrowId");
    long returnedDay = requiredNonNegativeLong(result, "gameDay");
    long quantityUnits = requiredPositiveLong(result, "quantityUnits");
    long riskMarkRaw = requiredPositiveLong(result, "riskMarkRaw");
    long dailyFeeRateBps = requiredNonNegativeLong(result, "dailyFeeRateBps");
    long feeMinorUnits = requiredNonNegativeLong(result, "feeMinorUnits");
    long totalAccruedFeeMinorUnits = requiredNonNegativeLong(result, "totalAccruedFeeMinorUnits");
    if (!returnedAccount.equals(account)
        || !returnedBorrow.equals(borrow)
        || returnedDay != gameDay
        || totalAccruedFeeMinorUnits < feeMinorUnits) {
      throw envelopeFailure("borrow fee accrual result does not match its request");
    }
    requireMutationObservation(
        response.observation, response.status == LiveRuntimeEnvelopeV1.StatusV1.APPLIED, false);
    observation = response.observation;
    return new BorrowFeeAccrualResultV1(
        response.observation,
        response.status == LiveRuntimeEnvelopeV1.StatusV1.APPLIED
            ? MutationStatusV1.APPLIED
            : MutationStatusV1.REPLAYED,
        returnedAccount,
        returnedBorrow,
        returnedDay,
        quantityUnits,
        riskMarkRaw,
        dailyFeeRateBps,
        feeMinorUnits,
        totalAccruedFeeMinorUnits);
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.put("accountId", account);
    request.put("amountMinorUnits", Long.valueOf(amount.minorUnits()));
    request.put("idempotencyKey", key);
    LiveRuntimeEnvelopeV1 response =
        invoke(() -> transport.repayDebt(handleId, JsonWrite.write(request)), "repayDebt");
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.APPLIED
        && response.status != LiveRuntimeEnvelopeV1.StatusV1.REPLAYED) {
      throw unexpectedStatus(response, "repayDebt");
    }
    Map<String, Object> result = requireResult(response);
    requireExactKeys(result, DEBT_REPAYMENT_RESULT_FIELDS, "debt repayment result");
    String transactionId = requiredText(result, "transactionId");
    long amountMinorUnits = requiredPositiveLong(result, "amountMinorUnits");
    long outstandingDebtMinorUnits = requiredNonNegativeLong(result, "outstandingDebtMinorUnits");
    long cashFreeMinorUnits = requiredNonNegativeLong(result, "cashFreeMinorUnits");
    if (amountMinorUnits != amount.minorUnits()) {
      throw envelopeFailure("debt repayment result amount differs");
    }
    requireMutationObservation(
        response.observation, response.status == LiveRuntimeEnvelopeV1.StatusV1.APPLIED, false);
    observation = response.observation;
    return new DebtRepaymentResultV1(
        response.observation,
        response.status == LiveRuntimeEnvelopeV1.StatusV1.APPLIED
            ? MutationStatusV1.APPLIED
            : MutationStatusV1.REPLAYED,
        transactionId,
        amount,
        Money.ofMinorUnits(outstandingDebtMinorUnits),
        Money.ofMinorUnits(cashFreeMinorUnits));
  }

  /**
   * 在显式 sequence fence 下安装或替换 canonical 产品目录。
   *
   * @param catalogJson 严格 canonical 产品目录 JSON
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 已安装或未变化的强类型结果
   */
  public ProductCatalogMutationResultV1 installProductCatalog(
      String catalogJson, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    ProductCatalogJson catalog = requireProductCatalogJson(catalogJson, "catalogJson");
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.put("catalogJson", catalog.source);
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.installProductCatalog(handleId, JsonWrite.write(request)),
            "installProductCatalog");
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.PRODUCT_CATALOG_INSTALLED
        && response.status != LiveRuntimeEnvelopeV1.StatusV1.UNCHANGED) {
      throw unexpectedStatus(response, "product catalog install");
    }
    Map<String, Object> result = requireResult(response);
    requireExactKeys(
        result, PRODUCT_CATALOG_INSTALL_RESULT_FIELDS, "product catalog install result");
    boolean changed = requiredBoolean(result, "changed");
    ProductCatalogJson returnedCatalog =
        requireProductCatalogJson(result.get("catalogJson"), "catalogJson");
    String catalogStateHash = requiredSha256(result, "catalogStateHash");
    if ((catalog.schemaVersion != 1 && !catalog.source.equals(returnedCatalog.source))
        || !returnedCatalog.stateHash.equals(catalogStateHash)
        || changed
            != (response.status == LiveRuntimeEnvelopeV1.StatusV1.PRODUCT_CATALOG_INSTALLED)) {
      throw envelopeFailure("product catalog install result is inconsistent");
    }
    requireCatalogMutationObservation(response.observation, changed, expectedSequence);
    observation = response.observation;
    return new ProductCatalogMutationResultV1(
        changed ? MutationStatusV1.APPLIED : MutationStatusV1.UNCHANGED,
        response.observation,
        returnedCatalog.source,
        catalogStateHash);
  }

  /**
   * 应用一组主线程 EconomyAPI 当前事实，并由 Rust 增量维护上市历史。
   *
   * @param observationBodyJson 严格对象，包含 policy、venue、observations 和来源消失键
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 已更新或未变化的强类型目录结果
   */
  public ProductCatalogMutationResultV1 observeProductCatalog(
      String observationBodyJson, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    Map<String, Object> body =
        strictObject(observationBodyJson, "product catalog observation body");
    requireExactKeys(
        body, PRODUCT_CATALOG_OBSERVATION_BODY_FIELDS, "product catalog observation body");
    requireOrderedFields(
        body, PRODUCT_CATALOG_OBSERVATION_BODY_FIELD_ORDER, "product catalog observation body");
    requireProductCatalogObservationBody(body);
    if (!JsonWrite.write(body).equals(observationBodyJson)) {
      throw formatFailure("product catalog observation body must use canonical JSON spelling");
    }

    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.putAll(body);
    try {
      LiveRuntimeEnvelopeV1 response =
          invoke(
              () -> transport.observeProductCatalog(handleId, JsonWrite.write(request)),
              "observeProductCatalog");
      return parseProductCatalogObservationResult(response, expectedSequence);
    } catch (RuntimeException failure) {
      try {
        resynchronizeObservationAfterUncertainMutation();
      } catch (RuntimeException resyncFailure) {
        failure.addSuppressed(resyncFailure);
      }
      throw failure;
    }
  }

  /**
   * 替换 canonical 产品目录中的全部指数定义，规范定义哈希由 Rust 重算。
   *
   * @param replacementBodyJson 只包含 indices 数组的严格 canonical 对象
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 已替换或未变化的强类型目录结果
   */
  public ProductCatalogMutationResultV1 replaceProductIndices(
      String replacementBodyJson, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    Map<String, Object> body = strictObject(replacementBodyJson, "product index replacement body");
    requireExactKeys(body, PRODUCT_INDEX_REPLACEMENT_BODY_FIELDS, "product index replacement body");
    requireOrderedFields(
        body, PRODUCT_INDEX_REPLACEMENT_BODY_FIELD_ORDER, "product index replacement body");
    requireProductIndexDefinitions(
        requiredObjectList(body, "indices", "product index replacement body indices"),
        "product index replacement body");
    if (!JsonWrite.write(body).equals(replacementBodyJson)) {
      throw formatFailure("product index replacement body must use canonical JSON spelling");
    }

    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.put("indices", body.get("indices"));
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.replaceProductIndices(handleId, JsonWrite.write(request)),
            "replaceProductIndices");
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.PRODUCT_INDICES_REPLACED
        && response.status != LiveRuntimeEnvelopeV1.StatusV1.UNCHANGED) {
      throw unexpectedStatus(response, "product index replacement");
    }
    Map<String, Object> result = requireResult(response);
    requireExactKeys(
        result, PRODUCT_CATALOG_INSTALL_RESULT_FIELDS, "product index replacement result");
    boolean changed = requiredBoolean(result, "changed");
    ProductCatalogJson returnedCatalog =
        requireProductCatalogJson(result.get("catalogJson"), "catalogJson");
    String catalogStateHash = requiredSha256(result, "catalogStateHash");
    if (!returnedCatalog.stateHash.equals(catalogStateHash)
        || changed
            != (response.status == LiveRuntimeEnvelopeV1.StatusV1.PRODUCT_INDICES_REPLACED)) {
      throw envelopeFailure("product index replacement result is inconsistent");
    }
    requireCatalogMutationObservation(response.observation, changed, expectedSequence);
    observation = response.observation;
    return new ProductCatalogMutationResultV1(
        changed ? MutationStatusV1.APPLIED : MutationStatusV1.UNCHANGED,
        response.observation,
        returnedCatalog.source,
        catalogStateHash);
  }

  /**
   * 读取当前商品主力合约派生视图，不推进 sequence。
   *
   * @param policyJson 严格 canonical 商品合约周期策略
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 产品目录存在时的强类型当前合约视图
   */
  public Optional<CurrentCommodityContractsViewV1> readCurrentCommodityContracts(
      String policyJson, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    Map<String, Object> policy = strictObject(policyJson, "commodity contract policy");
    requireExactKeys(
        policy,
        keys(
            "policyId",
            "cycleGameDays",
            "settlementWindowGameDays",
            "multiplierUnits",
            "marginPolicyId"),
        "commodity contract policy");
    requireOrderedFields(policy, PRODUCT_CONTRACT_POLICY_FIELDS, "commodity contract policy");
    requireCommodityContractPolicy(policy);
    if (!JsonWrite.write(policy).equals(policyJson)) {
      throw formatFailure("commodity contract policy must use canonical JSON spelling");
    }

    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.put("gameDay", Long.valueOf(observation.dayId));
    request.put("policy", policy);
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.readCurrentCommodityContracts(handleId, JsonWrite.write(request)),
            "readCurrentCommodityContracts");
    requireUnchangedObservation(response.observation);
    if (response.status == LiveRuntimeEnvelopeV1.StatusV1.NO_PRODUCT_CATALOG) {
      if (response.result != null || response.snapshotJson != null) {
        throw envelopeFailure("NO_PRODUCT_CATALOG must not carry a payload");
      }
      return Optional.empty();
    }
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.PRODUCT_CONTRACTS) {
      throw unexpectedStatus(response, "current commodity contracts");
    }
    Map<String, Object> result = requireResult(response);
    requireExactKeys(result, PRODUCT_CONTRACT_RESULT_FIELDS, "current commodity contract result");
    String catalogStateHash = requiredSha256(result, "catalogStateHash");
    List<CommodityContractViewV1> contracts =
        requireCurrentCommodityContracts(
            requiredObjectList(result, "contracts", "current commodity contracts"),
            "current commodity contracts");
    if (response.snapshotJson != null) {
      throw envelopeFailure("current commodity contracts must not carry a snapshot");
    }
    return Optional.of(
        new CurrentCommodityContractsViewV1(response.observation, catalogStateHash, contracts));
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
    Map<String, Object> request =
        commodityFenceRequest(market, requireText(accountId, "accountId"));
    request.put("action", "OPEN");
    request.put("side", "LONG");
    request.put("quantityUnits", Long.valueOf(requirePositive(quantityUnits, "quantityUnits")));
    request.put("commodityKey", commodityKey(sourceModId, commodityId));
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.previewCommodityOrder(handleId, JsonWrite.write(request)),
            "previewCommodityOpen");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.COMMODITY_ORDER_PREVIEWED);
    requireUnchangedObservation(response.observation);
    return parseCommodityTradePreview(requireResult(response), response.observation);
  }

  /** 预览商品 LONG FIFO 平仓，不修改 book、账本或 sequence。 */
  public CommodityTradePreviewV1 previewCommodityClose(
      String accountId,
      String contractInstrumentId,
      long quantityUnits,
      CommodityMarketReferenceV1 market) {
    Map<String, Object> request =
        commodityFenceRequest(market, requireText(accountId, "accountId"));
    request.put("action", "CLOSE");
    request.put("side", "LONG");
    request.put("quantityUnits", Long.valueOf(requirePositive(quantityUnits, "quantityUnits")));
    request.put(
        "contractInstrumentId",
        requireVisibleText(contractInstrumentId, "contractInstrumentId", 160));
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.previewCommodityOrder(handleId, JsonWrite.write(request)),
            "previewCommodityClose");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.COMMODITY_ORDER_PREVIEWED);
    requireUnchangedObservation(response.observation);
    return parseCommodityTradePreview(requireResult(response), response.observation);
  }

  /** 提交商品 LONG 全额现金开仓。 */
  public CommodityTradeResultV1 openCommodityPosition(
      String requestId,
      String accountId,
      String sourceModId,
      String commodityId,
      long quantityUnits,
      CommodityMarketReferenceV1 market) {
    Map<String, Object> request =
        commodityFenceRequest(market, requireText(accountId, "accountId"));
    request.put("requestId", requireVisibleText(requestId, "requestId", 128));
    request.put("commodityKey", commodityKey(sourceModId, commodityId));
    request.put("side", "LONG");
    request.put("quantityUnits", Long.valueOf(requirePositive(quantityUnits, "quantityUnits")));
    return invokeCommodityTradeMutation(
        market,
        request,
        LiveRuntimeEnvelopeV1.StatusV1.COMMODITY_POSITION_OPENED,
        "openCommodityPosition",
        false);
  }

  /** 提交商品 LONG FIFO 平仓。 */
  public CommodityTradeResultV1 closeCommodityPosition(
      String requestId,
      String accountId,
      String contractInstrumentId,
      long quantityUnits,
      CommodityMarketReferenceV1 market) {
    Map<String, Object> request =
        commodityFenceRequest(market, requireText(accountId, "accountId"));
    request.put("requestId", requireVisibleText(requestId, "requestId", 128));
    request.put(
        "contractInstrumentId",
        requireVisibleText(contractInstrumentId, "contractInstrumentId", 160));
    request.put("side", "LONG");
    request.put("quantityUnits", Long.valueOf(requirePositive(quantityUnits, "quantityUnits")));
    return invokeCommodityTradeMutation(
        market,
        request,
        LiveRuntimeEnvelopeV1.StatusV1.COMMODITY_POSITION_CLOSED,
        "closeCommodityPosition",
        true);
  }

  /** 使用 handle 当前认证报价标记一组已持有商品合约。 */
  public CommodityMarkResultV1 markCommodityContracts(
      List<String> contractInstrumentIds, CommodityMarketReferenceV1 market) {
    Objects.requireNonNull(contractInstrumentIds, "contractInstrumentIds");
    if (contractInstrumentIds.isEmpty() || contractInstrumentIds.size() > MAX_COMMODITY_MARKS) {
      throw new IllegalArgumentException("contractInstrumentIds count is invalid");
    }
    List<String> encodedIds = new ArrayList<String>(contractInstrumentIds.size());
    for (String contractInstrumentId : contractInstrumentIds) {
      encodedIds.add(requireVisibleText(contractInstrumentId, "contractInstrumentId", 160));
    }
    requireSortedUniqueText(encodedIds, "contractInstrumentIds", 160);
    Map<String, Object> request = commodityFenceRequest(market, null);
    request.put("contractInstrumentIds", encodedIds);
    try {
      LiveRuntimeEnvelopeV1 response =
          invoke(
              () -> transport.markCommodityContracts(handleId, JsonWrite.write(request)),
              "markCommodityContracts");
      CommodityMarkResultV1 result =
          parseCommodityMarkResult(response, market.observation().sequence());
      observation = response.observation;
      return result;
    } catch (RuntimeException failure) {
      resynchronizeCommodityMutation(failure);
      throw failure;
    }
  }

  /** 使用 handle 当前认证最终报价结算一个到期商品合约的全部账户。 */
  public CommodityExpiryResultV1 settleCommodityExpiry(
      String requestId, String contractInstrumentId, CommodityMarketReferenceV1 market) {
    Map<String, Object> request = commodityFenceRequest(market, null);
    request.put("requestId", requireVisibleText(requestId, "requestId", 128));
    request.put(
        "contractInstrumentId",
        requireVisibleText(contractInstrumentId, "contractInstrumentId", 160));
    try {
      LiveRuntimeEnvelopeV1 response =
          invoke(
              () -> transport.settleCommodityExpiry(handleId, JsonWrite.write(request)),
              "settleCommodityExpiry");
      CommodityExpiryResultV1 result =
          parseCommodityExpiryResult(response, market.observation().sequence());
      observation = response.observation;
      return result;
    } catch (RuntimeException failure) {
      resynchronizeCommodityMutation(failure);
      throw failure;
    }
  }

  /** 读取商品持仓、到期记录和公开 mark；不推进 sequence。 */
  public CommodityBookViewV1 readCommodityBook(
      String accountId, String contractInstrumentId, CommodityMarketReferenceV1 market) {
    Map<String, Object> request = commodityFenceRequest(market, null);
    if (accountId != null) {
      request.put("accountId", requireText(accountId, "accountId"));
    }
    if (contractInstrumentId != null) {
      request.put(
          "contractInstrumentId",
          requireVisibleText(contractInstrumentId, "contractInstrumentId", 160));
    }
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.readCommodityBook(handleId, JsonWrite.write(request)),
            "readCommodityBook");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.COMMODITY_BOOK);
    requireUnchangedObservation(response.observation);
    return parseCommodityBookView(requireResult(response), response.observation);
  }

  private CommodityTradeResultV1 invokeCommodityTradeMutation(
      CommodityMarketReferenceV1 market,
      Map<String, Object> request,
      LiveRuntimeEnvelopeV1.StatusV1 appliedStatus,
      String operation,
      boolean close) {
    try {
      LiveRuntimeEnvelopeV1 response =
          invoke(
              () ->
                  close
                      ? transport.closeCommodityPosition(handleId, JsonWrite.write(request))
                      : transport.openCommodityPosition(handleId, JsonWrite.write(request)),
              operation);
      CommodityTradeResultV1 result =
          parseCommodityTradeResult(response, market.observation().sequence(), appliedStatus);
      observation = response.observation;
      return result;
    } catch (RuntimeException failure) {
      resynchronizeCommodityMutation(failure);
      throw failure;
    }
  }

  /**
   * 应用一批公共 EconomyAPI 商品报价观测，并由 Rust 聚合 bid/ask/mid 与日线。
   *
   * @param observationBodyJson 只包含 catalogStateHash 和 observations 的严格 canonical 对象
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 已更新或未变化的强类型商品报价结果
   */
  public ProductQuoteMutationResultV1 observeProductQuotes(
      String observationBodyJson, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    Map<String, Object> body = strictObject(observationBodyJson, "product quote observation body");
    requireExactKeys(body, PRODUCT_QUOTE_OBSERVATION_BODY_FIELDS, "product quote observation body");
    requireOrderedFields(
        body, PRODUCT_QUOTE_OBSERVATION_BODY_FIELD_ORDER, "product quote observation body");
    requireProductQuoteObservationBody(body);
    if (!JsonWrite.write(body).equals(observationBodyJson)) {
      throw formatFailure("product quote observation body must use canonical JSON spelling");
    }
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.putAll(body);
    try {
      LiveRuntimeEnvelopeV1 response =
          invoke(
              () -> transport.observeProductQuotes(handleId, JsonWrite.write(request)),
              "observeProductQuotes");
      return parseProductQuoteMutationResult(response, expectedSequence, false);
    } catch (RuntimeException failure) {
      try {
        resynchronizeObservationAfterUncertainMutation();
      } catch (RuntimeException resyncFailure) {
        failure.addSuppressed(resyncFailure);
      }
      throw failure;
    }
  }

  /**
   * 从 HISTORY 安装严格 canonical 商品报价快照。
   *
   * @param quoteJson canonical 商品报价快照
   * @param catalogStateHash 快照绑定的当前产品目录哈希
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 已安装或未变化的强类型结果
   */
  public ProductQuoteMutationResultV1 installProductQuotes(
      String quoteJson, String catalogStateHash, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    String quote =
        requireBoundedCanonicalJson(
            quoteJson, "quoteJson", SectorBourseNativeBridge.MAX_PRODUCT_QUOTE_JSON_UTF8_BYTES);
    String catalogHash = requireSha256Text(catalogStateHash, "catalogStateHash");
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.put("catalogStateHash", catalogHash);
    request.put("quoteJson", quote);
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.installProductQuotes(handleId, JsonWrite.write(request)),
            "installProductQuotes");
    return parseProductQuoteMutationResult(response, expectedSequence, true);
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    if (sourceModId == null) {
      request.put("key", null);
    } else {
      Map<String, Object> key = new LinkedHashMap<String, Object>();
      key.put("sourceModId", requireText(sourceModId, "sourceModId"));
      key.put("commodityId", requireText(commodityId, "commodityId"));
      request.put("key", key);
    }
    request.put("historyDays", Integer.valueOf(historyDays));
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.readProductQuotes(handleId, JsonWrite.write(request)),
            "readProductQuotes");
    requireUnchangedObservation(response.observation);
    if (response.status == LiveRuntimeEnvelopeV1.StatusV1.NO_PRODUCT_QUOTES) {
      if (response.result != null || response.snapshotJson != null) {
        throw envelopeFailure("NO_PRODUCT_QUOTES must not carry a payload");
      }
      return Optional.empty();
    }
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.PRODUCT_QUOTES) {
      throw unexpectedStatus(response, "product quote read");
    }
    Map<String, Object> result = requireResult(response);
    requireExactKeys(result, PRODUCT_QUOTE_READ_RESULT_FIELDS, "product quote read result");
    String quoteStateHash = requiredSha256(result, "quoteStateHash");
    List<CommodityQuoteViewV1> quotes =
        requireCommodityQuotes(
            requiredObjectList(result, "quotes", "product quote read result quotes"),
            "product quote read result");
    List<CommodityDailyBarViewV1> history =
        requireCommodityDailyBars(
            requiredObjectList(result, "history", "product quote read result history"),
            "product quote read result");
    if (response.snapshotJson != null) {
      throw envelopeFailure("product quote read must not carry a snapshot");
    }
    return Optional.of(
        new ProductQuotesViewV1(response.observation, quoteStateHash, quotes, history));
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.readProductQuoteSnapshot(handleId, JsonWrite.write(request)),
            "readProductQuoteSnapshot");
    requireUnchangedObservation(response.observation);
    if (response.status == LiveRuntimeEnvelopeV1.StatusV1.NO_PRODUCT_QUOTES) {
      if (response.result != null || response.snapshotJson != null) {
        throw envelopeFailure("NO_PRODUCT_QUOTES must not carry a payload");
      }
      return Optional.empty();
    }
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.PRODUCT_QUOTE_SNAPSHOT) {
      throw unexpectedStatus(response, "product quote snapshot");
    }
    Map<String, Object> result = requireResult(response);
    requireExactKeys(result, PRODUCT_QUOTE_SNAPSHOT_RESULT_FIELDS, "product quote snapshot result");
    String quoteJson =
        requireBoundedCanonicalJson(
            result.get("quoteJson"),
            "quoteJson",
            SectorBourseNativeBridge.MAX_PRODUCT_QUOTE_JSON_UTF8_BYTES);
    String quoteStateHash = requiredSha256(result, "quoteStateHash");
    if (response.snapshotJson != null) {
      throw envelopeFailure("product quote snapshot result must not carry a runtime snapshot");
    }
    return Optional.of(
        new ProductQuoteSnapshotViewV1(response.observation, quoteJson, quoteStateHash));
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.readProductIndexLevels(handleId, JsonWrite.write(request)),
            "readProductIndexLevels");
    requireUnchangedObservation(response.observation);
    if (response.status == LiveRuntimeEnvelopeV1.StatusV1.NO_PRODUCT_CATALOG) {
      if (response.result != null || response.snapshotJson != null) {
        throw envelopeFailure("NO_PRODUCT_CATALOG must not carry a payload");
      }
      return Optional.empty();
    }
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.PRODUCT_INDEX_LEVELS) {
      throw unexpectedStatus(response, "product index levels");
    }
    Map<String, Object> result = requireResult(response);
    requireExactKeys(result, PRODUCT_INDEX_LEVELS_RESULT_FIELDS, "product index levels result");
    String catalogStateHash = requiredSha256(result, "catalogStateHash");
    long gameDay = requiredNonNegativeLong(result, "gameDay");
    List<ProductIndexLevelViewV1> indices =
        requireProductIndexLevels(
            requiredObjectList(result, "indices", "product index level result indices"),
            "product index level result");
    if (response.snapshotJson != null) {
      throw envelopeFailure("product index levels must not carry a runtime snapshot");
    }
    return Optional.of(
        new ProductIndexLevelsViewV1(response.observation, catalogStateHash, gameDay, indices));
  }

  /**
   * 读取指定标的最多 64 个最新已认证官方日收盘。
   *
   * @param instrumentId 稳定标的身份
   * @param throughGameDay 包含在内的截止游戏日
   * @param targetWindowDays 1 至 64 的窗口大小
   * @return 严格排序的认证历史
   */
  public OfficialCloseHistoryViewV1 readOfficialCloseHistory(
      String instrumentId, long throughGameDay, int targetWindowDays) {
    requireOwnerThread();
    requireOpen();
    String checkedInstrument = requireVisibleText(instrumentId, "instrumentId", 128);
    requireNonNegative(throughGameDay, "throughGameDay");
    if (targetWindowDays < 1 || targetWindowDays > MAX_OFFICIAL_CLOSE_WINDOW_DAYS) {
      throw new IllegalArgumentException(
          "targetWindowDays must be between 1 and " + MAX_OFFICIAL_CLOSE_WINDOW_DAYS);
    }
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(observation.sequence));
    request.put("instrumentId", checkedInstrument);
    request.put("throughGameDay", Long.valueOf(throughGameDay));
    request.put("targetWindowDays", Integer.valueOf(targetWindowDays));
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.readOfficialCloseHistory(handleId, JsonWrite.write(request)),
            "readOfficialCloseHistory");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.OFFICIAL_CLOSE_HISTORY);
    if (response.snapshotJson != null) {
      throw envelopeFailure("official close history must not carry a runtime snapshot");
    }
    requireUnchangedObservation(response.observation);
    return parseOfficialCloseHistory(
        requireResult(response),
        response.observation,
        checkedInstrument,
        throughGameDay,
        targetWindowDays);
  }

  /**
   * 读取各工具当前日消耗，不构造或解析 canonical snapshot。
   *
   * @return 工具身份到已提交日消耗单位的不可变映射
   */
  public Map<String, Long> dayConsumedByInstrument() {
    requireOwnerThread();
    requireOpen();
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(observation.sequence));
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.readDayConsumed(handleId, JsonWrite.write(request)), "readDayConsumed");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.DAY_CONSUMED);
    if (response.snapshotJson != null) {
      throw envelopeFailure("day-consumed read must not carry a runtime snapshot");
    }
    requireUnchangedObservation(response.observation);
    return parseDayConsumedProjection(requireResult(response));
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(observation.sequence));
    request.put("accountId", requiredAccountId);
    request.put("transactionId", requiredTransactionId);
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.hasCommittedTransaction(handleId, JsonWrite.write(request)),
            "hasCommittedTransaction");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.TRANSACTION_STATUS);
    if (response.snapshotJson != null) {
      throw envelopeFailure("transaction status must not carry a runtime snapshot");
    }
    requireUnchangedObservation(response.observation);
    Map<String, Object> result = requireResult(response);
    requireExactKeys(result, TRANSACTION_STATUS_RESULT_FIELDS, "transaction status result");
    if (!requiredAccountId.equals(requiredText(result, "accountId"))
        || !requiredTransactionId.equals(requiredText(result, "transactionId"))) {
      throw envelopeFailure("transaction status identity differs from the request");
    }
    return requiredBoolean(result, "committed");
  }

  private static OfficialCloseHistoryViewV1 parseOfficialCloseHistory(
      Map<String, Object> result,
      ObservationV1 observation,
      String expectedInstrumentId,
      long expectedThroughGameDay,
      int expectedTargetWindowDays) {
    requireExactKeys(result, OFFICIAL_CLOSE_HISTORY_RESULT_FIELDS, "official close history result");
    String policyId = requireText(requiredText(result, "policyId"), "official close policyId");
    if (!OFFICIAL_CLOSE_POLICY_ID.equals(policyId)) {
      throw formatFailure("official close policyId is unsupported");
    }
    long policyVersion = requiredNonNegativeLong(result, "policyVersion");
    if (policyVersion != OFFICIAL_CLOSE_POLICY_VERSION) {
      throw formatFailure("official close policyVersion is unsupported");
    }
    String instrumentId =
        requireVisibleIdentifier(result, "instrumentId", 128, "official close history");
    if (!expectedInstrumentId.equals(instrumentId)) {
      throw formatFailure("official close history instrument differs from the request");
    }
    long throughGameDay = requiredNonNegativeLong(result, "throughGameDay");
    if (throughGameDay != expectedThroughGameDay) {
      throw formatFailure("official close history cutoff differs from the request");
    }
    long targetWindowDays = requiredNonNegativeLong(result, "targetWindowDays");
    if (targetWindowDays != (long) expectedTargetWindowDays) {
      throw formatFailure("official close history window differs from the request");
    }
    String availability =
        requireText(requiredText(result, "availability"), "official close availability");
    if (!"CERTIFIED_SAMPLES".equals(availability) && !"NO_CERTIFIED_SAMPLES".equals(availability)) {
      throw formatFailure("official close availability is unsupported");
    }
    List<Map<String, Object>> encoded =
        requiredObjectList(result, "snapshots", "official close snapshots");
    if (encoded.size() > expectedTargetWindowDays) {
      throw formatFailure("official close history exceeds its window limit");
    }
    long availableCount = requiredNonNegativeLong(result, "availableCount");
    if (availableCount != (long) encoded.size()
        || (encoded.isEmpty() != "NO_CERTIFIED_SAMPLES".equals(availability))) {
      throw formatFailure("official close availability and count do not reconcile");
    }
    List<OfficialCloseSnapshotViewV1> snapshots =
        new ArrayList<OfficialCloseSnapshotViewV1>(encoded.size());
    long previousDay = -1L;
    for (Map<String, Object> value : encoded) {
      requireExactKeys(
          value,
          new java.util.HashSet<String>(OFFICIAL_CLOSE_SNAPSHOT_FIELD_ORDER),
          "official close snapshot");
      String snapshotId =
          requireVisibleIdentifier(value, "snapshotId", 160, "official close snapshot");
      long gameDay = requiredNonNegativeLong(value, "gameDay");
      if (gameDay <= previousDay || gameDay > throughGameDay) {
        throw formatFailure("official close snapshots are not strictly ordered within the cutoff");
      }
      previousDay = gameDay;
      Price officialClose = positivePrice(requiredPositiveLong(value, "officialCloseRaw"));
      long rawCount = requiredPositiveLong(value, "rawObservationCount");
      long eligibleCount = requiredPositiveLong(value, "eligibleObservationCount");
      if (rawCount != eligibleCount || eligibleCount > Integer.MAX_VALUE) {
        throw formatFailure("official close observation counts do not reconcile");
      }
      long capturedTick = requiredNonNegativeLong(value, "capturedTick");
      long sourceStateVersion = requiredNonNegativeLong(value, "sourceStateVersion");
      String sourceHash = requiredSha256(value, "sourceHash");
      snapshots.add(
          new OfficialCloseSnapshotViewV1(
              snapshotId,
              gameDay,
              officialClose,
              Math.toIntExact(eligibleCount),
              capturedTick,
              sourceStateVersion,
              sourceHash));
    }
    return new OfficialCloseHistoryViewV1(
        observation,
        instrumentId,
        throughGameDay,
        expectedTargetWindowDays,
        Collections.unmodifiableList(snapshots));
  }

  /**
   * 执行一条严格 canonical 的基金领域命令。
   *
   * @param commandBodyJson 不包含 generation/sequence 的 canonical 命令对象
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 基金命令结果
   */
  public FundCommandResultV1 executeFundCommand(String commandBodyJson, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    Map<String, Object> body = strictObject(commandBodyJson, "fund command body");
    requireAllowedKeys(body, FUND_COMMAND_BODY_FIELDS, "fund command body");
    if (!(body.get("kind") instanceof String)
        || body.containsKey("expectedGeneration")
        || body.containsKey("expectedSequence")
        || !JsonWrite.write(body).equals(commandBodyJson)) {
      throw formatFailure(
          "fund command body must be canonical and contain kind only as protocol data");
    }
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.putAll(body);
    try {
      LiveRuntimeEnvelopeV1 response =
          invoke(
              () -> transport.fundCommand(handleId, JsonWrite.write(request)),
              "executeFundCommand");
      if (response.status != LiveRuntimeEnvelopeV1.StatusV1.FUND_COMMAND_APPLIED
          && response.status != LiveRuntimeEnvelopeV1.StatusV1.FUND_RUNTIME_INSTALLED
          && response.status != LiveRuntimeEnvelopeV1.StatusV1.FUND_RUNTIME_INITIALIZED
          && response.status != LiveRuntimeEnvelopeV1.StatusV1.UNCHANGED) {
        throw unexpectedStatus(response, "fund command");
      }
      Map<String, Object> result = requireResult(response);
      requireAllowedKeys(result, FUND_MUTATION_RESULT_FIELDS, "fund command result");
      String bookStateHash = requiredSha256(result, "bookStateHash");
      String runtimeStateHash = requiredSha256(result, "runtimeStateHash");
      long runtimeSchemaVersion = requiredPositiveU32(result, "runtimeSchemaVersion");
      long serviceTick = requiredNonNegativeLong(result, "serviceTick");
      long serviceDay = requiredNonNegativeLong(result, "serviceDay");
      boolean changed = response.status != LiveRuntimeEnvelopeV1.StatusV1.UNCHANGED;
      requireCatalogMutationObservation(response.observation, changed, expectedSequence);
      observation = response.observation;
      return new FundCommandResultV1(
          changed ? MutationStatusV1.APPLIED : MutationStatusV1.UNCHANGED,
          response.observation,
          bookStateHash,
          runtimeStateHash,
          runtimeSchemaVersion,
          serviceTick,
          serviceDay,
          JsonWrite.write(result));
    } catch (RuntimeException failure) {
      try {
        resynchronizeObservationAfterUncertainMutation();
      } catch (RuntimeException resyncFailure) {
        failure.addSuppressed(resyncFailure);
      }
      throw failure;
    }
  }

  /**
   * 安装一个经过 Rust 校验的 canonical 基金 runtime 快照。
   *
   * @param runtimeJson canonical 基金 runtime 快照
   * @return runtime 安装结果
   */
  public FundCommandResultV1 installFundRuntimeSnapshot(String runtimeJson) {
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("kind", "INSTALL_RUNTIME_SNAPSHOT");
    body.put(
        "runtimeJson",
        requireBoundedCanonicalJson(
            runtimeJson, "runtimeJson", SectorBourseNativeBridge.MAX_FUND_RUNTIME_JSON_UTF8_BYTES));
    return executeFundBody(body);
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
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("kind", "INITIALIZE_STAGE5_RUNTIME");
    body.put("runtimeId", requireText(runtimeId, "runtimeId"));
    body.put("serviceTick", Long.valueOf(serviceTick));
    body.put("serviceDay", Long.valueOf(serviceDay));
    body.put("indexId", requireText(indexId, "indexId"));
    body.put("moneyMarketPolicyId", requireText(moneyMarketPolicyId, "moneyMarketPolicyId"));
    return executeFundBody(body);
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
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("kind", "ADVANCE_SERVICE_CLOCK");
    body.put("serviceTick", Long.valueOf(serviceTick));
    body.put("serviceDay", Long.valueOf(serviceDay));
    return executeFundBody(body);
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
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("kind", "PUBLISH_NAV");
    body.put("fundId", requireText(fundId, "fundId"));
    body.put("cutoffTick", Long.valueOf(cutoffTick));
    body.put("publishedTick", Long.valueOf(publishedTick));
    body.put("navRaw", Long.valueOf(navRaw));
    body.put("sourceKind", "COMPOSITE_INDEX_CLOSE");
    body.put("sourceIndexId", requireText(sourceIndexId, "sourceIndexId"));
    body.put("certifiedSnapshotId", requireText(certifiedSnapshotId, "certifiedSnapshotId"));
    body.put("sourceVersion", requireText(sourceVersion, "sourceVersion"));
    return executeFundBody(body);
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
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("kind", "PUBLISH_NAV");
    body.put("fundId", requireText(fundId, "fundId"));
    body.put("cutoffTick", Long.valueOf(cutoffTick));
    body.put("publishedTick", Long.valueOf(publishedTick));
    body.put("navRaw", Long.valueOf(navRaw));
    body.put("sourceKind", "MONEY_MARKET_VALUATION");
    body.put("sourcePolicyId", requireText(sourcePolicyId, "sourcePolicyId"));
    body.put("valuationId", requireText(valuationId, "valuationId"));
    body.put("sourceVersion", requireText(sourceVersion, "sourceVersion"));
    return executeFundBody(body);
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
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("kind", "SUBMIT_ORDER");
    body.put("accountId", requireText(accountId, "accountId"));
    body.put("fundId", requireText(fundId, "fundId"));
    body.put("clientRequestId", requireText(clientRequestId, "clientRequestId"));
    body.put("amountMinorUnits", Long.valueOf(amountMinorUnits));
    return executeFundBody(body);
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
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("kind", "SUBMIT_ORDER");
    body.put("accountId", requireText(accountId, "accountId"));
    body.put("fundId", requireText(fundId, "fundId"));
    body.put("clientRequestId", requireText(clientRequestId, "clientRequestId"));
    body.put("units", Long.valueOf(units));
    return executeFundBody(body);
  }

  /**
   * 取消尚未进入禁止取消状态的基金订单。
   *
   * @param orderId 订单身份
   * @param reasonCode 稳定原因码
   * @return 取消结果
   */
  public FundCommandResultV1 cancelFundOrder(String orderId, String reasonCode) {
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("kind", "CANCEL_ORDER");
    body.put("orderId", requireText(orderId, "orderId"));
    body.put("reasonCode", requireText(reasonCode, "reasonCode"));
    return executeFundBody(body);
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
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("kind", "CONFIRM_WINDOW");
    body.put("fundId", requireText(fundId, "fundId"));
    body.put("cutoffTick", Long.valueOf(cutoffTick));
    return executeFundBody(body);
  }

  /**
   * 准备基金订单的结算 intent；本方法不修改账本或钱包。
   *
   * @param orderId 已确认订单身份
   * @return 结算 intent
   */
  public FundCommandResultV1 prepareFundSettlement(String orderId) {
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("kind", "PREPARE_SETTLEMENT");
    body.put("orderId", requireText(orderId, "orderId"));
    return executeFundBody(body);
  }

  /**
   * 在外部账本已提交后回报基金结算完成。
   *
   * @param orderId 基金订单身份
   * @param ledgerTransactionId 已提交账本交易身份
   * @return 结算完成结果
   */
  public FundCommandResultV1 markFundOrderSettled(String orderId, String ledgerTransactionId) {
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("kind", "MARK_SETTLED");
    body.put("orderId", requireText(orderId, "orderId"));
    body.put("ledgerTransactionId", requireText(ledgerTransactionId, "ledgerTransactionId"));
    return executeFundBody(body);
  }

  /**
   * 开始基金终止等待流程。
   *
   * @param fundId 基金身份
   * @param terminationId 终止流程身份
   * @return 终止开始结果
   */
  public FundCommandResultV1 beginFundTermination(String fundId, String terminationId) {
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("kind", "BEGIN_TERMINATION");
    body.put("fundId", requireText(fundId, "fundId"));
    body.put("terminationId", requireText(terminationId, "terminationId"));
    return executeFundBody(body);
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
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("kind", "COMPLETE_TERMINATION");
    body.put("fundId", requireText(fundId, "fundId"));
    body.put("terminationId", requireText(terminationId, "terminationId"));
    body.put("finalNavSnapshotId", requireText(finalNavSnapshotId, "finalNavSnapshotId"));
    return executeFundBody(body);
  }

  private FundCommandResultV1 executeFundBody(Map<String, Object> body) {
    return executeFundCommand(JsonWrite.write(body), currentSequence());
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.readFundSnapshot(handleId, JsonWrite.write(request)),
            "readFundSnapshot");
    requireUnchangedObservation(response.observation);
    if (response.status == LiveRuntimeEnvelopeV1.StatusV1.NO_FUND_RUNTIME) {
      if (response.result != null || response.snapshotJson != null) {
        throw envelopeFailure("NO_FUND_RUNTIME must not carry a payload");
      }
      return Optional.empty();
    }
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.FUND_RUNTIME_SNAPSHOT) {
      throw unexpectedStatus(response, "fund snapshot");
    }
    Map<String, Object> result = requireResult(response);
    if (response.snapshotJson != null) {
      throw envelopeFailure("fund snapshot must not carry a runtime snapshot");
    }
    requireExactKeys(result, FUND_RUNTIME_SNAPSHOT_RESULT_FIELDS, "fund runtime snapshot result");
    String runtimeJson =
        requireBoundedCanonicalJson(
            result.get("runtimeJson"),
            "runtimeJson",
            SectorBourseNativeBridge.MAX_FUND_RUNTIME_JSON_UTF8_BYTES);
    String runtimeStateHash = requiredSha256(result, "runtimeStateHash");
    String bookStateHash = requiredSha256(result, "bookStateHash");
    long runtimeSchemaVersion = requiredPositiveU32(result, "runtimeSchemaVersion");
    long serviceTick = requiredNonNegativeLong(result, "serviceTick");
    long serviceDay = requiredNonNegativeLong(result, "serviceDay");
    return Optional.of(
        new FundSnapshotViewV1(
            response.observation,
            runtimeJson,
            runtimeStateHash,
            bookStateHash,
            runtimeSchemaVersion,
            serviceTick,
            serviceDay));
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.put("orderId", orderId);
    LiveRuntimeEnvelopeV1 response =
        invoke(() -> transport.readFundView(handleId, JsonWrite.write(request)), "readFundView");
    requireUnchangedObservation(response.observation);
    if (response.status == LiveRuntimeEnvelopeV1.StatusV1.NO_FUND_RUNTIME) {
      if (response.result != null || response.snapshotJson != null) {
        throw envelopeFailure("NO_FUND_RUNTIME must not carry a payload");
      }
      return Optional.empty();
    }
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.FUND_VIEW) {
      throw unexpectedStatus(response, "fund view");
    }
    Map<String, Object> result = requireResult(response);
    requireExactKeys(result, FUND_VIEW_RESULT_FIELDS, "fund view result");
    String bookStateHash = requiredSha256(result, "bookStateHash");
    String runtimeStateHash = requiredSha256(result, "runtimeStateHash");
    long runtimeSchemaVersion = requiredPositiveU32(result, "runtimeSchemaVersion");
    long serviceTick = requiredNonNegativeLong(result, "serviceTick");
    long serviceDay = requiredNonNegativeLong(result, "serviceDay");
    List<Map<String, Object>> navCursors =
        requiredObjectList(result, "navCursors", "fund NAV cursors");
    requireFundNavCursors(navCursors);
    requiredObjectList(result, "definitions", "fund definitions");
    requiredObjectList(result, "orders", "fund orders");
    requiredObjectList(result, "runtime", "fund runtimes");
    if (response.snapshotJson != null) {
      throw envelopeFailure("fund view must not carry a runtime snapshot");
    }
    return Optional.of(
        new FundViewV1(
            response.observation,
            bookStateHash,
            runtimeStateHash,
            runtimeSchemaVersion,
            serviceTick,
            serviceDay,
            JsonWrite.write(result)));
  }

  /**
   * 安装经过 Rust 校验的 canonical 分红 runtime 快照。
   *
   * @param runtimeJson canonical 分红 runtime 快照
   * @return runtime 安装结果
   */
  public DividendRuntimeMutationV1 installDividendRuntimeSnapshot(String runtimeJson) {
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("kind", "INSTALL_SNAPSHOT");
    body.put(
        "runtimeJson",
        requireBoundedCanonicalJson(
            runtimeJson,
            "runtimeJson",
            SectorBourseNativeBridge.MAX_DIVIDEND_RUNTIME_JSON_UTF8_BYTES));
    return executeDividendBody(body, currentSequence(), DIVIDEND_RUNTIME_PARSER);
  }

  /**
   * 初始化一个空分红 runtime。
   *
   * @param runtimeId 稳定 runtime 身份
   * @param serviceDay 可选初始服务日
   * @return runtime 初始化结果
   */
  public DividendRuntimeMutationV1 initializeDividendRuntime(String runtimeId, Long serviceDay) {
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("kind", "INITIALIZE_RUNTIME");
    body.put("runtimeId", requireText(runtimeId, "runtimeId"));
    if (serviceDay != null) {
      requireNonNegative(serviceDay.longValue(), "serviceDay");
      body.put("serviceDay", serviceDay);
    }
    return executeDividendBody(body, currentSequence(), DIVIDEND_RUNTIME_PARSER);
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
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("kind", "REGISTER_ACTION");
    body.put("actionId", requireText(actionId, "actionId"));
    body.put("companyId", requireText(companyId, "companyId"));
    body.put("instrumentId", requireText(instrumentId, "instrumentId"));
    body.put("announceDay", Long.valueOf(announceDay));
    body.put("recordDay", Long.valueOf(recordDay));
    body.put("exDay", Long.valueOf(exDay));
    body.put("payDay", Long.valueOf(payDay));
    body.put("amountPerShareMinorUnits", Long.valueOf(amountPerShareMinorUnits));
    return executeDividendBody(body, currentSequence(), DIVIDEND_ACTION_PARSER);
  }

  /**
   * 在记录日前取消分红公告。
   *
   * @param actionId 公告身份
   * @return 公告取消结果
   */
  public DividendActionMutationV1 cancelDividendAction(String actionId) {
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("kind", "CANCEL_ACTION");
    body.put("actionId", requireText(actionId, "actionId"));
    return executeDividendBody(body, currentSequence(), DIVIDEND_ACTION_PARSER);
  }

  /**
   * 推进分红服务日。
   *
   * @param serviceDay 新服务日
   * @return 服务日推进结果
   */
  public DividendAdvanceResultV1 advanceDividendServiceDay(long serviceDay) {
    requireNonNegative(serviceDay, "serviceDay");
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("kind", "ADVANCE_TO");
    body.put("serviceDay", Long.valueOf(serviceDay));
    return executeDividendBody(body, currentSequence(), DIVIDEND_ADVANCE_PARSER);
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
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("kind", "FREEZE_RECORD_DAY");
    body.put("actionId", requireText(actionId, "actionId"));
    body.put("recordDay", Long.valueOf(recordDay));
    body.put("positions", positions.toJsonMap());
    return executeDividendBody(body, currentSequence(), DIVIDEND_FREEZE_PARSER);
  }

  /**
   * 请 Rust 判定当前游戏日回调是否关闭月度周期，并在关闭时登记原版月报的唯一入账域。
   *
   * @param gameDay 非负宿主观察日
   * @param accountId 月报所属账户
   * @param signedUnitsByInstrument 按标的净持仓
   * @param cleanMarksByInstrument 按标的已提交洁净价
   * @return Rust 已计算的周期与投影
   */
  public MonthlyReportDividendClaimV1 claimMonthlyReportDividendIncome(
      long gameDay,
      String accountId,
      Map<String, Long> signedUnitsByInstrument,
      Map<String, Price> cleanMarksByInstrument) {
    requireNonNegative(gameDay, "gameDay");
    String checkedAccountId = requireText(accountId, "accountId");
    Objects.requireNonNull(signedUnitsByInstrument, "signedUnitsByInstrument");
    Objects.requireNonNull(cleanMarksByInstrument, "cleanMarksByInstrument");
    List<Object> signedUnits = new ArrayList<Object>();
    for (Map.Entry<String, Long> entry :
        new TreeMap<String, Long>(signedUnitsByInstrument).entrySet()) {
      Map<String, Object> item = new LinkedHashMap<String, Object>();
      item.put(
          "instrumentId",
          requireVisibleIdentifierValue(
              entry.getKey(), "instrumentId", 128, "monthly report positions"));
      item.put("signedUnits", Objects.requireNonNull(entry.getValue(), "signedUnits"));
      signedUnits.add(item);
    }
    List<Object> cleanMarks = new ArrayList<Object>();
    for (Map.Entry<String, Price> entry :
        new TreeMap<String, Price>(cleanMarksByInstrument).entrySet()) {
      Price price = Objects.requireNonNull(entry.getValue(), "cleanMark");
      Map<String, Object> item = new LinkedHashMap<String, Object>();
      item.put(
          "instrumentId",
          requireVisibleIdentifierValue(
              entry.getKey(), "instrumentId", 128, "monthly report clean marks"));
      item.put("priceRaw", Long.valueOf(price.raw()));
      cleanMarks.add(item);
    }
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("kind", "CLAIM_MONTHLY_REPORT_INCOME");
    body.put("gameDay", Long.valueOf(gameDay));
    body.put("accountId", checkedAccountId);
    body.put("signedUnits", signedUnits);
    body.put("cleanMarks", cleanMarks);
    return executeDividendBody(body, currentSequence(), DIVIDEND_MONTHLY_REPORT_PARSER);
  }

  /**
   * 读取当前公告的支付批次；不提交账本。
   *
   * @param actionId 公告身份
   * @return 支付批次结果
   */
  public DividendPaymentBatchV1 prepareDividendPaymentBatch(String actionId) {
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("kind", "PREPARE_PAYMENT_BATCH");
    body.put("actionId", requireText(actionId, "actionId"));
    return executeDividendBody(body, currentSequence(), DIVIDEND_BATCH_PARSER);
  }

  /**
   * 结算一个 claim。请求只携带 claimId，金额由 Rust 当前 payment item 决定。
   *
   * @param claimId claim 身份
   * @return 账本结算结果
   */
  public DividendPaymentSettlementV1 settleDividendPayment(String claimId) {
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("kind", "SETTLE_PAYMENT");
    body.put("claimId", requireText(claimId, "claimId"));
    return executeDividendBody(body, currentSequence(), DIVIDEND_SETTLEMENT_PARSER);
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.readDividendSnapshot(handleId, JsonWrite.write(request)),
            "readDividendSnapshot");
    requireUnchangedObservation(response.observation);
    if (response.status == LiveRuntimeEnvelopeV1.StatusV1.NO_DIVIDEND_RUNTIME) {
      if (response.result != null || response.snapshotJson != null) {
        throw envelopeFailure("NO_DIVIDEND_RUNTIME must not carry a payload");
      }
      return Optional.empty();
    }
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.DIVIDEND_RUNTIME_SNAPSHOT) {
      throw unexpectedStatus(response, "dividend snapshot");
    }
    Map<String, Object> result = requireResult(response);
    if (response.snapshotJson != null) {
      throw envelopeFailure("dividend snapshot must not carry a runtime snapshot");
    }
    requireExactKeys(result, DIVIDEND_SNAPSHOT_RESULT_FIELDS, "dividend runtime snapshot result");
    String runtimeJson =
        requireBoundedCanonicalJson(
            result.get("runtimeJson"),
            "runtimeJson",
            SectorBourseNativeBridge.MAX_DIVIDEND_RUNTIME_JSON_UTF8_BYTES);
    String runtimeStateHash = requiredSha256(result, "runtimeStateHash");
    Long serviceDay = nullableLong(result, "serviceDay");
    if (serviceDay != null && serviceDay.longValue() < 0L) {
      throw formatFailure("serviceDay must be non-negative when present");
    }
    long runtimeSchemaVersion = requiredPositiveU32(result, "runtimeSchemaVersion");
    if (runtimeSchemaVersion != 2L) {
      throw formatFailure("dividend runtime schema version is unsupported");
    }
    return Optional.of(
        new DividendSnapshotViewV1(
            response.observation, runtimeJson, runtimeStateHash, serviceDay, runtimeSchemaVersion));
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    if (activeScenario != null) {
      request.put("activeScenario", activeScenario);
    }
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.readDividendView(handleId, JsonWrite.write(request)),
            "readDividendView");
    requireUnchangedObservation(response.observation);
    if (response.status == LiveRuntimeEnvelopeV1.StatusV1.NO_DIVIDEND_RUNTIME) {
      if (response.result != null || response.snapshotJson != null) {
        throw envelopeFailure("NO_DIVIDEND_RUNTIME must not carry a payload");
      }
      return Optional.empty();
    }
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.DIVIDEND_VIEW) {
      throw unexpectedStatus(response, "dividend view");
    }
    Map<String, Object> result = requireResult(response);
    if (response.snapshotJson != null) {
      throw envelopeFailure("dividend view must not carry a runtime snapshot");
    }
    return Optional.of(parseDividendView(response.observation, result, activeScenario));
  }

  /**
   * 执行一条公司生命周期命令，并校验统一已提交观察与结果快照。
   *
   * @param kind 稳定命令类型
   * @param fields 不含栅栏与命令类型的严格请求字段
   * @return 变更状态、事件键与 Rust 已验证的 typed 快照
   */
  public CompanyLifecycleCommandResultV1 companyLifecycleCommand(
      String kind, Map<String, Object> fields) {
    requireOwnerThread();
    requireOpen();
    String requiredKind = requireText(kind, "kind");
    Objects.requireNonNull(fields, "fields");
    if (fields.containsKey("expectedGeneration")
        || fields.containsKey("expectedSequence")
        || fields.containsKey("kind")) {
      throw new IllegalArgumentException(
          "company lifecycle fields must not override fences or kind");
    }
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(observation.sequence()));
    request.put("kind", requiredKind);
    request.putAll(fields);
    try {
      LiveRuntimeEnvelopeV1 response =
          invoke(
              () -> transport.companyLifecycleCommand(handleId, JsonWrite.write(request)),
              "companyLifecycleCommand");
      if (response.status != LiveRuntimeEnvelopeV1.StatusV1.COMPANY_LIFECYCLE_RESULT) {
        throw unexpectedStatus(response, "company lifecycle result");
      }
      if (response.snapshotJson != null) {
        throw envelopeFailure("company lifecycle command must not carry runtime snapshotJson");
      }
      Map<String, Object> result = requireResult(response);
      requireExactKeys(
          result, COMPANY_LIFECYCLE_COMMAND_RESULT_FIELDS, "company lifecycle command result");
      String status = requiredText(result, "status");
      if (!(status.equals("APPLIED")
          || status.equals("REPLAYED")
          || status.equals("CONFLICT")
          || status.equals("REJECTED")
          || status.equals("PREPARED")
          || status.equals("PUBLISHED")
          || status.equals("ROLLED_BACK")
          || status.equals("UNCHANGED"))) {
        throw formatFailure("company lifecycle status is unsupported");
      }
      String reasonCode = nullableNonBlankText(result, "reasonCode");
      List<String> eventKeys = requiredStringList(result, "eventKeys");
      CompanyLifecycleSnapshotV1 snapshot =
          parseCompanyLifecycleSnapshotWireV1(
              result.get("snapshot"), "company lifecycle command snapshot");
      String snapshotStateHash = requiredSha256(result, "snapshotStateHash");
      if (!snapshot.stateHash().equals(snapshotStateHash)) {
        throw formatFailure("company lifecycle command snapshot stateHash mismatch");
      }
      Long candidateId = nullablePositiveLong(result, "candidateId");
      boolean changed =
          status.equals("APPLIED") || status.equals("PUBLISHED") || status.equals("ROLLED_BACK");
      requireMutationObservation(response.observation, changed, false);
      observation = response.observation;
      return new CompanyLifecycleCommandResultV1(
          response.observation,
          status,
          reasonCode,
          eventKeys,
          snapshot,
          snapshotStateHash,
          candidateId);
    } catch (RuntimeException failure) {
      try {
        resynchronizeObservationAfterUncertainMutation();
      } catch (RuntimeException resyncFailure) {
        failure.addSuppressed(resyncFailure);
      }
      throw failure;
    }
  }

  /**
   * 读取公司生命周期 typed 快照。
   *
   * @param expectedSequence 最后观察到的 sequence
   * @return 尚未安装时为空
   */
  public Optional<CompanyLifecycleSnapshotResultV1> readCompanyLifecycleSnapshot(
      long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.readCompanyLifecycleSnapshot(handleId, JsonWrite.write(request)),
            "readCompanyLifecycleSnapshot");
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.COMPANY_LIFECYCLE_SNAPSHOT) {
      throw unexpectedStatus(response, "company lifecycle snapshot");
    }
    if (response.snapshotJson != null) {
      throw envelopeFailure("company lifecycle snapshot must not carry runtime snapshotJson");
    }
    requireUnchangedObservation(response.observation);
    Map<String, Object> result = requireResult(response);
    requireExactKeys(
        result, COMPANY_LIFECYCLE_SNAPSHOT_RESULT_FIELDS, "company lifecycle snapshot result");
    Object rawSnapshot = result.get("snapshot");
    Object rawStateHash = result.get("stateHash");
    if (rawSnapshot == null && rawStateHash == null) {
      return Optional.empty();
    }
    if (rawSnapshot == null || rawStateHash == null) {
      throw formatFailure("company lifecycle snapshot and state hash must be paired");
    }
    CompanyLifecycleSnapshotV1 snapshot =
        parseCompanyLifecycleSnapshotWireV1(rawSnapshot, "company lifecycle snapshot");
    String stateHash = requiredSha256(result, "stateHash");
    if (!snapshot.stateHash().equals(stateHash)) {
      throw formatFailure("company lifecycle snapshot stateHash mismatch");
    }
    return Optional.of(
        new CompanyLifecycleSnapshotResultV1(response.observation, snapshot, stateHash));
  }

  /**
   * 把不可变公司生命周期快照投影为 Rust ABI 使用的 camelCase typed 对象。
   *
   * <p>本方法只复制字段与原始顺序，不重排、不计算规范哈希，也不执行领域闭包校验。
   *
   * @param snapshot 已由 Rust 验证的公司生命周期快照
   * @return 可由 {@link JsonWrite} 编码为 ABI 请求字段的 typed 对象
   */
  public static Map<String, Object> companyLifecycleSnapshotWireV1(
      CompanyLifecycleSnapshotV1 snapshot) {
    return Objects.requireNonNull(snapshot, "snapshot").toAbiWireFields();
  }

  /**
   * 把 Rust 已校验的 camelCase typed 对象映射为既有不可变公司生命周期快照。
   *
   * <p>Java 只校验协议字段集合、类型与枚举名，不解析规范 JSON、不重排集合、不重算或重复校验 state/event/batch/record 哈希；顶层 state hash
   * 由调用方与 Rust 随响应返回的哈希核对。
   *
   * @param raw Rust ABI 返回的 typed 对象
   * @param label 失败诊断标签
   * @return 保留 Rust 哈希与顺序的不可变快照
   */
  public static CompanyLifecycleSnapshotV1 parseCompanyLifecycleSnapshotWireV1(
      Object raw, String label) {
    try {
      return CompanyLifecycleSnapshotV1.fromAbiWireFields(raw, label);
    } catch (RuntimeException failure) {
      throw formatFailure(label + " is not a valid company lifecycle snapshot wire", failure);
    }
  }

  private <T> T executeDividendBody(
      Map<String, Object> body, long expectedSequence, DividendResponseParser<T> parser) {
    requireOwnerThread();
    requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.putAll(Objects.requireNonNull(body, "body"));
    try {
      LiveRuntimeEnvelopeV1 response =
          invoke(
              () -> transport.dividendCommand(handleId, JsonWrite.write(request)),
              "dividendCommand");
      T result = parser.parse(response, expectedSequence, observation);
      observation = response.observation;
      return result;
    } catch (RuntimeException failure) {
      try {
        resynchronizeObservationAfterUncertainMutation();
      } catch (RuntimeException resyncFailure) {
        failure.addSuppressed(resyncFailure);
      }
      throw failure;
    }
  }

  private static DividendRuntimeMutationV1 parseDividendRuntimeMutation(
      LiveRuntimeEnvelopeV1 response, long expectedSequence, ObservationV1 before) {
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.DIVIDEND_RUNTIME_INSTALLED
        && response.status != LiveRuntimeEnvelopeV1.StatusV1.DIVIDEND_RUNTIME_INITIALIZED
        && response.status != LiveRuntimeEnvelopeV1.StatusV1.UNCHANGED) {
      throw unexpectedStatus(response, "dividend runtime mutation");
    }
    Map<String, Object> result = requireDividendMutationResult(response);
    requireExactKeys(
        result, DIVIDEND_RUNTIME_MUTATION_RESULT_FIELDS, "dividend runtime mutation result");
    boolean changed = response.status != LiveRuntimeEnvelopeV1.StatusV1.UNCHANGED;
    requireCatalogMutationObservation(before, response.observation, changed, expectedSequence);
    String runtimeStateHash = requiredSha256(result, "runtimeStateHash");
    OptionalLong serviceDay = optionalNonNegativeDay(result, "serviceDay");
    return new DividendRuntimeMutationV1(
        changed ? MutationStatusV1.APPLIED : MutationStatusV1.UNCHANGED,
        response.observation,
        runtimeStateHash,
        serviceDay);
  }

  private static DividendActionMutationV1 parseDividendActionMutation(
      LiveRuntimeEnvelopeV1 response, long expectedSequence, ObservationV1 before) {
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.DIVIDEND_COMMAND_APPLIED
        && response.status != LiveRuntimeEnvelopeV1.StatusV1.UNCHANGED) {
      throw unexpectedStatus(response, "dividend action mutation");
    }
    Map<String, Object> result = requireDividendMutationResult(response);
    requireExactKeys(
        result, DIVIDEND_ACTION_MUTATION_RESULT_FIELDS, "dividend action mutation result");
    boolean changed = response.status != LiveRuntimeEnvelopeV1.StatusV1.UNCHANGED;
    requireCatalogMutationObservation(before, response.observation, changed, expectedSequence);
    return new DividendActionMutationV1(
        changed ? MutationStatusV1.APPLIED : MutationStatusV1.UNCHANGED,
        response.observation,
        requireVisibleIdentifier(result, "actionId", 128, "dividend action mutation"),
        enumValue(
            DividendActionStatusV1.class, requiredText(result, "status"), "dividend action status"),
        enumValue(
            DividendOutcomeV1.class, requiredText(result, "outcome"), "dividend action outcome"),
        requiredSha256(result, "runtimeStateHash"),
        optionalNonNegativeDay(result, "serviceDay"));
  }

  private static DividendAdvanceResultV1 parseDividendAdvanceResult(
      LiveRuntimeEnvelopeV1 response, long expectedSequence, ObservationV1 before) {
    requireDividendAppliedOrUnchanged(response, "dividend service-day advance");
    Map<String, Object> result = requireDividendMutationResult(response);
    requireExactKeys(result, DIVIDEND_ADVANCE_RESULT_FIELDS, "dividend advance result");
    boolean changed = response.status != LiveRuntimeEnvelopeV1.StatusV1.UNCHANGED;
    requireCatalogMutationObservation(before, response.observation, changed, expectedSequence);
    long previousDay = requiredNonNegativeLong(result, "previousDay");
    long currentDay = requiredNonNegativeLong(result, "currentDay");
    if (currentDay < previousDay) {
      throw formatFailure("dividend currentDay precedes previousDay");
    }
    List<String> newlyPayable = requiredStringList(result, "newlyPayableActionIds");
    requireSortedUniqueText(newlyPayable, "newlyPayableActionIds", 128);
    OptionalLong serviceDay = optionalNonNegativeDay(result, "serviceDay");
    if (!serviceDay.isPresent() || serviceDay.getAsLong() != currentDay) {
      throw formatFailure("dividend advance serviceDay differs from currentDay");
    }
    return new DividendAdvanceResultV1(
        changed ? MutationStatusV1.APPLIED : MutationStatusV1.UNCHANGED,
        response.observation,
        previousDay,
        currentDay,
        newlyPayable,
        requiredSha256(result, "runtimeStateHash"),
        serviceDay);
  }

  private static DividendFreezeResultV1 parseDividendFreezeResult(
      LiveRuntimeEnvelopeV1 response, long expectedSequence, ObservationV1 before) {
    requireDividendAppliedOrUnchanged(response, "dividend record-day freeze");
    Map<String, Object> result = requireDividendMutationResult(response);
    requireExactKeys(result, DIVIDEND_FREEZE_RESULT_FIELDS, "dividend freeze result");
    boolean changed = response.status != LiveRuntimeEnvelopeV1.StatusV1.UNCHANGED;
    requireCatalogMutationObservation(before, response.observation, changed, expectedSequence);
    requiredSha256(result, "receiptHash");
    List<String> claimIds = requiredStringList(result, "claimIds");
    requireSortedUniqueText(claimIds, "claimIds", 160);
    long claimCount = requiredNonNegativeLong(result, "claimCount");
    if (claimCount != (long) claimIds.size()) {
      throw formatFailure("dividend freeze claimCount differs from claimIds");
    }
    return new DividendFreezeResultV1(
        changed ? MutationStatusV1.APPLIED : MutationStatusV1.UNCHANGED,
        response.observation,
        claimIds,
        enumValue(
            DividendOutcomeV1.class, requiredText(result, "outcome"), "dividend freeze outcome"),
        requiredSha256(result, "runtimeStateHash"),
        optionalNonNegativeDay(result, "serviceDay"));
  }

  private static MonthlyReportDividendClaimV1 parseMonthlyReportDividendClaim(
      LiveRuntimeEnvelopeV1 response, long expectedSequence, ObservationV1 before) {
    requireDividendAppliedOrUnchanged(response, "monthly report dividend claim");
    Map<String, Object> result = requireDividendMutationResult(response);
    requireExactKeys(result, DIVIDEND_MONTHLY_REPORT_RESULT_FIELDS, "monthly report claim result");
    boolean changed = response.status == LiveRuntimeEnvelopeV1.StatusV1.DIVIDEND_COMMAND_APPLIED;
    requireCatalogMutationObservation(before, response.observation, changed, expectedSequence);
    requiredSha256(result, "runtimeStateHash");
    long reportingDay = requiredNonNegativeLong(result, "reportingDay");
    long period = requiredNonNegativeLong(result, "period");
    boolean writeReport = requiredBoolean(result, "writeReport");
    MonthlyReportDividendClaimV1.OutcomeV1 outcome =
        enumValue(
            MonthlyReportDividendClaimV1.OutcomeV1.class,
            requiredText(result, "outcome"),
            "monthly report claim outcome");
    if (writeReport != (outcome == MonthlyReportDividendClaimV1.OutcomeV1.APPLIED)) {
      throw formatFailure("monthly report claim writeReport disagrees with outcome");
    }
    String policyVersion =
        requireVisibleIdentifier(result, "policyVersion", 128, "monthly report claim policy");
    long monthlyYieldPpm = requiredPositiveLong(result, "monthlyYieldPpm");
    if (monthlyYieldPpm > 1_000_000L) {
      throw formatFailure("monthly report yield ppm exceeds its policy bound");
    }
    List<Map<String, Object>> encodedLines =
        requiredObjectList(result, "lines", "monthly report claim lines");
    List<MonthlyReportDividendClaimV1.IncomeLineV1> lines =
        new ArrayList<MonthlyReportDividendClaimV1.IncomeLineV1>(encodedLines.size());
    String previousInstrumentId = null;
    for (Map<String, Object> encoded : encodedLines) {
      requireExactKeys(encoded, DIVIDEND_MONTHLY_REPORT_LINE_FIELDS, "monthly report claim line");
      String instrumentId =
          requireVisibleIdentifier(encoded, "instrumentId", 128, "monthly report claim line");
      if (previousInstrumentId != null && previousInstrumentId.compareTo(instrumentId) >= 0) {
        throw formatFailure("monthly report claim lines are not uniquely sorted");
      }
      previousInstrumentId = instrumentId;
      long signedUnits = requiredLong(encoded, "signedUnits");
      if (signedUnits == 0L) {
        throw formatFailure("monthly report claim line signedUnits must be non-zero");
      }
      long cleanMarkRaw = requiredPositiveLong(encoded, "cleanMarkRaw");
      Price cleanMark;
      try {
        cleanMark = Price.ofRaw(cleanMarkRaw);
      } catch (IllegalArgumentException failure) {
        throw formatFailure("monthly report claim line cleanMarkRaw is invalid", failure);
      }
      Money amount = Money.ofMinorUnits(requiredPositiveLong(encoded, "amountMinorUnits"));
      boolean payable = requiredBoolean(encoded, "payable");
      if (payable != (signedUnits < 0L)) {
        throw formatFailure("monthly report claim line direction disagrees with signedUnits");
      }
      lines.add(
          new MonthlyReportDividendClaimV1.IncomeLineV1(
              instrumentId, signedUnits, cleanMark, amount, payable));
    }
    Money totalIncome =
        Money.ofMinorUnits(requiredNonNegativeLong(result, "totalIncomeMinorUnits"));
    Money totalUpkeep =
        Money.ofMinorUnits(requiredNonNegativeLong(result, "totalUpkeepMinorUnits"));
    Money net = Money.ofMinorUnits(requiredLong(result, "netMinorUnits"));
    try {
      if (net.minorUnits()
          != Math.subtractExact(totalIncome.minorUnits(), totalUpkeep.minorUnits())) {
        throw formatFailure("monthly report claim net differs from income minus upkeep");
      }
    } catch (ArithmeticException failure) {
      throw formatFailure("monthly report claim totals overflow", failure);
    }
    boolean expectsChange =
        outcome == MonthlyReportDividendClaimV1.OutcomeV1.APPLIED && !lines.isEmpty();
    if (changed != expectsChange) {
      throw formatFailure("monthly report claim mutation status disagrees with its outcome");
    }
    optionalNonNegativeDay(result, "serviceDay");
    return new MonthlyReportDividendClaimV1(
        reportingDay,
        period,
        outcome,
        writeReport,
        policyVersion,
        monthlyYieldPpm,
        lines,
        totalIncome,
        totalUpkeep,
        net);
  }

  private static DividendPaymentBatchV1 parseDividendPaymentBatch(
      LiveRuntimeEnvelopeV1 response, long expectedSequence, ObservationV1 before) {
    requireDividendAppliedOrUnchanged(response, "dividend payment batch");
    Map<String, Object> result = requireDividendMutationResult(response);
    requireExactKeys(result, DIVIDEND_BATCH_RESULT_FIELDS, "dividend payment batch result");
    boolean changed = response.status != LiveRuntimeEnvelopeV1.StatusV1.UNCHANGED;
    requireCatalogMutationObservation(before, response.observation, changed, expectedSequence);
    String batchId = requireVisibleIdentifier(result, "batchId", 160, "dividend payment batch");
    requiredSha256(result, "batchHash");
    String actionId = requireVisibleIdentifier(result, "actionId", 128, "dividend payment batch");
    List<Map<String, Object>> encodedItems =
        requiredObjectList(result, "items", "dividend payment batch items");
    if (encodedItems.size() > MAX_DIVIDEND_PAYMENT_ITEMS) {
      throw formatFailure("dividend payment batch exceeds its item limit");
    }
    List<DividendPaymentItemViewV1> items =
        new ArrayList<DividendPaymentItemViewV1>(encodedItems.size());
    String previousClaimId = null;
    for (Map<String, Object> encoded : encodedItems) {
      DividendPaymentItemViewV1 item = parseDividendPaymentItem(encoded);
      if (!actionId.equals(item.actionId())) {
        throw formatFailure("dividend payment item action differs from its batch");
      }
      if (previousClaimId != null && previousClaimId.compareTo(item.claimId()) >= 0) {
        throw formatFailure("dividend payment batch items are not sorted");
      }
      previousClaimId = item.claimId();
      items.add(item);
    }
    return new DividendPaymentBatchV1(
        changed ? MutationStatusV1.APPLIED : MutationStatusV1.UNCHANGED,
        response.observation,
        batchId,
        actionId,
        items,
        requiredSha256(result, "runtimeStateHash"),
        optionalNonNegativeDay(result, "serviceDay"));
  }

  private static DividendPaymentSettlementV1 parseDividendPaymentSettlement(
      LiveRuntimeEnvelopeV1 response, long expectedSequence, ObservationV1 before) {
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.DIVIDEND_PAYMENT_SETTLED) {
      throw unexpectedStatus(response, "dividend payment settlement");
    }
    Map<String, Object> result = requireDividendMutationResult(response);
    requireExactKeys(result, DIVIDEND_SETTLEMENT_RESULT_FIELDS, "dividend settlement result");
    DividendLedgerStatusV1 ledgerStatus =
        enumValue(
            DividendLedgerStatusV1.class,
            requiredText(result, "ledgerStatus"),
            "dividend ledger status");
    boolean changed = ledgerStatus == DividendLedgerStatusV1.COMMITTED;
    requireCatalogMutationObservation(before, response.observation, changed, expectedSequence);
    return new DividendPaymentSettlementV1(
        response.observation,
        ledgerStatus,
        requireVisibleIdentifier(result, "claimId", 160, "dividend settlement"),
        requiredPositiveLong(result, "paymentAmountMinorUnits"),
        requiredSha256(result, "runtimeStateHash"),
        optionalNonNegativeDay(result, "serviceDay"));
  }

  private static CommodityTradePreviewV1 parseCommodityTradePreview(
      Map<String, Object> result, ObservationV1 observation) {
    requireExactKeys(result, COMMODITY_TRADE_PREVIEW_FIELDS, "commodity trade preview");
    requireCommoditySchema(result);
    CommodityCashflowKindV1 kind =
        enumValue(
            CommodityCashflowKindV1.class, requiredText(result, "kind"), "commodity preview kind");
    CommodityCashContractViewV1 contract =
        parseCommodityCashContract(
            requiredObject(result, "contract", "commodity preview contract"));
    CommodityPositionSideV1 side =
        enumValue(
            CommodityPositionSideV1.class, requiredText(result, "side"), "commodity preview side");
    if (side != CommodityPositionSideV1.LONG) {
      throw formatFailure("commodity preview side must be LONG");
    }
    Quantity quantity = Quantity.ofUnits(requiredPositiveLong(result, "quantityUnits"));
    Price price = positivePrice(requiredPositiveLong(result, "priceRaw"));
    Money notional = nonNegativeMoney(result, "notionalMinorUnits");
    Money fee = nonNegativeMoney(result, "feeMinorUnits");
    Money marginDelta = requiredMoney(result, "marginDeltaMinorUnits");
    Money realizedPnl = requiredMoney(result, "realizedPnlMinorUnits");
    Money cashDelta = requiredMoney(result, "cashDeltaMinorUnits");
    Money availableCash = nonNegativeMoney(result, "availableCashMinorUnits");
    Money requiredCash = nonNegativeMoney(result, "requiredCashMinorUnits");
    boolean sufficientCash = requiredBoolean(result, "sufficientCash");
    Money expectedRequiredCash = commodityPreviewRequiredCash(marginDelta, cashDelta);
    if (!requiredCash.equals(expectedRequiredCash)
        || sufficientCash != (availableCash.compareTo(requiredCash) >= 0)) {
      throw formatFailure("commodity preview cash requirement does not reconcile");
    }
    switch (kind) {
      case OPEN:
        if (!marginDelta.equals(notional)
            || !cashDelta.equals(fee.negated())
            || !realizedPnl.isZero()) {
          throw formatFailure("commodity open preview economics do not reconcile");
        }
        break;
      case CLOSE:
        if (!marginDelta.isNegative()) {
          throw formatFailure("commodity close preview must release margin");
        }
        break;
      default:
        throw formatFailure("commodity preview kind is unsupported");
    }
    return new CommodityTradePreviewV1(
        observation,
        kind,
        requireText(requiredText(result, "accountId"), "accountId"),
        contract,
        quantity,
        price,
        notional,
        fee,
        marginDelta,
        realizedPnl,
        cashDelta,
        availableCash,
        requiredCash,
        sufficientCash);
  }

  private CommodityTradeResultV1 parseCommodityTradeResult(
      LiveRuntimeEnvelopeV1 response,
      long expectedSequence,
      LiveRuntimeEnvelopeV1.StatusV1 appliedStatus) {
    boolean applied = response.status == appliedStatus;
    if (!applied && response.status != LiveRuntimeEnvelopeV1.StatusV1.REPLAYED) {
      throw unexpectedStatus(response, appliedStatus.name() + " or REPLAYED");
    }
    requireMutationObservation(response.observation, applied, false);
    Map<String, Object> result = requireResult(response);
    requireExactKeys(result, COMMODITY_TRADE_RESULT_FIELDS, "commodity trade result");
    requireCommoditySchema(result);
    MutationStatusV1 status =
        enumValue(
            MutationStatusV1.class,
            requiredText(result, "status"),
            "commodity trade result status");
    if ((applied && status != MutationStatusV1.APPLIED)
        || (!applied && status != MutationStatusV1.REPLAYED)) {
      throw envelopeFailure("commodity trade result status differs from its envelope");
    }
    CommodityCashflowKindV1 kind =
        enumValue(
            CommodityCashflowKindV1.class, requiredText(result, "kind"), "commodity trade kind");
    LiveRuntimeEnvelopeV1.StatusV1 expectedStatus =
        kind == CommodityCashflowKindV1.OPEN
            ? LiveRuntimeEnvelopeV1.StatusV1.COMMODITY_POSITION_OPENED
            : LiveRuntimeEnvelopeV1.StatusV1.COMMODITY_POSITION_CLOSED;
    if (expectedStatus != appliedStatus) {
      throw envelopeFailure("commodity trade kind differs from the operation");
    }
    CommodityPositionSideV1 side =
        enumValue(
            CommodityPositionSideV1.class, requiredText(result, "side"), "commodity trade side");
    if (side != CommodityPositionSideV1.LONG) {
      throw formatFailure("commodity trade side must be LONG");
    }
    return new CommodityTradeResultV1(
        response.observation,
        status,
        kind,
        requireText(requiredText(result, "accountId"), "accountId"),
        parseCommodityCashContract(requiredObject(result, "contract", "commodity trade contract")),
        Quantity.ofUnits(requiredPositiveLong(result, "quantityUnits")),
        positivePrice(requiredPositiveLong(result, "priceRaw")),
        nonNegativeMoney(result, "notionalMinorUnits"),
        nonNegativeMoney(result, "feeMinorUnits"),
        requiredMoney(result, "marginDeltaMinorUnits"),
        requiredMoney(result, "realizedPnlMinorUnits"),
        requiredMoney(result, "cashDeltaMinorUnits"));
  }

  private CommodityMarkResultV1 parseCommodityMarkResult(
      LiveRuntimeEnvelopeV1 response, long expectedSequence) {
    boolean applied = response.status == LiveRuntimeEnvelopeV1.StatusV1.COMMODITY_CONTRACTS_MARKED;
    if (!applied && response.status != LiveRuntimeEnvelopeV1.StatusV1.REPLAYED) {
      throw unexpectedStatus(response, "commodity mark or replay");
    }
    requireMutationObservation(response.observation, applied, false);
    Map<String, Object> result = requireResult(response);
    requireExactKeys(result, COMMODITY_MARK_RESULT_FIELDS, "commodity mark result");
    requireCommoditySchema(result);
    MutationStatusV1 status =
        enumValue(MutationStatusV1.class, requiredText(result, "status"), "commodity mark status");
    if ((applied && status != MutationStatusV1.APPLIED)
        || (!applied && status != MutationStatusV1.REPLAYED)) {
      throw envelopeFailure("commodity mark status differs from its envelope");
    }
    List<String> ids = requiredStringList(result, "contractInstrumentIds");
    requireSortedUniqueText(ids, "contractInstrumentIds", 160);
    return new CommodityMarkResultV1(response.observation, status, ids);
  }

  private CommodityExpiryResultV1 parseCommodityExpiryResult(
      LiveRuntimeEnvelopeV1 response, long expectedSequence) {
    boolean applied = response.status == LiveRuntimeEnvelopeV1.StatusV1.COMMODITY_EXPIRY_SETTLED;
    if (!applied && response.status != LiveRuntimeEnvelopeV1.StatusV1.REPLAYED) {
      throw unexpectedStatus(response, "commodity expiry or replay");
    }
    requireMutationObservation(response.observation, applied, false);
    Map<String, Object> result = requireResult(response);
    requireExactKeys(result, COMMODITY_EXPIRY_RESULT_FIELDS, "commodity expiry result");
    requireCommoditySchema(result);
    MutationStatusV1 status =
        enumValue(
            MutationStatusV1.class, requiredText(result, "status"), "commodity expiry status");
    if ((applied && status != MutationStatusV1.APPLIED)
        || (!applied && status != MutationStatusV1.REPLAYED)) {
      throw envelopeFailure("commodity expiry status differs from its envelope");
    }
    List<Map<String, Object>> encoded =
        requiredObjectList(result, "settlements", "commodity expiry settlements");
    if (encoded.isEmpty() || encoded.size() > MAX_COMMODITY_MARKS) {
      throw formatFailure("commodity expiry settlement count is invalid");
    }
    List<CommodityExpirySettlementV1> settlements =
        new ArrayList<CommodityExpirySettlementV1>(encoded.size());
    String previousAccount = null;
    for (Map<String, Object> value : encoded) {
      CommodityExpirySettlementV1 settlement = parseCommodityExpirySettlement(value);
      if (previousAccount != null && previousAccount.compareTo(settlement.accountId()) >= 0) {
        throw formatFailure("commodity expiry settlements are not sorted");
      }
      previousAccount = settlement.accountId();
      settlements.add(settlement);
    }
    return new CommodityExpiryResultV1(response.observation, status, settlements);
  }

  private static CommodityExpirySettlementV1 parseCommodityExpirySettlement(
      Map<String, Object> value) {
    requireExactKeys(value, COMMODITY_EXPIRY_SETTLEMENT_FIELDS, "commodity expiry settlement");
    return new CommodityExpirySettlementV1(
        requireVisibleIdentifierValue(
            requiredText(value, "accountId"), "accountId", 160, "commodity expiry settlement"),
        parseCommodityCashContract(requiredObject(value, "contract", "expiry contract")),
        requiredNonNegativeLong(value, "gameDay"),
        Quantity.ofUnits(requiredNonNegativeLong(value, "longQuantityUnits")),
        Quantity.ofUnits(requiredNonNegativeLong(value, "shortQuantityUnits")),
        requiredMoney(value, "cashDeltaMinorUnits"),
        nonNegativeMoney(value, "marginReleaseMinorUnits"),
        requiredMoney(value, "realizedPnlMinorUnits"),
        parseCommodityFinalMark(requiredObject(value, "finalMark", "commodity final mark")));
  }

  private static CommodityBookViewV1 parseCommodityBookView(
      Map<String, Object> result, ObservationV1 observation) {
    requireExactKeys(result, COMMODITY_BOOK_RESULT_FIELDS, "commodity book result");
    requireCommoditySchema(result);
    List<Map<String, Object>> encodedPositions =
        requiredObjectList(result, "positions", "commodity book positions");
    List<Map<String, Object>> encodedExpiries =
        requiredObjectList(result, "expiries", "commodity book expiries");
    List<Map<String, Object>> encodedMarks =
        requiredObjectList(result, "marks", "commodity book marks");
    if (encodedPositions.size() > MAX_COMMODITY_POSITIONS
        || encodedExpiries.size() > MAX_COMMODITY_EXPIRIES
        || encodedMarks.size() > MAX_COMMODITY_MARKS
        || requiredNonNegativeLong(result, "positionCount") != encodedPositions.size()
        || requiredNonNegativeLong(result, "expiryCount") != encodedExpiries.size()) {
      throw formatFailure("commodity book collection counts are invalid");
    }
    List<CommodityBookPositionV1> positions =
        new ArrayList<CommodityBookPositionV1>(encodedPositions.size());
    TreeMap<String, CommodityBookPositionV1> positionKeys =
        new TreeMap<String, CommodityBookPositionV1>();
    for (Map<String, Object> value : encodedPositions) {
      CommodityBookPositionV1 position = parseCommodityBookPosition(value);
      String key = position.accountId() + "\u0000" + position.contract().contractInstrumentId();
      if (positionKeys.put(key, position) != null) {
        throw formatFailure("commodity book position identities are duplicated");
      }
      positions.add(position);
    }
    List<CommodityExpirySettlementV1> expiries =
        new ArrayList<CommodityExpirySettlementV1>(encodedExpiries.size());
    String previousExpiryKey = null;
    for (Map<String, Object> value : encodedExpiries) {
      CommodityExpirySettlementV1 settlement = parseCommodityExpirySettlement(value);
      String key = settlement.accountId() + "\u0000" + settlement.contract().contractInstrumentId();
      if (previousExpiryKey != null && previousExpiryKey.compareTo(key) >= 0) {
        throw formatFailure("commodity book expiries are not sorted");
      }
      previousExpiryKey = key;
      expiries.add(settlement);
    }
    List<CommodityBookMarkV1> marks = new ArrayList<CommodityBookMarkV1>(encodedMarks.size());
    String previousMarkContract = null;
    for (Map<String, Object> value : encodedMarks) {
      requireExactKeys(value, COMMODITY_BOOK_MARK_FIELDS, "commodity book mark");
      String contractId =
          requireVisibleIdentifierValue(
              requiredText(value, "contractInstrumentId"),
              "contractInstrumentId",
              160,
              "commodity book mark");
      if (previousMarkContract != null && previousMarkContract.compareTo(contractId) >= 0) {
        throw formatFailure("commodity book marks are not sorted");
      }
      previousMarkContract = contractId;
      marks.add(
          new CommodityBookMarkV1(
              contractId,
              requiredNonNegativeLong(value, "gameDay"),
              positivePrice(requiredPositiveLong(value, "priceRaw"))));
    }
    return new CommodityBookViewV1(observation, positions, expiries, marks);
  }

  private static CommodityBookPositionV1 parseCommodityBookPosition(Map<String, Object> value) {
    requireExactKeys(value, COMMODITY_BOOK_POSITION_FIELDS, "commodity book position");
    Object rawMark = value.get("lastMark");
    Map<String, Object> encodedMark =
        rawMark == null ? null : strictObject(rawMark, "commodity position mark");
    CommodityBookPositionMarkV1 mark = null;
    if (encodedMark != null) {
      requireExactKeys(encodedMark, COMMODITY_BOOK_POSITION_MARK_FIELDS, "commodity position mark");
      mark =
          new CommodityBookPositionMarkV1(
              requiredNonNegativeLong(encodedMark, "gameDay"),
              positivePrice(requiredPositiveLong(encodedMark, "priceRaw")),
              requiredMoney(encodedMark, "unrealizedPnlMinorUnits"));
    }
    return new CommodityBookPositionV1(
        requireVisibleIdentifierValue(
            requiredText(value, "accountId"), "accountId", 160, "commodity book position"),
        parseCommodityCashContract(
            requiredObject(value, "contract", "commodity position contract")),
        enumValue(
            CommodityPositionSideV1.class, requiredText(value, "side"), "commodity position side"),
        Quantity.ofUnits(requiredPositiveLong(value, "quantityUnits")),
        positivePrice(requiredPositiveLong(value, "entryPriceRaw")),
        requiredNonNegativeLong(value, "openedGameDay"),
        nonNegativeMoney(value, "initialMarginMinorUnits"),
        nonNegativeMoney(value, "maintenanceMarginMinorUnits"),
        mark);
  }

  private static CommodityCashContractViewV1 parseCommodityCashContract(Map<String, Object> value) {
    requireExactKeys(value, COMMODITY_CASH_CONTRACT_FIELDS, "commodity cash contract");
    Map<String, Object> commodity =
        requiredObject(value, "commodity", "commodity cash contract key");
    requireExactKeys(commodity, COMMODITY_KEY_VIEW_FIELDS, "commodity cash contract key");
    String contractInstrumentId =
        requireVisibleIdentifierValue(
            requiredText(value, "contractInstrumentId"),
            "contractInstrumentId",
            160,
            "commodity cash contract");
    long lastTradeGameDay = requiredNonNegativeLong(value, "lastTradeGameDay");
    long expiryGameDay = requiredNonNegativeLong(value, "expiryGameDay");
    Quantity multiplier = Quantity.ofUnits(requiredPositiveLong(value, "multiplierUnits"));
    if (expiryGameDay <= lastTradeGameDay) {
      throw formatFailure("commodity contract day ordering is invalid");
    }
    return new CommodityCashContractViewV1(
        requireText(requiredText(commodity, "sourceModId"), "sourceModId"),
        requireText(requiredText(commodity, "commodityId"), "commodityId"),
        contractInstrumentId,
        lastTradeGameDay,
        expiryGameDay,
        multiplier);
  }

  private static CommodityFinalMarkV1 parseCommodityFinalMark(Map<String, Object> value) {
    requireExactKeys(value, COMMODITY_FINAL_MARK_FIELDS, "commodity final mark");
    return new CommodityFinalMarkV1(
        requiredNonNegativeLong(value, "gameDay"),
        positivePrice(requiredPositiveLong(value, "priceRaw")),
        requiredNonNegativeLong(value, "certifiedAtTick"));
  }

  private static void requireCommoditySchema(Map<String, Object> result) {
    if (requiredPositiveU32(result, "schemaVersion") != COMMODITY_ABI_SCHEMA_VERSION) {
      throw formatFailure("commodity result schemaVersion is unsupported");
    }
  }

  private static Money commodityPreviewRequiredCash(Money marginDelta, Money cashDelta) {
    try {
      long netFreeCashChange = Math.subtractExact(cashDelta.minorUnits(), marginDelta.minorUnits());
      return Money.ofMinorUnits(netFreeCashChange < 0L ? Math.negateExact(netFreeCashChange) : 0L);
    } catch (ArithmeticException overflow) {
      throw formatFailure("commodity preview cash requirement overflows", overflow);
    }
  }

  private static Money requiredMoney(Map<String, Object> value, String field) {
    return Money.ofMinorUnits(requiredLong(value, field));
  }

  private static Money nonNegativeMoney(Map<String, Object> value, String field) {
    return Money.ofMinorUnits(requiredNonNegativeLong(value, field));
  }

  private static Map<String, Object> requireDividendMutationResult(LiveRuntimeEnvelopeV1 response) {
    Map<String, Object> result = requireResult(response);
    if (response.snapshotJson != null) {
      throw envelopeFailure("dividend mutation must not carry a runtime snapshot");
    }
    return result;
  }

  private static void requireDividendAppliedOrUnchanged(
      LiveRuntimeEnvelopeV1 response, String label) {
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.DIVIDEND_COMMAND_APPLIED
        && response.status != LiveRuntimeEnvelopeV1.StatusV1.UNCHANGED) {
      throw unexpectedStatus(response, label);
    }
  }

  private static DividendViewV1 parseDividendView(
      ObservationV1 observation, Map<String, Object> result, String requestedScenario) {
    requireExactKeys(result, DIVIDEND_VIEW_RESULT_FIELDS, "dividend view result");
    String runtimeStateHash = requiredSha256(result, "runtimeStateHash");
    long serviceDay = requiredNonNegativeLong(result, "serviceDay");
    String activeScenario = nullableNonBlankText(result, "activeScenario");
    if ((requestedScenario == null) != (activeScenario == null)
        || (requestedScenario != null && !requestedScenario.equals(activeScenario))) {
      throw envelopeFailure("dividend activeScenario differs from the request");
    }
    List<Map<String, Object>> encodedActions =
        requiredObjectList(result, "actions", "dividend actions");
    List<Map<String, Object>> encodedClaims =
        requiredObjectList(result, "claims", "dividend claims");
    List<Map<String, Object>> encodedReceipts =
        requiredObjectList(result, "paymentReceipts", "dividend payment receipts");
    List<Map<String, Object>> encodedItems =
        requiredObjectList(result, "paymentItems", "dividend payment items");
    if (encodedActions.size() > MAX_DIVIDEND_ACTIONS
        || encodedClaims.size() > MAX_DIVIDEND_CLAIMS
        || encodedReceipts.size() > MAX_DIVIDEND_RECEIPTS
        || encodedItems.size() > MAX_DIVIDEND_PAYMENT_ITEMS) {
      throw envelopeFailure("dividend view exceeds its collection limits");
    }
    TreeMap<String, DividendActionViewV1> actions = new TreeMap<String, DividendActionViewV1>();
    for (Map<String, Object> encoded : encodedActions) {
      DividendActionViewV1 action = parseDividendAction(encoded);
      if (actions.put(action.actionId(), action) != null) {
        throw formatFailure("dividend action identities are duplicated");
      }
    }
    TreeMap<String, DividendClaimViewV1> claims = new TreeMap<String, DividendClaimViewV1>();
    for (Map<String, Object> encoded : encodedClaims) {
      DividendClaimViewV1 claim = parseDividendClaim(encoded);
      if (claims.put(claim.claimId(), claim) != null) {
        throw formatFailure("dividend claim identities are duplicated");
      }
      DividendActionViewV1 action = actions.get(claim.actionId());
      if (action == null || !action.instrumentId().equals(claim.instrumentId())) {
        throw formatFailure("dividend claim does not close with its action");
      }
    }
    TreeMap<String, DividendPaymentReceiptViewV1> receipts =
        new TreeMap<String, DividendPaymentReceiptViewV1>();
    for (Map<String, Object> encoded : encodedReceipts) {
      DividendPaymentReceiptViewV1 receipt = parseDividendPaymentReceipt(encoded);
      if (receipts.put(receipt.claimId(), receipt) != null) {
        throw formatFailure("dividend payment receipt identities are duplicated");
      }
      DividendClaimViewV1 claim = claims.get(receipt.claimId());
      if (claim == null || !claim.actionId().equals(receipt.actionId())) {
        throw formatFailure("dividend receipt does not close with its claim");
      }
      receipt.requireClosedFor(claim);
      if (receipt.observedDay() > serviceDay) {
        throw formatFailure("dividend receipt observedDay is in the future");
      }
    }
    TreeMap<String, DividendPaymentItemViewV1> items =
        new TreeMap<String, DividendPaymentItemViewV1>();
    String previousItemKey = null;
    for (Map<String, Object> encoded : encodedItems) {
      DividendPaymentItemViewV1 item = parseDividendPaymentItem(encoded);
      String itemKey = item.actionId() + "\u0000" + item.claimId();
      if (previousItemKey != null && previousItemKey.compareTo(itemKey) >= 0) {
        throw formatFailure("dividend payment items are not sorted");
      }
      previousItemKey = itemKey;
      if (items.put(item.claimId(), item) != null) {
        throw formatFailure("dividend payment item identities are duplicated");
      }
      DividendClaimViewV1 claim = claims.get(item.claimId());
      DividendPaymentReceiptViewV1 receipt = receipts.get(item.claimId());
      if (claim == null) {
        throw formatFailure("dividend payment item has no claim");
      }
      item.requireClosedFor(claim, receipt);
    }
    return new DividendViewV1(
        observation,
        runtimeStateHash,
        serviceDay,
        activeScenario,
        new ArrayList<DividendActionViewV1>(actions.values()),
        new ArrayList<DividendClaimViewV1>(claims.values()),
        new ArrayList<DividendPaymentReceiptViewV1>(receipts.values()),
        new ArrayList<DividendPaymentItemViewV1>(items.values()));
  }

  private static DividendActionViewV1 parseDividendAction(Map<String, Object> value) {
    requireExactKeys(value, DIVIDEND_ACTION_VIEW_FIELDS, "dividend action");
    String actionId = requireVisibleIdentifier(value, "actionId", 128, "dividend action");
    String companyId = requireVisibleIdentifier(value, "companyId", 128, "dividend action");
    String instrumentId = requireVisibleIdentifier(value, "instrumentId", 128, "dividend action");
    long announceDay = requiredNonNegativeLong(value, "announceDay");
    long recordDay = requiredNonNegativeLong(value, "recordDay");
    long exDay = requiredNonNegativeLong(value, "exDay");
    long payDay = requiredNonNegativeLong(value, "payDay");
    if (announceDay > recordDay || recordDay >= exDay || exDay > payDay) {
      throw formatFailure("dividend action day ordering is invalid");
    }
    requiredSha256(value, "actionHash");
    return new DividendActionViewV1(
        actionId,
        companyId,
        instrumentId,
        announceDay,
        recordDay,
        exDay,
        payDay,
        requiredPositiveLong(value, "amountPerShareMinorUnits"),
        enumValue(
            DividendActionStatusV1.class, requiredText(value, "status"), "dividend action status"));
  }

  private static DividendClaimViewV1 parseDividendClaim(Map<String, Object> value) {
    requireExactKeys(value, DIVIDEND_CLAIM_VIEW_FIELDS, "dividend claim");
    requiredSha256(value, "claimHash");
    return new DividendClaimViewV1(
        requireVisibleIdentifier(value, "claimId", 160, "dividend claim"),
        requireVisibleIdentifier(value, "actionId", 128, "dividend claim"),
        requireVisibleIdentifier(value, "accountId", 160, "dividend claim"),
        requireVisibleIdentifier(value, "instrumentId", 128, "dividend claim"),
        requiredPositiveLong(value, "quantityUnits"),
        enumValue(
            DividendDirectionV1.class, requiredText(value, "direction"), "dividend direction"),
        requiredPositiveLong(value, "amountMinorUnits"),
        requiredNonNegativeLong(value, "recordDay"));
  }

  private static DividendPaymentReceiptViewV1 parseDividendPaymentReceipt(
      Map<String, Object> value) {
    requireExactKeys(value, DIVIDEND_PAYMENT_RECEIPT_VIEW_FIELDS, "dividend payment receipt");
    requiredSha256(value, "receiptHash");
    String ledgerTransactionId = nullableNonBlankText(value, "ledgerTransactionId");
    if (ledgerTransactionId != null && ledgerTransactionId.length() > 160) {
      throw formatFailure("dividend ledgerTransactionId exceeds its limit");
    }
    return new DividendPaymentReceiptViewV1(
        requireVisibleIdentifier(value, "claimId", 160, "dividend payment receipt"),
        requireVisibleIdentifier(value, "actionId", 128, "dividend payment receipt"),
        ledgerTransactionId,
        enumValue(
            DividendPaymentStatusV1.class,
            requiredText(value, "status"),
            "dividend payment status"),
        requiredNonNegativeLong(value, "previousCumulativePaidMinorUnits"),
        requiredNonNegativeLong(value, "paymentAmountMinorUnits"),
        requiredNonNegativeLong(value, "cumulativePaidMinorUnits"),
        requiredNonNegativeLong(value, "remainingAmountMinorUnits"),
        requiredNonNegativeLong(value, "observedDay"));
  }

  private static DividendPaymentItemViewV1 parseDividendPaymentItem(Map<String, Object> value) {
    requireExactKeys(value, DIVIDEND_PAYMENT_ITEM_VIEW_FIELDS, "dividend payment item");
    requiredSha256(value, "claimHash");
    String claimId = requireVisibleIdentifier(value, "claimId", 160, "dividend payment item");
    String ledgerSource =
        requireVisibleIdentifier(value, "ledgerSource", 256, "dividend payment item");
    if (!("sector_bourse.dividend-payment/" + claimId).equals(ledgerSource)) {
      throw formatFailure("dividend payment item ledgerSource is invalid");
    }
    return new DividendPaymentItemViewV1(
        claimId,
        requireVisibleIdentifier(value, "actionId", 128, "dividend payment item"),
        requireVisibleIdentifier(value, "accountId", 160, "dividend payment item"),
        requireVisibleIdentifier(value, "instrumentId", 128, "dividend payment item"),
        enumValue(
            DividendDirectionV1.class,
            requiredText(value, "direction"),
            "dividend payment item direction"),
        requiredPositiveLong(value, "claimAmountMinorUnits"),
        requiredNonNegativeLong(value, "cumulativePaidMinorUnits"),
        requiredPositiveLong(value, "remainingAmountMinorUnits"));
  }

  private static OptionalLong optionalNonNegativeDay(Map<String, Object> value, String field) {
    Long day = nullableLong(value, field);
    if (day == null) {
      return OptionalLong.empty();
    }
    if (day.longValue() < 0L) {
      throw formatFailure(field + " must be non-negative when present");
    }
    return OptionalLong.of(day.longValue());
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

  @FunctionalInterface
  private interface DividendResponseParser<T> {
    T parse(LiveRuntimeEnvelopeV1 response, long expectedSequence, ObservationV1 before);
  }

  private ProductQuoteMutationResultV1 parseProductQuoteMutationResult(
      LiveRuntimeEnvelopeV1 response, long expectedSequence, boolean install) {
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.UNCHANGED
        && response.status != LiveRuntimeEnvelopeV1.StatusV1.PRODUCT_QUOTES_UPDATED
        && response.status != LiveRuntimeEnvelopeV1.StatusV1.PRODUCT_QUOTES_INSTALLED) {
      throw unexpectedStatus(response, install ? "product quote install" : "product quote update");
    }
    if ((install && response.status == LiveRuntimeEnvelopeV1.StatusV1.PRODUCT_QUOTES_UPDATED)
        || (!install
            && response.status == LiveRuntimeEnvelopeV1.StatusV1.PRODUCT_QUOTES_INSTALLED)) {
      throw envelopeFailure("product quote mutation status differs from operation");
    }
    Map<String, Object> result = requireResult(response);
    requireExactKeys(result, PRODUCT_QUOTE_MUTATION_RESULT_FIELDS, "product quote mutation result");
    String quoteJson =
        requireBoundedCanonicalJson(
            result.get("quoteJson"),
            "quoteJson",
            SectorBourseNativeBridge.MAX_PRODUCT_QUOTE_JSON_UTF8_BYTES);
    String quoteStateHash = requiredSha256(result, "quoteStateHash");
    boolean changed = requiredBoolean(result, "changed");
    long changedCount = requiredNonNegativeLong(result, "changedCount");
    long matchedCount = requiredNonNegativeLong(result, "matchedCount");
    List<CommodityQuoteViewV1> quotes =
        requireCommodityQuotes(
            requiredObjectList(result, "quotes", "product quote mutation result quotes"),
            "product quote mutation result");
    boolean changedStatus =
        response.status == LiveRuntimeEnvelopeV1.StatusV1.PRODUCT_QUOTES_UPDATED
            || response.status == LiveRuntimeEnvelopeV1.StatusV1.PRODUCT_QUOTES_INSTALLED;
    if (changed != changedStatus
        || matchedCount != (long) quotes.size()
        || (changedCount > matchedCount)
        || (install && matchedCount != 0L && changedCount != 1L)) {
      throw envelopeFailure("product quote mutation result is inconsistent");
    }
    requireCatalogMutationObservation(response.observation, changed, expectedSequence);
    observation = response.observation;
    return new ProductQuoteMutationResultV1(
        changed ? MutationStatusV1.APPLIED : MutationStatusV1.UNCHANGED,
        response.observation,
        quoteJson,
        quoteStateHash,
        (int) changedCount,
        (int) matchedCount,
        quotes);
  }

  private ProductCatalogMutationResultV1 parseProductCatalogObservationResult(
      LiveRuntimeEnvelopeV1 response, long expectedSequence) {
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.PRODUCT_CATALOG_UPDATED
        && response.status != LiveRuntimeEnvelopeV1.StatusV1.UNCHANGED) {
      throw unexpectedStatus(response, "product catalog observation");
    }
    Map<String, Object> result = requireResult(response);
    requireExactKeys(
        result, PRODUCT_CATALOG_INSTALL_RESULT_FIELDS, "product catalog observation result");
    boolean changed = requiredBoolean(result, "changed");
    ProductCatalogJson returnedCatalog =
        requireProductCatalogJson(result.get("catalogJson"), "catalogJson");
    String catalogStateHash = requiredSha256(result, "catalogStateHash");
    if (!returnedCatalog.stateHash.equals(catalogStateHash)
        || changed != (response.status == LiveRuntimeEnvelopeV1.StatusV1.PRODUCT_CATALOG_UPDATED)) {
      throw envelopeFailure("product catalog observation result is inconsistent");
    }
    requireCatalogMutationObservation(response.observation, changed, expectedSequence);
    observation = response.observation;
    return new ProductCatalogMutationResultV1(
        changed ? MutationStatusV1.APPLIED : MutationStatusV1.UNCHANGED,
        response.observation,
        returnedCatalog.source,
        catalogStateHash);
  }

  private void resynchronizeObservationAfterUncertainMutation() {
    LiveRuntimeEnvelopeV1 response =
        invoke(() -> transport.snapshot(handleId), "observationResync");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.SNAPSHOT);
    if (response.result != null || response.snapshotJson == null) {
      throw envelopeFailure("observation resync snapshot payload is invalid");
    }
    ObservationV1 next = response.observation;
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
    validateSnapshotEnvelopePayload(response);
    observation = next;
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", expectedGeneration.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.readProductCatalog(handleId, JsonWrite.write(request)),
            "readProductCatalog");
    requireUnchangedObservation(response.observation);
    if (response.status == LiveRuntimeEnvelopeV1.StatusV1.NO_PRODUCT_CATALOG) {
      if (response.result != null || response.snapshotJson != null) {
        throw envelopeFailure("NO_PRODUCT_CATALOG must not carry a payload");
      }
      return Optional.empty();
    }
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.PRODUCT_CATALOG) {
      throw unexpectedStatus(response, "product catalog read");
    }
    Map<String, Object> result = requireResult(response);
    requireExactKeys(result, PRODUCT_CATALOG_READ_RESULT_FIELDS, "product catalog read result");
    ProductCatalogJson catalog =
        requireProductCatalogJson(result.get("catalogJson"), "catalogJson");
    String catalogStateHash = requiredSha256(result, "catalogStateHash");
    if (!catalog.stateHash.equals(catalogStateHash) || response.snapshotJson != null) {
      throw envelopeFailure("product catalog read must not carry a snapshot");
    }
    return Optional.of(
        new ProductCatalogViewV1(response.observation, catalog.source, catalogStateHash));
  }

  /**
   * 提交一笔由钱包 saga 产生的 canonical ledger transaction。
   *
   * <p>该命令是显式账本迁移边界，只允许 DIGIT/钱包交易 JSON；请求在 owner 线程上执行 generation/sequence fence，原生层负责检查账本
   * tick、余额和完整状态闭包。
   *
   * @param transactionJson 严格 canonical ledger transaction JSON
   * @return 带 cash 余额的提交结果
   */
  public LedgerCommitResultV1 commitLedgerTransaction(String transactionJson) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(transactionJson, "transactionJson");
    Object parsed = strictParse(transactionJson, "ledger transaction");
    if (!(parsed instanceof Map)) {
      throw formatFailure("ledger transaction must be a JSON object");
    }
    long expectedSequence = currentSequence();
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.put("transaction", parsed);
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.commitLedger(handleId, JsonWrite.write(request)),
            "commitLedgerTransaction");
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.APPLIED
        && response.status != LiveRuntimeEnvelopeV1.StatusV1.REPLAYED) {
      throw unexpectedStatus(response, "commitLedgerTransaction");
    }
    Map<String, Object> result = requireResult(response);
    requireExactKeys(result, LEDGER_COMMIT_RESULT_FIELDS, "ledger commit result");
    String transactionId = requiredText(result, "transactionId");
    boolean replayed = requiredBoolean(result, "replayed");
    long cashMinorUnits = requiredNonNegativeLong(result, "cashMinorUnits");
    if (replayed != (response.status == LiveRuntimeEnvelopeV1.StatusV1.REPLAYED)) {
      throw envelopeFailure("ledger commit status and replay flag disagree");
    }
    requireMutationObservation(
        response.observation, response.status == LiveRuntimeEnvelopeV1.StatusV1.APPLIED, false);
    observation = response.observation;
    return new LedgerCommitResultV1(
        response.status == LiveRuntimeEnvelopeV1.StatusV1.APPLIED
            ? MutationStatusV1.APPLIED
            : MutationStatusV1.REPLAYED,
        response.observation,
        transactionId,
        replayed,
        cashMinorUnits);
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
    Map<String, Object> payload = new LinkedHashMap<String, Object>();
    payload.put("idempotencyKey", command.idempotencyKey());
    payload.put("accountId", command.accountId());
    payload.put("companyId", command.companyId());
    payload.put("instrumentId", command.instrumentId());
    payload.put("planId", command.planId());
    payload.put("quoteId", command.quoteId());
    payload.put("quoteHash", command.quoteHash());
    payload.put("expectedCompanyStateHash", command.expectedCompanyStateHash());
    payload.put("expectedMarketEvidenceHash", command.expectedMarketEvidenceHash());
    payload.put("expectedGenerationId", command.expectedGenerationId().value());
    payload.put("settlementGameDay", Long.valueOf(command.settlementGameDay()));
    payload.put("stateGeneration", Long.valueOf(command.stateGeneration()));
    payload.put("referencePriceRaw", Long.valueOf(referencePrice.raw()));
    payload.put("feeRatePpm", Long.valueOf(feeRate.ppm()));
    payload.put("fixedFeeMinorUnits", Long.valueOf(fixedFee.minorUnits()));
    payload.put("explicitHaircutMinorUnits", Long.valueOf(explicitHaircut.minorUnits()));
    payload.put("auditBatchIdentityHash", auditBatchIdentityHash);
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.put("command", payload);
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.settleTermination(handleId, JsonWrite.write(request)),
            "settleTermination");
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.APPLIED
        && response.status != LiveRuntimeEnvelopeV1.StatusV1.REPLAYED) {
      throw unexpectedStatus(response, "settleTermination");
    }
    Map<String, Object> result = requireResult(response);
    requireExactKeys(result, TERMINATION_SETTLEMENT_RESULT_FIELDS, "termination result");
    String transactionId = requiredText(result, "transactionId");
    String resultAuditBatchIdentityHash = requiredText(result, "auditBatchIdentityHash");
    LedgerTransaction ledgerTransaction =
        parseLedgerTransactionWireV1(
            result.get("ledgerTransaction"), "termination settlement ledgerTransaction");
    if (!isLowerHex64(resultAuditBatchIdentityHash)
        || !resultAuditBatchIdentityHash.equals(auditBatchIdentityHash)
        || !ledgerTransaction
            .terminationBatchIdentityHash()
            .orElse("")
            .equals(resultAuditBatchIdentityHash)) {
      throw envelopeFailure(
          "termination result audit batch identity differs from command or ledger");
    }
    String terminationBatchIdentityHash =
        ledgerTransaction.terminationBatchIdentityHash().orElse("");
    int settlementCashflowVersion = ledgerTransaction.settlementCashflowVersion().orElse(0);
    String terminationSourceEvent = ledgerTransaction.sourceEventId().orElse("");
    if (!transactionId.equals(ledgerTransaction.transactionId())
        || !ledgerTransaction.accountId().equals(command.accountId())
        || !ledgerTransaction.idempotencyKey().equals(command.idempotencyKey())
        || ledgerTransaction.tick() != command.stateGeneration()
        || ledgerTransaction.kind() != LedgerTransactionKind.TERMINATION_SETTLEMENT
        || ledgerTransaction.status() != LedgerStatus.COMMITTED
        || !isLowerHex64(terminationBatchIdentityHash)
        || !transactionId.equals("term-tx-" + terminationBatchIdentityHash)
        || !terminationSourceEvent.equals("term-receipt-" + terminationBatchIdentityHash)
        || settlementCashflowVersion != 1) {
      throw envelopeFailure("termination result ledger transaction is inconsistent");
    }
    boolean replayed = requiredBoolean(result, "replayed");
    long settledQuantity =
        positiveQuantity(requiredNonNegativeLong(result, "settledQuantityUnits")).units();
    Price resultReferencePrice = positivePrice(requiredPositiveLong(result, "referencePriceRaw"));
    long grossNotional = requiredNonNegativeLong(result, "grossNotionalMinorUnits");
    long haircut = requiredNonNegativeLong(result, "explicitHaircutMinorUnits");
    long grossCashflow = requiredNonNegativeLong(result, "grossCashflowMinorUnits");
    long carryingAmount = requiredNonNegativeLong(result, "carryingAmountMinorUnits");
    long fee = requiredNonNegativeLong(result, "terminationFeeMinorUnits");
    long netCashflow = requiredLong(result, "netCashflowMinorUnits");
    long cashIncrease = requiredNonNegativeLong(result, "cashIncreaseMinorUnits");
    long cashDecrease = requiredNonNegativeLong(result, "cashDecreaseMinorUnits");
    long debtIncrease = requiredNonNegativeLong(result, "debtIncreaseMinorUnits");
    long realizedPnl = requiredLong(result, "realizedPnlMinorUnits");
    Long beforeVersion = nullableLong(result, "beforePositionVersion");
    String beforeHash = nullableText(result, "beforePositionHash");
    Long afterVersion = nullableLong(result, "afterPositionVersion");
    String afterHash = nullableText(result, "afterPositionHash");
    try {
      long expectedHaircut = terminationHaircut(grossNotional, explicitHaircut.minorUnits());
      long expectedGross = Math.subtractExact(grossNotional, expectedHaircut);
      long expectedFee = terminationFee(expectedGross, feeRate, fixedFee);
      long expectedNet = Math.subtractExact(expectedGross, expectedFee);
      boolean beforePresent = beforeVersion != null;
      boolean afterPresent = afterVersion != null;
      if (replayed != (response.status == LiveRuntimeEnvelopeV1.StatusV1.REPLAYED)
          || !resultReferencePrice.equals(referencePrice)
          || grossNotional != Math.multiplyExact(settledQuantity, referencePrice.raw())
          || haircut != expectedHaircut
          || grossCashflow != expectedGross
          || fee != expectedFee
          || netCashflow != expectedNet
          || netCashflow
              != Math.subtractExact(Math.subtractExact(cashIncrease, cashDecrease), debtIncrease)
          || (cashIncrease > 0L && cashDecrease > 0L)
          || (netCashflow >= 0L && debtIncrease != 0L)
          || realizedPnl != Math.subtractExact(grossCashflow, carryingAmount)
          || ((beforeVersion == null) != (beforeHash == null))
          || ((afterVersion == null) != (afterHash == null))
          || beforePresent != afterPresent
          || !beforePresent
          || !isLowerHex64(beforeHash)
          || !isLowerHex64(afterHash)
          || (beforeVersion != null && beforeVersion.longValue() <= 0L)
          || (afterVersion != null && afterVersion.longValue() <= 0L)
          || (beforeVersion != null
              && afterVersion != null
              && Math.addExact(beforeVersion.longValue(), 1L) != afterVersion.longValue())
          || beforeVersion == null
          || afterVersion == null) {
        throw envelopeFailure("termination settlement result is inconsistent");
      }
    } catch (ArithmeticException overflow) {
      throw envelopeFailure("termination settlement result overflows", overflow);
    }
    requireTerminationObservation(
        response.observation,
        response.status == LiveRuntimeEnvelopeV1.StatusV1.APPLIED,
        expectedSequence);
    observation = response.observation;
    return new TerminationSettlementReceiptV1(
        response.status == LiveRuntimeEnvelopeV1.StatusV1.APPLIED
            ? MutationStatusV1.APPLIED
            : MutationStatusV1.REPLAYED,
        response.observation,
        transactionId,
        ledgerTransaction,
        replayed,
        settledQuantity,
        resultReferencePrice,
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.put("accountId", requiredAccountId);
    request.put("idempotencyKey", idempotencyKey);
    request.put("transactionId", transactionId);
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.readTerminationReceipt(handleId, JsonWrite.write(request)),
            "readTerminationReceipt");
    if (response.status == LiveRuntimeEnvelopeV1.StatusV1.NOT_FOUND) {
      if (response.result != null || response.snapshotJson != null) {
        throw envelopeFailure("termination receipt NOT_FOUND response contains a payload");
      }
      requireTerminationObservation(response.observation, false, expectedSequence);
      observation = response.observation;
      return Optional.empty();
    }
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.TERMINATION_RECEIPT) {
      throw unexpectedStatus(response, "readTerminationReceipt");
    }
    if (response.snapshotJson != null) {
      throw envelopeFailure("termination receipt response contains a snapshot");
    }
    requireTerminationObservation(response.observation, false, expectedSequence);
    observation = response.observation;
    return Optional.of(
        parseTerminationReceiptView(
            requireResult(response), response.observation, requiredAccountId));
  }

  private AdvanceMarketSessionResultV1 parseAdvanceMarketSessionResult(
      Map<String, Object> result,
      ObservationV1 nextObservation,
      String expectedRequestId,
      boolean applied) {
    requireExactKeys(result, MARKET_ADVANCE_RESULT_FIELDS, "market advance result");
    String resultRequestId = requireText(requiredText(result, "requestId"), "requestId");
    String status = requireText(requiredText(result, "status"), "market advance status");
    String expectedStatus =
        applied
            ? AdvanceMarketSessionResultV1.StatusV1.APPLIED.name()
            : AdvanceMarketSessionResultV1.StatusV1.REPLAYED.name();
    if ((expectedRequestId != null && !expectedRequestId.equals(resultRequestId))
        || !expectedStatus.equals(status)) {
      throw envelopeFailure("market advance result identity or status differs from its envelope");
    }
    AdvanceMarketSessionResultV1.PositionV1 from =
        parseAdvanceMarketPosition(result.get("from"), "market advance from");
    AdvanceMarketSessionResultV1.PositionV1 to =
        parseAdvanceMarketPosition(result.get("to"), "market advance to");
    if (applied) {
      validateMarketAdvanceEndpoint(from, observation, "from");
    }
    validateMarketAdvanceEndpoint(to, nextObservation, "to");
    int endpointComparison = compareAdvancePosition(to, from);
    if (endpointComparison < 0 || (applied && endpointComparison == 0)) {
      throw envelopeFailure("market advance endpoints are not monotonic");
    }

    List<Map<String, Object>> tickValues =
        requiredObjectList(result, "ticks", "market advance ticks");
    List<AdvanceMarketSessionResultV1.TickV1> ticks =
        new ArrayList<AdvanceMarketSessionResultV1.TickV1>(tickValues.size());
    long previousTickDay = -1L;
    long previousTickLocal = -1L;
    long previousTickLedger = -1L;
    for (Map<String, Object> value : tickValues) {
      requireExactKeys(value, MARKET_ADVANCE_TICK_FIELDS, "market advance tick");
      long dayId = requiredNonNegativeLong(value, "dayId");
      long localTick = requiredNonNegativeLong(value, "localTick");
      long ledgerTick = requiredNonNegativeLong(value, "ledgerTick");
      if (compareAdvanceTuple(dayId, localTick, previousTickDay, previousTickLocal) <= 0
          || ledgerTick < previousTickLedger) {
        throw envelopeFailure("market advance ticks are not strictly ordered");
      }
      List<String> fillIds = requiredStringList(value, "fillIds");
      List<String> expiredOrderIds = requiredStringList(value, "expiredOrderIds");
      for (String fillId : fillIds) {
        requireText(fillId, "fillId");
      }
      for (String expiredOrderId : expiredOrderIds) {
        requireText(expiredOrderId, "expiredOrderId");
      }
      ticks.add(
          new AdvanceMarketSessionResultV1.TickV1(
              dayId, localTick, ledgerTick, fillIds, expiredOrderIds));
      previousTickDay = dayId;
      previousTickLocal = localTick;
      previousTickLedger = ledgerTick;
    }

    List<Long> closedDays = requiredNonNegativeLongList(result, "closedDays", "closedDays");
    for (int index = 1; index < closedDays.size(); index++) {
      if (closedDays.get(index).longValue() <= closedDays.get(index - 1).longValue()) {
        throw envelopeFailure("market advance closedDays is not strictly ordered");
      }
    }
    List<Map<String, Object>> openedValues =
        requiredObjectList(result, "openedDays", "market advance openedDays");
    for (Map<String, Object> value : openedValues) {
      requireExactKeys(value, MARKET_ADVANCE_OPENED_DAY_FIELDS, "market advance opened day");
      requiredNonNegativeLong(value, "dayId");
      requiredSha256(value, "factsHash");
      requiredSha256(value, "bundleHash");
    }
    List<Map<String, Object>> companyValues =
        requiredObjectList(result, "companyDays", "market advance companyDays");
    for (Map<String, Object> value : companyValues) {
      requireExactKeys(value, MARKET_ADVANCE_COMPANY_DAY_FIELDS, "market advance company day");
      requiredNonNegativeLong(value, "gameDay");
      String companyStatus = requiredText(value, "status");
      if (!("APPLIED".equals(companyStatus) || "REPLAYED".equals(companyStatus))) {
        throw envelopeFailure("market advance company day status is unsupported");
      }
      nullableNonBlankText(value, "reasonCode");
      String lifecycleStatus = nullableNonBlankText(value, "lifecycleStatus");
      if (lifecycleStatus != null
          && !("APPLIED".equals(lifecycleStatus) || "REPLAYED".equals(lifecycleStatus))) {
        throw envelopeFailure("market advance company lifecycle status is unsupported");
      }
      nullableNonBlankText(value, "lifecycleReasonCode");
      String shutdownBaseline = requiredText(value, "shutdownBaseline");
      if (!("UNCHANGED".equals(shutdownBaseline)
          || "APPLIED".equals(shutdownBaseline)
          || "REPLAYED".equals(shutdownBaseline))) {
        throw envelopeFailure("market advance shutdown baseline disposition is unsupported");
      }
      requiredSha256(value, "stateHash");
    }

    Map<String, Object> fundService =
        requiredObject(result, "fundService", "market advance fundService");
    requireExactKeys(fundService, MARKET_ADVANCE_FUND_SERVICE_FIELDS, "market advance fundService");
    Long beforeFundTick = nullableNonNegativeLong(fundService, "beforeTick");
    Long beforeFundDay = nullableNonNegativeLong(fundService, "beforeDay");
    Long afterFundTick = nullableNonNegativeLong(fundService, "afterTick");
    Long afterFundDay = nullableNonNegativeLong(fundService, "afterDay");
    if ((beforeFundTick == null) != (beforeFundDay == null)
        || (afterFundTick == null) != (afterFundDay == null)) {
      throw envelopeFailure("market advance fund service clock is not paired");
    }
    Map<String, Object> dividendService =
        requiredObject(result, "dividendService", "market advance dividendService");
    requireExactKeys(
        dividendService, MARKET_ADVANCE_DIVIDEND_SERVICE_FIELDS, "market advance dividendService");
    Long beforeDividendDay = nullableNonNegativeLong(dividendService, "beforeDay");
    Long afterDividendDay = nullableNonNegativeLong(dividendService, "afterDay");
    if (beforeDividendDay != null
        && afterDividendDay != null
        && afterDividendDay.longValue() < beforeDividendDay.longValue()) {
      throw envelopeFailure("market advance dividend service day regressed");
    }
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

  private static AdvanceMarketSessionResultV1.PositionV1 parseAdvanceMarketPosition(
      Object raw, String label) {
    Map<String, Object> value = strictObject(raw, label);
    requireExactKeys(value, MARKET_ADVANCE_POSITION_FIELDS, label);
    return new AdvanceMarketSessionResultV1.PositionV1(
        requiredNonNegativeLong(value, "dayId"),
        requiredNonNegativeLong(value, "localTick"),
        requiredNonNegativeLong(value, "ledgerTick"),
        requiredBoolean(value, "closed"));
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

  private TerminationActionV1 validateTerminationCommandRequest(Map<String, Object> request) {
    if (requiredPositiveU32(request, "schemaVersion") != 1L) {
      throw formatFailure("terminationCommand schemaVersion must be 1");
    }
    TerminationActionV1 action =
        enumValue(
            TerminationActionV1.class,
            requireText(requiredText(request, "action"), "action"),
            "termination action");
    switch (action) {
      case RECORD_EVENT:
        requireExactKeys(
            request, TERMINATION_RECORD_EVENT_REQUEST_FIELDS, "termination record-event request");
        requireText(requiredText(request, "eventId"), "eventId");
        requireText(requiredText(request, "idempotencyKey"), "idempotencyKey");
        requireText(requiredText(request, "companyId"), "companyId");
        requireText(requiredText(request, "instrumentId"), "instrumentId");
        if (enumValue(TerminationKindV1.class, requiredText(request, "kind"), "termination kind")
            != TerminationKindV1.STOCK_DELIST) {
          throw formatFailure("termination kind must be STOCK_DELIST");
        }
        requiredNonNegativeLong(request, "gameDay");
        requiredSha256(request, "companyStateHash");
        requiredSha256(request, "sourceEvidenceHash");
        requiredSha256(request, "feePolicyHash");
        requiredNonNegativeLong(request, "terminationFeeMinorUnits");
        break;
      case EVALUATE_PRICE:
        requireExactKeys(
            request,
            TERMINATION_EVALUATE_PRICE_REQUEST_FIELDS,
            "termination price evaluation request");
        validateTerminationPriceEvaluationBody(
            requiredObject(request, "request", "termination price request"));
        validateTerminationPricePolicy(
            requiredObject(request, "policy", "termination price policy"));
        validateTerminationClosingHistory(
            requiredObject(request, "history", "termination closing history"));
        break;
      case ISSUE_PLAN:
        requireExactKeys(
            request, TERMINATION_ISSUE_PLAN_REQUEST_FIELDS, "termination issue-plan request");
        validateTerminationPlanBody(requiredObject(request, "request", "termination plan request"));
        break;
      case REGISTER_QUOTE:
        requireExactKeys(
            request,
            TERMINATION_REGISTER_QUOTE_REQUEST_FIELDS,
            "termination register-quote request");
        parseTerminationLiquidityQuoteWire(
            requiredText(request, "quoteJson"), "termination quoteJson");
        break;
      case SETTLE:
        requireExactKeys(request, TERMINATION_SETTLE_REQUEST_FIELDS, "termination settle request");
        parseTerminationSettlementCommandWire(
            requiredText(request, "commandJson"), "termination commandJson");
        break;
      default:
        throw formatFailure("unsupported termination action");
    }
    return action;
  }

  private static void validateTerminationPriceEvaluationBody(Map<String, Object> request) {
    requireExactKeys(
        request, TERMINATION_EVALUATE_PRICE_BODY_FIELDS, "termination price evaluation body");
    requireText(requiredText(request, "terminationEventId"), "terminationEventId");
    requireText(requiredText(request, "instrumentId"), "instrumentId");
    long gameDay = requiredNonNegativeLong(request, "gameDay");
    long collectionEndGameDay = requiredNonNegativeLong(request, "collectionEndGameDay");
    if (collectionEndGameDay < gameDay) {
      throw formatFailure("collectionEndGameDay must not precede gameDay");
    }
    requiredNonNegativeLong(request, "recordStateGeneration");
    requiredNonNegativeLong(request, "createdTick");
  }

  private static void validateTerminationPricePolicy(Map<String, Object> policy) {
    requireExactKeys(policy, TERMINATION_PRICE_POLICY_FIELDS, "termination price policy");
    requireText(requiredText(policy, "policyId"), "policyId");
    requiredPositiveU32(policy, "policyVersion");
    if (enumValue(
            TerminationKindV1.class,
            requiredText(policy, "terminationKind"),
            "termination policy kind")
        != TerminationKindV1.STOCK_DELIST) {
      throw formatFailure("termination policy kind must be STOCK_DELIST");
    }
    if (enumValue(
            TerminationValueKindV1.class,
            requiredText(policy, "valueKind"),
            "termination policy value kind")
        != TerminationValueKindV1.OFFICIAL_CLOSE) {
      throw formatFailure("termination policy value kind must be OFFICIAL_CLOSE");
    }
    long targetWindowDays = requiredPositiveU32(policy, "targetWindowDays");
    long minimumCertifiedDays = requiredPositiveU32(policy, "minimumCertifiedDays");
    if (minimumCertifiedDays > targetWindowDays) {
      throw formatFailure("minimumCertifiedDays exceeds targetWindowDays");
    }
    requiredNonNegativeU32(policy, "maxLatestSnapshotAgeDays");
    requiredNonNegativeU32(policy, "maxDeferredCollectionDays");
    enumValue(
        TerminationMedianRuleV1.class,
        requiredText(policy, "medianRule"),
        "termination median rule");
    requiredPositiveLong(policy, "priceQuantumRaw");
    String fallback = requiredText(policy, "fallback");
    if (!"DEFER".equals(fallback) && !"FORBID".equals(fallback)) {
      throw formatFailure("termination price fallback is unsupported");
    }
    requireText(requiredText(policy, "algorithmVersion"), "algorithmVersion");
  }

  private static void validateTerminationClosingHistory(Map<String, Object> history) {
    requireExactKeys(history, TERMINATION_CLOSING_HISTORY_FIELDS, "termination closing history");
    requireText(requiredText(history, "instrumentId"), "instrumentId");
    long throughGameDay = requiredNonNegativeLong(history, "throughGameDay");
    String status = requiredText(history, "status");
    if (!"COMPLETE".equals(status)
        && !"PARTIAL".equals(status)
        && !"GAPPED".equals(status)
        && !"STALE".equals(status)) {
      throw formatFailure("termination closing history status is unsupported");
    }
    Set<Long> gameDays = new LinkedHashSet<Long>();
    for (Map<String, Object> sample :
        requiredObjectList(history, "samples", "termination closing samples")) {
      requireExactKeys(sample, TERMINATION_CLOSING_SAMPLE_FIELDS, "termination closing sample");
      requireText(requiredText(sample, "snapshotId"), "snapshotId");
      if (!gameDays.add(Long.valueOf(requiredNonNegativeLong(sample, "gameDay")))) {
        throw formatFailure("termination closing samples contain duplicate game day");
      }
      if (requiredNonNegativeLong(sample, "gameDay") > throughGameDay) {
        throw formatFailure("termination closing sample exceeds throughGameDay");
      }
      requiredPositiveLong(sample, "officialCloseRaw");
      requiredNonNegativeLong(sample, "committedTick");
      requiredNonNegativeLong(sample, "stateVersion");
      requiredSha256(sample, "sourceHash");
      requiredBoolean(sample, "certified");
    }
  }

  private static void validateTerminationPlanBody(Map<String, Object> request) {
    requireExactKeys(request, TERMINATION_PLAN_BODY_FIELDS, "termination plan body");
    requireText(requiredText(request, "terminationEventId"), "terminationEventId");
    requireText(requiredText(request, "priceRecordId"), "priceRecordId");
    requiredPositiveU32(request, "planPolicyVersion");
    validateTerminationFeePolicy(requiredObject(request, "feePolicy", "termination fee policy"));
    requireText(requiredText(request, "budgetPolicyId"), "budgetPolicyId");
    requiredPositiveU32(request, "budgetPolicyVersion");
    requiredSha256(request, "budgetPolicyHash");
    requiredNonNegativeLong(request, "issuedTick");
    requiredNonNegativeLong(request, "stateGeneration");
  }

  private static void validateTerminationFeePolicy(Map<String, Object> feePolicy) {
    requireExactKeys(feePolicy, TERMINATION_FEE_POLICY_FIELDS, "termination fee policy");
    requireText(requiredText(feePolicy, "feePolicyId"), "feePolicyId");
    requiredPositiveU32(feePolicy, "feePolicyVersion");
    long ratePpm = requiredNonNegativeLong(feePolicy, "settlementFeeRatePpm");
    if (ratePpm > 1_000_000L) {
      throw formatFailure("settlementFeeRatePpm must be within the unit interval");
    }
    requiredNonNegativeLong(feePolicy, "fixedFeeMinorUnits");
    requiredNonNegativeLong(feePolicy, "explicitTerminationHaircutMinorUnits");
  }

  private TerminationStateRequestContext validateTerminationStateRequest(
      Map<String, Object> request) {
    requireAllowedKeys(
        request, TERMINATION_READ_STATE_ALLOWED_FIELDS, "readTerminationState request");
    requireRequiredKeys(
        request, TERMINATION_READ_STATE_REQUIRED_FIELDS, "readTerminationState request");
    if (requiredPositiveU32(request, "schemaVersion") != 1L) {
      throw formatFailure("readTerminationState schemaVersion must be 1");
    }
    String generation =
        requireText(requiredText(request, "expectedGeneration"), "expectedGeneration");
    long sequence = requiredNonNegativeLong(request, "expectedSequence");
    if (!observation.generation.value().equals(generation) || sequence != observation.sequence) {
      throw stateFenceFailure("readTerminationState request fence is stale");
    }
    String eventId = nullableNonBlankText(request, "eventId");
    String priceRecordId = nullableNonBlankText(request, "priceRecordId");
    String planId = nullableNonBlankText(request, "planId");
    String quoteId = nullableNonBlankText(request, "quoteId");
    String accountId = nullableNonBlankText(request, "accountId");
    String settlementKey = nullableNonBlankText(request, "settlementIdempotencyKey");
    boolean includeSnapshots =
        request.containsKey("includeSnapshots") && requiredBoolean(request, "includeSnapshots");
    return new TerminationStateRequestContext(
        eventId, priceRecordId, planId, quoteId, accountId, settlementKey, includeSnapshots);
  }

  private static TerminationCommandResultV1 parseTerminationCommandResult(
      LiveRuntimeEnvelopeV1 response, TerminationActionV1 expectedAction) {
    Map<String, Object> result = requireResult(response);
    TerminationActionV1 resultAction =
        enumValue(
            TerminationActionV1.class,
            requireText(requiredText(result, "action"), "action"),
            "termination result action");
    if (resultAction != expectedAction) {
      throw envelopeFailure("termination result action differs from request action");
    }
    TerminationCommandStatusV1 status = terminationCommandStatus(response.status);
    TerminationCommandPayloadV1 payload;
    switch (resultAction) {
      case RECORD_EVENT:
        payload = parseRecordEventResult(result, status);
        break;
      case EVALUATE_PRICE:
        payload = parseEvaluatePriceResult(result, status);
        break;
      case ISSUE_PLAN:
        payload = parseIssuePlanResult(result, status);
        break;
      case REGISTER_QUOTE:
        payload = parseRegisterQuoteResult(result, status);
        break;
      case SETTLE:
        payload = parseSettleCommandResult(result, status);
        break;
      default:
        throw envelopeFailure("unsupported termination result action");
    }
    return new TerminationCommandResultV1(
        response.observation, status, resultAction, payload, JsonWrite.write(result));
  }

  private static TerminationCommandStatusV1 terminationCommandStatus(
      LiveRuntimeEnvelopeV1.StatusV1 status) {
    switch (status) {
      case APPLIED:
        return TerminationCommandStatusV1.APPLIED;
      case REPLAYED:
        return TerminationCommandStatusV1.REPLAYED;
      case DEFERRED:
        return TerminationCommandStatusV1.DEFERRED;
      case REJECTED:
        return TerminationCommandStatusV1.REJECTED;
      default:
        throw envelopeFailure("unexpected termination command status " + status);
    }
  }

  private static TerminationRecordEventResultV1 parseRecordEventResult(
      Map<String, Object> result, TerminationCommandStatusV1 status) {
    requireExactKeys(
        result, TERMINATION_RECORD_EVENT_RESULT_FIELDS, "termination record-event result");
    TerminationRecordEventOutcomeV1 outcome =
        enumValue(
            TerminationRecordEventOutcomeV1.class,
            requiredText(result, "outcome"),
            "termination record-event outcome");
    if (status == TerminationCommandStatusV1.APPLIED) {
      if (outcome != TerminationRecordEventOutcomeV1.CREATED) {
        throw envelopeFailure("applied record-event result must be CREATED");
      }
    } else if (status == TerminationCommandStatusV1.REPLAYED) {
      if (outcome != TerminationRecordEventOutcomeV1.EXISTING) {
        throw envelopeFailure("replayed record-event result must be EXISTING");
      }
    } else {
      throw envelopeFailure("record-event cannot be DEFERRED or REJECTED");
    }
    TerminationEventWireV1 event =
        parseTerminationEventWire(
            requiredObject(result, "event", "termination record-event event"));
    String eventsStateHash = requiredSha256(result, "terminationEventsStateHash");
    String storeStateHash = nullableSha256(result, "terminationStoreStateHash");
    if (status == TerminationCommandStatusV1.APPLIED && storeStateHash == null) {
      throw envelopeFailure("applied record-event requires a termination store state hash");
    }
    return new TerminationRecordEventResultV1(outcome, event, eventsStateHash, storeStateHash);
  }

  private static TerminationEvaluatePriceResultV1 parseEvaluatePriceResult(
      Map<String, Object> result, TerminationCommandStatusV1 status) {
    requireExactKeys(
        result, TERMINATION_EVALUATE_PRICE_RESULT_FIELDS, "termination price-evaluation result");
    TerminationPriceRecordOutcomeV1 outcome =
        enumValue(
            TerminationPriceRecordOutcomeV1.class,
            requiredText(result, "outcome"),
            "termination price-evaluation outcome");
    TerminationPriceReasonCodeV1 reasonCode =
        nullableEnumValue(
            TerminationPriceReasonCodeV1.class, result, "reasonCode", "termination price reason");
    String recordId = nullableNonBlankText(result, "recordId");
    String recordHash = nullableSha256(result, "recordHash");
    Long recordVersion = nullablePositiveU32(result, "recordVersion");
    TerminationPriceStatusV1 recordStatus =
        nullableEnumValue(
            TerminationPriceStatusV1.class,
            result,
            "recordStatus",
            "termination price record status");
    String exactCandidateKey = nullableNonBlankText(result, "exactCandidateKey");
    String priceRecordJson = nullableNonBlankText(result, "priceRecordJson");
    TerminationPriceRecordWireV1 record =
        priceRecordJson == null
            ? null
            : parseTerminationPriceRecordWire(priceRecordJson, "termination priceRecordJson");
    String storeStateHash = requiredSha256(result, "terminationStoreStateHash");
    if (status == TerminationCommandStatusV1.APPLIED) {
      if (outcome != TerminationPriceRecordOutcomeV1.CREATED
          && outcome != TerminationPriceRecordOutcomeV1.DEFERRED) {
        throw envelopeFailure("applied price evaluation must create or defer a record");
      }
    } else if (status == TerminationCommandStatusV1.REPLAYED) {
      if (outcome != TerminationPriceRecordOutcomeV1.EXISTING) {
        throw envelopeFailure("replayed price evaluation must return EXISTING");
      }
    } else if (status == TerminationCommandStatusV1.REJECTED) {
      if (outcome != TerminationPriceRecordOutcomeV1.REJECTED) {
        throw envelopeFailure("rejected price evaluation must return REJECTED");
      }
    } else {
      throw envelopeFailure("price evaluation cannot be DEFERRED at the envelope level");
    }
    if (outcome == TerminationPriceRecordOutcomeV1.REJECTED) {
      if (reasonCode == null
          || recordId != null
          || recordHash != null
          || recordVersion != null
          || recordStatus != null
          || exactCandidateKey != null
          || record != null) {
        throw envelopeFailure("rejected price-evaluation payload is inconsistent");
      }
    } else {
      if (record == null
          || recordId == null
          || recordHash == null
          || recordVersion == null
          || recordStatus == null
          || exactCandidateKey == null
          || !recordId.equals(record.recordId())
          || !recordHash.equals(record.recordHash())
          || recordVersion.longValue() != record.recordVersion()
          || recordStatus != record.status()) {
        throw envelopeFailure("price-evaluation record fields do not close");
      }
      if (outcome == TerminationPriceRecordOutcomeV1.CREATED
          && (reasonCode != null || recordStatus != TerminationPriceStatusV1.CERTIFIED)) {
        throw envelopeFailure("created price record must be certified without a reason code");
      }
      if (outcome == TerminationPriceRecordOutcomeV1.DEFERRED
          && (reasonCode == null
              || recordStatus != TerminationPriceStatusV1.DEFERRED
              || reasonCode != record.reasonCode())) {
        throw envelopeFailure("deferred price record reason does not close");
      }
      if (outcome == TerminationPriceRecordOutcomeV1.EXISTING && reasonCode != null) {
        throw envelopeFailure("existing price record must not carry a failure reason");
      }
    }
    return new TerminationEvaluatePriceResultV1(
        outcome,
        reasonCode,
        recordId,
        recordHash,
        recordVersion == null ? null : Long.valueOf(recordVersion.longValue()),
        recordStatus,
        exactCandidateKey,
        record,
        storeStateHash);
  }

  private static TerminationIssuePlanResultV1 parseIssuePlanResult(
      Map<String, Object> result, TerminationCommandStatusV1 status) {
    requireExactKeys(result, TERMINATION_ISSUE_PLAN_RESULT_FIELDS, "termination issue-plan result");
    TerminationExecutionPlanOutcomeV1 outcome =
        enumValue(
            TerminationExecutionPlanOutcomeV1.class,
            requiredText(result, "outcome"),
            "termination issue-plan outcome");
    String planId = nullableNonBlankText(result, "planId");
    String planHash = nullableSha256(result, "planHash");
    String planJson = nullableNonBlankText(result, "planJson");
    String priceRecordJson = nullableNonBlankText(result, "priceRecordJson");
    TerminationExecutionPlanWireV1 plan =
        planJson == null
            ? null
            : parseTerminationExecutionPlanWire(planJson, "termination planJson");
    TerminationPriceRecordWireV1 record =
        priceRecordJson == null
            ? null
            : parseTerminationPriceRecordWire(priceRecordJson, "termination priceRecordJson");
    String storeStateHash = requiredSha256(result, "terminationStoreStateHash");
    if (status == TerminationCommandStatusV1.APPLIED) {
      if (outcome != TerminationExecutionPlanOutcomeV1.CREATED) {
        throw envelopeFailure("applied issue-plan result must be CREATED");
      }
    } else if (status == TerminationCommandStatusV1.REPLAYED) {
      if (outcome != TerminationExecutionPlanOutcomeV1.EXISTING) {
        throw envelopeFailure("replayed issue-plan result must be EXISTING");
      }
    } else if (status == TerminationCommandStatusV1.REJECTED) {
      if (outcome != TerminationExecutionPlanOutcomeV1.REJECTED) {
        throw envelopeFailure("rejected issue-plan result must be REJECTED");
      }
    } else {
      throw envelopeFailure("issue-plan cannot be DEFERRED");
    }
    if (outcome == TerminationExecutionPlanOutcomeV1.REJECTED) {
      if (planId != null
          || planHash != null
          || planJson != null
          || priceRecordJson != null
          || plan != null
          || record != null) {
        throw envelopeFailure("rejected issue-plan payload is inconsistent");
      }
    } else if (plan == null
        || record == null
        || planId == null
        || planHash == null
        || record.status() != TerminationPriceStatusV1.CERTIFIED
        || !planId.equals(plan.planId())
        || !planHash.equals(plan.planHash())
        || !plan.terminationPriceRecordId().equals(record.recordId())) {
      throw envelopeFailure("issue-plan result payload does not close");
    }
    return new TerminationIssuePlanResultV1(
        outcome, planId, planHash, plan, record, storeStateHash);
  }

  private static TerminationRegisterQuoteResultV1 parseRegisterQuoteResult(
      Map<String, Object> result, TerminationCommandStatusV1 status) {
    requireExactKeys(
        result, TERMINATION_REGISTER_QUOTE_RESULT_FIELDS, "termination register-quote result");
    TerminationQuoteRegistrationOutcomeV1 outcome =
        enumValue(
            TerminationQuoteRegistrationOutcomeV1.class,
            requiredText(result, "outcome"),
            "termination register-quote outcome");
    String quoteId = requireText(requiredText(result, "quoteId"), "quoteId");
    String quoteHash = requiredSha256(result, "quoteHash");
    String planId = requireText(requiredText(result, "planId"), "planId");
    TerminationLiquidityQuoteWireV1 quote =
        parseTerminationLiquidityQuoteWire(
            requiredText(result, "quoteJson"), "termination quoteJson");
    String storeStateHash = requiredSha256(result, "terminationStoreStateHash");
    if (status == TerminationCommandStatusV1.APPLIED) {
      if (outcome != TerminationQuoteRegistrationOutcomeV1.CREATED) {
        throw envelopeFailure("applied register-quote result must be CREATED");
      }
    } else if (status == TerminationCommandStatusV1.REPLAYED) {
      if (outcome != TerminationQuoteRegistrationOutcomeV1.EXISTING) {
        throw envelopeFailure("replayed register-quote result must be EXISTING");
      }
    } else {
      throw envelopeFailure("register-quote cannot be DEFERRED or REJECTED");
    }
    if (!quoteId.equals(quote.quoteId())
        || !quoteHash.equals(quote.quoteHash())
        || !planId.equals(quote.planId())) {
      throw envelopeFailure("register-quote result fields do not close");
    }
    return new TerminationRegisterQuoteResultV1(
        outcome, quoteId, quoteHash, planId, quote, storeStateHash);
  }

  private static TerminationSettleCommandResultV1 parseSettleCommandResult(
      Map<String, Object> result, TerminationCommandStatusV1 status) {
    requireExactKeys(result, TERMINATION_SETTLE_RESULT_FIELDS, "termination settle result");
    TerminationSettlementStatusV1 innerStatus =
        enumValue(
            TerminationSettlementStatusV1.class,
            requiredText(result, "status"),
            "termination settlement status");
    if (innerStatus == TerminationSettlementStatusV1.CONFLICT
        || innerStatus == TerminationSettlementStatusV1.RECOVERY_REQUIRED) {
      throw envelopeFailure("conflict and recovery-required settlements must use ERROR");
    }
    if (!innerStatus.name().equals(status.name())) {
      throw envelopeFailure("settlement result status differs from envelope status");
    }
    TerminationSettlementReasonCodeV1 reasonCode =
        nullableEnumValue(
            TerminationSettlementReasonCodeV1.class,
            result,
            "reasonCode",
            "termination settlement reason");
    String recoveryEvidence = nullableNonBlankText(result, "recoveryEvidence");
    String commandIdempotencyKey =
        requireText(requiredText(result, "commandIdempotencyKey"), "commandIdempotencyKey");
    TerminationSettlementCommandWireV1 command =
        parseTerminationSettlementCommandWire(
            requiredText(result, "settlementCommandJson"), "settlementCommandJson");
    TerminationSettlementResultWireV1 settlementResult =
        parseTerminationSettlementResultWire(
            requiredText(result, "settlementResultJson"), "settlementResultJson");
    String batchId = nullableNonBlankText(result, "batchId");
    String cashflowId = nullableNonBlankText(result, "cashflowId");
    String queueId = nullableNonBlankText(result, "queueId");
    String ledgerTransactionId = nullableNonBlankText(result, "ledgerTransactionId");
    String batchJson = nullableNonBlankText(result, "batchJson");
    String cashflowJson = nullableNonBlankText(result, "cashflowJson");
    String queueJson = nullableNonBlankText(result, "queueJson");
    LedgerTransaction ledgerTransaction =
        result.get("ledgerTransaction") == null
            ? null
            : parseLedgerTransactionWireV1(
                result.get("ledgerTransaction"), "settlement ledgerTransaction");
    TerminationExecutionBatchWireV1 batch =
        batchJson == null
            ? null
            : parseTerminationExecutionBatchWire(batchJson, "termination batchJson");
    TerminationSettlementCashflowWireV1 cashflow =
        cashflowJson == null
            ? null
            : parseTerminationSettlementCashflowWire(
                cashflowJson, ledgerTransaction, "termination cashflowJson");
    TerminationExecutionQueueWireV1 queue =
        queueJson == null
            ? null
            : parseTerminationExecutionQueueWire(queueJson, "termination queueJson");
    Map<String, Object> companySettlementObject =
        nullableObject(result, "companySettlement", "termination companySettlement");
    TerminationCompanySettlementWireV1 companySettlement =
        companySettlementObject == null
            ? null
            : parseTerminationCompanySettlementWire(companySettlementObject);
    String companyDayStateHash = nullableSha256(result, "companyDayStateHash");
    String storeStateHash = requiredSha256(result, "terminationStoreStateHash");
    if (!commandIdempotencyKey.equals(command.idempotencyKey())) {
      throw envelopeFailure("settlement command idempotency key differs");
    }
    if (settlementResult.status() != innerStatus) {
      throw envelopeFailure("settlement inner result status differs");
    }
    if (innerStatus == TerminationSettlementStatusV1.APPLIED
        || innerStatus == TerminationSettlementStatusV1.REPLAYED) {
      requireSuccessfulSettlementPayload(
          status,
          command,
          settlementResult,
          reasonCode,
          recoveryEvidence,
          batchId,
          cashflowId,
          queueId,
          ledgerTransactionId,
          ledgerTransaction,
          batch,
          cashflow,
          queue,
          companySettlement,
          companyDayStateHash);
    } else {
      if (reasonCode == null
          || recoveryEvidence != null
          || batchId != null
          || cashflowId != null
          || queueId != null
          || ledgerTransactionId != null
          || ledgerTransaction != null
          || batchJson != null
          || cashflowJson != null
          || queueJson != null
          || batch != null
          || cashflow != null
          || queue != null
          || companySettlement != null
          || companyDayStateHash != null) {
        throw envelopeFailure("failed settlement payload is inconsistent");
      }
      if (innerStatus == TerminationSettlementStatusV1.DEFERRED
          && reasonCode == TerminationSettlementReasonCodeV1.RECOVERY_REQUIRED) {
        throw envelopeFailure("deferred settlement cannot require recovery");
      }
    }
    return new TerminationSettleCommandResultV1(
        innerStatus,
        reasonCode,
        recoveryEvidence,
        commandIdempotencyKey,
        command,
        settlementResult,
        batchId,
        cashflowId,
        queueId,
        ledgerTransactionId,
        batch,
        cashflow,
        queue,
        companySettlement,
        companyDayStateHash,
        storeStateHash);
  }

  private static void requireSuccessfulSettlementPayload(
      TerminationCommandStatusV1 envelopeStatus,
      TerminationSettlementCommandWireV1 command,
      TerminationSettlementResultWireV1 settlementResult,
      TerminationSettlementReasonCodeV1 reasonCode,
      String recoveryEvidence,
      String batchId,
      String cashflowId,
      String queueId,
      String ledgerTransactionId,
      LedgerTransaction ledgerTransaction,
      TerminationExecutionBatchWireV1 batch,
      TerminationSettlementCashflowWireV1 cashflow,
      TerminationExecutionQueueWireV1 queue,
      TerminationCompanySettlementWireV1 companySettlement,
      String companyDayStateHash) {
    if (reasonCode != null
        || recoveryEvidence != null
        || batchId == null
        || cashflowId == null
        || queueId == null
        || ledgerTransactionId == null
        || ledgerTransaction == null
        || batch == null
        || cashflow == null
        || queue == null
        || companyDayStateHash == null) {
      throw envelopeFailure("successful settlement result payload is incomplete");
    }
    if (envelopeStatus == TerminationCommandStatusV1.REPLAYED && companySettlement != null) {
      throw envelopeFailure("replayed settlement must not carry a new company settlement");
    }
    if (!batchId.equals(settlementResult.batchId().orElse(null))
        || !cashflowId.equals(settlementResult.cashflowId().orElse(null))
        || !queueId.equals(settlementResult.queueId().orElse(null))
        || !batchId.equals(batch.batchId())
        || !cashflowId.equals(cashflow.cashflowId())
        || !queueId.equals(queue.queueId())
        || !ledgerTransactionId.equals(cashflow.ledgerTransactionId())) {
      throw envelopeFailure("settlement result identifiers do not close");
    }
    if (!command.planId().equals(batch.planId())
        || !command.quoteId().equals(batch.quoteId())
        || !command.quoteHash().equals(batch.quoteHash())
        || !command.accountId().equals(batch.accountId())
        || command.settlementGameDay() != batch.settlementGameDay()
        || command.stateGeneration() != batch.stateGeneration()
        || !command.planId().equals(cashflow.planId())
        || !command.quoteId().equals(cashflow.quoteId())
        || !command.quoteHash().equals(cashflow.quoteHash())
        || !command.accountId().equals(cashflow.accountId())
        || command.settlementGameDay() != cashflow.settlementGameDay()
        || command.stateGeneration() != cashflow.stateGeneration()
        || !command.planId().equals(queue.planId())
        || !command.accountId().equals(queue.accountId())
        || !queue.lastQuoteId().orElse("").equals(command.quoteId())
        || !batch.settlementCashflowId().equals(cashflow.cashflowId())
        || !batch.cashflowPayloadHash().equals(cashflow.cashflowPayloadHash())
        || !batch.terminationBatchIdentityHash().equals(cashflow.terminationBatchIdentityHash())) {
      throw envelopeFailure("settlement command, batch, cashflow, and queue do not close");
    }
    if (companySettlement != null
        && (!command.companyId().equals(companySettlement.companyId())
            || !command
                .expectedCompanyStateHash()
                .equals(companySettlement.expectedCompanyStateHash())
            || command.settlementGameDay() != companySettlement.settlementGameDay()
            || !cashflow.cashflowId().equals(companySettlement.cashflowId())
            || !cashflow.cashflowPayloadHash().equals(companySettlement.cashflowPayloadHash()))) {
      throw envelopeFailure("company settlement does not bind the committed cashflow");
    }
  }

  private static TerminationStateResultV1 parseTerminationStateResult(
      Map<String, Object> result,
      ObservationV1 observation,
      TerminationStateRequestContext request) {
    requireExactKeys(result, TERMINATION_STATE_RESULT_FIELDS, "termination state result");
    if (requiredPositiveU32(result, "schemaVersion") != 1L) {
      throw envelopeFailure("termination state schemaVersion must be 1");
    }

    Map<String, Object> eventState =
        requiredObject(result, "terminationEvents", "termination events state");
    requireExactKeys(eventState, TERMINATION_EVENT_STATE_FIELDS, "termination events state");
    TerminationStateDomainStatusV1 eventDomainStatus =
        enumValue(
            TerminationStateDomainStatusV1.class,
            requiredText(eventState, "status"),
            "termination events domain status");
    String eventStateHash = nullableSha256(eventState, "stateHash");
    long eventCount = requiredNonNegativeLong(eventState, "count");
    String eventSnapshotJson = nullableNonBlankText(eventState, "snapshotJson");
    TerminationEventSnapshotWireV1 eventSnapshot =
        eventSnapshotJson == null
            ? null
            : parseTerminationEventSnapshotWire(
                eventSnapshotJson, "terminationEvents.snapshotJson");
    validateTerminationEventStateView(
        eventDomainStatus,
        eventStateHash,
        eventCount,
        eventSnapshotJson,
        eventSnapshot,
        request.includeSnapshots());
    TerminationEventStateViewV1 eventStateView =
        new TerminationEventStateViewV1(
            eventDomainStatus, eventStateHash, eventCount, eventSnapshotJson, eventSnapshot);

    Map<String, Object> storeState =
        requiredObject(result, "terminationStore", "termination store state");
    requireExactKeys(storeState, TERMINATION_STORE_STATE_FIELDS, "termination store state");
    TerminationStateDomainStatusV1 storeDomainStatus =
        enumValue(
            TerminationStateDomainStatusV1.class,
            requiredText(storeState, "status"),
            "termination store domain status");
    String storeStateHash = nullableSha256(storeState, "stateHash");
    Map<String, Object> countsObject =
        requiredObject(storeState, "counts", "termination store counts");
    requireExactKeys(countsObject, TERMINATION_STORE_COUNT_FIELDS, "termination store counts");
    TerminationStoreCountsV1 counts =
        new TerminationStoreCountsV1(
            requiredNonNegativeLong(countsObject, "priceRecords"),
            requiredNonNegativeLong(countsObject, "plans"),
            requiredNonNegativeLong(countsObject, "settlementEntries"),
            requiredNonNegativeLong(countsObject, "queues"),
            requiredNonNegativeLong(countsObject, "batches"),
            requiredNonNegativeLong(countsObject, "cashflows"),
            requiredNonNegativeLong(countsObject, "quotes"));
    String storeSnapshotJson = nullableNonBlankText(storeState, "snapshotJson");
    Object rawStoreLedgerTransactions = storeState.get("ledgerTransactions");
    List<LedgerTransaction> storeLedgerTransactions =
        rawStoreLedgerTransactions == null
            ? null
            : parseLedgerTransactionWireV1List(
                rawStoreLedgerTransactions, "terminationStore ledgerTransactions");
    TerminationStoreSnapshotWireV1 storeSnapshot =
        storeSnapshotJson == null
            ? null
            : parseTerminationStoreSnapshotWire(
                storeSnapshotJson, storeLedgerTransactions, "terminationStore.snapshotJson");
    validateTerminationStoreStateView(
        storeDomainStatus,
        storeStateHash,
        counts,
        storeSnapshotJson,
        storeSnapshot,
        storeLedgerTransactions,
        request.includeSnapshots());
    TerminationStoreStateViewV1 storeStateView =
        new TerminationStoreStateViewV1(
            storeDomainStatus, storeStateHash, counts, storeSnapshotJson, storeSnapshot);

    String companyDayStateHash = nullableSha256(result, "companyDayStateHash");
    Map<String, Object> query = requiredObject(result, "query", "termination state query");
    TerminationStateQueryV1 stateQuery =
        parseTerminationStateQuery(query, request, eventSnapshot, storeSnapshot);
    return new TerminationStateResultV1(
        observation,
        1L,
        eventStateView,
        storeStateView,
        companyDayStateHash,
        stateQuery,
        JsonWrite.write(result));
  }

  private static void validateTerminationEventStateView(
      TerminationStateDomainStatusV1 status,
      String stateHash,
      long count,
      String snapshotJson,
      TerminationEventSnapshotWireV1 snapshot,
      boolean includeSnapshots) {
    if (status == TerminationStateDomainStatusV1.EMPTY) {
      if (stateHash != null || count != 0L || snapshotJson != null || snapshot != null) {
        throw envelopeFailure("empty termination events state carries payload");
      }
      return;
    }
    if (stateHash == null) {
      throw envelopeFailure("available termination events state requires a stateHash");
    }
    if (includeSnapshots != (snapshotJson != null)) {
      throw envelopeFailure("termination events snapshot presence differs from request");
    }
    if (snapshot != null
        && (!stateHash.equals(snapshot.stateHash()) || count != snapshot.events().size())) {
      throw envelopeFailure("termination events snapshot does not match its summary");
    }
  }

  private static void validateTerminationStoreStateView(
      TerminationStateDomainStatusV1 status,
      String stateHash,
      TerminationStoreCountsV1 counts,
      String snapshotJson,
      TerminationStoreSnapshotWireV1 snapshot,
      List<LedgerTransaction> ledgerTransactions,
      boolean includeSnapshots) {
    if (status == TerminationStateDomainStatusV1.EMPTY) {
      if (stateHash != null
          || snapshotJson != null
          || snapshot != null
          || ledgerTransactions != null
          || !counts.isZero()) {
        throw envelopeFailure("empty termination store state carries payload");
      }
      return;
    }
    if (stateHash == null) {
      throw envelopeFailure("available termination store state requires a stateHash");
    }
    if (includeSnapshots != (snapshotJson != null)) {
      throw envelopeFailure("termination store snapshot presence differs from request");
    }
    if ((snapshotJson != null) != (ledgerTransactions != null)) {
      throw envelopeFailure("termination store ledger transactions presence differs from snapshot");
    }
    if (snapshot != null
        && (!stateHash.equals(snapshot.stateHash()) || !counts.matches(snapshot))) {
      throw envelopeFailure("termination store snapshot does not match its summary counts");
    }
  }

  private static TerminationStateQueryV1 parseTerminationStateQuery(
      Map<String, Object> query,
      TerminationStateRequestContext request,
      TerminationEventSnapshotWireV1 eventSnapshot,
      TerminationStoreSnapshotWireV1 storeSnapshot) {
    requireAllowedKeys(query, TERMINATION_STATE_QUERY_ALLOWED_FIELDS, "termination state query");
    Set<String> expectedKeys = new LinkedHashSet<String>();
    if (request.eventId() != null) {
      expectedKeys.add("event");
    }
    if (request.priceRecordId() != null) {
      expectedKeys.add("priceRecordJson");
    }
    if (request.planId() != null) {
      expectedKeys.add("planJson");
    }
    if (request.quoteId() != null) {
      expectedKeys.add("quoteJson");
    }
    TerminationSettlementQueryV1 settlementQuery = null;
    if (request.settlementKey() != null) {
      expectedKeys.add("settlement");
      settlementQuery =
          parseTerminationSettlementQuery(
              requiredObject(query, "settlement", "termination settlement query"),
              request.settlementKey());
      if (settlementQuery.found()
          && storeSnapshot != null
          && !containsSettlementEntry(
              storeSnapshot.settlementEntries(),
              settlementQuery.command().orElse(null),
              settlementQuery.result().orElse(null))) {
        throw envelopeFailure("settlement query differs from the full store snapshot");
      }
    }
    boolean executionArraysExpected =
        request.accountId() != null
            || request.planId() != null
            || (settlementQuery != null && settlementQuery.found());
    if (executionArraysExpected) {
      expectedKeys.add("queueJson");
      expectedKeys.add("batchJson");
      expectedKeys.add("cashflowJson");
      expectedKeys.add("ledgerTransactions");
    }
    if (!query.keySet().equals(expectedKeys)) {
      Set<String> missing = new LinkedHashSet<String>(expectedKeys);
      missing.removeAll(query.keySet());
      Set<String> unknown = new LinkedHashSet<String>(query.keySet());
      unknown.removeAll(expectedKeys);
      throw envelopeFailure(
          "termination state query keys do not close; missing=" + missing + " unknown=" + unknown);
    }

    TerminationEventWireV1 event = null;
    if (expectedKeys.contains("event")) {
      Object raw = query.get("event");
      if (raw != null) {
        event = parseTerminationEventWire(strictObject(raw, "termination state query event"));
        if (!request.eventId().equals(event.eventId())) {
          throw envelopeFailure("termination event query returned another identity");
        }
        if (eventSnapshot != null && !containsEvent(eventSnapshot.events(), event)) {
          throw envelopeFailure("termination event query is absent from the full snapshot");
        }
      }
    }
    TerminationPriceRecordWireV1 priceRecord = null;
    if (expectedKeys.contains("priceRecordJson")) {
      String source = nullableNonBlankText(query, "priceRecordJson");
      if (source != null) {
        priceRecord = parseTerminationPriceRecordWire(source, "termination query priceRecordJson");
        if (!request.priceRecordId().equals(priceRecord.recordId())) {
          throw envelopeFailure("termination price record query returned another identity");
        }
        if (storeSnapshot != null
            && !containsPriceRecord(storeSnapshot.priceRecords(), priceRecord)) {
          throw envelopeFailure("termination price record query differs from the full snapshot");
        }
      }
    }
    TerminationExecutionPlanWireV1 plan = null;
    if (expectedKeys.contains("planJson")) {
      String source = nullableNonBlankText(query, "planJson");
      if (source != null) {
        plan = parseTerminationExecutionPlanWire(source, "termination query planJson");
        if (!request.planId().equals(plan.planId())) {
          throw envelopeFailure("termination plan query returned another identity");
        }
        if (storeSnapshot != null && !containsPlan(storeSnapshot.plans(), plan)) {
          throw envelopeFailure("termination plan query differs from the full snapshot");
        }
      }
    }
    TerminationLiquidityQuoteWireV1 quote = null;
    if (expectedKeys.contains("quoteJson")) {
      String source = nullableNonBlankText(query, "quoteJson");
      if (source != null) {
        quote = parseTerminationLiquidityQuoteWire(source, "termination query quoteJson");
        if (!request.quoteId().equals(quote.quoteId())) {
          throw envelopeFailure("termination quote query returned another identity");
        }
        if (storeSnapshot != null && !containsQuote(storeSnapshot.quotes(), quote)) {
          throw envelopeFailure("termination quote query differs from the full snapshot");
        }
      }
    }
    List<TerminationExecutionQueueWireV1> queues =
        Collections.<TerminationExecutionQueueWireV1>emptyList();
    List<TerminationExecutionBatchWireV1> batches =
        Collections.<TerminationExecutionBatchWireV1>emptyList();
    List<TerminationSettlementCashflowWireV1> cashflows =
        Collections.<TerminationSettlementCashflowWireV1>emptyList();
    if (executionArraysExpected) {
      queues =
          parseTerminationExecutionQueueList(
              requiredStringList(query, "queueJson"), "termination query queueJson");
      batches =
          parseTerminationExecutionBatchList(
              requiredStringList(query, "batchJson"), "termination query batchJson");
      List<LedgerTransaction> ledgerTransactions =
          // Rust 与 cashflowJson 并行输出同序 typed 交易数组，缺失或长度不一致均由后续校验拒绝。
          parseLedgerTransactionWireV1List(
              query.get("ledgerTransactions"), "termination query ledgerTransactions");
      cashflows =
          parseTerminationSettlementCashflowList(
              requiredStringList(query, "cashflowJson"),
              ledgerTransactions,
              "termination query cashflowJson");
      if (storeSnapshot != null) {
        requireExecutionQuerySubset(queues, batches, cashflows, storeSnapshot);
      }
      String effectiveAccount =
          request.accountId() != null
              ? request.accountId()
              : (settlementQuery != null && settlementQuery.found()
                  ? settlementQuery.command().get().accountId()
                  : null);
      String effectivePlan =
          request.planId() != null
              ? request.planId()
              : (settlementQuery != null && settlementQuery.found()
                  ? settlementQuery.command().get().planId()
                  : null);
      for (TerminationExecutionQueueWireV1 queue : queues) {
        if ((effectiveAccount != null && !effectiveAccount.equals(queue.accountId()))
            || (effectivePlan != null && !effectivePlan.equals(queue.planId()))) {
          throw envelopeFailure("termination queue query violates its account or plan filter");
        }
      }
      for (TerminationExecutionBatchWireV1 batch : batches) {
        if ((effectiveAccount != null && !effectiveAccount.equals(batch.accountId()))
            || (effectivePlan != null && !effectivePlan.equals(batch.planId()))) {
          throw envelopeFailure("termination batch query violates its account or plan filter");
        }
      }
      for (TerminationSettlementCashflowWireV1 cashflow : cashflows) {
        if ((effectiveAccount != null && !effectiveAccount.equals(cashflow.accountId()))
            || (effectivePlan != null && !effectivePlan.equals(cashflow.planId()))) {
          throw envelopeFailure("termination cashflow query violates its account or plan filter");
        }
      }
    }
    TerminationSettlementResultWireV1 queriedSettlementResult =
        settlementQuery == null ? null : settlementQuery.result().orElse(null);
    if (queriedSettlementResult != null
        && (queriedSettlementResult.status() == TerminationSettlementStatusV1.APPLIED
            || queriedSettlementResult.status() == TerminationSettlementStatusV1.REPLAYED)) {
      TerminationSettlementCommandWireV1 queriedSettlementCommand = settlementQuery.command().get();
      boolean settlementFallsWithinFilters =
          (request.accountId() == null
                  || request.accountId().equals(queriedSettlementCommand.accountId()))
              && (request.planId() == null
                  || request.planId().equals(queriedSettlementCommand.planId()));
      String batchId = queriedSettlementResult.batchId().orElse(null);
      String cashflowId = queriedSettlementResult.cashflowId().orElse(null);
      String queueId = queriedSettlementResult.queueId().orElse(null);
      if (settlementFallsWithinFilters
          && (!containsBatch(batches, batchId)
              || !containsCashflow(cashflows, cashflowId)
              || !containsQueue(queues, queueId))) {
        throw envelopeFailure("settlement query references absent execution collections");
      }
    }
    return new TerminationStateQueryV1(
        expectedKeys.contains("event"),
        event,
        expectedKeys.contains("priceRecordJson"),
        priceRecord,
        expectedKeys.contains("planJson"),
        plan,
        expectedKeys.contains("quoteJson"),
        quote,
        settlementQuery,
        executionArraysExpected,
        queues,
        batches,
        cashflows);
  }

  private static TerminationSettlementQueryV1 parseTerminationSettlementQuery(
      Map<String, Object> value, String requestedKey) {
    requireExactKeys(value, TERMINATION_SETTLEMENT_QUERY_FIELDS, "termination settlement query");
    boolean found = requiredBoolean(value, "found");
    String commandJson = nullableNonBlankText(value, "commandJson");
    String resultJson = nullableNonBlankText(value, "resultJson");
    if (!found) {
      if (commandJson != null || resultJson != null) {
        throw envelopeFailure("missing settlement query carries a payload");
      }
      return new TerminationSettlementQueryV1(false, null, null, null, null);
    }
    if (commandJson == null || resultJson == null) {
      throw envelopeFailure("found settlement query is missing command or result JSON");
    }
    TerminationSettlementCommandWireV1 command =
        parseTerminationSettlementCommandWire(
            commandJson, "termination settlement query commandJson");
    TerminationSettlementResultWireV1 result =
        parseTerminationSettlementResultWire(resultJson, "termination settlement query resultJson");
    if (!requestedKey.equals(command.idempotencyKey())
        || result.status() == TerminationSettlementStatusV1.REJECTED
        || result.status() == TerminationSettlementStatusV1.DEFERRED
        || result.status() == TerminationSettlementStatusV1.CONFLICT
        || result.status() == TerminationSettlementStatusV1.RECOVERY_REQUIRED) {
      throw envelopeFailure("committed settlement query identity or status is invalid");
    }
    return new TerminationSettlementQueryV1(true, command, result, commandJson, resultJson);
  }

  private static TerminationEventWireV1 parseTerminationEventWire(Map<String, Object> value) {
    requireExactKeys(value, TERMINATION_EVENT_FIELDS, "termination event");
    return new TerminationEventWireV1(
        requiredText(value, "eventId"),
        requiredText(value, "idempotencyKey"),
        requiredText(value, "companyId"),
        requiredText(value, "instrumentId"),
        enumValue(TerminationKindV1.class, requiredText(value, "kind"), "termination event kind"),
        requiredNonNegativeLong(value, "gameDay"),
        requiredSha256(value, "companyStateHash"),
        requiredSha256(value, "sourceEvidenceHash"),
        requiredSha256(value, "feePolicyHash"),
        requiredNonNegativeLong(value, "terminationFeeMinorUnits"),
        requiredSha256(value, "eventHash"),
        JsonWrite.write(value));
  }

  private static TerminationEventWireV1 parseTerminationEventSnapshotItem(
      Map<String, Object> value) {
    requireExactKeys(
        value, TERMINATION_EVENT_SNAPSHOT_ITEM_FIELDS, "termination event snapshot item");
    return new TerminationEventWireV1(
        requiredText(value, "event_id"),
        requiredText(value, "idempotency_key"),
        requiredText(value, "company_id"),
        requiredText(value, "instrument_id"),
        enumValue(TerminationKindV1.class, requiredText(value, "kind"), "termination event kind"),
        requiredNonNegativeLong(value, "game_day"),
        requiredSha256(value, "company_state_hash"),
        requiredSha256(value, "source_evidence_hash"),
        requiredSha256(value, "fee_policy_hash"),
        requiredNonNegativeLong(value, "termination_fee_minor_units"),
        requiredSha256(value, "event_hash"),
        JsonWrite.write(value));
  }

  private static TerminationPriceSampleWireV1 parseTerminationPriceSampleWire(
      Map<String, Object> value) {
    requireExactKeys(value, TERMINATION_PRICE_SAMPLE_FIELDS, "termination price sample");
    long weight = requiredNonNegativeLong(value, "effective_weight_ppm");
    if (weight > 1_000_000L) {
      throw formatFailure("effective_weight_ppm must be within the unit interval");
    }
    return new TerminationPriceSampleWireV1(
        requiredText(value, "snapshot_id"),
        requiredNonNegativeLong(value, "game_day"),
        requiredPositiveLong(value, "raw_value"),
        requiredPositiveLong(value, "adjusted_value"),
        weight,
        requiredSha256(value, "source_hash"),
        enumValue(
            TerminationPriceSampleStatusV1.class,
            requiredText(value, "certification_status"),
            "termination price sample certification status"));
  }

  private static TerminationPriceRecordWireV1 parseTerminationPriceRecordWire(
      String source, String label) {
    Map<String, Object> value = canonicalTerminationWireObject(source, label);
    requireExactKeys(value, TERMINATION_PRICE_RECORD_FIELDS, label);
    long recordVersion = requiredPositiveU32(value, "record_version");
    requireText(requiredText(value, "record_series_id"), "record_series_id");
    requireText(requiredText(value, "record_id"), "record_id");
    requireText(requiredText(value, "idempotency_key"), "idempotency_key");
    requireText(requiredText(value, "instrument_id"), "instrument_id");
    requireText(requiredText(value, "termination_event_id"), "termination_event_id");
    TerminationKindV1 terminationKind =
        enumValue(
            TerminationKindV1.class, requiredText(value, "termination_kind"), "termination kind");
    TerminationValueKindV1 valueKind =
        enumValue(
            TerminationValueKindV1.class,
            requiredText(value, "value_kind"),
            "termination value kind");
    long gameDay = requiredNonNegativeLong(value, "game_day");
    long collectionEndGameDay = requiredNonNegativeLong(value, "collection_end_game_day");
    if (collectionEndGameDay < gameDay) {
      throw formatFailure(label + " collection day precedes game day");
    }
    long targetWindowDays = requiredPositiveU32(value, "target_window_days");
    long minimumCertifiedDays = requiredPositiveU32(value, "minimum_certified_days");
    if (minimumCertifiedDays > targetWindowDays) {
      throw formatFailure(label + " minimum certified days exceed target window");
    }
    requiredNonNegativeU32(value, "max_latest_snapshot_age_days");
    requiredNonNegativeU32(value, "max_deferred_collection_days");
    requiredPositiveLong(value, "price_quantum_raw");
    requireText(requiredText(value, "policy_id"), "policy_id");
    requiredPositiveU32(value, "policy_version");
    requiredSha256(value, "policy_hash");
    requireText(requiredText(value, "algorithm_version"), "algorithm_version");
    TerminationMedianRuleV1 medianRule =
        enumValue(
            TerminationMedianRuleV1.class,
            requiredText(value, "median_rule"),
            "termination median rule");
    List<TerminationPriceSampleWireV1> samples = new ArrayList<TerminationPriceSampleWireV1>();
    Set<Long> sampleDays = new LinkedHashSet<Long>();
    long previousSampleDay = -1L;
    for (Map<String, Object> sample : requiredObjectList(value, "samples", label + " samples")) {
      TerminationPriceSampleWireV1 parsed = parseTerminationPriceSampleWire(sample);
      if (!sampleDays.add(Long.valueOf(parsed.gameDay())) || parsed.gameDay() < previousSampleDay) {
        throw formatFailure(label + " samples must be uniquely ordered by game day");
      }
      previousSampleDay = parsed.gameDay();
      samples.add(parsed);
    }
    if (samples.size() > targetWindowDays) {
      throw formatFailure(label + " sample count exceeds target window");
    }
    requiredSha256(value, "sample_window_hash");
    Long certifiedMedianRaw = nullablePositiveLong(value, "certified_median_raw");
    TerminationReferenceBasisV1 referenceBasis =
        nullableEnumValue(
            TerminationReferenceBasisV1.class,
            value,
            "reference_basis",
            "termination reference basis");
    requiredNonNegativeLong(value, "state_generation");
    TerminationPriceStatusV1 status =
        enumValue(
            TerminationPriceStatusV1.class,
            requiredText(value, "status"),
            "termination price status");
    TerminationPriceReasonCodeV1 reasonCode =
        enumValue(
            TerminationPriceReasonCodeV1.class,
            requiredText(value, "reason_code"),
            "termination price reason code");
    String supersedesRecordId = nullableNonBlankText(value, "supersedes_record_id");
    requiredNonNegativeLong(value, "created_tick");
    Long certifiedTick = nullableNonNegativeLong(value, "certified_tick");
    requiredSha256(value, "record_hash");
    if ((recordVersion == 1L) != (supersedesRecordId == null)) {
      throw formatFailure(label + " supersedes linkage differs from record version");
    }
    if (status == TerminationPriceStatusV1.CERTIFIED) {
      if (certifiedMedianRaw == null
          || referenceBasis == null
          || certifiedTick == null
          || reasonCode != TerminationPriceReasonCodeV1.CERTIFIED
          || samples.size() < minimumCertifiedDays) {
        throw formatFailure(label + " certified payload is incomplete");
      }
    } else if (certifiedMedianRaw != null
        || referenceBasis != null
        || certifiedTick != null
        || reasonCode == TerminationPriceReasonCodeV1.CERTIFIED) {
      throw formatFailure(label + " deferred payload carries certified evidence");
    }
    return new TerminationPriceRecordWireV1(
        source,
        recordVersion,
        requiredText(value, "record_series_id"),
        requiredText(value, "record_id"),
        requiredText(value, "idempotency_key"),
        requiredText(value, "instrument_id"),
        requiredText(value, "termination_event_id"),
        terminationKind,
        valueKind,
        gameDay,
        collectionEndGameDay,
        targetWindowDays,
        minimumCertifiedDays,
        requiredNonNegativeU32(value, "max_latest_snapshot_age_days"),
        requiredNonNegativeU32(value, "max_deferred_collection_days"),
        requiredPositiveLong(value, "price_quantum_raw"),
        requiredText(value, "policy_id"),
        requiredPositiveU32(value, "policy_version"),
        requiredSha256(value, "policy_hash"),
        requiredText(value, "algorithm_version"),
        medianRule,
        samples,
        requiredSha256(value, "sample_window_hash"),
        certifiedMedianRaw,
        referenceBasis,
        requiredNonNegativeLong(value, "state_generation"),
        status,
        reasonCode,
        supersedesRecordId,
        requiredNonNegativeLong(value, "created_tick"),
        certifiedTick,
        requiredSha256(value, "record_hash"));
  }

  private static TerminationExecutionPlanWireV1 parseTerminationExecutionPlanWire(
      String source, String label) {
    Map<String, Object> value = canonicalTerminationWireObject(source, label);
    requireExactKeys(value, TERMINATION_EXECUTION_PLAN_FIELDS, label);
    long ratePpm = requiredNonNegativeLong(value, "settlement_fee_rate_ppm");
    if (ratePpm > 1_000_000L) {
      throw formatFailure(label + " settlement fee rate exceeds the unit interval");
    }
    return new TerminationExecutionPlanWireV1(
        source,
        requiredText(value, "plan_id"),
        requiredText(value, "idempotency_key"),
        requiredPositiveU32(value, "plan_policy_version"),
        requiredText(value, "termination_price_record_id"),
        requiredText(value, "fee_policy_id"),
        requiredPositiveU32(value, "fee_policy_version"),
        requiredSha256(value, "fee_policy_hash"),
        ratePpm,
        requiredNonNegativeLong(value, "fixed_fee_minor_units"),
        requiredNonNegativeLong(value, "explicit_haircut_minor_units"),
        requiredText(value, "settlement_budget_policy_id"),
        requiredPositiveU32(value, "settlement_queue_policy_version"),
        requiredSha256(value, "settlement_budget_policy_hash"),
        requiredNonNegativeLong(value, "issued_tick"),
        requiredNonNegativeLong(value, "state_generation"),
        requiredSha256(value, "plan_hash"));
  }

  private static TerminationLiquidityQuoteWireV1 parseTerminationLiquidityQuoteWire(
      String source, String label) {
    Map<String, Object> value = canonicalTerminationWireObject(source, label);
    requireExactKeys(value, TERMINATION_LIQUIDITY_QUOTE_FIELDS, label);
    long feeRatePpm = requiredNonNegativeLong(value, "settlement_fee_rate_ppm");
    if (feeRatePpm > 1_000_000L) {
      throw formatFailure(label + " settlement fee rate exceeds the unit interval");
    }
    TerminationSettlementModeV1 settlementMode =
        enumValue(
            TerminationSettlementModeV1.class,
            requiredText(value, "settlement_mode"),
            "termination settlement mode");
    if (settlementMode != TerminationSettlementModeV1.CASH_ONLY) {
      throw formatFailure(label + " settlement mode must be CASH_ONLY");
    }
    long gameDay = requiredNonNegativeLong(value, "game_day");
    long collectionEndGameDay = requiredNonNegativeLong(value, "collection_end_game_day");
    if (collectionEndGameDay < gameDay) {
      throw formatFailure(label + " collection day precedes game day");
    }
    return new TerminationLiquidityQuoteWireV1(
        source,
        requiredText(value, "quote_id"),
        requiredText(value, "idempotency_key"),
        requiredText(value, "plan_id"),
        requiredSha256(value, "plan_hash"),
        requiredText(value, "account_id"),
        requiredText(value, "instrument_id"),
        requiredText(value, "termination_event_id"),
        requiredSha256(value, "termination_event_hash"),
        requiredText(value, "termination_price_record_id"),
        requiredText(value, "record_series_id"),
        requiredPositiveU32(value, "record_version"),
        requiredSha256(value, "record_hash"),
        gameDay,
        collectionEndGameDay,
        requiredSha256(value, "sample_window_hash"),
        requiredNonNegativeLong(value, "record_state_generation"),
        requiredNonNegativeLong(value, "settlement_game_day"),
        requiredNonNegativeLong(value, "state_generation"),
        requiredSha256(value, "market_evidence_hash"),
        requiredNonNegativeLong(value, "notional_budget_minor_units"),
        requiredNonNegativeLong(value, "remaining_daily_notional_minor_units"),
        requiredSha256(value, "fee_policy_hash"),
        requiredPositiveU32(value, "fee_policy_version"),
        feeRatePpm,
        requiredNonNegativeLong(value, "fixed_fee_minor_units"),
        requiredNonNegativeLong(value, "explicit_haircut_minor_units"),
        settlementMode,
        requiredPositiveU32(value, "budget_policy_version"),
        requiredSha256(value, "budget_policy_hash"),
        requiredPositiveU32(value, "liquidity_policy_version"),
        requiredSha256(value, "liquidity_policy_hash"),
        requiredNonNegativeLong(value, "expires_at_tick"),
        enumValue(
            TerminationLiquidityQuoteStatusV1.class,
            requiredText(value, "status"),
            "termination quote status"),
        requiredText(value, "reason_code"),
        requiredSha256(value, "quote_hash"));
  }

  private static TerminationSettlementCommandWireV1 parseTerminationSettlementCommandWire(
      String source, String label) {
    Map<String, Object> value = canonicalTerminationWireObject(source, label);
    requireExactKeys(value, TERMINATION_SETTLEMENT_COMMAND_FIELDS, label);
    GenerationId expectedGeneration;
    try {
      expectedGeneration = new GenerationId(requiredText(value, "expected_generation_id"));
    } catch (IllegalArgumentException exception) {
      throw formatFailure(label + " expected_generation_id is invalid", exception);
    }
    return new TerminationSettlementCommandWireV1(
        source,
        requiredText(value, "idempotency_key"),
        requiredText(value, "account_id"),
        requiredText(value, "company_id"),
        requiredText(value, "instrument_id"),
        requiredText(value, "plan_id"),
        requiredText(value, "quote_id"),
        requiredSha256(value, "quote_hash"),
        requiredSha256(value, "expected_company_state_hash"),
        requiredSha256(value, "expected_market_evidence_hash"),
        expectedGeneration,
        requiredNonNegativeLong(value, "settlement_game_day"),
        requiredNonNegativeLong(value, "state_generation"),
        requiredSha256(value, "command_hash"));
  }

  private static TerminationSettlementResultWireV1 parseTerminationSettlementResultWire(
      String source, String label) {
    Map<String, Object> value = canonicalTerminationWireObject(source, label);
    requireExactKeys(value, TERMINATION_SETTLEMENT_WIRE_RESULT_FIELDS, label);
    TerminationSettlementStatusV1 status =
        enumValue(
            TerminationSettlementStatusV1.class,
            requiredText(value, "status"),
            "termination settlement status");
    String batchId = nullableNonBlankText(value, "batch_id");
    String cashflowId = nullableNonBlankText(value, "cashflow_id");
    String queueId = nullableNonBlankText(value, "queue_id");
    TerminationSettlementReasonCodeV1 reasonCode =
        nullableEnumValue(
            TerminationSettlementReasonCodeV1.class,
            value,
            "reason_code",
            "termination settlement reason");
    String recoveryEvidence = nullableNonBlankText(value, "recovery_evidence");
    boolean success =
        status == TerminationSettlementStatusV1.APPLIED
            || status == TerminationSettlementStatusV1.REPLAYED;
    if (success) {
      if (batchId == null
          || cashflowId == null
          || queueId == null
          || reasonCode != null
          || recoveryEvidence != null) {
        throw formatFailure(label + " successful payload is inconsistent");
      }
    } else if (batchId != null || cashflowId != null || queueId != null || reasonCode == null) {
      throw formatFailure(label + " failed payload is inconsistent");
    }
    if (status == TerminationSettlementStatusV1.DEFERRED
        || status == TerminationSettlementStatusV1.REJECTED) {
      if (recoveryEvidence != null
          || reasonCode == TerminationSettlementReasonCodeV1.RECOVERY_REQUIRED) {
        throw formatFailure(label + " deferred or rejected payload is inconsistent");
      }
      if (status == TerminationSettlementStatusV1.DEFERRED
          && reasonCode != TerminationSettlementReasonCodeV1.NO_LIQUIDITY) {
        throw formatFailure(label + " deferred settlement must use NO_LIQUIDITY");
      }
      if (status == TerminationSettlementStatusV1.REJECTED
          && reasonCode == TerminationSettlementReasonCodeV1.IDEMPOTENCY_CONFLICT) {
        throw formatFailure(label + " rejected settlement must not use IDEMPOTENCY_CONFLICT");
      }
    } else if (status == TerminationSettlementStatusV1.CONFLICT) {
      if (reasonCode != TerminationSettlementReasonCodeV1.IDEMPOTENCY_CONFLICT
          || recoveryEvidence != null) {
        throw formatFailure(label + " conflict payload is inconsistent");
      }
    } else if (status == TerminationSettlementStatusV1.RECOVERY_REQUIRED) {
      if (reasonCode != TerminationSettlementReasonCodeV1.RECOVERY_REQUIRED
          || recoveryEvidence == null) {
        throw formatFailure(label + " recovery payload is inconsistent");
      }
    }
    return new TerminationSettlementResultWireV1(
        source, status, batchId, cashflowId, queueId, reasonCode, recoveryEvidence);
  }

  private static TerminationExecutionQueueWireV1 parseTerminationExecutionQueueWire(
      String source, String label) {
    Map<String, Object> value = canonicalTerminationWireObject(source, label);
    requireExactKeys(value, TERMINATION_EXECUTION_QUEUE_FIELDS, label);
    long lastQuoteGeneration = requiredNonNegativeLong(value, "last_quote_state_generation");
    long lastCommittedGeneration =
        requiredNonNegativeLong(value, "last_committed_state_generation");
    long preSettlement = requiredPositiveLong(value, "pre_settlement_remaining_units");
    long settled = requiredNonNegativeLong(value, "settled_quantity_units");
    long remaining = requiredNonNegativeLong(value, "remaining_quantity_units");
    if (settled > Long.MAX_VALUE - remaining || settled + remaining != preSettlement) {
      throw formatFailure(label + " quantities do not conserve");
    }
    long nextBatchSequence = requiredPositiveU32(value, "next_batch_sequence");
    long lastBatchSequence = requiredNonNegativeU32(value, "last_committed_batch_sequence");
    if (nextBatchSequence != lastBatchSequence + 1L) {
      throw formatFailure(label + " batch sequence does not close");
    }
    TerminationQueueStatusV1 status =
        enumValue(
            TerminationQueueStatusV1.class,
            requiredText(value, "status"),
            "termination queue status");
    if (remaining == 0L) {
      if (status != TerminationQueueStatusV1.SETTLED) {
        throw formatFailure(label + " zero remaining requires SETTLED");
      }
    } else if (settled > 0L) {
      if (status != TerminationQueueStatusV1.PARTIALLY_SETTLED) {
        throw formatFailure(label + " positive settled quantity requires PARTIALLY_SETTLED");
      }
    } else if (status != TerminationQueueStatusV1.QUEUED
        && status != TerminationQueueStatusV1.DEFERRED
        && status != TerminationQueueStatusV1.FENCED) {
      throw formatFailure(label + " zero-progress queue status is invalid");
    }
    return new TerminationExecutionQueueWireV1(
        source,
        requiredText(value, "queue_id"),
        requiredText(value, "plan_id"),
        requiredText(value, "account_id"),
        requiredText(value, "price_record_id"),
        lastQuoteGeneration,
        lastCommittedGeneration,
        preSettlement,
        settled,
        remaining,
        nextBatchSequence,
        lastBatchSequence,
        nullableNonBlankText(value, "last_quote_id"),
        status,
        requiredSha256(value, "queue_hash"));
  }

  private static TerminationExecutionBatchWireV1 parseTerminationExecutionBatchWire(
      String source, String label) {
    Map<String, Object> value = canonicalTerminationWireObject(source, label);
    requireExactKeys(value, TERMINATION_EXECUTION_BATCH_FIELDS, label);
    long batchSequence = requiredPositiveU32(value, "batch_sequence");
    long quantity = requiredPositiveLong(value, "batch_quantity_units");
    long notional = requiredPositiveLong(value, "batch_notional_minor_units");
    long referencePrice = requiredPositiveLong(value, "reference_price_raw");
    long expectedNotional;
    try {
      expectedNotional = Math.multiplyExact(quantity, referencePrice);
    } catch (ArithmeticException exception) {
      throw formatFailure(label + " notional multiplication overflow", exception);
    }
    if (expectedNotional != notional) {
      throw formatFailure(label + " notional does not equal quantity times reference price");
    }
    TerminationExecutionBatchStatusV1 status =
        enumValue(
            TerminationExecutionBatchStatusV1.class,
            requiredText(value, "status"),
            "termination execution-batch status");
    if (status != TerminationExecutionBatchStatusV1.COMMITTED) {
      throw formatFailure(label + " batch status must be COMMITTED");
    }
    return new TerminationExecutionBatchWireV1(
        source,
        requiredText(value, "batch_id"),
        requiredText(value, "plan_id"),
        requiredText(value, "quote_id"),
        requiredSha256(value, "quote_hash"),
        requiredText(value, "account_id"),
        batchSequence,
        requiredNonNegativeLong(value, "settlement_game_day"),
        requiredNonNegativeLong(value, "state_generation"),
        requiredSha256(value, "market_evidence_hash"),
        requiredSha256(value, "termination_batch_identity_hash"),
        quantity,
        notional,
        referencePrice,
        requiredPositiveU32(value, "cashflow_version"),
        requiredSha256(value, "cashflow_payload_hash"),
        requiredText(value, "settlement_cashflow_id"),
        requiredText(value, "ledger_transaction_id"),
        requiredText(value, "idempotency_key"),
        status,
        requiredSha256(value, "batch_hash"));
  }

  /**
   * 将 Rust ABI 的 camelCase 交易对象映射为既有不可变账本值。
   *
   * <p>金额字段保持 minor units、数量字段保持 units，可选字段显式为 null。
   *
   * <p>本方法不解析规范交易 JSON、不重算哈希，平衡、分录与终止围栏由既有值对象校验。
   *
   * <p>字段缺失、未知、越界或结构错误立即抛出客户端格式失败，调用方不得发布 observation。
   */
  private static LedgerTransaction parseLedgerTransactionWireV1(Object raw, String label) {
    Map<String, Object> value = strictObject(raw, label);
    requireExactKeys(value, LEDGER_TRANSACTION_WIRE_FIELDS, label);
    try {
      List<Map<String, Object>> encodedPostings =
          requiredObjectList(value, "postings", label + " postings");
      List<LedgerPosting> postings = new ArrayList<LedgerPosting>(encodedPostings.size());
      for (Map<String, Object> posting : encodedPostings) {
        requireExactKeys(posting, LEDGER_POSTING_WIRE_FIELDS, label + " posting");
        Long version = nullableLong(posting, "settlementCashflowVersion");
        Long quantity = nullableLong(posting, "quantityUnits");
        postings.add(
            new LedgerPosting(
                enumValue(
                    AccountCode.class,
                    requiredText(posting, "accountCode"),
                    label + " posting accountCode"),
                Money.ofMinorUnits(requiredLong(posting, "debitMinorUnits")),
                Money.ofMinorUnits(requiredLong(posting, "creditMinorUnits")),
                nullableText(posting, "instrumentId"),
                quantity == null ? 0L : quantity.longValue(),
                nullableText(posting, "terminationBatchIdentityHash"),
                version == null ? 0 : Math.toIntExact(version.longValue()),
                nullableText(posting, "memoKey")));
      }
      Long version = nullableLong(value, "settlementCashflowVersion");
      return new LedgerTransaction(
          requiredText(value, "transactionId"),
          requiredText(value, "accountId"),
          requiredText(value, "idempotencyKey"),
          requiredLong(value, "tick"),
          enumValue(
              LedgerTransactionKind.class,
              requiredText(value, "kind"),
              label + " transaction kind"),
          enumValue(
              LedgerStatus.class, requiredText(value, "status"), label + " transaction status"),
          nullableText(value, "sourceEventId"),
          nullableText(value, "sourceBusinessKey"),
          nullableText(value, "terminationBatchIdentityHash"),
          version == null ? 0 : Math.toIntExact(version.longValue()),
          postings);
    } catch (RuntimeException failure) {
      throw formatFailure(label + " is not a valid ledger transaction", failure);
    }
  }

  /** 严格映射 Rust 输出的交易数组；顺序由调用方与同批 cashflow 对齐，长度不一致时整体失败。 */
  private static List<LedgerTransaction> parseLedgerTransactionWireV1List(
      Object raw, String label) {
    if (!(raw instanceof List)) {
      throw formatFailure(label + " must be a JSON array");
    }
    List<?> values = (List<?>) raw;
    List<LedgerTransaction> result = new ArrayList<LedgerTransaction>(values.size());
    for (Object value : values) {
      result.add(parseLedgerTransactionWireV1(value, label + " item"));
    }
    return Collections.unmodifiableList(result);
  }

  /**
   * 解析终止现金流 envelope，并把同批 Rust typed ledgerTransaction 绑定到该现金流。
   *
   * <p>嵌套 `ledger_transaction` 仅作为 Rust 持久化载荷文本存在，不在 Java 解码；typed 交易的 账户、种类、状态、终止哈希与现金流版本必须与
   * envelope 闭合，否则整体失败。
   */
  private static TerminationSettlementCashflowWireV1 parseTerminationSettlementCashflowWire(
      String source, LedgerTransaction ledgerTransaction, String label) {
    Map<String, Object> value = canonicalTerminationWireObject(source, label);
    requireExactKeys(value, TERMINATION_SETTLEMENT_CASHFLOW_FIELDS, label);
    String accountId = requiredText(value, "account_id");
    long batchSequence = requiredPositiveU32(value, "batch_sequence");
    long cashflowVersion = requiredPositiveU32(value, "cashflow_version");
    long settledQuantity = requiredPositiveLong(value, "settled_quantity_units");
    long referencePrice = requiredPositiveLong(value, "reference_price_raw");
    long grossNotional = requiredPositiveLong(value, "gross_notional_minor_units");
    long explicitHaircut = requiredNonNegativeLong(value, "explicit_haircut_minor_units");
    long grossCashflow = requiredPositiveLong(value, "gross_cashflow_minor_units");
    long carryingAmount = requiredNonNegativeLong(value, "carrying_amount_minor_units");
    long terminationFee = requiredNonNegativeLong(value, "termination_fee_minor_units");
    requiredNonNegativeLong(value, "cash_decrease_minor_units");
    requiredNonNegativeLong(value, "debt_increase_minor_units");
    long beforePositionVersion = requiredNonNegativeLong(value, "before_position_version");
    long afterPositionVersion = requiredNonNegativeLong(value, "after_position_version");
    long expectedNotional;
    long expectedGross;
    long expectedAfterVersion;
    long netCashflow;
    try {
      expectedNotional = Math.multiplyExact(settledQuantity, referencePrice);
      expectedGross = Math.subtractExact(grossNotional, explicitHaircut);
      expectedAfterVersion = Math.addExact(beforePositionVersion, 1L);
      netCashflow = Math.subtractExact(grossCashflow, terminationFee);
    } catch (ArithmeticException exception) {
      throw formatFailure(label + " arithmetic overflow", exception);
    }
    if (expectedNotional != grossNotional
        || expectedGross != grossCashflow
        || expectedAfterVersion != afterPositionVersion) {
      throw formatFailure(label + " monetary or position closure is inconsistent");
    }
    long cashDecrease = requiredNonNegativeLong(value, "cash_decrease_minor_units");
    long debtIncrease = requiredNonNegativeLong(value, "debt_increase_minor_units");
    if (netCashflow > 0L) {
      if (cashDecrease != 0L || debtIncrease != 0L) {
        throw formatFailure(label + " positive net cashflow cannot create a cash obligation");
      }
    } else {
      long obligation;
      try {
        obligation = Math.negateExact(netCashflow);
      } catch (ArithmeticException exception) {
        throw formatFailure(label + " net cashflow negation overflow", exception);
      }
      long paid;
      try {
        paid = Math.addExact(cashDecrease, debtIncrease);
      } catch (ArithmeticException exception) {
        throw formatFailure(label + " cash obligation overflow", exception);
      }
      if (paid != obligation) {
        throw formatFailure(label + " cash and debt increases do not conserve net cashflow");
      }
    }
    requiredText(value, "ledger_transaction");
    Objects.requireNonNull(ledgerTransaction, "ledgerTransaction");
    String terminationBatchIdentityHash = requiredSha256(value, "termination_batch_identity_hash");
    if (!accountId.equals(ledgerTransaction.accountId())
        || ledgerTransaction.kind() != LedgerTransactionKind.TERMINATION_SETTLEMENT
        || ledgerTransaction.status() != LedgerStatus.COMMITTED
        || !terminationBatchIdentityHash.equals(
            ledgerTransaction.terminationBatchIdentityHash().orElse(""))
        || ledgerTransaction.settlementCashflowVersion().orElse(-1) != cashflowVersion) {
      throw formatFailure(label + " ledger_transaction does not repeat the cashflow fence");
    }
    return new TerminationSettlementCashflowWireV1(
        source,
        requiredText(value, "cashflow_id"),
        requiredText(value, "idempotency_key"),
        requiredText(value, "plan_id"),
        requiredText(value, "quote_id"),
        accountId,
        requiredText(value, "termination_price_record_id"),
        requiredSha256(value, "plan_hash"),
        requiredSha256(value, "quote_hash"),
        terminationBatchIdentityHash,
        batchSequence,
        cashflowVersion,
        requiredNonNegativeLong(value, "settlement_game_day"),
        requiredNonNegativeLong(value, "state_generation"),
        settledQuantity,
        referencePrice,
        grossNotional,
        explicitHaircut,
        grossCashflow,
        carryingAmount,
        terminationFee,
        cashDecrease,
        debtIncrease,
        beforePositionVersion,
        requiredSha256(value, "before_position_hash"),
        afterPositionVersion,
        requiredSha256(value, "after_position_hash"),
        ledgerTransaction,
        requiredSha256(value, "cashflow_payload_hash"));
  }

  private static TerminationCompanySettlementWireV1 parseTerminationCompanySettlementWire(
      Map<String, Object> value) {
    requireExactKeys(
        value, TERMINATION_COMPANY_SETTLEMENT_FIELDS, "termination company settlement");
    return new TerminationCompanySettlementWireV1(
        requiredText(value, "companyId"),
        requiredSha256(value, "expectedCompanyStateHash"),
        requiredText(value, "cashflowId"),
        requiredSha256(value, "cashflowPayloadHash"),
        requiredNonNegativeLong(value, "settlementGameDay"),
        JsonWrite.write(value));
  }

  private static TerminationEventSnapshotWireV1 parseTerminationEventSnapshotWire(
      String source, String label) {
    Map<String, Object> value = canonicalTerminationWireObject(source, label);
    requireExactKeys(value, TERMINATION_EVENT_SNAPSHOT_FIELDS, label);
    if (requiredPositiveU32(value, "schema_version") != 1L
        || requiredPositiveU32(value, "canonical_encoding_version") != 1L) {
      throw formatFailure(label + " schema or canonical encoding version must be 1");
    }
    List<TerminationEventWireV1> events = new ArrayList<TerminationEventWireV1>();
    Set<String> eventIds = new LinkedHashSet<String>();
    Set<String> idempotencyKeys = new LinkedHashSet<String>();
    String previousEventId = null;
    for (Map<String, Object> item : requiredObjectList(value, "events", label + " events")) {
      TerminationEventWireV1 event = parseTerminationEventSnapshotItem(item);
      if (!eventIds.add(event.eventId())
          || !idempotencyKeys.add(event.idempotencyKey())
          || (previousEventId != null && previousEventId.compareTo(event.eventId()) >= 0)) {
        throw formatFailure(label + " events are not uniquely ordered by event id");
      }
      previousEventId = event.eventId();
      events.add(event);
    }
    return new TerminationEventSnapshotWireV1(
        source, 1L, 1L, events, requiredSha256(value, "state_hash"));
  }

  /** 解析终止 store 快照；外部 ledgerTransactions 必须与快照 cashflows 同序等长，否则整体失败。 */
  private static TerminationStoreSnapshotWireV1 parseTerminationStoreSnapshotWire(
      String source, List<LedgerTransaction> ledgerTransactions, String label) {
    Map<String, Object> value = canonicalTerminationWireObject(source, label);
    requireExactKeys(value, TERMINATION_STORE_SNAPSHOT_FIELDS, label);
    if (requiredPositiveU32(value, "schema_version") != 1L
        || requiredPositiveU32(value, "canonical_encoding_version") != 1L) {
      throw formatFailure(label + " schema or canonical encoding version must be 1");
    }
    List<TerminationLiquidityQuoteWireV1> quotes =
        parseTerminationLiquidityQuoteList(requiredStringList(value, "quotes"), label + " quotes");
    List<TerminationPriceRecordWireV1> records =
        parseTerminationPriceRecordList(
            requiredStringList(value, "price_records"), label + " price_records");
    List<TerminationExecutionPlanWireV1> plans =
        parseTerminationExecutionPlanList(requiredStringList(value, "plans"), label + " plans");
    List<TerminationExecutionQueueWireV1> queues =
        parseTerminationExecutionQueueList(requiredStringList(value, "queues"), label + " queues");
    List<TerminationExecutionBatchWireV1> batches =
        parseTerminationExecutionBatchList(
            requiredStringList(value, "batches"), label + " batches");
    List<String> cashflowSources = requiredStringList(value, "cashflows");
    if (ledgerTransactions == null || ledgerTransactions.size() != cashflowSources.size()) {
      throw formatFailure(label + " ledgerTransactions count differs from cashflows");
    }
    List<TerminationSettlementCashflowWireV1> cashflows =
        parseTerminationSettlementCashflowList(
            cashflowSources, ledgerTransactions, label + " cashflows");
    List<TerminationSettlementEntryWireV1> entries =
        new ArrayList<TerminationSettlementEntryWireV1>();
    for (String entrySource : requiredStringList(value, "settlement_entries")) {
      Map<String, Object> entry = canonicalTerminationWireObject(entrySource, label + " entry");
      requireExactKeys(entry, TERMINATION_SETTLEMENT_ENTRY_FIELDS, label + " entry");
      TerminationSettlementCommandWireV1 command =
          parseTerminationSettlementCommandWire(
              requiredText(entry, "command"), label + " settlement entry command");
      TerminationSettlementResultWireV1 result =
          parseTerminationSettlementResultWire(
              requiredText(entry, "result"), label + " settlement entry result");
      entries.add(new TerminationSettlementEntryWireV1(entrySource, command, result));
    }
    requireCanonicalTerminationStoreOrder(
        quotes, records, plans, queues, batches, cashflows, entries);
    TerminationStoreSnapshotWireV1 snapshot =
        new TerminationStoreSnapshotWireV1(
            source,
            1L,
            1L,
            quotes,
            records,
            plans,
            queues,
            batches,
            cashflows,
            entries,
            requiredSha256(value, "state_hash"));
    validateTerminationStoreSnapshotReferences(snapshot, label);
    return snapshot;
  }

  private static List<TerminationPriceRecordWireV1> parseTerminationPriceRecordList(
      List<String> values, String label) {
    List<TerminationPriceRecordWireV1> result =
        new ArrayList<TerminationPriceRecordWireV1>(values.size());
    Set<String> identities = new LinkedHashSet<String>();
    Set<String> idempotencyKeys = new LinkedHashSet<String>();
    Set<String> seriesVersions = new LinkedHashSet<String>();
    for (int index = 0; index < values.size(); index++) {
      TerminationPriceRecordWireV1 value =
          parseTerminationPriceRecordWire(values.get(index), label + "[" + index + "]");
      if (!identities.add(value.recordId())
          || !idempotencyKeys.add(value.idempotencyKey())
          || !seriesVersions.add(value.recordSeriesId() + '\u0000' + value.recordVersion())) {
        throw formatFailure(label + " contains duplicate record ids");
      }
      result.add(value);
    }
    return Collections.unmodifiableList(result);
  }

  private static List<TerminationExecutionPlanWireV1> parseTerminationExecutionPlanList(
      List<String> values, String label) {
    List<TerminationExecutionPlanWireV1> result =
        new ArrayList<TerminationExecutionPlanWireV1>(values.size());
    Set<String> identities = new LinkedHashSet<String>();
    Set<String> idempotencyKeys = new LinkedHashSet<String>();
    for (int index = 0; index < values.size(); index++) {
      TerminationExecutionPlanWireV1 value =
          parseTerminationExecutionPlanWire(values.get(index), label + "[" + index + "]");
      if (!identities.add(value.planId()) || !idempotencyKeys.add(value.idempotencyKey())) {
        throw formatFailure(label + " contains duplicate plan ids");
      }
      result.add(value);
    }
    return Collections.unmodifiableList(result);
  }

  private static List<TerminationLiquidityQuoteWireV1> parseTerminationLiquidityQuoteList(
      List<String> values, String label) {
    List<TerminationLiquidityQuoteWireV1> result =
        new ArrayList<TerminationLiquidityQuoteWireV1>(values.size());
    Set<String> identities = new LinkedHashSet<String>();
    Set<String> idempotencyKeys = new LinkedHashSet<String>();
    Set<String> logicalIdentities = new LinkedHashSet<String>();
    for (int index = 0; index < values.size(); index++) {
      TerminationLiquidityQuoteWireV1 value =
          parseTerminationLiquidityQuoteWire(values.get(index), label + "[" + index + "]");
      String logical =
          value.planId()
              + '\u0000'
              + value.planHash()
              + '\u0000'
              + value.accountId()
              + '\u0000'
              + value.settlementGameDay()
              + '\u0000'
              + value.stateGeneration();
      if (!identities.add(value.quoteId())
          || !idempotencyKeys.add(value.idempotencyKey())
          || !logicalIdentities.add(logical)) {
        throw formatFailure(label + " contains duplicate quote ids");
      }
      result.add(value);
    }
    return Collections.unmodifiableList(result);
  }

  private static List<TerminationExecutionQueueWireV1> parseTerminationExecutionQueueList(
      List<String> values, String label) {
    List<TerminationExecutionQueueWireV1> result =
        new ArrayList<TerminationExecutionQueueWireV1>(values.size());
    Set<String> identities = new LinkedHashSet<String>();
    for (int index = 0; index < values.size(); index++) {
      TerminationExecutionQueueWireV1 value =
          parseTerminationExecutionQueueWire(values.get(index), label + "[" + index + "]");
      if (!identities.add(value.queueId())) {
        throw formatFailure(label + " contains duplicate queue ids");
      }
      result.add(value);
    }
    return Collections.unmodifiableList(result);
  }

  private static List<TerminationExecutionBatchWireV1> parseTerminationExecutionBatchList(
      List<String> values, String label) {
    List<TerminationExecutionBatchWireV1> result =
        new ArrayList<TerminationExecutionBatchWireV1>(values.size());
    Set<String> identities = new LinkedHashSet<String>();
    for (int index = 0; index < values.size(); index++) {
      TerminationExecutionBatchWireV1 value =
          parseTerminationExecutionBatchWire(values.get(index), label + "[" + index + "]");
      if (!identities.add(value.batchId())) {
        throw formatFailure(label + " contains duplicate batch ids");
      }
      result.add(value);
    }
    return Collections.unmodifiableList(result);
  }

  /** 按 ABI 顺序成对映射 cashflow 文本与 Rust typed 交易数组，数量不一致即失败。 */
  private static List<TerminationSettlementCashflowWireV1> parseTerminationSettlementCashflowList(
      List<String> values, List<LedgerTransaction> ledgerTransactions, String label) {
    if (ledgerTransactions == null || ledgerTransactions.size() != values.size()) {
      throw formatFailure(label + " ledgerTransactions count differs from cashflow entries");
    }
    List<TerminationSettlementCashflowWireV1> result =
        new ArrayList<TerminationSettlementCashflowWireV1>(values.size());
    Set<String> identities = new LinkedHashSet<String>();
    for (int index = 0; index < values.size(); index++) {
      TerminationSettlementCashflowWireV1 value =
          parseTerminationSettlementCashflowWire(
              values.get(index), ledgerTransactions.get(index), label + "[" + index + "]");
      if (!identities.add(value.cashflowId())) {
        throw formatFailure(label + " contains duplicate cashflow ids");
      }
      result.add(value);
    }
    return Collections.unmodifiableList(result);
  }

  private static void validateTerminationStoreSnapshotReferences(
      TerminationStoreSnapshotWireV1 snapshot, String label) {
    validateTerminationRecordSeries(snapshot.priceRecords(), label);
    Map<String, TerminationExecutionPlanWireV1> plans =
        new LinkedHashMap<String, TerminationExecutionPlanWireV1>();
    Map<String, TerminationPriceRecordWireV1> records =
        new LinkedHashMap<String, TerminationPriceRecordWireV1>();
    Map<String, TerminationLiquidityQuoteWireV1> quotes =
        new LinkedHashMap<String, TerminationLiquidityQuoteWireV1>();
    Map<String, TerminationExecutionBatchWireV1> batches =
        new LinkedHashMap<String, TerminationExecutionBatchWireV1>();
    Map<String, TerminationSettlementCashflowWireV1> cashflows =
        new LinkedHashMap<String, TerminationSettlementCashflowWireV1>();
    Map<String, TerminationExecutionQueueWireV1> queues =
        new LinkedHashMap<String, TerminationExecutionQueueWireV1>();
    for (TerminationExecutionPlanWireV1 plan : snapshot.plans()) {
      plans.put(plan.planId(), plan);
    }
    for (TerminationPriceRecordWireV1 record : snapshot.priceRecords()) {
      records.put(record.recordId(), record);
    }
    for (TerminationLiquidityQuoteWireV1 quote : snapshot.quotes()) {
      quotes.put(quote.quoteId(), quote);
      TerminationExecutionPlanWireV1 plan = plans.get(quote.planId());
      TerminationPriceRecordWireV1 record = records.get(quote.terminationPriceRecordId());
      if (plan == null
          || record == null
          || !quote.planHash().equals(plan.planHash())
          || !quote.terminationPriceRecordId().equals(plan.terminationPriceRecordId())
          || !quote.recordHash().equals(record.recordHash())
          || quote.recordVersion() != record.recordVersion()
          || !quote.recordSeriesId().equals(record.recordSeriesId())
          || quote.gameDay() != record.gameDay()
          || quote.collectionEndGameDay() != record.collectionEndGameDay()
          || !quote.sampleWindowHash().equals(record.sampleWindowHash())
          || quote.recordStateGeneration() != record.stateGeneration()) {
        throw formatFailure(label + " quote references do not close");
      }
    }
    for (TerminationExecutionPlanWireV1 plan : snapshot.plans()) {
      if (!records.containsKey(plan.terminationPriceRecordId())) {
        throw formatFailure(label + " plan references an absent price record");
      }
    }
    for (TerminationExecutionQueueWireV1 queue : snapshot.queues()) {
      queues.put(queue.queueId(), queue);
      if (!plans.containsKey(queue.planId()) || !records.containsKey(queue.priceRecordId())) {
        throw formatFailure(label + " queue references an absent plan or record");
      }
    }
    for (TerminationExecutionBatchWireV1 batch : snapshot.batches()) {
      batches.put(batch.batchId(), batch);
      TerminationLiquidityQuoteWireV1 quote = quotes.get(batch.quoteId());
      if (!plans.containsKey(batch.planId())
          || quote == null
          || quote.status() != TerminationLiquidityQuoteStatusV1.CERTIFIED
          || !batch.quoteHash().equals(quote.quoteHash())
          || !batch.accountId().equals(quote.accountId())
          || batch.settlementGameDay() != quote.settlementGameDay()
          || batch.stateGeneration() != quote.stateGeneration()
          || !batch.marketEvidenceHash().equals(quote.marketEvidenceHash())) {
        throw formatFailure(label + " batch references an absent plan or quote");
      }
    }
    for (TerminationSettlementCashflowWireV1 cashflow : snapshot.cashflows()) {
      cashflows.put(cashflow.cashflowId(), cashflow);
      TerminationExecutionPlanWireV1 plan = plans.get(cashflow.planId());
      TerminationLiquidityQuoteWireV1 quote = quotes.get(cashflow.quoteId());
      TerminationPriceRecordWireV1 record = records.get(cashflow.terminationPriceRecordId());
      if (plan == null
          || quote == null
          || record == null
          || !cashflow.planHash().equals(plan.planHash())
          || !cashflow.quoteHash().equals(quote.quoteHash())
          || !cashflow.terminationPriceRecordId().equals(quote.terminationPriceRecordId())
          || !cashflow.accountId().equals(quote.accountId())
          || cashflow.settlementGameDay() != quote.settlementGameDay()
          || cashflow.stateGeneration() != quote.stateGeneration()) {
        throw formatFailure(label + " cashflow references an absent plan, quote, or record");
      }
      TerminationExecutionBatchWireV1 closingBatch = null;
      for (TerminationExecutionBatchWireV1 candidate : snapshot.batches()) {
        if (candidate.settlementCashflowId().equals(cashflow.cashflowId())) {
          if (closingBatch != null) {
            throw formatFailure(label + " multiple batches reference one cashflow");
          }
          closingBatch = candidate;
        }
      }
      if (closingBatch == null
          || closingBatch.cashflowVersion() != cashflow.cashflowVersion()
          || closingBatch.batchSequence() != cashflow.batchSequence()
          || !closingBatch.cashflowPayloadHash().equals(cashflow.cashflowPayloadHash())
          || !closingBatch
              .terminationBatchIdentityHash()
              .equals(cashflow.terminationBatchIdentityHash())
          || !closingBatch.ledgerTransactionId().equals(cashflow.ledgerTransactionId())) {
        throw formatFailure(label + " batch and cashflow closure is inconsistent");
      }
    }
    Set<String> idempotencyKeys = new LinkedHashSet<String>();
    for (TerminationSettlementEntryWireV1 entry : snapshot.settlementEntries()) {
      TerminationSettlementCommandWireV1 command = entry.command();
      TerminationExecutionPlanWireV1 plan = plans.get(command.planId());
      TerminationLiquidityQuoteWireV1 quote = quotes.get(command.quoteId());
      if (!idempotencyKeys.add(command.idempotencyKey())
          || plan == null
          || quote == null
          || !command.quoteHash().equals(quote.quoteHash())
          || !command.accountId().equals(quote.accountId())
          || !command.instrumentId().equals(quote.instrumentId())
          || !command.expectedMarketEvidenceHash().equals(quote.marketEvidenceHash())
          || command.settlementGameDay() != quote.settlementGameDay()
          || command.stateGeneration() != quote.stateGeneration()) {
        throw formatFailure(label + " settlement entry references do not close");
      }
      if (entry.result().status() == TerminationSettlementStatusV1.APPLIED
          || entry.result().status() == TerminationSettlementStatusV1.REPLAYED) {
        TerminationExecutionBatchWireV1 batch = batches.get(entry.result().batchId().orElse(null));
        TerminationSettlementCashflowWireV1 cashflow =
            cashflows.get(entry.result().cashflowId().orElse(null));
        TerminationExecutionQueueWireV1 queue = queues.get(entry.result().queueId().orElse(null));
        if (batch == null
            || cashflow == null
            || queue == null
            || !batch.accountId().equals(command.accountId())
            || !batch.planId().equals(command.planId())
            || !batch.quoteId().equals(command.quoteId())
            || !cashflow.accountId().equals(command.accountId())
            || !cashflow.planId().equals(command.planId())
            || !cashflow.quoteId().equals(command.quoteId())
            || !queue.accountId().equals(command.accountId())
            || !queue.planId().equals(command.planId())) {
          throw formatFailure(label + " settlement entry result references absent evidence");
        }
      }
    }
  }

  private static void validateTerminationRecordSeries(
      List<TerminationPriceRecordWireV1> records, String label) {
    Map<String, List<TerminationPriceRecordWireV1>> bySeries =
        new LinkedHashMap<String, List<TerminationPriceRecordWireV1>>();
    for (TerminationPriceRecordWireV1 record : records) {
      List<TerminationPriceRecordWireV1> values = bySeries.get(record.recordSeriesId());
      if (values == null) {
        values = new ArrayList<TerminationPriceRecordWireV1>();
        bySeries.put(record.recordSeriesId(), values);
      }
      values.add(record);
    }
    for (List<TerminationPriceRecordWireV1> series : bySeries.values()) {
      Collections.sort(
          series,
          new java.util.Comparator<TerminationPriceRecordWireV1>() {
            @Override
            public int compare(
                TerminationPriceRecordWireV1 left, TerminationPriceRecordWireV1 right) {
              return Long.compare(left.recordVersion(), right.recordVersion());
            }
          });
      for (int index = 0; index < series.size(); index++) {
        TerminationPriceRecordWireV1 record = series.get(index);
        if (record.recordVersion() != index + 1L) {
          throw formatFailure(label + " price-record series versions are not consecutive");
        }
        String expectedPrevious = index == 0 ? null : series.get(index - 1).recordId();
        if (!Objects.equals(record.supersedesRecordId().orElse(null), expectedPrevious)) {
          throw formatFailure(label + " price-record supersedes chain does not close");
        }
      }
    }
  }

  private static void requireCanonicalTerminationStoreOrder(
      List<TerminationLiquidityQuoteWireV1> quotes,
      List<TerminationPriceRecordWireV1> records,
      List<TerminationExecutionPlanWireV1> plans,
      List<TerminationExecutionQueueWireV1> queues,
      List<TerminationExecutionBatchWireV1> batches,
      List<TerminationSettlementCashflowWireV1> cashflows,
      List<TerminationSettlementEntryWireV1> entries) {
    for (int index = 1; index < quotes.size(); index++) {
      if (quotes.get(index - 1).quoteId().compareTo(quotes.get(index).quoteId()) >= 0) {
        throw formatFailure("termination store quotes are not strictly ordered");
      }
    }
    for (int index = 1; index < records.size(); index++) {
      if (records.get(index - 1).recordId().compareTo(records.get(index).recordId()) >= 0) {
        throw formatFailure("termination store price records are not strictly ordered");
      }
    }
    for (int index = 1; index < plans.size(); index++) {
      if (plans.get(index - 1).planId().compareTo(plans.get(index).planId()) >= 0) {
        throw formatFailure("termination store plans are not strictly ordered");
      }
    }
    for (int index = 1; index < entries.size(); index++) {
      if (entries
              .get(index - 1)
              .command()
              .idempotencyKey()
              .compareTo(entries.get(index).command().idempotencyKey())
          >= 0) {
        throw formatFailure("termination store settlement entries are not strictly ordered");
      }
    }
    for (int index = 1; index < queues.size(); index++) {
      TerminationExecutionQueueWireV1 previous = queues.get(index - 1);
      TerminationExecutionQueueWireV1 current = queues.get(index);
      if (compareTerminationQueueOrder(
              previous.planId(), previous.accountId(), current.planId(), current.accountId())
          >= 0) {
        throw formatFailure("termination store queues are not strictly ordered");
      }
    }
    for (int index = 1; index < batches.size(); index++) {
      TerminationExecutionBatchWireV1 previous = batches.get(index - 1);
      TerminationExecutionBatchWireV1 current = batches.get(index);
      int order =
          compareTerminationQueueOrder(
              previous.planId(), previous.accountId(), current.planId(), current.accountId());
      if (order > 0
          || (order == 0
              && (previous.batchSequence() > current.batchSequence()
                  || (previous.batchSequence() == current.batchSequence()
                      && previous.batchId().compareTo(current.batchId()) >= 0)))) {
        throw formatFailure("termination store batches are not strictly ordered");
      }
    }
    for (int index = 1; index < cashflows.size(); index++) {
      TerminationSettlementCashflowWireV1 previous = cashflows.get(index - 1);
      TerminationSettlementCashflowWireV1 current = cashflows.get(index);
      int order =
          compareTerminationQueueOrder(
              previous.planId(), previous.accountId(), current.planId(), current.accountId());
      if (order > 0
          || (order == 0
              && (previous.batchSequence() > current.batchSequence()
                  || (previous.batchSequence() == current.batchSequence()
                      && previous.cashflowId().compareTo(current.cashflowId()) >= 0)))) {
        throw formatFailure("termination store cashflows are not strictly ordered");
      }
    }
  }

  private static int compareTerminationQueueOrder(
      String leftPlanId, String leftAccountId, String rightPlanId, String rightAccountId) {
    int length = Integer.compare(leftPlanId.length(), rightPlanId.length());
    if (length != 0) {
      return length;
    }
    int plan = leftPlanId.compareTo(rightPlanId);
    return plan != 0 ? plan : leftAccountId.compareTo(rightAccountId);
  }

  private static void requireExecutionQuerySubset(
      List<TerminationExecutionQueueWireV1> queues,
      List<TerminationExecutionBatchWireV1> batches,
      List<TerminationSettlementCashflowWireV1> cashflows,
      TerminationStoreSnapshotWireV1 snapshot) {
    for (TerminationExecutionQueueWireV1 value : queues) {
      if (snapshot.queues().stream()
          .noneMatch(candidate -> candidate.json().equals(value.json()))) {
        throw envelopeFailure("termination queue query differs from the full snapshot");
      }
    }
    for (TerminationExecutionBatchWireV1 value : batches) {
      if (snapshot.batches().stream()
          .noneMatch(candidate -> candidate.json().equals(value.json()))) {
        throw envelopeFailure("termination batch query differs from the full snapshot");
      }
    }
    for (TerminationSettlementCashflowWireV1 value : cashflows) {
      if (snapshot.cashflows().stream()
          .noneMatch(candidate -> candidate.json().equals(value.json()))) {
        throw envelopeFailure("termination cashflow query differs from the full snapshot");
      }
    }
  }

  private static boolean containsBatch(
      List<TerminationExecutionBatchWireV1> values, String batchId) {
    for (TerminationExecutionBatchWireV1 value : values) {
      if (value.batchId().equals(batchId)) {
        return true;
      }
    }
    return false;
  }

  private static boolean containsEvent(
      List<TerminationEventWireV1> values, TerminationEventWireV1 expected) {
    for (TerminationEventWireV1 value : values) {
      if (value.eventId().equals(expected.eventId())
          && value.idempotencyKey().equals(expected.idempotencyKey())
          && value.companyId().equals(expected.companyId())
          && value.instrumentId().equals(expected.instrumentId())
          && value.kind() == expected.kind()
          && value.gameDay() == expected.gameDay()
          && value.companyStateHash().equals(expected.companyStateHash())
          && value.sourceEvidenceHash().equals(expected.sourceEvidenceHash())
          && value.feePolicyHash().equals(expected.feePolicyHash())
          && value.terminationFeeMinorUnits() == expected.terminationFeeMinorUnits()
          && value.eventHash().equals(expected.eventHash())) {
        return true;
      }
    }
    return false;
  }

  private static boolean containsPriceRecord(
      List<TerminationPriceRecordWireV1> values, TerminationPriceRecordWireV1 expected) {
    for (TerminationPriceRecordWireV1 value : values) {
      if (value.recordId().equals(expected.recordId()) && value.json().equals(expected.json())) {
        return true;
      }
    }
    return false;
  }

  private static boolean containsPlan(
      List<TerminationExecutionPlanWireV1> values, TerminationExecutionPlanWireV1 expected) {
    for (TerminationExecutionPlanWireV1 value : values) {
      if (value.planId().equals(expected.planId()) && value.json().equals(expected.json())) {
        return true;
      }
    }
    return false;
  }

  private static boolean containsQuote(
      List<TerminationLiquidityQuoteWireV1> values, TerminationLiquidityQuoteWireV1 expected) {
    for (TerminationLiquidityQuoteWireV1 value : values) {
      if (value.quoteId().equals(expected.quoteId()) && value.json().equals(expected.json())) {
        return true;
      }
    }
    return false;
  }

  private static boolean containsSettlementEntry(
      List<TerminationSettlementEntryWireV1> values,
      TerminationSettlementCommandWireV1 command,
      TerminationSettlementResultWireV1 result) {
    if (command == null || result == null) {
      return false;
    }
    for (TerminationSettlementEntryWireV1 value : values) {
      if (value.command().json().equals(command.json())
          && value.result().json().equals(result.json())) {
        return true;
      }
    }
    return false;
  }

  private static boolean containsCashflow(
      List<TerminationSettlementCashflowWireV1> values, String cashflowId) {
    for (TerminationSettlementCashflowWireV1 value : values) {
      if (value.cashflowId().equals(cashflowId)) {
        return true;
      }
    }
    return false;
  }

  private static boolean containsQueue(
      List<TerminationExecutionQueueWireV1> values, String queueId) {
    for (TerminationExecutionQueueWireV1 value : values) {
      if (value.queueId().equals(queueId)) {
        return true;
      }
    }
    return false;
  }

  private static Map<String, Object> canonicalTerminationWireObject(String source, String label) {
    String checked = requireText(source, label);
    if (!checked.equals(checked.trim())) {
      throw formatFailure(label + " must not contain outer whitespace");
    }
    Map<String, Object> parsed = strictObject(checked, label);
    if (!JsonWrite.write(parsed).equals(checked)) {
      throw formatFailure(label + " must use canonical JSON spelling");
    }
    return parsed;
  }

  private static String nullableSha256(Map<String, Object> object, String field) {
    String value = nullableNonBlankText(object, field);
    if (value == null) {
      return null;
    }
    if (!value.matches("[0-9a-f]{64}")) {
      throw formatFailure(field + " must be a lower-case SHA-256");
    }
    return value;
  }

  private static Long nullableNonNegativeU32(Map<String, Object> object, String field) {
    Long value = nullableLong(object, field);
    if (value == null) {
      return null;
    }
    if (value.longValue() < 0L || value.longValue() > 0xffff_ffffL) {
      throw formatFailure(field + " must be an unsigned 32-bit integer");
    }
    return value;
  }

  private static Long nullablePositiveU32(Map<String, Object> object, String field) {
    Long value = nullableNonNegativeU32(object, field);
    if (value != null && value.longValue() == 0L) {
      throw formatFailure(field + " must be positive");
    }
    return value;
  }

  private static <T extends Enum<T>> T nullableEnumValue(
      Class<T> type, Map<String, Object> object, String field, String label) {
    String value = nullableText(object, field);
    return value == null ? null : enumValue(type, value, label);
  }

  private static Long nullableNonNegativeLong(Map<String, Object> value, String field) {
    Long raw = nullableLong(value, field);
    if (raw != null && raw.longValue() < 0L) {
      throw envelopeFailure(field + " must be non-negative");
    }
    return raw;
  }

  private static List<Long> requiredNonNegativeLongList(
      Map<String, Object> value, String field, String label) {
    Object raw = value.get(field);
    if (!(raw instanceof List)) {
      throw envelopeFailure(label + " must be a JSON array");
    }
    List<?> encoded = (List<?>) raw;
    List<Long> result = new ArrayList<Long>(encoded.size());
    for (Object item : encoded) {
      if (!(item instanceof Long) || ((Long) item).longValue() < 0L) {
        throw envelopeFailure(label + " must contain non-negative integers");
      }
      result.add((Long) item);
    }
    return Collections.unmodifiableList(result);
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", expectedGeneration.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.put("accountId", accountId);
    request.put("instrumentId", instrumentId);
    request.put("orderId", orderId);
    LiveRuntimeEnvelopeV1 response =
        invoke(() -> transport.readView(handleId, JsonWrite.write(request)), "readView");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.READ_VIEW);
    ReadViewResultV1 result =
        parseReadView(
            requireResult(response), response.observation, accountId, instrumentId, orderId);
    requireUnchangedObservation(response.observation);
    return result;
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", expectedGeneration.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.put("accountId", accountId);
    request.put("riskPolicyId", riskPolicyId);
    if (includeRiskAccountProjection) {
      request.put("includeRiskAccountProjection", Boolean.TRUE);
      request.put("borrowInstrumentId", borrowInstrumentId);
    }
    LiveRuntimeEnvelopeV1 response =
        invoke(() -> transport.readRisk(handleId, JsonWrite.write(request)), "readRisk");
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.RISK_AVAILABLE
        && response.status != LiveRuntimeEnvelopeV1.StatusV1.RISK_UNAVAILABLE) {
      throw unexpectedStatus(response, "readRisk");
    }
    RiskReadResultV1 result =
        parseRiskRead(
            response.status,
            requireResult(response),
            response.observation,
            accountId,
            riskPolicyId,
            includeRiskAccountProjection,
            borrowInstrumentId);
    requireUnchangedObservation(response.observation);
    return result;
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", expectedGeneration.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.put("instrumentId", query.instrumentId());
    request.put("role", query.role().name());
    request.put("income", metricRequest(query.income()));
    request.put("upkeep", metricRequest(query.upkeep()));
    request.put("sharesOutstandingUnits", Long.valueOf(query.sharesOutstandingUnits()));
    request.put("minimumMarketCapCredits", Long.valueOf(query.minimumMarketCapCredits()));
    request.put("maximumMarketCapCredits", Long.valueOf(query.maximumMarketCapCredits()));
    request.put("tickSizeRaw", Long.valueOf(query.tickSize().raw()));
    request.put("currentPriceRaw", Long.valueOf(query.currentPrice().raw()));
    request.put("disruption", disruptionRequest(query.disruption()));
    request.put("gameDay", Long.valueOf(query.gameDay()));
    request.put("signals", signalsRequest(query.signals()));
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.readCompanyValuation(handleId, JsonWrite.write(request)),
            "readCompanyValuation");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.COMPANY_VALUATION);
    CompanyValuationReadViewV1 result = parseCompanyValuation(requireResult(response), query);
    requireUnchangedObservation(response.observation);
    return result;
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", expectedGeneration.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.put("accountId", accountId);
    request.put("instrumentId", instrumentId);
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.readBorrowPools(handleId, JsonWrite.write(request)), "readBorrowPools");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.BORROW_POOLS);
    List<StockBorrowPoolViewV1> result =
        parseBorrowPools(requireResult(response), accountId, instrumentId);
    requireUnchangedObservation(response.observation);
    return Collections.unmodifiableList(new ArrayList<StockBorrowPoolViewV1>(result));
  }

  /**
   * 在当前 observation fence 下预留影子保证金容量。
   *
   * @param accountId 所属账户
   * @param command 已静态校验的预占命令
   * @return 强类型预占结果
   */
  public MarginCapacityMutationResultV1 reserveMarginCapacity(
      String accountId, MarginCapacityReserveCommandV1 command) {
    return reserveMarginCapacity(accountId, command, currentSequence());
  }

  /**
   * 在显式 sequence fence 下预留影子保证金容量。
   *
   * @param accountId 所属账户
   * @param command 已静态校验的预占命令
   * @param expectedSequence 显式 sequence fence
   * @return 强类型预占结果
   */
  public MarginCapacityMutationResultV1 reserveMarginCapacity(
      String accountId, MarginCapacityReserveCommandV1 command, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    String requiredAccountId = requireText(accountId, "accountId");
    Objects.requireNonNull(command, "command");
    requireNonNegative(expectedSequence, "expectedSequence");
    Map<String, Object> commandJson = new LinkedHashMap<String, Object>();
    commandJson.put("reservationId", command.reservationId());
    commandJson.put("orderId", command.orderId());
    commandJson.put("instrumentId", command.instrumentId());
    commandJson.put("amountMinorUnits", Long.valueOf(command.amount().minorUnits()));
    commandJson.put("accountLedgerVersion", Long.valueOf(command.accountLedgerVersion()));
    commandJson.put("createdTick", Long.valueOf(command.createdTick()));
    commandJson.put("commandId", command.commandId());
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.put("accountId", requiredAccountId);
    request.put("command", commandJson);
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.reserveMarginCapacity(handleId, JsonWrite.write(request)),
            "reserveMarginCapacity");
    return parseMarginCapacityMutation(
        response, expectedSequence, requiredAccountId, command, null);
  }

  /**
   * 在当前 observation fence 下结算影子保证金容量预占。
   *
   * @param accountId 所属账户
   * @param command 已静态校验的结算命令
   * @return 强类型结算结果
   */
  public MarginCapacityMutationResultV1 settleMarginCapacity(
      String accountId, MarginCapacitySettleCommandV1 command) {
    return settleMarginCapacity(accountId, command, currentSequence());
  }

  /**
   * 在显式 sequence fence 下结算影子保证金容量预占。
   *
   * @param accountId 所属账户
   * @param command 已静态校验的结算命令
   * @param expectedSequence 显式 sequence fence
   * @return 强类型结算结果
   */
  public MarginCapacityMutationResultV1 settleMarginCapacity(
      String accountId, MarginCapacitySettleCommandV1 command, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    String requiredAccountId = requireText(accountId, "accountId");
    Objects.requireNonNull(command, "command");
    requireNonNegative(expectedSequence, "expectedSequence");
    Map<String, Object> commandJson = new LinkedHashMap<String, Object>();
    commandJson.put("reservationId", command.reservationId());
    commandJson.put(
        "consumedAmountMinorUnits", Long.valueOf(command.consumedAmount().minorUnits()));
    commandJson.put("settlementTick", Long.valueOf(command.settlementTick()));
    commandJson.put("commandId", command.commandId());
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.put("accountId", requiredAccountId);
    request.put("command", commandJson);
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.settleMarginCapacity(handleId, JsonWrite.write(request)),
            "settleMarginCapacity");
    return parseMarginCapacityMutation(
        response, expectedSequence, requiredAccountId, null, command);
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", expectedGeneration.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.put("accountId", accountId);
    request.put("lifecycleMarkets", lifecycleMarketsRequest(lifecycleMarkets));
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.accountSnapshot(handleId, JsonWrite.write(request)), "accountSnapshot");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.ACCOUNT_SNAPSHOT);
    CashTradingAccountReadViewV1 result =
        parseAccountSnapshot(requireResult(response), response.observation, accountId);
    requireUnchangedObservation(response.observation);
    return result;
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", expectedGeneration.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.put("accountId", accountId);
    request.put("instrumentId", instrumentId);
    request.put("orderId", orderId);
    request.put("scope", scope.name());
    LiveRuntimeEnvelopeV1 response =
        invoke(() -> transport.orderSnapshot(handleId, JsonWrite.write(request)), "orderSnapshot");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.ORDER_SNAPSHOT);
    CashTradingOrderReadViewV1 result =
        parseOrderSnapshot(
            requireResult(response), response.observation, accountId, instrumentId, orderId, scope);
    requireUnchangedObservation(response.observation);
    return result;
  }

  /**
   * 读取同一 committed observation 的宿主视图；读取不推进 sequence。
   *
   * @param requestJson 严格 JSON 的 ABI115 请求，原样透传给 Rust
   * @return 已校验的市场、账户、订单、风险与 side domain 视图
   */
  public CommittedHostViewResultV1 readCommittedHostView(String requestJson) {
    requireOwnerThread();
    requireOpen();
    String request = requireStrictJsonObjectText(requestJson, "readCommittedHostView request");
    String requestedAccountId = requireHostViewRequestAccountId(request);
    HostEnvelopeV1 response =
        invokeHost(
            () -> transport.readCommittedHostView(handleId, request), "readCommittedHostView");
    requireHostStatus(response, HostStatusV1.COMMITTED_HOST_VIEW);
    requireUnchangedObservation(response.observation);
    return parseCommittedHostViewResult(response, requestedAccountId);
  }

  /**
   * 使用当前 generation 和显式 sequence 栅栏读取 committed 宿主视图。
   *
   * @param accountId 已提交账户身份
   * @param expectedSequence 最后观察到的 sequence
   * @return 已校验的提交视图
   */
  public CommittedHostViewResultV1 readCommittedHostView(String accountId, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    requireText(accountId, "accountId");
    requireNonNegative(expectedSequence, "expectedSequence");
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("schemaVersion", Integer.valueOf(1));
    request.put("accountId", accountId);
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    return readCommittedHostView(JsonWrite.write(request));
  }

  /**
   * 在活动 handle 上原子观察一个公司日。
   *
   * @param requestJson 严格 JSON 的 ABI116 请求，原样透传给 Rust
   * @return 已校验的公司日结果与提交后的 observation
   */
  public CompanyDayResultV1 observeCompanyDay(String requestJson) {
    requireOwnerThread();
    requireOpen();
    String request = requireStrictJsonObjectText(requestJson, "observeCompanyDay request");
    HostEnvelopeV1 response =
        invokeHost(() -> transport.observeCompanyDay(handleId, request), "observeCompanyDay");
    requireHostStatus(response, HostStatusV1.COMPANY_DAY_RESULT);
    CompanyDayResultV1 result = parseCompanyDayResult(response);
    requireMutationObservation(
        response.observation, result.status() == CompanyDayMutationStatusV1.APPLIED, false);
    observation = response.observation;
    return result;
  }

  /**
   * 在单一 committed 市场 owner 上原子推进会话。
   *
   * @param requestJson 严格 JSON 的 ABI117 请求，原样透传给 Rust
   * @return 已校验的 APPLIED、REPLAYED 或 REJECTED 推进结果
   */
  public AdvanceMarketSessionResultV1 advanceMarketSession(String requestJson) {
    requireOwnerThread();
    requireOpen();
    String request = requireStrictJsonObjectText(requestJson, "advanceMarketSession request");
    Map<String, Object> fields = strictObject(request, "advanceMarketSession request");
    requireRequiredKeys(
        fields, MARKET_ADVANCE_REQUEST_REQUIRED_FIELDS, "advanceMarketSession request");
    requireAllowedKeys(
        fields, MARKET_ADVANCE_REQUEST_ALLOWED_FIELDS, "advanceMarketSession request");
    if (requiredPositiveU32(fields, "schemaVersion") != 1L) {
      throw formatFailure("advanceMarketSession schemaVersion must be 1");
    }
    String requestId = nullableNonBlankText(fields, "requestId");
    String generation =
        requireText(requiredText(fields, "expectedGeneration"), "expectedGeneration");
    long expectedSequence = requiredNonNegativeLong(fields, "expectedSequence");
    if (!generation.equals(observation.generation.value())
        || expectedSequence != observation.sequence) {
      throw stateFenceFailure("advanceMarketSession request fence is stale");
    }
    LiveRuntimeEnvelopeV1 response =
        invoke(() -> transport.advanceMarketSession(handleId, request), "advanceMarketSession");
    if (response.status == LiveRuntimeEnvelopeV1.StatusV1.REJECTED) {
      Map<String, Object> result = requireResult(response);
      requireExactKeys(result, MARKET_ADVANCE_REJECTION_FIELDS, "market advance rejection");
      if (!"REJECTED".equals(requiredText(result, "status"))) {
        throw envelopeFailure("market advance rejected result status is invalid");
      }
      String resultRequestId = requireText(requiredText(result, "requestId"), "requestId");
      if (requestId != null && !requestId.equals(resultRequestId)) {
        throw envelopeFailure("market advance rejection requestId differs from the request");
      }
      String reasonCode = requireVisibleText(requiredText(result, "reasonCode"), "reasonCode", 96);
      String resultDiagnosticCode =
          requireVisibleText(requiredText(result, "diagnosticCode"), "diagnosticCode", 128);
      String diagnostic = requireText(requiredText(result, "diagnostic"), "diagnostic");
      if (response.diagnosticCode == null
          || response.diagnosticCode.trim().isEmpty()
          || !response.diagnosticCode.equals(resultDiagnosticCode)) {
        throw envelopeFailure("market advance rejection diagnostic codes disagree");
      }
      requireUnchangedObservation(response.observation);
      observation = response.observation;
      return AdvanceMarketSessionResultV1.rejected(
          response.observation, resultRequestId, reasonCode, resultDiagnosticCode, diagnostic);
    }
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.APPLIED
        && response.status != LiveRuntimeEnvelopeV1.StatusV1.REPLAYED) {
      throw unexpectedStatus(response, "APPLIED, REPLAYED, or REJECTED");
    }
    boolean applied = response.status == LiveRuntimeEnvelopeV1.StatusV1.APPLIED;
    AdvanceMarketSessionResultV1 result =
        parseAdvanceMarketSessionResult(
            requireResult(response), response.observation, requestId, applied);
    if (applied) {
      requireMutationObservation(response.observation, true, true);
    } else {
      requireMarketAdvanceReplayObservation(response.observation);
    }
    observation = response.observation;
    return result;
  }

  /**
   * 在活动 handle 上提交一条原子终止工作流写命令。
   *
   * <p>请求必须包含当前 generation 与 sequence。只有 APPLIED 会推进本地 observation 一序列； REPLAYED 和 REJECTED
   * 都必须保持同一已提交状态，错误信封不会更新本地 observation。
   *
   * @param requestJson 严格 JSON 的 ABI118 请求，原样透传给 Rust
   * @return 已校验的 APPLIED、REPLAYED 或 REJECTED 强类型结果
   */
  public TerminationCommandResultV1 terminationCommand(String requestJson) {
    requireOwnerThread();
    requireOpen();
    String request = requireStrictJsonObjectText(requestJson, "terminationCommand request");
    Map<String, Object> fields = strictObject(request, "terminationCommand request");
    TerminationActionV1 action = validateTerminationCommandRequest(fields);
    if (!observation.generation.value().equals(requiredText(fields, "expectedGeneration"))
        || requiredNonNegativeLong(fields, "expectedSequence") != observation.sequence) {
      throw stateFenceFailure("terminationCommand request fence is stale");
    }
    LiveRuntimeEnvelopeV1 response =
        invoke(() -> transport.terminationCommand(handleId, request), "terminationCommand");
    if (response.snapshotJson != null) {
      throw envelopeFailure("termination command response must not carry snapshotJson");
    }
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.APPLIED
        && response.status != LiveRuntimeEnvelopeV1.StatusV1.REPLAYED
        && response.status != LiveRuntimeEnvelopeV1.StatusV1.DEFERRED
        && response.status != LiveRuntimeEnvelopeV1.StatusV1.REJECTED) {
      throw unexpectedStatus(response, "APPLIED, REPLAYED, DEFERRED, or REJECTED");
    }
    if (response.status == LiveRuntimeEnvelopeV1.StatusV1.REJECTED
        && !"SXB-LIVE-COMMAND-REJECTED".equals(response.diagnosticCode)) {
      throw envelopeFailure("termination rejection diagnosticCode is invalid");
    }
    TerminationCommandResultV1 result = parseTerminationCommandResult(response, action);
    if (response.status == LiveRuntimeEnvelopeV1.StatusV1.APPLIED) {
      requireMutationObservation(response.observation, true, false);
      observation = response.observation;
    } else {
      requireMutationObservation(response.observation, false, false);
    }
    return result;
  }

  /**
   * 读取 committed 终止域摘要、完整快照与按身份查询结果。
   *
   * <p>该操作只有读语义：请求 fence 必须与本地 observation 一致，响应 observation 必须逐字段不变，调用后也不得推进本地 sequence。
   *
   * @param requestJson 严格 JSON 的 ABI119 请求，原样透传给 Rust
   * @return 已校验的终止摘要、快照和查询结果
   */
  public TerminationStateResultV1 readTerminationState(String requestJson) {
    requireOwnerThread();
    requireOpen();
    String request = requireStrictJsonObjectText(requestJson, "readTerminationState request");
    Map<String, Object> fields = strictObject(request, "readTerminationState request");
    TerminationStateRequestContext requestContext = validateTerminationStateRequest(fields);
    LiveRuntimeEnvelopeV1 response =
        invoke(() -> transport.readTerminationState(handleId, request), "readTerminationState");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.TERMINATION_STATE);
    if (response.snapshotJson != null) {
      throw envelopeFailure("termination state response must not carry snapshotJson");
    }
    requireUnchangedObservation(response.observation);
    return parseTerminationStateResult(
        requireResult(response), response.observation, requestContext);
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("schemaVersion", Long.valueOf(1L));
    request.put("accountId", requiredAccountId);
    request.put("riskPolicyId", requiredRiskPolicy);
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(observation.sequence));
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.readHostRuntimeSnapshot(handleId, JsonWrite.write(request)),
            "readHostRuntimeSnapshot");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.HOST_RUNTIME_SNAPSHOT);
    if (response.snapshotJson != null) {
      throw envelopeFailure("host runtime snapshot must not carry snapshotJson");
    }
    requireUnchangedObservation(response.observation);
    return parseHostRuntimeSnapshotResult(response, requiredAccountId, requiredRiskPolicy);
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("schemaVersion", Long.valueOf(1L));
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(observation.sequence));
    request.put("instrumentId", requiredInstrument);
    request.put("maximumSamples", Integer.valueOf(maximumSamples));
    if (beforeDayId != null) {
      request.put("beforeDayId", beforeDayId);
      request.put("beforeTick", beforeTick);
    }
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.readHostRuntimePriceHistory(handleId, JsonWrite.write(request)),
            "readHostRuntimePriceHistory");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.HOST_RUNTIME_PRICE_HISTORY);
    if (response.snapshotJson != null) {
      throw envelopeFailure("host runtime price history must not carry snapshotJson");
    }
    requireUnchangedObservation(response.observation);
    return parseHostRuntimePriceHistoryResult(response, requiredInstrument, maximumSamples);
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("schemaVersion", Long.valueOf(1L));
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(observation.sequence));
    request.put("accountId", requiredAccount);
    request.put("instrumentId", requiredInstrument);
    request.put("idempotencyKey", requiredKey);
    LiveRuntimeEnvelopeV1 response =
        invoke(
            () -> transport.executeNpcTermination(handleId, JsonWrite.write(request)),
            "executeNpcTermination");
    if (response.snapshotJson != null) {
      throw envelopeFailure("NPC termination response must not carry snapshotJson");
    }
    LiveRuntimeEnvelopeV1.StatusV1 status = response.status;
    if (status != LiveRuntimeEnvelopeV1.StatusV1.APPLIED
        && status != LiveRuntimeEnvelopeV1.StatusV1.REPLAYED
        && status != LiveRuntimeEnvelopeV1.StatusV1.DEFERRED
        && status != LiveRuntimeEnvelopeV1.StatusV1.REJECTED
        && status != LiveRuntimeEnvelopeV1.StatusV1.CONFLICT
        && status != LiveRuntimeEnvelopeV1.StatusV1.RECOVERY_REQUIRED) {
      throw unexpectedStatus(
          response, "APPLIED, REPLAYED, DEFERRED, REJECTED, CONFLICT, or RECOVERY_REQUIRED");
    }
    if (status == LiveRuntimeEnvelopeV1.StatusV1.REJECTED
        && !"SXB-LIVE-COMMAND-REJECTED".equals(response.diagnosticCode)) {
      throw envelopeFailure("NPC termination rejection diagnosticCode is invalid");
    }
    TerminationSettlementResultV1 result =
        parseNpcTerminationReceipt(
            response, status, requiredAccount, requiredInstrument, requiredKey);
    requireMutationObservation(
        response.observation, status == LiveRuntimeEnvelopeV1.StatusV1.APPLIED, false);
    observation = response.observation;
    return result;
  }

  /**
   * 返回并验证一个 canonical 快照响应。
   *
   * @return 强类型快照结果
   */
  public SnapshotResultV1 snapshot() {
    requireOwnerThread();
    requireOpen();
    LiveRuntimeEnvelopeV1 response = invoke(() -> transport.snapshot(handleId), "snapshot");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.SNAPSHOT);
    requireUnchangedObservation(response.observation);
    SnapshotResultV1 snapshot = validateSnapshotEnvelopePayload(response);
    observation = response.observation;
    return snapshot;
  }

  /**
   * 导出完整 committed 状态的单个 sector_bourse.save 不透明快照文本。
   *
   * <p>该操作只读，不推进本地 observation；只有完整元数据和当前 observation 一致时才返回。
   *
   * @return 单 key 快照文本及其已校验元数据
   */
  public CommittedSnapshotExportResultV1 exportCommittedSnapshot() {
    requireOwnerThread();
    requireOpen();
    LiveRuntimeEnvelopeV1 response =
        invoke(() -> transport.exportCommittedSnapshot(handleId), "exportCommittedSnapshot");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.COMMITTED_SNAPSHOT);
    if (response.snapshotJson != null) {
      throw envelopeFailure("committed snapshot export response must not carry snapshotJson");
    }
    requireUnchangedObservation(response.observation);
    return parseCommittedSnapshotExportResult(requireResult(response), response.observation);
  }

  /** 在 owner 线程上只关闭一次原生 handle；重复调用保持幂等。 */
  @Override
  public void close() {
    requireOwnerThread();
    if (closed) {
      return;
    }
    LiveRuntimeEnvelopeV1 response = invoke(() -> transport.close(handleId), "close");
    requireStatus(response, LiveRuntimeEnvelopeV1.StatusV1.CLOSED);
    requireUnchangedObservation(response.observation);
    if (response.result != null || response.snapshotJson != null) {
      throw envelopeFailure("close response payload is invalid");
    }
    observation = response.observation;
    closed = true;
  }

  private OrderCommandResultV1 parseAndApplyOrderResult(
      LiveRuntimeEnvelopeV1 response,
      OrderOperation operation,
      OrderSubmissionCommandV1 submission,
      OrderCancelCommandV1 cancellation) {
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.APPLIED
        && response.status != LiveRuntimeEnvelopeV1.StatusV1.REPLAYED
        && response.status != LiveRuntimeEnvelopeV1.StatusV1.REJECTED) {
      throw unexpectedStatus(response, operation.label);
    }
    OrderCommandResultV1 result = parseOrderResult(requireResult(response), response.observation);
    if (response.status == LiveRuntimeEnvelopeV1.StatusV1.REJECTED
        && result.commandStatus != OrderCommandStatusV1.REJECTED
        && result.commandStatus != OrderCommandStatusV1.RECOVERY_REQUIRED) {
      throw envelopeFailure("rejected envelope requires a failed order result");
    }
    if (response.status == LiveRuntimeEnvelopeV1.StatusV1.REPLAYED
        && result.commandStatus != OrderCommandStatusV1.REPLAYED) {
      throw envelopeFailure("replayed envelope requires a replayed order result");
    }
    if (response.status == LiveRuntimeEnvelopeV1.StatusV1.APPLIED) {
      boolean validAppliedStatus =
          operation == OrderOperation.SUBMIT
              ? result.commandStatus == OrderCommandStatusV1.ACCEPTED
                  || result.commandStatus == OrderCommandStatusV1.UPDATED
              : result.commandStatus == OrderCommandStatusV1.CANCELLED
                  || result.commandStatus == OrderCommandStatusV1.EXPIRED
                  || result.commandStatus == OrderCommandStatusV1.UPDATED;
      if (!validAppliedStatus) {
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
    requireMutationObservation(
        response.observation, response.status == LiveRuntimeEnvelopeV1.StatusV1.APPLIED, false);
    observation = response.observation;
    return result;
  }

  private OrderPreviewResultV1 parsePreview(
      Map<String, Object> result,
      OrderSubmissionCommandV1 command,
      ObservationV1 responseObservation,
      ReservationKind expectedReservationKind) {
    requireExactKeys(result, PREVIEW_FIELDS, "preview result");
    String orderId = requiredText(result, "orderId");
    String accountId = requiredText(result, "accountId");
    String instrumentId = requiredText(result, "instrumentId");
    OrderSide side = enumValue(OrderSide.class, requiredText(result, "side"), "preview side");
    OrderType orderType =
        enumValue(OrderType.class, requiredText(result, "orderType"), "preview order type");
    Quantity requestedQuantity =
        positiveQuantity(requiredNonNegativeLong(result, "requestedQuantityUnits"));
    Price limitPrice = nullablePrice(result, "limitPriceRaw");
    Price referencePrice = positivePrice(requiredLong(result, "referencePriceRaw"));
    Price expectedFillPrice = positivePrice(requiredLong(result, "expectedFillPriceRaw"));
    long estimatedNotional = requiredNonNegativeLong(result, "estimatedNotionalMinorUnits");
    long estimatedFee = requiredNonNegativeLong(result, "estimatedFeeMinorUnits");
    long reservedCash = requiredNonNegativeLong(result, "reservedCashMinorUnits");
    boolean limitSatisfied = requiredBoolean(result, "limitSatisfied");
    ReservationV1 reservation =
        parseReservation(requiredObject(result, "reservation", "preview reservation"));
    MarginLongPreviewV1 marginLong = parseOptionalMarginLongPreview(result.get("marginLong"));
    if (!accountId.equals(command.accountId())
        || !instrumentId.equals(command.instrumentId())
        || side != command.side()
        || orderType != command.orderType()
        || !requestedQuantity.equals(command.requestedQuantity())
        || !Objects.equals(limitPrice, command.limitPrice().orElse(null))) {
      throw envelopeFailure("preview result does not match its command");
    }
    if (!reservation.orderId().equals(orderId)
        || !reservation.accountId().equals(accountId)
        || !reservation.instrumentId().equals(instrumentId)
        || !reservation.generationId().equals(command.generationId())
        || reservation.kind()
            != (side == OrderSide.BUY ? expectedReservationKind : ReservationKind.CLOSE_LONG)
        || !reservation.reservedQuantity().equals(requestedQuantity)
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
        || reservation.totalCashReservation().minorUnits() != reservedCash) {
      throw envelopeFailure("preview reservation does not match its command");
    }
    return new OrderPreviewResultV1(
        responseObservation,
        orderId,
        accountId,
        instrumentId,
        side,
        orderType,
        requestedQuantity,
        limitPrice,
        referencePrice,
        expectedFillPrice,
        estimatedNotional,
        estimatedFee,
        reservedCash,
        limitSatisfied,
        reservation,
        marginLong);
  }

  private static MarginLongPreviewV1 parseOptionalMarginLongPreview(Object encoded) {
    if (encoded == null) {
      return null;
    }
    if (!(encoded instanceof Map)) {
      throw formatFailure("margin long preview must be a JSON object");
    }
    @SuppressWarnings("unchecked")
    Map<String, Object> value = (Map<String, Object>) encoded;
    requireExactKeys(value, MARGIN_LONG_PREVIEW_FIELDS, "margin long preview");
    try {
      return new MarginLongPreviewV1(
          MarginLeverageV1.ofHalfUnits(
              Math.toIntExact(requiredPositiveLong(value, "leverageHalfUnits"))),
          Money.ofMinorUnits(requiredNonNegativeLong(value, "estimatedInitialMarginMinorUnits")),
          Money.ofMinorUnits(
              requiredNonNegativeLong(value, "estimatedMaintenanceMarginMinorUnits")),
          nonNegativeQuantity(requiredNonNegativeLong(value, "maxBuyQuantityUnits")),
          nullablePrice(value, "estimatedLiquidationPriceRaw"));
    } catch (LiveRuntimeClientException exception) {
      throw exception;
    } catch (RuntimeException exception) {
      throw envelopeFailure("margin long preview is invalid", exception);
    }
  }

  private static StockShortPreviewV1 parseShortPreview(
      Map<String, Object> result,
      OrderSubmissionCommandV1 command,
      ObservationV1 responseObservation) {
    requireExactKeys(result, SHORT_PREVIEW_FIELDS, "short preview result");
    String generation = requiredText(result, "generationId");
    String accountId = requiredText(result, "accountId");
    String instrumentId = requiredText(result, "instrumentId");
    long dayId = requiredNonNegativeLong(result, "dayId");
    long tick = requiredNonNegativeLong(result, "tick");
    OrderType orderType =
        enumValue(OrderType.class, requiredText(result, "orderType"), "short preview order type");
    long requestedQuantity = requiredPositiveMatchingQuantity(result, command);
    Long limitPrice = nullableLong(result, "limitPriceRaw");
    if (!generation.equals(responseObservation.generation.value())
        || !generation.equals(command.generationId().value())
        || !accountId.equals(command.accountId())
        || !instrumentId.equals(command.instrumentId())
        || orderType != command.orderType()
        || dayId != responseObservation.dayId
        || tick != responseObservation.tick
        || !Objects.equals(
            limitPrice,
            command.limitPrice().isPresent()
                ? Long.valueOf(command.limitPrice().get().raw())
                : null)) {
      throw envelopeFailure("short preview result does not match its command or observation");
    }
    String borrowPoolId = nullableNonBlankText(result, "borrowPoolId");
    String borrowPoolHash = nullableNonBlankText(result, "borrowPoolStateHash");
    Long borrowRate = nullableLong(result, "borrowDailyFeeRateBps");
    String riskStatus = nullableNonBlankText(result, "riskStatus");
    String riskReason = nullableNonBlankText(result, "riskReasonCode");
    String reason = nullableNonBlankText(result, "reasonCode");
    if ((borrowPoolId == null) != (borrowPoolHash == null)
        || (borrowPoolId == null) != (borrowRate == null)) {
      throw envelopeFailure("short preview borrow fields disagree");
    }
    if (borrowPoolHash != null && !isLowerHex64(borrowPoolHash)) {
      throw envelopeFailure("short preview borrow pool hash is invalid");
    }
    try {
      return new StockShortPreviewV1(
          requiredText(result, "orderId"),
          accountId,
          instrumentId,
          generation,
          dayId,
          tick,
          orderType,
          requestedQuantity,
          limitPrice,
          requiredPositiveLong(result, "referencePriceRaw"),
          requiredPositiveLong(result, "expectedFillPriceRaw"),
          requiredBoolean(result, "limitSatisfied"),
          requiredNonNegativeLong(result, "grossProceedsMinorUnits"),
          requiredNonNegativeLong(result, "estimatedOrderFeeMinorUnits"),
          borrowPoolId,
          borrowPoolHash,
          borrowRate,
          requiredNonNegativeLong(result, "estimatedDailyBorrowFeeMinorUnits"),
          requiredNonNegativeLong(result, "availableBorrowUnits"),
          requiredNonNegativeLong(result, "cashFreeMinorUnits"),
          requiredNonNegativeLong(result, "estimatedInitialMarginMinorUnits"),
          requiredNonNegativeLong(result, "estimatedMaintenanceMarginMinorUnits"),
          requiredText(result, "riskPolicyId"),
          requiredText(result, "riskPolicyHash"),
          riskStatus,
          riskReason,
          requiredBoolean(result, "canOpen"),
          reason);
    } catch (IllegalArgumentException exception) {
      throw formatFailure("short preview result is invalid", exception);
    }
  }

  private static long requiredPositiveMatchingQuantity(
      Map<String, Object> result, OrderSubmissionCommandV1 command) {
    long quantity = requiredPositiveLong(result, "requestedQuantityUnits");
    if (quantity != command.requestedQuantity().units()) {
      throw envelopeFailure("short preview quantity differs from its command");
    }
    return quantity;
  }

  private static OrderCommandResultV1 parseOrderResult(
      Map<String, Object> result, ObservationV1 responseObservation) {
    OrderCommandStatusV1 commandStatus =
        enumValue(
            OrderCommandStatusV1.class,
            requiredText(result, "orderStatus"),
            "order command status");
    if (commandStatus == OrderCommandStatusV1.REJECTED
        || commandStatus == OrderCommandStatusV1.RECOVERY_REQUIRED) {
      String recoveryEvidence = null;
      if (commandStatus == OrderCommandStatusV1.RECOVERY_REQUIRED
          && result.keySet().equals(RECOVERY_ORDER_RESULT_FIELDS)) {
        recoveryEvidence = nullableNonBlankText(result, "recoveryEvidence");
        if (recoveryEvidence == null) {
          throw envelopeFailure("recovery-required result has blank evidence");
        }
      } else {
        requireExactKeys(result, REJECTED_ORDER_RESULT_FIELDS, "failed order result");
      }
      OrderReasonCode reasonCode = nullableReason(result, "reasonCode");
      if (reasonCode == null) {
        throw envelopeFailure("failed order result requires a reason");
      }
      return new OrderCommandResultV1(
          responseObservation, commandStatus, reasonCode, null, recoveryEvidence);
    }
    requireExactKeys(result, FULL_ORDER_RESULT_FIELDS, "full order result");
    OrderReasonCode reasonCode = nullableReason(result, "reasonCode");
    OrderV2 order = parseOrder(requiredObject(result, "order", "committed order"));
    Map<String, Object> reservationObject =
        nullableObject(result, "reservation", "committed reservation");
    ReservationV1 reservation =
        reservationObject == null ? null : parseReservation(reservationObject);
    List<OrderEventV1> events = new ArrayList<OrderEventV1>();
    for (Map<String, Object> event : requiredObjectList(result, "events", "order events")) {
      events.add(parseOrderEvent(event, order.orderId()));
    }
    OrderReadViewV1 readView;
    try {
      readView = new OrderReadViewV1(order, reservation, events);
    } catch (RuntimeException exception) {
      throw envelopeFailure("order read view is inconsistent", exception);
    }
    validateFullOrderReadView(readView, responseObservation);
    return new OrderCommandResultV1(responseObservation, commandStatus, reasonCode, readView, null);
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

  private static ReservationV1 parseReservation(Map<String, Object> value) {
    requireExactKeys(value, RESERVATION_FIELDS, "reservation");
    try {
      return new ReservationV1(
          requiredText(value, "reservationId"),
          requiredText(value, "accountId"),
          new GenerationId(requiredText(value, "generationId")),
          requiredText(value, "orderId"),
          requiredText(value, "instrumentId"),
          enumValue(ReservationKind.class, requiredText(value, "kind"), "reservation kind"),
          positiveQuantity(requiredNonNegativeLong(value, "reservedQuantityUnits")),
          positivePrice(requiredLong(value, "referencePriceRaw")),
          Money.ofMinorUnits(requiredNonNegativeLong(value, "marginAmountMinorUnits")),
          Money.ofMinorUnits(requiredNonNegativeLong(value, "feeBufferMinorUnits")),
          Money.ofMinorUnits(requiredNonNegativeLong(value, "impactBufferMinorUnits")),
          Money.ofMinorUnits(requiredNonNegativeLong(value, "cashBufferMinorUnits")),
          MarginLeverageV1.ofHalfUnits(
              Math.toIntExact(requiredPositiveLong(value, "marginLeverageHalfUnits"))),
          requiredText(value, "riskPolicyId"),
          requiredText(value, "riskPolicyHash"),
          requiredPositiveLong(value, "reservationVersion"),
          requiredNonNegativeLong(value, "createdMoment"),
          enumValue(ReservationState.class, requiredText(value, "state"), "reservation state"));
    } catch (LiveRuntimeClientException exception) {
      throw exception;
    } catch (RuntimeException exception) {
      throw envelopeFailure("reservation is invalid", exception);
    }
  }

  private static OrderV2 parseOrder(Map<String, Object> value) {
    requireExactKeys(value, ORDER_VIEW_FIELDS, "committed order");
    try {
      return new OrderV2(
          requiredText(value, "accountId"),
          new GenerationId(requiredText(value, "generationId")),
          requiredText(value, "orderId"),
          requiredText(value, "instrumentId"),
          enumValue(OrderType.class, requiredText(value, "orderType"), "order type"),
          enumValue(OrderSide.class, requiredText(value, "side"), "order side"),
          positiveQuantity(requiredNonNegativeLong(value, "requestedQuantityUnits")),
          nonNegativeQuantity(requiredNonNegativeLong(value, "remainingQuantityUnits")),
          nullablePrice(value, "limitPriceRaw"),
          nullablePrice(value, "triggerPriceRaw"),
          nullableRateBps(value, "protectionBps"),
          enumValue(TimeInForce.class, requiredText(value, "timeInForce"), "time in force"),
          enumValue(OrderStatus.class, requiredText(value, "status"), "order status"),
          nullableNonBlankText(value, "reservationId"),
          enumValue(OrderFillPolicy.class, requiredText(value, "fillPolicy"), "fill policy"),
          requiredPositiveLong(value, "version"),
          requiredText(value, "idempotencyKey"),
          requiredNonNegativeLong(value, "createdMoment"),
          requiredNonNegativeLong(value, "sequenceNo"),
          requiredNonNegativeLong(value, "globalSequenceNo"),
          nullableReason(value, "reasonCode"));
    } catch (LiveRuntimeClientException exception) {
      throw exception;
    } catch (RuntimeException exception) {
      throw envelopeFailure("committed order is invalid", exception);
    }
  }

  private static OrderEventV1 parseOrderEvent(Map<String, Object> value, String orderId) {
    requireExactKeys(value, ORDER_EVENT_FIELDS, "order event");
    try {
      return new OrderEventV1(
          requiredText(value, "eventId"),
          orderId,
          requiredPositiveLong(value, "orderSequence"),
          nullableOrderStatus(value, "fromStatus"),
          enumValue(OrderStatus.class, requiredText(value, "toStatus"), "event target status"),
          requiredNonNegativeLong(value, "tick"),
          nullableNonBlankText(value, "attemptId"),
          Money.ofMinorUnits(requiredLong(value, "reservationDeltaMinorUnits")),
          nullableNonBlankText(value, "tradeId"),
          nullableReason(value, "reasonCode"),
          requiredText(value, "correlationId"),
          nullableNonBlankText(value, "snapshotHash"));
    } catch (LiveRuntimeClientException exception) {
      throw exception;
    } catch (RuntimeException exception) {
      throw envelopeFailure("order event is invalid", exception);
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

  private static List<Map<String, Object>> lifecycleMarketsRequest(
      List<CashTradingAccountReadViewV1.LifecycleMarketContextV1> lifecycleMarkets) {
    List<Map<String, Object>> result = new ArrayList<Map<String, Object>>(lifecycleMarkets.size());
    for (CashTradingAccountReadViewV1.LifecycleMarketContextV1 context : lifecycleMarkets) {
      Objects.requireNonNull(context, "lifecycleMarket");
      Map<String, Object> value = new LinkedHashMap<String, Object>();
      value.put("instrumentId", context.instrumentId());
      value.put("marketStatus", context.marketStatus().name());
      value.put("marketAvailability", context.marketAvailability().name());
      value.put("companyPresent", Boolean.valueOf(context.companyPresent()));
      value.put(
          "companyLifecycle",
          context.companyLifecycle() == null ? null : context.companyLifecycle().name());
      value.put("companyListed", context.companyListed());
      result.add(value);
    }
    return result;
  }

  private static CashTradingAccountReadViewV1 parseAccountSnapshot(
      Map<String, Object> result, ObservationV1 responseObservation, String accountId) {
    requireExactKeys(result, ACCOUNT_SNAPSHOT_RESULT_FIELDS, "account snapshot result");
    if (!accountId.equals(requiredText(result, "accountId"))) {
      throw envelopeFailure("account snapshot result does not match its request");
    }
    Map<String, Object> cashObject = requiredObject(result, "cash", "account cash");
    long[] cash = parseCashBuckets(cashObject);
    long ledgerVersion = requiredNonNegativeLong(cashObject, "ledgerVersion");
    String ledgerHash = requiredText(cashObject, "ledgerHash");
    List<CashTradingAccountReadViewV1.PositionV1> positions =
        new ArrayList<CashTradingAccountReadViewV1.PositionV1>();
    String previousInstrument = null;
    for (Map<String, Object> value : requiredObjectList(result, "positions", "account positions")) {
      CashTradingAccountReadViewV1.PositionV1 position = parseAccountPosition(value);
      if (previousInstrument != null
          && previousInstrument.compareTo(position.instrumentId()) >= 0) {
        throw envelopeFailure("account positions are not strictly sorted by instrument");
      }
      previousInstrument = position.instrumentId();
      positions.add(position);
    }
    List<ReservationV1> reservations = new ArrayList<ReservationV1>();
    String previousReservation = null;
    for (Map<String, Object> value :
        requiredObjectList(result, "openReservations", "open reservations")) {
      ReservationV1 reservation = parseReservation(value);
      if (!reservation.accountId().equals(accountId)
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
        new ArrayList<CashTradingAccountReadViewV1.FillV1>();
    String previousFill = null;
    long previousFillTick = Long.MAX_VALUE;
    for (Map<String, Object> value :
        requiredObjectList(result, "recentFills", "recent account fills")) {
      CashTradingAccountReadViewV1.FillV1 fill = parseCoreFill(value);
      if (previousFillTick < fill.transactionTick()
          || (previousFillTick == fill.transactionTick()
              && previousFill != null
              && previousFill.compareTo(fill.fillId()) <= 0)) {
        throw envelopeFailure("recent fills are not in stable reverse order");
      }
      previousFillTick = fill.transactionTick();
      previousFill = fill.fillId();
      fills.add(fill);
    }
    if (fills.size() > 20) {
      throw envelopeFailure("account snapshot recent fills exceed the protocol limit");
    }
    List<AccountLedgerEventV1> ledgerEvents = new ArrayList<AccountLedgerEventV1>();
    String previousLedgerEvent = null;
    long previousLedgerDay = Long.MAX_VALUE;
    long previousLedgerTick = Long.MAX_VALUE;
    for (Map<String, Object> value :
        requiredObjectList(result, "recentLedgerEvents", "recent account ledger events")) {
      AccountLedgerEventV1 event = parseAccountLedgerEvent(value);
      if (previousLedgerDay < event.gameDay()
          || (previousLedgerDay == event.gameDay()
              && (previousLedgerTick < event.transactionTick()
                  || (previousLedgerTick == event.transactionTick()
                      && previousLedgerEvent != null
                      && previousLedgerEvent.compareTo(event.eventId()) <= 0)))) {
        throw envelopeFailure("recent ledger events are not in stable reverse order");
      }
      previousLedgerDay = event.gameDay();
      previousLedgerTick = event.transactionTick();
      previousLedgerEvent = event.eventId();
      ledgerEvents.add(event);
    }
    if (ledgerEvents.size() > 40) {
      throw envelopeFailure("account snapshot recent ledger events exceed the protocol limit");
    }
    CashTradingAccountReadViewV1.RealizedPnlV1 realizedPnl =
        parseCoreRealizedPnl(requiredObject(result, "realizedPnl", "account realized PnL"));
    AccountUnrealizedPnlReadViewV1 unrealizedPnlSummary =
        parseUnrealizedPnlSummary(
            requiredObject(result, "unrealizedPnlSummary", "account unrealized PnL summary"));
    List<CompanyLifecycleTerminalStatusReadViewV1> lifecycleTerminalStatuses =
        new ArrayList<CompanyLifecycleTerminalStatusReadViewV1>();
    String previousLifecycleInstrument = null;
    for (Map<String, Object> value :
        requiredObjectList(
            result, "lifecycleTerminalStatuses", "account lifecycle terminal statuses")) {
      CompanyLifecycleTerminalStatusReadViewV1 status = parseLifecycleTerminalStatus(value);
      if (previousLifecycleInstrument != null
          && previousLifecycleInstrument.compareTo(status.instrumentId()) >= 0) {
        throw envelopeFailure("lifecycle terminal statuses are not strictly sorted by instrument");
      }
      previousLifecycleInstrument = status.instrumentId();
      lifecycleTerminalStatuses.add(status);
    }
    Map<String, Object> evidenceObject = requiredObject(result, "evidence", "account evidence");
    requireExactKeys(evidenceObject, ACCOUNT_EVIDENCE_FIELDS, "account evidence");
    String source = requiredText(evidenceObject, "source");
    String snapshotStateHash = requiredText(evidenceObject, "snapshotStateHash");
    if (!"COMMITTED_LIVE_RUNTIME_STATE_HASH".equals(source)
        || !snapshotStateHash.equals(responseObservation.stateHash())) {
      throw envelopeFailure("account evidence identity differs from the response");
    }
    CashTradingAccountReadViewV1.EvidenceV1 evidence =
        new CashTradingAccountReadViewV1.EvidenceV1(source, snapshotStateHash);
    try {
      return new CashTradingAccountReadViewV1(
          coreObservation(responseObservation),
          accountId,
          Money.ofMinorUnits(cash[0]),
          Money.ofMinorUnits(cash[1]),
          Money.ofMinorUnits(cash[2]),
          Money.ofMinorUnits(cash[3]),
          Money.ofMinorUnits(cash[4]),
          Money.ofMinorUnits(cash[5]),
          positions,
          reservations,
          fills,
          realizedPnl,
          evidence,
          Long.valueOf(ledgerVersion),
          ledgerHash,
          ledgerEvents,
          unrealizedPnlSummary,
          lifecycleTerminalStatuses);
    } catch (RuntimeException exception) {
      throw envelopeFailure("account snapshot is inconsistent", exception);
    }
  }

  private static CompanyLifecycleTerminalStatusReadViewV1 parseLifecycleTerminalStatus(
      Map<String, Object> value) {
    requireExactKeys(value, LIFECYCLE_TERMINAL_STATUS_FIELDS, "lifecycle terminal status");
    String instrumentId = requiredText(value, "instrumentId");
    InstrumentStatus instrumentStatus =
        enumValue(
            InstrumentStatus.class,
            requiredText(value, "instrumentStatus"),
            "lifecycle instrument status");
    InstrumentAvailability availability =
        enumValue(
            InstrumentAvailability.class,
            requiredText(value, "availability"),
            "lifecycle availability");
    Long positionUnits = nullableLong(value, "positionUnits");
    long activeOrderCount = requiredNonNegativeLong(value, "activeOrderCount");
    boolean normallyTradable = requiredBoolean(value, "normallyTradable");
    boolean terminationPending = requiredBoolean(value, "terminationPending");
    Boolean hasResidualPosition = nullableBoolean(value, "hasResidualPosition").orElse(null);
    Boolean blockedByActiveOrders = nullableBoolean(value, "blockedByActiveOrders").orElse(null);
    Boolean cashSettlementReady = nullableBoolean(value, "cashSettlementReady").orElse(null);
    Boolean noResidualPosition = nullableBoolean(value, "noResidualPosition").orElse(null);
    boolean settled = requiredBoolean(value, "settled");
    try {
      return new CompanyLifecycleTerminalStatusReadViewV1(
          instrumentId,
          instrumentStatus,
          availability,
          positionUnits,
          activeOrderCount,
          normallyTradable,
          terminationPending,
          hasResidualPosition,
          blockedByActiveOrders,
          cashSettlementReady,
          noResidualPosition,
          settled);
    } catch (IllegalArgumentException exception) {
      throw envelopeFailure("lifecycle terminal status is inconsistent", exception);
    }
  }

  private static AccountUnrealizedPnlReadViewV1 parseUnrealizedPnlSummary(
      Map<String, Object> value) {
    requireExactKeys(value, UNREALIZED_PNL_SUMMARY_FIELDS, "unrealized PnL summary");
    List<AccountUnrealizedPnlReadViewV1.PositionV1> positions =
        new ArrayList<AccountUnrealizedPnlReadViewV1.PositionV1>();
    String previousInstrument = null;
    for (Map<String, Object> position :
        requiredObjectList(value, "positions", "unrealized PnL positions")) {
      requireExactKeys(position, UNREALIZED_PNL_POSITION_FIELDS, "unrealized PnL position");
      String instrumentId = requiredText(position, "instrumentId");
      if (previousInstrument != null && previousInstrument.compareTo(instrumentId) >= 0) {
        throw envelopeFailure("unrealized PnL positions are not strictly sorted");
      }
      previousInstrument = instrumentId;
      positions.add(
          new AccountUnrealizedPnlReadViewV1.PositionV1(
              instrumentId,
              nullableLong(position, "signedUnits"),
              nullableLong(position, "signedCostMinorUnits"),
              nullableLong(position, "lastMarkRaw"),
              nullableLong(position, "marketValueMinorUnits"),
              nullableLong(position, "unrealizedPnlMinorUnits"),
              requiredBoolean(position, "complete")));
    }
    AccountUnrealizedPnlReadViewV1.DirectionV1 direction =
        enumValue(
            AccountUnrealizedPnlReadViewV1.DirectionV1.class,
            requiredText(value, "direction"),
            "unrealized PnL direction");
    return new AccountUnrealizedPnlReadViewV1(
        positions,
        nullableLong(value, "totalUnrealizedPnlMinorUnits"),
        nullableLong(value, "totalCostBasisMinorUnits"),
        direction,
        requiredBoolean(value, "complete"),
        requiredText(value, "returnPercentText"));
  }

  private static CashTradingOrderReadViewV1 parseOrderSnapshot(
      Map<String, Object> result,
      ObservationV1 responseObservation,
      String accountId,
      String instrumentId,
      String orderId,
      CashTradingOrderScopeV1 requestedScope) {
    requireExactKeys(result, ORDER_SNAPSHOT_RESULT_FIELDS, "order snapshot result");
    if (!accountId.equals(requiredText(result, "accountId"))
        || !Objects.equals(instrumentId, nullableText(result, "instrumentId"))
        || !Objects.equals(orderId, nullableText(result, "orderId"))
        || requestedScope
            != enumValue(
                CashTradingOrderScopeV1.class,
                requiredText(result, "scope"),
                "order snapshot scope")) {
      throw envelopeFailure("order snapshot result does not match its request");
    }
    List<OrderReadViewV1> views = new ArrayList<OrderReadViewV1>();
    String previousOrder = null;
    for (Map<String, Object> value : requiredObjectList(result, "orders", "complete orders")) {
      requireExactKeys(value, ORDER_SNAPSHOT_ITEM_FIELDS, "complete order");
      OrderV2 order = parseOrder(requiredObject(value, "order", "complete order"));
      ReservationV1 reservation =
          nullableObject(value, "reservation", "complete order reservation") == null
              ? null
              : parseReservation(
                  requiredObject(value, "reservation", "complete order reservation"));
      List<OrderEventV1> events = new ArrayList<OrderEventV1>();
      for (Map<String, Object> event :
          requiredObjectList(value, "events", "complete order events")) {
        events.add(parseOrderEvent(event, order.orderId()));
      }
      if (!order.accountId().equals(accountId)
          || (instrumentId != null && !order.instrumentId().equals(instrumentId))
          || (orderId != null && !order.orderId().equals(orderId))
          || !scopeIncludes(requestedScope, order.status())) {
        throw envelopeFailure("complete order is outside the requested scope or ownership");
      }
      String sortKey = order.instrumentId() + "\u0000" + order.orderId();
      if (previousOrder != null && previousOrder.compareTo(sortKey) >= 0) {
        throw envelopeFailure("complete orders are not strictly sorted");
      }
      previousOrder = sortKey;
      OrderReadViewV1 view;
      try {
        view = new OrderReadViewV1(order, reservation, events);
      } catch (RuntimeException exception) {
        throw envelopeFailure("complete order view is inconsistent", exception);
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
    } catch (RuntimeException exception) {
      throw envelopeFailure("order snapshot is inconsistent", exception);
    }
  }

  private static long[] parseCashBuckets(Map<String, Object> value) {
    requireExactKeys(value, CASH_BUCKETS_FIELDS, "cash buckets");
    long free = requiredNonNegativeLong(value, "freeMinorUnits");
    long reserved = requiredNonNegativeLong(value, "reservedOrderMinorUnits");
    long restricted = requiredNonNegativeLong(value, "restrictedShortMinorUnits");
    long holdback = requiredNonNegativeLong(value, "settlementHoldbackMinorUnits");
    long payable = requiredNonNegativeLong(value, "payableReserveMinorUnits");
    long total = requiredNonNegativeLong(value, "totalMinorUnits");
    long expected;
    try {
      expected =
          Math.addExact(
              Math.addExact(Math.addExact(free, reserved), Math.addExact(restricted, holdback)),
              payable);
    } catch (ArithmeticException exception) {
      throw formatFailure("cash buckets overflow long", exception);
    }
    if (expected != total) {
      throw envelopeFailure("cash buckets do not equal their total");
    }
    return new long[] {free, reserved, restricted, holdback, payable, total};
  }

  private static CashTradingAccountReadViewV1.PositionV1 parseAccountPosition(
      Map<String, Object> value) {
    requireExactKeys(value, ACCOUNT_POSITION_FIELDS, "account position");
    String instrumentId = requiredText(value, "instrumentId");
    long quantity = requiredLong(value, "quantityUnits");
    long cost = requiredLong(value, "costMinorUnits");
    List<CashTradingAccountReadViewV1.LotV1> lots =
        new ArrayList<CashTradingAccountReadViewV1.LotV1>();
    String previousLot = null;
    for (Map<String, Object> lot : requiredObjectList(value, "lots", "position lots")) {
      CashTradingAccountReadViewV1.LotV1 parsed = parseAccountLot(lot);
      if (!instrumentId.equals(parsed.instrumentId())) {
        throw envelopeFailure("position lot has another instrument");
      }
      String key = parsed.openedTick() + "\u0000" + parsed.lotId();
      if (previousLot != null && previousLot.compareTo(key) >= 0) {
        throw envelopeFailure("position lots are not strictly sorted");
      }
      previousLot = key;
      lots.add(parsed);
    }
    if (lots.isEmpty()) {
      throw envelopeFailure("account position must materialize its lots");
    }
    try {
      return new CashTradingAccountReadViewV1.PositionV1(
          instrumentId, quantity, Money.ofMinorUnits(cost), lots.size(), lots);
    } catch (RuntimeException exception) {
      throw envelopeFailure("account position does not close", exception);
    }
  }

  private static AccountLedgerEventV1 parseAccountLedgerEvent(Map<String, Object> value) {
    requireExactKeys(value, ACCOUNT_LEDGER_EVENT_FIELDS, "account ledger event");
    String eventId = requiredText(value, "eventId");
    LedgerTransactionKind kind =
        enumValue(
            LedgerTransactionKind.class, requiredText(value, "kind"), "account ledger event kind");
    long gameDay = requiredNonNegativeLong(value, "gameDay");
    long transactionTick = requiredNonNegativeLong(value, "transactionTick");
    String instrumentId = nullableText(value, "instrumentId");
    Long quantityUnits = nullablePositiveLong(value, "quantityUnits");
    if (quantityUnits != null && instrumentId == null) {
      throw envelopeFailure("account ledger quantity requires an instrument");
    }
    return new AccountLedgerEventV1(
        eventId,
        kind,
        gameDay,
        transactionTick,
        instrumentId,
        quantityUnits,
        requiredLong(value, "cashMinorDelta"),
        requiredLong(value, "cashFreeMinorDelta"),
        requiredLong(value, "marginLoanMinorDelta"),
        requiredLong(value, "debtMinorDelta"),
        requiredLong(value, "realizedPnlMinorDelta"),
        requiredLong(value, "dividendIncomeMinorDelta"),
        requiredLong(value, "expenseMinorDelta"));
  }

  private static CashTradingAccountReadViewV1.LotV1 parseAccountLot(Map<String, Object> value) {
    requireExactKeys(value, ACCOUNT_LOT_FIELDS, "position lot");
    return new CashTradingAccountReadViewV1.LotV1(
        requiredText(value, "lotId"),
        requiredText(value, "instrumentId"),
        requiredLong(value, "signedQuantityUnits"),
        requiredNonNegativeLong(value, "openedTick"),
        Money.ofMinorUnits(requiredNonNegativeLong(value, "costPerUnitMinorUnits")),
        requiredText(value, "sourceFillId"));
  }

  private static CashTradingAccountReadViewV1.FillV1 parseCoreFill(Map<String, Object> value) {
    FillSummaryV1 fill = parseFillSummary(value);
    return new CashTradingAccountReadViewV1.FillV1(
        fill.fillId(),
        fill.orderId(),
        fill.instrumentId(),
        fill.side(),
        fill.gameDay(),
        fill.transactionTick(),
        fill.quantity(),
        fill.fillPrice(),
        fill.feeMinorUnits().isPresent() ? Long.valueOf(fill.feeMinorUnits().getAsLong()) : null,
        fill.realizedPnlMinorUnits().isPresent()
            ? Long.valueOf(fill.realizedPnlMinorUnits().getAsLong())
            : null,
        fill.positionEffect());
  }

  private static CashTradingAccountReadViewV1.RealizedPnlV1 parseCoreRealizedPnl(
      Map<String, Object> value) {
    RealizedPnlViewV1 pnl = parseRealizedPnl(value);
    return pnl.available()
        ? CashTradingAccountReadViewV1.RealizedPnlV1.available(
            pnl.valueMinorUnits().longValue(), pnl.source())
        : CashTradingAccountReadViewV1.RealizedPnlV1.unavailable(
            pnl.source(), pnl.unavailableReason());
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

  /** 从 canonical live snapshot 读取各工具当前日消耗。 */
  private static Map<String, Long> parseDayConsumed(String source) {
    Map<String, Object> root = strictObject(source, "snapshotJson");
    List<Map<String, Object>> values = requiredObjectList(root, "day_consumed", "day consumed");
    Map<String, Long> result = new LinkedHashMap<String, Long>();
    for (Map<String, Object> value : values) {
      String instrumentId = requiredText(value, "instrument_id");
      long consumed = requiredNonNegativeLong(value, "consumed_units");
      if (result.put(instrumentId, Long.valueOf(consumed)) != null) {
        throw formatFailure("snapshot contains duplicate day-consumed instrument");
      }
    }
    return Collections.unmodifiableMap(result);
  }

  /** 从轻量 day-consumed 投影读取各工具当前日消耗。 */
  private static Map<String, Long> parseDayConsumedProjection(Map<String, Object> result) {
    requireExactKeys(result, DAY_CONSUMED_RESULT_FIELDS, "day-consumed result");
    List<Map<String, Object>> values =
        requiredObjectList(result, "dayConsumed", "day-consumed result values");
    Map<String, Long> parsed = new LinkedHashMap<String, Long>();
    for (Map<String, Object> value : values) {
      requireExactKeys(value, DAY_CONSUMED_VALUE_FIELDS, "day-consumed result value");
      String instrumentId = requiredText(value, "instrumentId");
      long consumed = requiredNonNegativeLong(value, "consumedUnits");
      if (parsed.put(instrumentId, Long.valueOf(consumed)) != null) {
        throw formatFailure("day-consumed result contains a duplicate instrument");
      }
    }
    return Collections.unmodifiableMap(parsed);
  }

  /** 在 canonical snapshot 中查找账户已提交交易身份。 */
  private static boolean containsCommittedTransaction(
      String source, String accountId, String transactionId) {
    Map<String, Object> root = strictObject(source, "snapshotJson");
    Map<String, Object> ledger = requiredObject(root, "ledger", "ledger");
    for (Map<String, Object> account : requiredObjectList(ledger, "accounts", "ledger accounts")) {
      if (!accountId.equals(requiredText(account, "account_id"))) {
        continue;
      }
      for (Map<String, Object> transaction :
          requiredObjectList(account, "transactions", "ledger transactions")) {
        if (transactionId.equals(requiredText(transaction, "transaction_id"))) {
          return true;
        }
      }
      return false;
    }
    return false;
  }

  private static boolean scopeIncludes(CashTradingOrderScopeV1 scope, OrderStatus status) {
    return scope == CashTradingOrderScopeV1.ALL
        || (scope == CashTradingOrderScopeV1.ACTIVE && !status.isTerminal())
        || (scope == CashTradingOrderScopeV1.TERMINAL && status.isTerminal());
  }

  private static Map<String, Object> metricRequest(CompanyValuationQueryV1.MetricV1 metric) {
    Map<String, Object> value = new LinkedHashMap<String, Object>();
    value.put("knownSumMinorUnits", Long.valueOf(metric.knownSumMinorUnits()));
    value.put("sourceCount", Long.valueOf(metric.sourceCount()));
    value.put("presentSourceCount", Long.valueOf(metric.presentSourceCount()));
    return value;
  }

  private static Map<String, Object> disruptionRequest(
      CompanyValuationQueryV1.DisruptionV1 disruption) {
    Map<String, Object> value = new LinkedHashMap<String, Object>();
    value.put("fullyComplete", Boolean.valueOf(disruption.fullyComplete()));
    value.put(
        "knownTotalExposureMinorUnits",
        optionalLongOrNull(disruption.knownTotalExposureMinorUnits()));
    value.put(
        "knownCurrentRemainingLossMinorUnits",
        optionalLongOrNull(disruption.knownCurrentRemainingLossMinorUnits()));
    value.put(
        "knownOneDayIncomeLossMinorUnits",
        optionalLongOrNull(disruption.knownOneDayIncomeLossMinorUnits()));
    value.put(
        "knownSixtyDayIncomeLossMinorUnits",
        optionalLongOrNull(disruption.knownSixtyDayIncomeLossMinorUnits()));
    value.put(
        "knownOneHundredTwentyDayIncomeLossMinorUnits",
        optionalLongOrNull(disruption.knownOneHundredTwentyDayIncomeLossMinorUnits()));
    value.put(
        "knownPermanentDamageMinorUnits",
        optionalLongOrNull(disruption.knownPermanentDamageMinorUnits()));
    value.put(
        "knownRestartCostMinorUnits", optionalLongOrNull(disruption.knownRestartCostMinorUnits()));
    return value;
  }

  private static Long optionalLongOrNull(OptionalLong value) {
    return value.isPresent() ? Long.valueOf(value.getAsLong()) : null;
  }

  private static List<Map<String, Object>> signalsRequest(
      List<CompanyValuationQueryV1.SignalV1> signals) {
    List<Map<String, Object>> result = new ArrayList<Map<String, Object>>(signals.size());
    for (CompanyValuationQueryV1.SignalV1 signal : signals) {
      Map<String, Object> value = new LinkedHashMap<String, Object>();
      value.put("sourceId", signal.sourceId());
      value.put("sourceDay", Long.valueOf(signal.sourceDay()));
      value.put("expiresAfterDays", Long.valueOf(signal.expiresAfterDays()));
      value.put("pressureDeltaBpsRaw", Long.valueOf(signal.pressureDeltaBpsRaw()));
      value.put("sourceWeightPpm", Long.valueOf(signal.sourceWeightPpm()));
      result.add(value);
    }
    return result;
  }

  private static CompanyValuationReadViewV1 parseCompanyValuation(
      Map<String, Object> result, CompanyValuationQueryV1 query) {
    requireExactKeys(result, COMPANY_VALUATION_RESULT_FIELDS, "company valuation result");
    if (!query.instrumentId().equals(requiredText(result, "instrumentId"))) {
      throw envelopeFailure("company valuation result does not match its instrument");
    }
    return new CompanyValuationReadViewV1(
        parseCompanyFinancialProjection(
            requiredObject(result, "financial", "company financial projection")),
        parseCompanyValuationGap(requiredObject(result, "valuationGap", "company valuation gap")),
        parseCompanySignalBalance(
            requiredObject(result, "signalBalance", "company signal balance")));
  }

  private static CompanyValuationReadViewV1.SignalBalanceV1 parseCompanySignalBalance(
      Map<String, Object> result) {
    requireExactKeys(result, COMPANY_SIGNAL_BALANCE_FIELDS, "company signal balance");
    long bullishWeight = requiredLong(result, "bullishWeightRaw");
    long bearishWeight = requiredLong(result, "bearishWeightRaw");
    int bullishCount = requiredNonNegativeInt(result, "bullishSignalCount");
    int bearishCount = requiredNonNegativeInt(result, "bearishSignalCount");
    int neutralCount = requiredNonNegativeInt(result, "neutralSignalCount");
    int activeCount = requiredNonNegativeInt(result, "activeSignalCount");
    boolean valuationAvailable = requiredBoolean(result, "valuationAvailable");
    long valuationContribution = requiredLong(result, "valuationContributionRaw");
    try {
      return new CompanyValuationReadViewV1.SignalBalanceV1(
          bullishWeight,
          bearishWeight,
          bullishCount,
          bearishCount,
          neutralCount,
          activeCount,
          valuationAvailable,
          valuationContribution);
    } catch (IllegalArgumentException exception) {
      throw envelopeFailure("company signal balance is invalid", exception);
    }
  }

  private static CompanyFinancialProjectionReadViewV1 parseCompanyFinancialProjection(
      Map<String, Object> result) {
    requireExactKeys(result, COMPANY_FINANCIAL_PROJECTION_FIELDS, "company financial projection");
    CompanyFinancialProjectionReadViewV1.MetricV1 income =
        parseCompanyFinancialMetric(requiredObject(result, "income", "company income"));
    CompanyFinancialProjectionReadViewV1.MetricV1 upkeep =
        parseCompanyFinancialMetric(requiredObject(result, "upkeep", "company upkeep"));
    Long operatingResult = nullableLong(result, "operatingResultMinorUnits");
    Long marketCap = nullableLong(result, "marketCapMinorUnits");
    Long assetBase = nullableLong(result, "assetBaseMinorUnits");
    Long shares = nullableLong(result, "sharesOutstandingUnits");
    boolean marketCapScaled = requiredBoolean(result, "marketCapScaled");
    Long scaledCurrent = nullableLong(result, "scaledCurrentRemainingLossMinorUnits");
    Long scaledOneDay = nullableLong(result, "scaledOneDayIncomeLossMinorUnits");
    Long scaledSixtyDay = nullableLong(result, "scaledSixtyDayIncomeLossMinorUnits");
    Long scaledOneTwentyDay = nullableLong(result, "scaledOneHundredTwentyDayIncomeLossMinorUnits");
    Long scaledPermanent = nullableLong(result, "scaledPermanentDamageMinorUnits");
    Long scaledRestart = nullableLong(result, "scaledRestartCostMinorUnits");
    try {
      return new CompanyFinancialProjectionReadViewV1(
          income,
          upkeep,
          operatingResult,
          marketCap,
          assetBase,
          shares,
          marketCapScaled,
          scaledCurrent,
          scaledOneDay,
          scaledSixtyDay,
          scaledOneTwentyDay,
          scaledPermanent,
          scaledRestart);
    } catch (IllegalArgumentException exception) {
      throw envelopeFailure("company financial projection is invalid", exception);
    }
  }

  private static CompanyFinancialProjectionReadViewV1.MetricV1 parseCompanyFinancialMetric(
      Map<String, Object> result) {
    requireExactKeys(result, COMPANY_FINANCIAL_METRIC_FIELDS, "company financial metric");
    long knownSum = requiredLong(result, "knownSumMinorUnits");
    int sourceCount = requiredNonNegativeInt(result, "sourceCount");
    int presentSourceCount = requiredNonNegativeInt(result, "presentSourceCount");
    Long completeSum = nullableLong(result, "completeSumMinorUnits");
    try {
      return new CompanyFinancialProjectionReadViewV1.MetricV1(
          knownSum, sourceCount, presentSourceCount, completeSum);
    } catch (IllegalArgumentException exception) {
      throw envelopeFailure("company financial metric is invalid", exception);
    }
  }

  private static Optional<CompanyValuationGapReadViewV1> parseCompanyValuationGap(
      Map<String, Object> result) {
    requireExactKeys(result, COMPANY_VALUATION_GAP_FIELDS, "company valuation gap");
    boolean available = requiredBoolean(result, "available");
    if (!available) {
      if (nullableLong(result, "fundamentalReferencePriceRaw") != null
          || nullableLong(result, "valuationGapPpm") != null
          || nullableLong(result, "oneDayConvergenceMovePpm") != null
          || nullableNonBlankText(result, "unavailableReason") == null) {
        throw envelopeFailure("unavailable valuation gap must carry only a reason");
      }
      return Optional.empty();
    }
    if (nullableNonBlankText(result, "unavailableReason") != null) {
      throw envelopeFailure("available valuation gap must not carry an unavailable reason");
    }
    return Optional.of(
        new CompanyValuationGapReadViewV1(
            positivePrice(requiredPositiveLong(result, "fundamentalReferencePriceRaw")),
            requiredLong(result, "valuationGapPpm"),
            requiredLong(result, "oneDayConvergenceMovePpm")));
  }

  private static ReadViewResultV1 parseReadView(
      Map<String, Object> result,
      ObservationV1 responseObservation,
      String accountId,
      String instrumentId,
      String orderId) {
    requireExactKeys(result, READ_VIEW_RESULT_FIELDS, "read-view result");
    if (!accountId.equals(requiredText(result, "accountId"))
        || !Objects.equals(instrumentId, nullableText(result, "instrumentId"))
        || !Objects.equals(orderId, nullableText(result, "orderId"))) {
      throw envelopeFailure("read-view result does not match its request filters");
    }
    CashViewV1 cash = parseCashView(requiredObject(result, "cash", "read-view cash"));
    List<PositionViewV1> positions = new ArrayList<PositionViewV1>();
    for (Map<String, Object> value :
        requiredObjectList(result, "positions", "read-view positions")) {
      positions.add(parsePositionView(value));
    }
    OrdersViewV1 orders = parseOrdersView(requiredObject(result, "orders", "read-view orders"));
    List<FillSummaryV1> recentFills = new ArrayList<FillSummaryV1>();
    for (Map<String, Object> value : requiredObjectList(result, "recentFills", "recent fills")) {
      recentFills.add(parseFillSummary(value));
    }
    if (recentFills.size() > 20) {
      throw envelopeFailure("recent fills exceed the protocol limit");
    }
    RealizedPnlViewV1 realizedPnl =
        parseRealizedPnl(requiredObject(result, "realizedPnl", "realized PnL"));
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

  private static CashViewV1 parseCashView(Map<String, Object> value) {
    requireExactKeys(value, CASH_VIEW_FIELDS, "cash view");
    long free = requiredNonNegativeLong(value, "freeMinorUnits");
    long reserved = requiredNonNegativeLong(value, "reservedMinorUnits");
    long total = requiredNonNegativeLong(value, "totalMinorUnits");
    long ledgerVersion = requiredNonNegativeLong(value, "ledgerVersion");
    String ledgerHash = requiredText(value, "ledgerHash");
    long expectedTotal;
    try {
      expectedTotal = Math.addExact(free, reserved);
    } catch (ArithmeticException exception) {
      throw formatFailure("cash total overflows long", exception);
    }
    if (expectedTotal != total) {
      throw envelopeFailure("cash total differs from free plus reserved");
    }
    return new CashViewV1(free, reserved, total, ledgerVersion, ledgerHash);
  }

  private static PositionViewV1 parsePositionView(Map<String, Object> value) {
    requireExactKeys(value, READ_POSITION_FIELDS, "read-view position");
    return new PositionViewV1(
        requiredText(value, "instrumentId"),
        positiveQuantity(requiredNonNegativeLong(value, "quantityUnits")),
        requiredNonNegativeLong(value, "costMinorUnits"),
        requiredPositiveLong(value, "lotCount"));
  }

  private static OrdersViewV1 parseOrdersView(Map<String, Object> value) {
    requireExactKeys(value, ORDERS_VIEW_FIELDS, "orders view");
    List<OrderSummaryV1> active = new ArrayList<OrderSummaryV1>();
    for (Map<String, Object> order : requiredObjectList(value, "active", "active orders")) {
      OrderSummaryV1 parsed = parseOrderSummary(order);
      if (parsed.status().isTerminal()) {
        throw envelopeFailure("active order list contains a terminal order");
      }
      active.add(parsed);
    }
    List<OrderSummaryV1> terminal = new ArrayList<OrderSummaryV1>();
    for (Map<String, Object> order : requiredObjectList(value, "terminal", "terminal orders")) {
      OrderSummaryV1 parsed = parseOrderSummary(order);
      if (!parsed.status().isTerminal()) {
        throw envelopeFailure("terminal order list contains an active order");
      }
      terminal.add(parsed);
    }
    return new OrdersViewV1(active, terminal);
  }

  private static OrderSummaryV1 parseOrderSummary(Map<String, Object> value) {
    requireExactKeys(value, ORDER_SUMMARY_FIELDS, "order summary");
    OrderType orderType =
        enumValue(OrderType.class, requiredText(value, "orderType"), "order summary type");
    Price limitPrice = nullablePrice(value, "limitPriceRaw");
    if ((orderType == OrderType.LIMIT) != (limitPrice != null)) {
      throw envelopeFailure("order summary limit presence does not match order type");
    }
    Quantity requested = positiveQuantity(requiredNonNegativeLong(value, "requestedQuantityUnits"));
    Quantity remaining =
        nonNegativeQuantity(requiredNonNegativeLong(value, "remainingQuantityUnits"));
    if (remaining.units() > requested.units()) {
      throw envelopeFailure("order summary remaining quantity exceeds requested");
    }
    return new OrderSummaryV1(
        requiredText(value, "orderId"),
        requiredText(value, "instrumentId"),
        enumValue(OrderSide.class, requiredText(value, "side"), "order summary side"),
        orderType,
        enumValue(OrderStatus.class, requiredText(value, "status"), "order summary status"),
        requested,
        remaining,
        limitPrice,
        enumValue(
            org.sectorbourse.contracts.order.TimeInForce.class,
            requiredText(value, "timeInForce"),
            "order summary time in force"),
        requiredPositiveLong(value, "version"),
        requiredNonNegativeLong(value, "globalSequenceNo"),
        nullableReason(value, "reasonCode"));
  }

  private static FillSummaryV1 parseFillSummary(Map<String, Object> value) {
    requireExactKeys(value, FILL_SUMMARY_FIELDS, "fill summary");
    return new FillSummaryV1(
        requiredText(value, "fillId"),
        requiredText(value, "orderId"),
        requiredText(value, "instrumentId"),
        enumValue(OrderSide.class, requiredText(value, "side"), "fill side"),
        requiredNonNegativeLong(value, "gameDay"),
        requiredNonNegativeLong(value, "transactionTick"),
        positiveQuantity(requiredNonNegativeLong(value, "quantityUnits")),
        positivePrice(requiredLong(value, "fillPriceRaw")),
        Long.valueOf(requiredNonNegativeLong(value, "feeMinorUnits")),
        Long.valueOf(requiredLong(value, "realizedPnlMinorUnits")),
        enumValue(
            FillPositionEffectV1.class,
            requiredText(value, "positionEffect"),
            "fill position effect"));
  }

  private static RealizedPnlViewV1 parseRealizedPnl(Map<String, Object> value) {
    requireExactKeys(value, REALIZED_PNL_FIELDS, "realized PnL");
    boolean available = requiredBoolean(value, "available");
    Long amount = nullableLong(value, "valueMinorUnits");
    String source = requiredText(value, "source");
    String unavailableReason = nullableNonBlankText(value, "unavailableReason");
    if (available != (amount != null) || available == (unavailableReason != null)) {
      throw envelopeFailure("realized PnL availability and payload disagree");
    }
    return new RealizedPnlViewV1(available, amount, source, unavailableReason);
  }

  private static RiskReadResultV1 parseRiskRead(
      LiveRuntimeEnvelopeV1.StatusV1 envelopeStatus,
      Map<String, Object> result,
      ObservationV1 responseObservation,
      String accountId,
      String riskPolicyId,
      boolean includeRiskAccountProjection,
      String borrowInstrumentId) {
    requireExactKeys(
        result,
        includeRiskAccountProjection ? RISK_RESULT_WITH_PROJECTION_FIELDS : RISK_RESULT_FIELDS,
        "risk result");
    RiskEvaluationStatusV1 evaluationStatus =
        enumValue(
            RiskEvaluationStatusV1.class,
            requiredText(result, "evaluationStatus"),
            "risk evaluation status");
    String responsePolicyId = requiredText(result, "riskPolicyId");
    if (!riskPolicyId.equals(responsePolicyId)) {
      throw envelopeFailure("risk result policy id does not match the request");
    }
    String responsePolicyHash = requiredText(result, "riskPolicyHash");
    if (!isLowerHex64(responsePolicyHash)) {
      throw envelopeFailure("risk result policy hash is invalid");
    }
    RiskStatusV1 riskStatus = nullableRiskStatus(result, "riskStatus");
    RiskReasonCodeV1 reasonCode = nullableRiskReason(result, "reasonCode");
    Map<String, Object> snapshotObject = nullableObject(result, "snapshot", "risk snapshot");
    RiskSnapshotV1 snapshot = snapshotObject == null ? null : parseRiskSnapshot(snapshotObject);
    RiskAccountProjectionRawV1 riskAccountProjection =
        includeRiskAccountProjection
            ? parseRiskAccountProjection(
                requiredObject(result, "riskAccountProjection", "risk account projection"),
                accountId,
                borrowInstrumentId,
                snapshot)
            : null;
    List<CircuitBreakerEvidenceV1> circuitBreakers =
        parseCircuitBreakers(result, responseObservation);
    if ((envelopeStatus == LiveRuntimeEnvelopeV1.StatusV1.RISK_AVAILABLE)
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
        riskAccountProjection,
        circuitBreakers);
  }

  private static RiskAccountProjectionRawV1 parseRiskAccountProjection(
      Map<String, Object> result,
      String accountId,
      String borrowInstrumentId,
      RiskSnapshotV1 snapshot) {
    requireExactKeys(result, RISK_ACCOUNT_PROJECTION_FIELDS, "risk account projection");
    List<String> positionOrder = requiredStringList(result, "riskPositionOrder");
    Set<String> orderedInstruments = new LinkedHashSet<String>();
    for (String instrumentId : positionOrder) {
      requireVisibleIdentifierValue(instrumentId, "riskPositionOrder", 128, "risk position order");
      if (!orderedInstruments.add(instrumentId)) {
        throw envelopeFailure("risk position order contains duplicate instruments");
      }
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

    Map<String, Object> borrow = requiredObject(result, "borrow", "risk borrow projection");
    requireExactKeys(borrow, BORROW_RISK_VIEW_FIELDS, "risk borrow projection");
    Map<String, Object> poolsContainer = new LinkedHashMap<String, Object>();
    poolsContainer.put("pools", requiredObjectList(borrow, "pools", "risk borrow pools"));
    List<StockBorrowPoolViewV1> borrowPools =
        parseBorrowPools(poolsContainer, accountId, borrowInstrumentId);
    List<StockBorrowContractViewV1> borrowContracts = new ArrayList<StockBorrowContractViewV1>();
    Set<String> borrowIds = new LinkedHashSet<String>();
    Set<String> poolBorrowIds = new LinkedHashSet<String>();
    for (StockBorrowPoolViewV1 pool : borrowPools) {
      for (StockBorrowContractViewV1 contract : pool.contracts()) {
        if (!poolBorrowIds.add(contract.borrowId())) {
          throw envelopeFailure("borrow pools repeat a contract identity");
        }
      }
    }
    for (Map<String, Object> encoded :
        requiredObjectList(borrow, "contracts", "risk borrow contracts")) {
      StockBorrowContractViewV1 contract = parseBorrowContract(encoded);
      if (!borrowIds.add(contract.borrowId())) {
        throw envelopeFailure("risk borrow contracts contain duplicate identities");
      }
      borrowContracts.add(contract);
    }
    if (!poolBorrowIds.equals(borrowIds)) {
      throw envelopeFailure("risk borrow contracts differ from their pools");
    }
    boolean borrowDataUnavailable = requiredBoolean(borrow, "borrowDataUnavailable");
    long recalledContractCount = requiredNonNegativeLong(borrow, "recalledContractCount");
    long buyInRequiredContractCount = requiredNonNegativeLong(borrow, "buyInRequiredContractCount");
    long activeRiskOrderCount = requiredNonNegativeLong(result, "activeRiskOrderCount");
    return new RiskAccountProjectionRawV1(
        positionOrder,
        borrowPools,
        borrowContracts,
        borrowDataUnavailable,
        activeRiskOrderCount,
        recalledContractCount,
        buyInRequiredContractCount);
  }

  private static List<CircuitBreakerEvidenceV1> parseCircuitBreakers(
      Map<String, Object> result, ObservationV1 observation) {
    List<Map<String, Object>> encoded =
        requiredObjectList(result, "circuitBreakers", "circuit breaker evidence");
    if (encoded.size() > 4_096) {
      throw envelopeFailure("circuit breaker evidence exceeds the response limit");
    }
    List<CircuitBreakerEvidenceV1> parsed = new ArrayList<CircuitBreakerEvidenceV1>(encoded.size());
    String previousInstrumentId = null;
    for (Map<String, Object> value : encoded) {
      requireExactKeys(value, RISK_CIRCUIT_BREAKER_FIELDS, "circuit breaker evidence");
      CircuitBreakerEvidenceV1 evidence;
      try {
        evidence = parseCircuitBreaker(value);
      } catch (IllegalArgumentException exception) {
        throw envelopeFailure("circuit breaker evidence is invalid", exception);
      }
      if (evidence.evaluationDay() != observation.dayId()
          || evidence.evaluationTick() != observation.tick()) {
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

  private static CircuitBreakerEvidenceV1 parseCircuitBreaker(Map<String, Object> value) {
    return new CircuitBreakerEvidenceV1(
        requiredText(value, "instrumentId"),
        requiredNonNegativeLong(value, "evaluationDay"),
        requiredNonNegativeLong(value, "evaluationTick"),
        requiredNonNegativeInt(value, "stateSchemaVersion"),
        requiredText(value, "policyId"),
        requiredNonNegativeInt(value, "policySchemaVersion"),
        requiredPositiveLong(value, "abnormalTickMoveBpsRaw"),
        requiredNonNegativeInt(value, "volatilityMultiple"),
        requiredNonNegativeInt(value, "volatilityLookbackTicks"),
        requiredPositiveLong(value, "pauseTicks"),
        requiredPositiveLong(value, "dailyLimitMoveBpsRaw"),
        requiredPositiveLong(value, "multiDayLimitMoveBpsRaw"),
        requiredPositiveLong(value, "cooldownDays"),
        optionalRaw(value, "lastTick"),
        optionalRaw(value, "lastDay"),
        optionalRaw(value, "lastAcceptedTick"),
        optionalRaw(value, "lastAcceptedRiskPriceRaw"),
        optionalRaw(value, "lastAcceptedBidRaw"),
        optionalRaw(value, "lastAcceptedAskRaw"),
        optionalRaw(value, "lastObservedPriceRaw"),
        optionalRaw(value, "currentDayReferencePriceRaw"),
        requiredNonNegativeInt(value, "recentMoveSampleCount"),
        requiredNonNegativeLong(value, "recentNormalVolatilityBpsRaw"),
        optionalRaw(value, "latestRecentMoveBpsRaw"),
        optionalRaw(value, "pausedUntilTick"),
        optionalRaw(value, "dailyLimitDay"),
        optionalRaw(value, "cooldownUntilDay"),
        requiredBoolean(value, "currentlyPaused"),
        requiredBoolean(value, "currentlyDailyLimited"),
        requiredBoolean(value, "currentlyInCooldown"),
        enumValue(
            CircuitBreakerModeV1.class,
            requiredText(value, "currentMode"),
            "circuit breaker mode"));
  }

  private static RiskSnapshotV1 parseRiskSnapshot(Map<String, Object> value) {
    requireExactKeys(value, RISK_SNAPSHOT_FIELDS, "risk snapshot");
    List<RiskPositionViewV1> positions = new ArrayList<RiskPositionViewV1>();
    for (Map<String, Object> position : requiredObjectList(value, "positions", "risk positions")) {
      positions.add(parseRiskPosition(position));
    }
    return new RiskSnapshotV1(
        requiredLong(value, "cashMinorUnits"),
        requiredLong(value, "cashFreeMinorUnits"),
        requiredLong(value, "cashReservedOrderMinorUnits"),
        requiredLong(value, "cashRestrictedShortMinorUnits"),
        requiredLong(value, "cashSettlementHoldbackMinorUnits"),
        requiredLong(value, "cashPayableReserveMinorUnits"),
        requiredLong(value, "loanMinorUnits"),
        requiredLong(value, "debtMinorUnits"),
        requiredLong(value, "payableMinorUnits"),
        requiredLong(value, "longRiskValueMinorUnits"),
        requiredLong(value, "shortRiskValueMinorUnits"),
        requiredLong(value, "grossExposureMinorUnits"),
        requiredLong(value, "netExposureMinorUnits"),
        requiredLong(value, "marginEquityMinorUnits"),
        requiredLong(value, "initialMarginMinorUnits"),
        requiredLong(value, "maintenanceMarginMinorUnits"),
        requiredLong(value, "warningMarginMinorUnits"),
        requiredLong(value, "liquidationMarginMinorUnits"),
        requiredBoolean(value, "explicitMarginAmounts"),
        requiredLong(value, "reservedMarginCapacityMinorUnits"),
        requiredLong(value, "availableMarginMinorUnits"),
        requiredLong(value, "riskBufferMinorUnits"),
        nullableLong(value, "marginRatioPpm"),
        requiredBoolean(value, "canOpenRisk"),
        requiredBoolean(value, "requiresLiquidation"),
        positions);
  }

  private static RiskPositionViewV1 parseRiskPosition(Map<String, Object> value) {
    requireExactKeys(value, RISK_POSITION_FIELDS, "risk position");
    long signedUnits = requiredLong(value, "signedUnits");
    boolean isLong = requiredBoolean(value, "isLong");
    if (signedUnits == 0L || isLong != (signedUnits > 0L)) {
      throw envelopeFailure("risk position direction is inconsistent");
    }
    Long markPriceRaw = nullableLong(value, "markPriceRaw");
    Long markTick = nullableLong(value, "markTick");
    String evidenceHash = nullableNonBlankText(value, "markEvidenceHash");
    boolean anyMark = markPriceRaw != null || markTick != null || evidenceHash != null;
    boolean completeMark = markPriceRaw != null && markTick != null && evidenceHash != null;
    if (anyMark != completeMark
        || (markTick != null && markTick.longValue() < 0L)
        || (evidenceHash != null && !isLowerHex64(evidenceHash))) {
      throw envelopeFailure("risk position mark fields are inconsistent");
    }
    return new RiskPositionViewV1(
        requiredText(value, "instrumentId"),
        signedUnits,
        isLong,
        requiredNonNegativeLong(value, "riskNotionalMinorUnits"),
        requiredNonNegativeLong(value, "initialMarginMinorUnits"),
        requiredNonNegativeLong(value, "maintenanceMarginMinorUnits"),
        requiredNonNegativeLong(value, "warningMarginMinorUnits"),
        requiredNonNegativeLong(value, "liquidationMarginMinorUnits"),
        markPriceRaw == null ? null : positivePrice(markPriceRaw.longValue()),
        markTick,
        evidenceHash);
  }

  private static List<StockBorrowPoolViewV1> parseBorrowPools(
      Map<String, Object> result, String accountFilter, String instrumentFilter) {
    requireExactKeys(result, BORROW_POOL_READ_RESULT_FIELDS, "borrow-pool result");
    List<Map<String, Object>> encodedPools = requiredObjectList(result, "pools", "borrow pools");
    if (encodedPools.size() > 1_024) {
      throw envelopeFailure("borrow-pool result exceeds the pool limit");
    }
    List<StockBorrowPoolViewV1> pools = new ArrayList<StockBorrowPoolViewV1>();
    Set<String> poolIds = new LinkedHashSet<String>();
    Set<String> instruments = new LinkedHashSet<String>();
    String previousPoolId = null;
    long visibleContracts = 0L;
    for (Map<String, Object> encodedPool : encodedPools) {
      StockBorrowPoolViewV1 pool;
      try {
        pool = parseBorrowPool(encodedPool);
      } catch (IllegalArgumentException exception) {
        throw formatFailure("borrow pool payload is invalid", exception);
      }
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

  private static StockBorrowPoolViewV1 parseBorrowPool(Map<String, Object> value) {
    requireExactKeys(value, BORROW_POOL_VIEW_FIELDS, "borrow pool");
    List<StockBorrowContractViewV1> contracts = new ArrayList<StockBorrowContractViewV1>();
    String previousBorrowId = null;
    for (Map<String, Object> encodedContract :
        requiredObjectList(value, "contracts", "borrow pool contracts")) {
      StockBorrowContractViewV1 contract = parseBorrowContract(encodedContract);
      if (previousBorrowId != null && previousBorrowId.compareTo(contract.borrowId()) >= 0) {
        throw envelopeFailure("borrow contracts are duplicated or unsorted");
      }
      previousBorrowId = contract.borrowId();
      contracts.add(contract);
    }
    return new StockBorrowPoolViewV1(
        requiredText(value, "poolId"),
        requiredText(value, "instrumentId"),
        requiredNonNegativeLong(value, "dailyFeeRateBps"),
        requiredPositiveLong(value, "totalSupplyUnits"),
        requiredNonNegativeLong(value, "unencumberedQuantityUnits"),
        requiredNonNegativeLong(value, "reservedQuantityUnits"),
        requiredNonNegativeLong(value, "borrowedQuantityUnits"),
        requiredNonNegativeLong(value, "reservationCount"),
        requiredNonNegativeLong(value, "releasedRequestCount"),
        requiredNonNegativeLong(value, "committedRequestCount"),
        requiredNonNegativeLong(value, "visibleContractCount"),
        requiredNonNegativeLong(value, "releaseRecordCount"),
        requiredText(value, "poolStateHash"),
        contracts);
  }

  private static StockBorrowContractViewV1 parseBorrowContract(Map<String, Object> value) {
    requireExactKeys(value, BORROW_CONTRACT_VIEW_FIELDS, "borrow contract");
    return new StockBorrowContractViewV1(
        requiredText(value, "borrowId"),
        requiredText(value, "accountId"),
        requiredText(value, "instrumentId"),
        requiredText(value, "lenderPoolId"),
        requiredPositiveLong(value, "originalQuantityUnits"),
        requiredNonNegativeLong(value, "remainingQuantityUnits"),
        requiredNonNegativeLong(value, "dailyFeeRateBps"),
        requiredNonNegativeLong(value, "openedTick"),
        requiredNonNegativeLong(value, "recallEligibleTick"),
        enumValue(
            StockBorrowContractStatusV1.class,
            requiredText(value, "status"),
            "borrow contract status"),
        nullableLong(value, "recallTick"),
        nullableLong(value, "buyInDeadlineTick"),
        nullableLong(value, "buyInTick"),
        nullableNonBlankText(value, "buyInEvidenceHash"),
        requiredNonNegativeLong(value, "totalAccruedFeeMinorUnits"),
        nullableLong(value, "lastAccrualDay"),
        nullableLong(value, "lastCloseTick"),
        requiredNonNegativeLong(value, "accrualCount"),
        requiredNonNegativeLong(value, "closeRecordCount"));
  }

  private static CommittedSnapshotExportResultV1 parseCommittedSnapshotExportResult(
      Map<String, Object> result, ObservationV1 observation) {
    String singleKeySnapshot = requiredText(result, "singleKeySnapshot");
    long decodedEnvelopeLen = validateSingleKeySnapshotText(singleKeySnapshot, "singleKeySnapshot");
    CommittedSnapshotMetadataV1 metadata =
        validateCommittedSnapshotMetadata(
            result,
            observation,
            COMMITTED_SNAPSHOT_EXPORT_RESULT_FIELDS,
            decodedEnvelopeLen,
            "committed snapshot export result");
    return new CommittedSnapshotExportResultV1(observation, singleKeySnapshot, metadata);
  }

  private static CommittedSnapshotMetadataV1 validateCommittedSnapshotMetadata(
      Map<String, Object> result,
      ObservationV1 observation,
      Set<String> expectedFields,
      long decodedEnvelopeLength,
      String label) {
    requireExactKeys(result, expectedFields, label);
    String snapshotKey = requiredText(result, "snapshotKey");
    if (!SINGLE_KEY_SNAPSHOT_KEY.equals(snapshotKey)) {
      throw envelopeFailure(label + " snapshotKey is invalid");
    }
    String buildId = requiredText(result, "buildId");
    if (!COMMITTED_SNAPSHOT_BUILD_ID.equals(buildId)) {
      throw envelopeFailure(label + " buildId is unsupported");
    }
    long stateSchemaVersion = requiredPositiveLong(result, "stateSchemaVersion");
    if (stateSchemaVersion != 1L) {
      throw envelopeFailure(label + " stateSchemaVersion is unsupported");
    }
    long envelopeSchemaVersion = requiredPositiveLong(result, "envelopeSchemaVersion");
    if (envelopeSchemaVersion != 1L) {
      throw envelopeFailure(label + " envelopeSchemaVersion is unsupported");
    }
    String committedStateHash = requiredSha256(result, "committedStateHash");
    if (!committedStateHash.equals(observation.stateHash)) {
      throw envelopeFailure(label + " committedStateHash differs from observation");
    }
    long sequence = requiredNonNegativeLong(result, "sequence");
    if (sequence != observation.sequence) {
      throw envelopeFailure(label + " sequence differs from observation");
    }
    long stateLen = requiredPositiveLong(result, "stateLen");
    long compressedLen = requiredPositiveLong(result, "compressedLen");
    long envelopeLen = requiredPositiveLong(result, "envelopeLen");
    String stateSha256 = requiredSha256(result, "stateSha256");
    String compressedSha256 = requiredSha256(result, "compressedSha256");
    long expectedEnvelopeLen;
    try {
      expectedEnvelopeLen =
          Math.addExact(
              compressedLen,
              Math.addExact(COMMITTED_SNAPSHOT_ENVELOPE_OVERHEAD_BYTES, buildId.length()));
    } catch (ArithmeticException exception) {
      throw envelopeFailure(label + " envelope length overflows", exception);
    }
    if (envelopeLen != expectedEnvelopeLen || envelopeLen != decodedEnvelopeLength) {
      throw envelopeFailure(label + " envelope length is inconsistent");
    }
    return new CommittedSnapshotMetadataV1(
        snapshotKey,
        buildId,
        (int) stateSchemaVersion,
        (int) envelopeSchemaVersion,
        committedStateHash,
        sequence,
        stateLen,
        compressedLen,
        envelopeLen,
        stateSha256,
        compressedSha256);
  }

  /**
   * 校验稳定单 key 文本的版本前缀、严格 Base64 与非规范填充，返回解码后的 envelope 字节数。
   *
   * <p>本方法只验证不透明文本外形，不解析二进制 envelope 或业务状态。
   */
  private static long validateSingleKeySnapshotText(String source, String label) {
    if (!source.startsWith(SINGLE_KEY_SNAPSHOT_PREFIX)) {
      throw formatFailure(label + " must start with " + SINGLE_KEY_SNAPSHOT_PREFIX);
    }
    int offset = SINGLE_KEY_SNAPSHOT_PREFIX.length();
    int length = source.length() - offset;
    if (length == 0 || length % 4 != 0) {
      throw formatFailure(label + " Base64 length is invalid");
    }
    int padding = 0;
    if (source.charAt(source.length() - 1) == '=') {
      padding = source.length() >= 2 && source.charAt(source.length() - 2) == '=' ? 2 : 1;
    }
    for (int index = offset; index < source.length(); index += 4) {
      char first = source.charAt(index);
      char second = source.charAt(index + 1);
      char third = source.charAt(index + 2);
      char fourth = source.charAt(index + 3);
      boolean last = index + 4 == source.length();
      int firstValue = singleKeyBase64Value(first);
      int secondValue = singleKeyBase64Value(second);
      if (firstValue < 0 || secondValue < 0) {
        throw formatFailure(label + " contains an invalid Base64 character");
      }
      if (third == '=') {
        if (!last || padding != 2 || fourth != '=' || (secondValue & 0x0f) != 0) {
          throw formatFailure(label + " Base64 padding is non-canonical");
        }
        continue;
      }
      int thirdValue = singleKeyBase64Value(third);
      if (thirdValue < 0) {
        throw formatFailure(label + " contains an invalid Base64 character");
      }
      if (fourth == '=') {
        if (!last || padding != 1 || (thirdValue & 0x03) != 0) {
          throw formatFailure(label + " Base64 padding is non-canonical");
        }
        continue;
      }
      if (singleKeyBase64Value(fourth) < 0) {
        throw formatFailure(label + " contains an invalid Base64 character");
      }
    }
    return (long) (length / 4) * 3L - padding;
  }

  private static int singleKeyBase64Value(char value) {
    if (value >= 'A' && value <= 'Z') {
      return value - 'A';
    }
    if (value >= 'a' && value <= 'z') {
      return value - 'a' + 26;
    }
    if (value >= '0' && value <= '9') {
      return value - '0' + 52;
    }
    if (value == '+') {
      return 62;
    }
    if (value == '/') {
      return 63;
    }
    return -1;
  }

  /**
   * 验证 SNAPSHOT 响应，并把核心 JSON、统一 committed hash 与可选侧域绑定为同一观察值。
   *
   * <p>旧原生端省略 result 时保持纯股票核心快照兼容；新原生端必须提供精确六字段元数据。
   */
  private static SnapshotResultV1 validateSnapshotEnvelopePayload(LiveRuntimeEnvelopeV1 response) {
    if (response == null || response.snapshotJson == null || response.observation == null) {
      throw envelopeFailure("snapshot response payload is invalid");
    }
    String runtimeStateHash = response.observation.stateHash;
    boolean extendedMetadata = false;
    boolean marketMetadata = false;
    boolean campaignConfigurationMetadata = false;
    String marketStateHash = null;
    String marketStateJson = null;
    String primaryInstrumentId = null;
    String bootstrapHash = null;
    String productCatalogJson = null;
    String productQuoteJson = null;
    String fundRuntimeJson = null;
    String dividendRuntimeJson = null;
    String campaignStartConfigurationJson = null;
    String companyDayJson = null;
    String companyLifecycleJson = null;
    String companyCatalogJson = null;
    String terminationEventsJson = null;
    String terminationStoreJson = null;
    if (response.result != null) {
      Map<String, Object> metadata = strictObject(response.result, "snapshot metadata");
      if (metadata.keySet().equals(SNAPSHOT_METADATA_FIELDS_V1)) {
        requireExactKeys(metadata, SNAPSHOT_METADATA_FIELDS_V1, "snapshot metadata");
      } else if (metadata.keySet().equals(SNAPSHOT_METADATA_FIELDS_V2)) {
        extendedMetadata = true;
        requireExactKeys(metadata, SNAPSHOT_METADATA_FIELDS_V2, "snapshot metadata");
      } else if (metadata.keySet().equals(SNAPSHOT_METADATA_FIELDS_V3)) {
        extendedMetadata = true;
        marketMetadata = true;
        requireExactKeys(metadata, SNAPSHOT_METADATA_FIELDS_V3, "snapshot metadata");
      } else if (metadata.keySet().equals(SNAPSHOT_METADATA_FIELDS_V4)) {
        extendedMetadata = true;
        marketMetadata = true;
        campaignConfigurationMetadata = true;
        requireExactKeys(metadata, SNAPSHOT_METADATA_FIELDS_V4, "snapshot metadata");
      } else {
        throw envelopeFailure(
            "snapshot metadata fields must match the exact seven-, thirteen-, fifteen-, or sixteen-field schema");
      }
      runtimeStateHash =
          requireText(requiredText(metadata, "runtimeStateHash"), "runtimeStateHash");
      String committedStateHash =
          requireText(requiredText(metadata, "committedStateHash"), "committedStateHash");
      if (!isLowerHex64(runtimeStateHash)
          || !isLowerHex64(committedStateHash)
          || !committedStateHash.equals(response.observation.stateHash)) {
        throw envelopeFailure("snapshot metadata state hashes are invalid");
      }
      productCatalogJson = optionalSnapshotPayload(metadata, "productCatalogJson");
      productQuoteJson = optionalSnapshotPayload(metadata, "productQuoteJson");
      fundRuntimeJson = optionalSnapshotPayload(metadata, "fundRuntimeJson");
      dividendRuntimeJson = optionalSnapshotPayload(metadata, "dividendRuntimeJson");
      companyLifecycleJson = optionalSnapshotPayload(metadata, "companyLifecycleJson");
      if (extendedMetadata) {
        primaryInstrumentId = optionalSnapshotText(metadata, "primaryInstrumentId");
        bootstrapHash = optionalSnapshotHash(metadata, "bootstrapHash");
        if (campaignConfigurationMetadata) {
          campaignStartConfigurationJson =
              optionalSnapshotPayload(metadata, "campaignStartConfigurationJson");
          if (campaignStartConfigurationJson == null) {
            throw envelopeFailure(
                "snapshot campaignStartConfigurationJson must be present in sixteen-field metadata");
          }
        }
        companyDayJson = optionalSnapshotPayload(metadata, "companyDayJson");
        companyCatalogJson = optionalSnapshotPayload(metadata, "companyCatalogJson");
        terminationEventsJson = optionalSnapshotPayload(metadata, "terminationEventsJson");
        terminationStoreJson = optionalSnapshotPayload(metadata, "terminationStoreJson");
        if ((primaryInstrumentId == null) != (bootstrapHash == null)) {
          throw envelopeFailure("snapshot primaryInstrumentId and bootstrapHash must be paired");
        }
        if ((companyDayJson == null) != (companyLifecycleJson == null)
            || (companyDayJson == null) != (companyCatalogJson == null)) {
          throw envelopeFailure(
              "snapshot companyDayJson, companyLifecycleJson and companyCatalogJson must be paired");
        }
        if ((terminationEventsJson == null) != (terminationStoreJson == null)
            || (terminationEventsJson != null && companyDayJson == null)) {
          throw envelopeFailure(
              "snapshot termination domains must be paired and require companyDayJson");
        }
      }
      if (marketMetadata) {
        marketStateHash = optionalSnapshotHash(metadata, "marketStateHash");
        marketStateJson = optionalSnapshotPayload(metadata, "marketStateJson");
        if (marketStateHash == null || marketStateJson == null) {
          throw envelopeFailure("snapshot market owner metadata must be present as one pair");
        }
        validateMarketStateDocument(marketStateJson, marketStateHash, response.observation);
      }
      boolean hasSideDomain =
          productCatalogJson != null
              || productQuoteJson != null
              || fundRuntimeJson != null
              || dividendRuntimeJson != null
              || companyDayJson != null
              || companyLifecycleJson != null
              || companyCatalogJson != null
              || terminationEventsJson != null
              || terminationStoreJson != null
              || campaignStartConfigurationJson != null;
      boolean hasCommittedIdentity = hasSideDomain || primaryInstrumentId != null || marketMetadata;
      if ((productQuoteJson != null || fundRuntimeJson != null) && productCatalogJson == null
          || fundRuntimeJson != null && productQuoteJson == null
          || !hasCommittedIdentity && !runtimeStateHash.equals(committedStateHash)) {
        throw envelopeFailure("snapshot metadata domain closure is invalid");
      }
    }
    validateSnapshotDocument(response.snapshotJson, response.observation, runtimeStateHash);
    return new SnapshotResultV1(
        response.observation,
        response.snapshotJson,
        runtimeStateHash,
        extendedMetadata,
        marketMetadata,
        marketStateHash,
        marketStateJson,
        primaryInstrumentId,
        bootstrapHash,
        productCatalogJson,
        productQuoteJson,
        fundRuntimeJson,
        dividendRuntimeJson,
        campaignStartConfigurationJson,
        companyDayJson,
        companyLifecycleJson,
        companyCatalogJson,
        terminationEventsJson,
        terminationStoreJson);
  }

  private static void validateMarketStateDocument(
      String source, String expectedMarketStateHash, ObservationV1 observation) {
    Map<String, Object> document = strictObject(source, "market state document");
    long codecVersion = requiredNonNegativeLong(document, "codecVersion");
    if (codecVersion != 1L && codecVersion != 2L) {
      throw envelopeFailure("market state codecVersion is unsupported");
    }
    requireExactKeys(
        document,
        codecVersion == 2L ? MARKET_STATE_DOCUMENT_FIELDS_V2 : MARKET_STATE_DOCUMENT_FIELDS,
        "market state document");
    long ledgerTick = requiredNonNegativeLong(document, "ledgerTick");
    Map<String, Object> clock = canonicalObjectText(document, "clockJson", "market clock");
    canonicalObjectText(document, "impactPolicyJson", "fill impact policy");
    canonicalObjectText(document, "officialCloseHistoryJson", "official close history");
    if (codecVersion == 2L) {
      canonicalObjectText(document, "priceHistoryJson", "market price history");
    }
    if (!requiredText(clock, "generationId").equals(observation.generation.value())
        || requiredNonNegativeLong(clock, "dayId") != observation.dayId
        || requiredNonNegativeLong(clock, "localTick") != observation.tick
        || ledgerTick != observation.ledgerTick) {
      throw envelopeFailure("market state owner clock differs from its response observation");
    }
    Object receipts = document.get("receipts");
    if (!(receipts instanceof List)) {
      throw envelopeFailure("market state receipts must be a JSON array");
    }
    String stateHash = requiredSha256(document, "stateHash");
    if (!expectedMarketStateHash.equals(stateHash)) {
      throw envelopeFailure("market state hash differs from snapshot metadata");
    }
  }

  private static Map<String, Object> canonicalObjectText(
      Map<String, Object> container, String field, String label) {
    Object raw = container.get(field);
    if (!(raw instanceof String)) {
      throw envelopeFailure(label + " embedded JSON must be a string");
    }
    String source = (String) raw;
    if (source.isEmpty()
        || source.charAt(0) != '{'
        || source.charAt(source.length() - 1) != '}'
        || source.indexOf('\n') >= 0
        || source.indexOf('\r') >= 0) {
      throw envelopeFailure(label + " embedded JSON is not one canonical object");
    }
    return strictObject(source, label + " embedded JSON");
  }

  /** 读取可选的单行 canonical 侧域载荷；null 表示该域尚未安装。 */
  private static String optionalSnapshotPayload(Map<String, Object> metadata, String field) {
    Object raw = metadata.get(field);
    if (raw == null) {
      return null;
    }
    if (!(raw instanceof String)) {
      throw envelopeFailure("snapshot metadata " + field + " must be a string or null");
    }
    String value = requireText((String) raw, field);
    if (value.indexOf('\n') >= 0
        || value.indexOf('\r') >= 0
        || value.charAt(0) != '{'
        || value.charAt(value.length() - 1) != '}') {
      throw envelopeFailure("snapshot metadata " + field + " is not a canonical object");
    }
    strictObject(value, "snapshot metadata " + field);
    return value;
  }

  private static String optionalSnapshotText(Map<String, Object> metadata, String field) {
    String value = nullableText(metadata, field);
    if (value == null) {
      return null;
    }
    if (value.trim().isEmpty()) {
      throw envelopeFailure("snapshot metadata " + field + " must not be blank");
    }
    return value;
  }

  private static String optionalSnapshotHash(Map<String, Object> metadata, String field) {
    String value = nullableText(metadata, field);
    if (value == null) {
      return null;
    }
    if (!isLowerHex64(value)) {
      throw envelopeFailure("snapshot metadata " + field + " must be a lower-case SHA-256");
    }
    return value;
  }

  private static void validateSnapshotDocument(
      String snapshotJson, ObservationV1 responseObservation, String expectedRuntimeStateHash) {
    Map<String, Object> snapshot = strictObject(snapshotJson, "snapshotJson");
    if (isMarketOwnerExecutionSnapshot(snapshot)) {
      validateMarketOwnerExecutionSnapshot(snapshot, responseObservation, expectedRuntimeStateHash);
      return;
    }
    long canonicalEncoding = requiredNonNegativeLong(snapshot, "canonical_encoding_version");
    if (canonicalEncoding < 7L || canonicalEncoding > 11L) {
      throw envelopeFailure("legacy snapshot v1-v6 must use the Rust isolated importer");
    }
    if (canonicalEncoding == 7L) {
      boolean hasMargin = snapshot.containsKey("margin_capacity");
      boolean hasTermination = snapshot.containsKey("termination_receipts");
      boolean hasBorrow = snapshot.containsKey("stock_borrow_pools");
      boolean hasShort = snapshot.containsKey("short_position_books");
      if (!snapshot.containsKey("risk_confirmation_states")) {
        throw envelopeFailure("v7 snapshot requires risk confirmation states");
      }
      requireExactKeys(
          snapshot,
          snapshotFieldsV7(hasMargin, hasTermination, hasBorrow, hasShort),
          "snapshot document");
    } else if (canonicalEncoding == 8L) {
      boolean hasMargin = snapshot.containsKey("margin_capacity");
      boolean hasTermination = snapshot.containsKey("termination_receipts");
      boolean hasBorrow = snapshot.containsKey("stock_borrow_pools");
      boolean hasShort = snapshot.containsKey("short_position_books");
      boolean hasRisk = snapshot.containsKey("risk_confirmation_states");
      if (!snapshot.containsKey("circuit_breaker_states")) {
        throw envelopeFailure("v8 snapshot requires circuit breaker states");
      }
      requireExactKeys(
          snapshot,
          snapshotFieldsV8(hasMargin, hasTermination, hasBorrow, hasShort, hasRisk),
          "snapshot document");
    } else if (canonicalEncoding == 9L) {
      boolean hasMargin = snapshot.containsKey("margin_capacity");
      boolean hasTermination = snapshot.containsKey("termination_receipts");
      boolean hasBorrow = snapshot.containsKey("stock_borrow_pools");
      boolean hasShort = snapshot.containsKey("short_position_books");
      boolean hasRisk = snapshot.containsKey("risk_confirmation_states");
      if (!snapshot.containsKey("circuit_breaker_states")
          || !snapshot.containsKey("liquidation_plans")) {
        throw envelopeFailure("v9 snapshot requires circuit breaker states and liquidation plans");
      }
      requireExactKeys(
          snapshot,
          snapshotFieldsV9(hasMargin, hasTermination, hasBorrow, hasShort, hasRisk),
          "snapshot document");
    } else if (canonicalEncoding == 10L) {
      boolean hasMargin = snapshot.containsKey("margin_capacity");
      boolean hasTermination = snapshot.containsKey("termination_receipts");
      boolean hasBorrow = snapshot.containsKey("stock_borrow_pools");
      boolean hasShort = snapshot.containsKey("short_position_books");
      boolean hasRisk = snapshot.containsKey("risk_confirmation_states");
      requireExactKeys(
          snapshot,
          snapshotFieldsV10(
              hasMargin,
              hasTermination,
              hasBorrow,
              hasShort,
              hasRisk,
              snapshot.containsKey("circuit_breaker_states"),
              snapshot.containsKey("liquidation_plans")),
          "snapshot document");
      validateCommoditySnapshotState(snapshot, requiredNonNegativeLong(snapshot, "day_id"));
    } else if (canonicalEncoding == 11L) {
      boolean hasMargin = snapshot.containsKey("margin_capacity");
      boolean hasTermination = snapshot.containsKey("termination_receipts");
      boolean hasBorrow = snapshot.containsKey("stock_borrow_pools");
      boolean hasShort = snapshot.containsKey("short_position_books");
      boolean hasRisk = snapshot.containsKey("risk_confirmation_states");
      boolean hasCommodity = snapshot.containsKey("commodity_contract_policy");
      if (!snapshot.containsKey("official_close_history")) {
        throw envelopeFailure("v11 snapshot requires official close history");
      }
      requireExactKeys(
          snapshot,
          snapshotFieldsV11(
              hasMargin,
              hasTermination,
              hasBorrow,
              hasShort,
              hasRisk,
              snapshot.containsKey("circuit_breaker_states"),
              snapshot.containsKey("liquidation_plans"),
              hasCommodity),
          "snapshot document");
      if (hasCommodity) {
        validateCommoditySnapshotState(snapshot, requiredNonNegativeLong(snapshot, "day_id"));
      }
    } else {
      throw envelopeFailure("snapshot canonical encoding version is unsupported");
    }
    long ticksPerDay = requiredPositiveLong(snapshot, "ticks_per_day");
    long snapshotTick = requiredNonNegativeLong(snapshot, "tick");
    if (requiredNonNegativeLong(snapshot, "schema_version") != 1L
        || !requiredText(snapshot, "generation_id").equals(responseObservation.generation.value())
        || requiredNonNegativeLong(snapshot, "day_id") != responseObservation.dayId
        || snapshotTick % ticksPerDay != responseObservation.tick
        || !requiredText(snapshot, "state_hash").equals(expectedRuntimeStateHash)) {
      throw envelopeFailure("snapshot identity differs from its response envelope");
    }
    if (canonicalEncoding == 11L) {
      validateOfficialCloseHistorySnapshot(
          requiredObject(snapshot, "official_close_history", "official close history"),
          snapshot,
          ticksPerDay,
          requiredNonNegativeLong(snapshot, "day_id"),
          snapshotTick % ticksPerDay);
    }
    requiredPositiveLong(snapshot, "max_active_orders");
    if (ticksPerDay > 0xffff_ffffL
        || !(snapshot.get("reservation_policy") instanceof Map)
        || !(snapshot.get("quotes") instanceof List)
        || !(snapshot.get("account_ids") instanceof List)
        || !(snapshot.get("ledger") instanceof Map)
        || !(snapshot.get("positions") instanceof Map)
        || !(snapshot.get("orders") instanceof Map)
        || !(snapshot.get("tick_consumed") instanceof List)
        || !(snapshot.get("day_consumed") instanceof List)
        || !(snapshot.get("tick_receipts") instanceof List)) {
      throw envelopeFailure("snapshot document field types are invalid");
    }
    if (snapshot.containsKey("termination_receipts")) {
      List<Map<String, Object>> receipts =
          requiredObjectList(snapshot, "termination_receipts", "snapshot termination receipts");
      if (receipts.isEmpty() || receipts.size() > 4_096) {
        throw envelopeFailure("snapshot termination receipt count is invalid");
      }
      for (Map<String, Object> receipt : receipts) {
        validateTerminationReceiptSnapshot(receipt, responseObservation.generation.value());
      }
    }
    List<String> accountIds = requiredStringList(snapshot, "account_ids");
    if (snapshot.containsKey("short_position_books")) {
      List<Map<String, Object>> shortBooks =
          requiredObjectList(snapshot, "short_position_books", "snapshot short position books");
      if (shortBooks.isEmpty() || shortBooks.size() > accountIds.size()) {
        throw envelopeFailure("snapshot short position book count is invalid");
      }
    }
    if (snapshot.containsKey("risk_confirmation_states")) {
      List<Map<String, Object>> riskStates =
          requiredObjectList(
              snapshot, "risk_confirmation_states", "snapshot risk confirmation states");
      if (riskStates.isEmpty() || riskStates.size() > accountIds.size()) {
        throw envelopeFailure("snapshot risk confirmation state count is invalid");
      }
    }
    if (snapshot.containsKey("circuit_breaker_states")) {
      validateCircuitBreakerStates(snapshot);
    }
    if (snapshot.containsKey("liquidation_plans")) {
      validateLiquidationPlanSnapshots(snapshot, accountIds);
    }
  }

  private static boolean isMarketOwnerExecutionSnapshot(Map<String, Object> snapshot) {
    return !snapshot.containsKey("day_id")
        && !snapshot.containsKey("tick")
        && !snapshot.containsKey("ticks_per_day")
        && !snapshot.containsKey("quotes")
        && !snapshot.containsKey("tick_consumed")
        && !snapshot.containsKey("day_consumed")
        && !snapshot.containsKey("tick_receipts");
  }

  private static void validateMarketOwnerExecutionSnapshot(
      Map<String, Object> snapshot,
      ObservationV1 responseObservation,
      String expectedRuntimeStateHash) {
    requireRequiredKeys(
        snapshot, SNAPSHOT_FIELDS_MARKET_OWNER_REQUIRED, "market-owner execution snapshot");
    requireAllowedKeys(
        snapshot, SNAPSHOT_FIELDS_MARKET_OWNER_ALLOWED, "market-owner execution snapshot");
    if (requiredNonNegativeLong(snapshot, "schema_version") != 1L
        || requiredNonNegativeLong(snapshot, "canonical_encoding_version") != 1L
        || !requiredText(snapshot, "generation_id").equals(responseObservation.generation.value())
        || !requiredSha256(snapshot, "state_hash").equals(expectedRuntimeStateHash)) {
      throw envelopeFailure("market-owner execution snapshot identity differs from its envelope");
    }
    requiredPositiveLong(snapshot, "max_active_orders");
    requiredObject(snapshot, "reservation_policy", "snapshot reservation policy");
    List<String> accountIds = requiredStringList(snapshot, "account_ids");
    if (accountIds.isEmpty()) {
      throw envelopeFailure("market-owner execution snapshot requires at least one account");
    }
    requiredObject(snapshot, "ledger", "snapshot ledger");
    requiredObject(snapshot, "positions", "snapshot positions");
    requiredObject(snapshot, "orders", "snapshot orders");

    boolean hasContractPolicy = snapshot.containsKey("commodity_contract_policy");
    boolean hasMarginPolicy = snapshot.containsKey("commodity_margin_policy");
    boolean hasContractBook = snapshot.containsKey("commodity_contract_book");
    boolean hasContractBookHash = snapshot.containsKey("commodity_contract_book_state_hash");
    if (hasContractPolicy || hasMarginPolicy || hasContractBook || hasContractBookHash) {
      if (!(hasContractPolicy && hasMarginPolicy && hasContractBook && hasContractBookHash)) {
        throw envelopeFailure("commodity snapshot fields must be present as one complete group");
      }
      validateCommoditySnapshotState(snapshot, responseObservation.dayId);
    }

    if (snapshot.containsKey("termination_receipts")) {
      List<Map<String, Object>> receipts =
          requiredObjectList(snapshot, "termination_receipts", "snapshot termination receipts");
      if (receipts.isEmpty() || receipts.size() > 4_096) {
        throw envelopeFailure("snapshot termination receipt count is invalid");
      }
      for (Map<String, Object> receipt : receipts) {
        validateTerminationReceiptSnapshot(receipt, responseObservation.generation.value());
      }
    }

    validateOptionalSnapshotDomainCount(snapshot, "short_position_books", accountIds.size());
    validateOptionalSnapshotDomainCount(snapshot, "risk_confirmation_states", accountIds.size());
    if (snapshot.containsKey("liquidation_plans")) {
      List<Map<String, Object>> plans =
          requiredObjectList(snapshot, "liquidation_plans", "snapshot liquidation plans");
      if (plans.isEmpty() || plans.size() > accountIds.size()) {
        throw envelopeFailure("snapshot liquidation plan count is invalid");
      }
    }
    if (snapshot.containsKey("circuit_breaker_states")) {
      List<Map<String, Object>> breakers =
          requiredObjectList(snapshot, "circuit_breaker_states", "snapshot circuit breaker states");
      if (breakers.isEmpty()) {
        throw envelopeFailure("snapshot circuit breaker state count is invalid");
      }
    }
  }

  private static void validateOptionalSnapshotDomainCount(
      Map<String, Object> snapshot, String field, int accountCount) {
    if (!snapshot.containsKey(field)) {
      return;
    }
    List<Map<String, Object>> values = requiredObjectList(snapshot, field, "snapshot " + field);
    if (values.isEmpty() || values.size() > accountCount) {
      throw envelopeFailure("snapshot " + field + " count is invalid");
    }
  }

  private static void validateCommoditySnapshotState(
      Map<String, Object> snapshot, long snapshotDay) {
    Map<String, Object> contractPolicy =
        strictObject(snapshot.get("commodity_contract_policy"), "commodity contract policy");
    requireExactKeys(
        contractPolicy, COMMODITY_CONTRACT_POLICY_SNAPSHOT_FIELDS, "commodity contract policy");
    long cycleDays = requiredPositiveLong(contractPolicy, "cycle_game_days");
    long settlementWindowDays = requiredPositiveLong(contractPolicy, "settlement_window_game_days");
    if (settlementWindowDays >= cycleDays
        || !isLowerHex64(requiredText(contractPolicy, "policy_hash"))) {
      throw envelopeFailure("commodity contract policy is invalid");
    }
    requiredPositiveLong(contractPolicy, "multiplier_units");
    requiredText(contractPolicy, "policy_id");
    String contractMarginPolicyId = requiredText(contractPolicy, "margin_policy_id");

    Map<String, Object> marginPolicy =
        strictObject(snapshot.get("commodity_margin_policy"), "commodity margin policy");
    requireExactKeys(
        marginPolicy, COMMODITY_MARGIN_POLICY_SNAPSHOT_FIELDS, "commodity margin policy");
    long initialMarginPpm = requiredNonNegativeLong(marginPolicy, "initial_margin_ppm");
    long maintenanceMarginPpm = requiredNonNegativeLong(marginPolicy, "maintenance_margin_ppm");
    if (initialMarginPpm > 1_000_000L
        || maintenanceMarginPpm > initialMarginPpm
        || !isLowerHex64(requiredText(marginPolicy, "policy_hash"))) {
      throw envelopeFailure("commodity margin policy is invalid");
    }
    if (!contractMarginPolicyId.equals(requiredText(marginPolicy, "policy_id"))) {
      throw envelopeFailure("commodity contract and margin policy identities disagree");
    }

    Map<String, Object> book =
        strictObject(snapshot.get("commodity_contract_book"), "commodity contract book");
    requireExactKeys(book, COMMODITY_CONTRACT_BOOK_SNAPSHOT_FIELDS, "commodity contract book");
    if (requiredNonNegativeLong(book, "schema_version") != 1L
        || requiredNonNegativeLong(book, "canonical_encoding_version") != 1L
        || !(book.get("positions") instanceof List)
        || !(book.get("intents") instanceof List)
        || !(book.get("receipts") instanceof List)
        || !(book.get("marks") instanceof List)
        || !(book.get("expiries") instanceof List)
        || requiredNonNegativeLong(book, "current_game_day") > snapshotDay) {
      throw envelopeFailure("commodity contract book shape is invalid");
    }
    requiredNonNegativeLong(book, "next_open_sequence");
    String bookStateHash = requiredText(book, "state_hash");
    String boundBookStateHash = requiredText(snapshot, "commodity_contract_book_state_hash");
    if (!isLowerHex64(bookStateHash) || !bookStateHash.equals(boundBookStateHash)) {
      throw envelopeFailure("commodity contract book hash binding is invalid");
    }
  }

  private static void validateOfficialCloseHistorySnapshot(
      Map<String, Object> history,
      Map<String, Object> snapshot,
      long ticksPerDay,
      long snapshotDay,
      long snapshotLocalTick) {
    requireOrderedFields(
        history, OFFICIAL_CLOSE_HISTORY_SNAPSHOT_FIELD_ORDER, "official close history");
    requireExactKeys(history, OFFICIAL_CLOSE_HISTORY_SNAPSHOT_FIELDS, "official close history");
    if (requiredNonNegativeLong(history, "schemaVersion") != 1L
        || !OFFICIAL_CLOSE_POLICY_ID.equals(requiredText(history, "policyId"))
        || requiredNonNegativeLong(history, "policyVersion") != OFFICIAL_CLOSE_POLICY_VERSION
        || !isLowerHex64(requiredText(history, "stateHash"))
        || ticksPerDay < 1L
        || ticksPerDay > MAX_OFFICIAL_CLOSE_TICKS_PER_DAY) {
      throw envelopeFailure("official close history header is invalid");
    }
    Set<String> quoteInstruments = new java.util.LinkedHashSet<String>();
    for (Map<String, Object> quote : requiredObjectList(snapshot, "quotes", "snapshot quotes")) {
      quoteInstruments.add(requiredText(quote, "instrument_id"));
    }
    Map<String, java.util.TreeSet<Long>> snapshotDays =
        new java.util.LinkedHashMap<String, java.util.TreeSet<Long>>();
    Set<String> observationKeys = new java.util.LinkedHashSet<String>();
    Map<String, java.util.TreeMap<Long, java.util.TreeSet<Long>>> observedDays =
        new java.util.LinkedHashMap<String, java.util.TreeMap<Long, java.util.TreeSet<Long>>>();

    List<Map<String, Object>> observations =
        requiredObjectList(history, "observations", "official close observations");
    if (observations.size() > MAX_OFFICIAL_CLOSE_OBSERVATIONS) {
      throw envelopeFailure("official close observations exceed their limit");
    }
    String previousInstrument = null;
    long previousDay = -1L;
    long previousTick = -1L;
    for (Map<String, Object> observation : observations) {
      requireExactKeys(
          observation, OFFICIAL_CLOSE_OBSERVATION_SNAPSHOT_FIELDS, "official close observation");
      String instrument =
          requireVisibleIdentifier(observation, "instrumentId", 128, "official close observation");
      long gameDay = requiredNonNegativeLong(observation, "gameDay");
      long tick = requiredNonNegativeLong(observation, "tick");
      requiredNonNegativeLong(observation, "quoteStateVersion");
      if (!quoteInstruments.contains(instrument)
          || gameDay > snapshotDay
          || (gameDay == snapshotDay && tick > snapshotLocalTick)
          || tick >= ticksPerDay
          || (previousInstrument != null
              && (previousInstrument.compareTo(instrument) > 0
                  || (previousInstrument.equals(instrument)
                      && (previousDay > gameDay
                          || (previousDay == gameDay && previousTick >= tick)))))) {
        throw envelopeFailure("official close observations are outside or unsorted");
      }
      requiredPositiveLong(observation, "cleanMarkRaw");
      if (!isLowerHex64(requiredText(observation, "quoteSnapshotHash"))
          || !observationKeys.add(instrument + "\u0000" + gameDay + "\u0000" + tick)) {
        throw envelopeFailure("official close observation hash or tick is duplicated");
      }
      observedDays
          .computeIfAbsent(
              instrument, ignored -> new java.util.TreeMap<Long, java.util.TreeSet<Long>>())
          .computeIfAbsent(Long.valueOf(gameDay), ignored -> new java.util.TreeSet<Long>())
          .add(Long.valueOf(tick));
      previousInstrument = instrument;
      previousDay = gameDay;
      previousTick = tick;
    }

    List<Map<String, Object>> dailySnapshots =
        requiredObjectList(history, "snapshots", "official close daily snapshots");
    if (dailySnapshots.size() > MAX_OFFICIAL_CLOSE_SNAPSHOTS) {
      throw envelopeFailure("official close daily snapshots exceed their limit");
    }
    String previousSnapshotInstrument = null;
    long previousSnapshotDay = -1L;
    for (Map<String, Object> daily : dailySnapshots) {
      requireExactKeys(daily, OFFICIAL_CLOSE_DAY_SNAPSHOT_FIELDS, "official close daily snapshot");
      String instrument =
          requireVisibleIdentifier(daily, "instrumentId", 128, "official close daily snapshot");
      long gameDay = requiredNonNegativeLong(daily, "gameDay");
      if (!quoteInstruments.contains(instrument)
          || gameDay >= snapshotDay
          || (previousSnapshotInstrument != null
              && (previousSnapshotInstrument.compareTo(instrument) > 0
                  || (previousSnapshotInstrument.equals(instrument)
                      && previousSnapshotDay >= gameDay)))) {
        throw envelopeFailure("official close daily snapshots are outside or unsorted");
      }
      if (!"DAY_CLOSE".equals(requiredText(daily, "closePhase"))
          || !"EQUAL_COMMITTED_TICK".equals(requiredText(daily, "weightRule"))
          || !"LOWER_CENTER".equals(requiredText(daily, "medianRule"))
          || !OFFICIAL_CLOSE_POLICY_ID.equals(requiredText(daily, "policyId"))
          || requiredNonNegativeLong(daily, "policyVersion") != OFFICIAL_CLOSE_POLICY_VERSION) {
        throw envelopeFailure("official close daily policy is unsupported");
      }
      requireVisibleIdentifier(daily, "snapshotId", 160, "official close daily snapshot");
      long rawCount = requiredPositiveLong(daily, "rawObservationCount");
      long eligibleCount = requiredPositiveLong(daily, "eligibleObservationCount");
      long close = requiredPositiveLong(daily, "officialCloseRaw");
      long capturedTick = requiredNonNegativeLong(daily, "capturedTick");
      long sourceStateVersion = requiredNonNegativeLong(daily, "sourceStateVersion");
      String sourceHash = requiredText(daily, "sourceHash");
      if (rawCount != eligibleCount
          || rawCount != ticksPerDay
          || capturedTick != ticksPerDay - 1L
          || !isLowerHex64(sourceHash)) {
        throw envelopeFailure("official close daily counts or hash are invalid");
      }
      List<Map<String, Object>> ticks =
          requiredObjectList(daily, "selectedTicks", "official close selected ticks");
      if (ticks.size() != Math.toIntExact(rawCount)) {
        throw envelopeFailure("official close selected tick count differs from its counters");
      }
      List<Long> prices = new ArrayList<Long>(ticks.size());
      long previousSelectedTick = -1L;
      for (Map<String, Object> value : ticks) {
        requireExactKeys(
            value, OFFICIAL_CLOSE_TICK_SNAPSHOT_FIELDS, "official close selected tick");
        long tick = requiredNonNegativeLong(value, "tick");
        long price = requiredPositiveLong(value, "cleanMarkRaw");
        requiredNonNegativeLong(value, "quoteStateVersion");
        if ((previousSelectedTick >= 0L && tick != previousSelectedTick + 1L)
            || !isLowerHex64(requiredText(value, "quoteSnapshotHash"))) {
          throw envelopeFailure("official close selected ticks are not consecutive");
        }
        previousSelectedTick = tick;
        prices.add(Long.valueOf(price));
      }
      if (previousSelectedTick != capturedTick
          || ticks.isEmpty()
          || requiredNonNegativeLong(ticks.get(0), "tick") != 0L) {
        throw envelopeFailure("official close captured tick differs from its evidence");
      }
      if (sourceStateVersion
          != requiredNonNegativeLong(ticks.get(ticks.size() - 1), "quoteStateVersion")) {
        throw envelopeFailure("official close source state version differs from its evidence");
      }
      java.util.Collections.sort(prices);
      if (prices.isEmpty() || prices.get((prices.size() - 1) / 2).longValue() != close) {
        throw envelopeFailure("official close lower-center median does not re-derive");
      }
      java.util.TreeSet<Long> instrumentDays =
          snapshotDays.computeIfAbsent(instrument, ignored -> new java.util.TreeSet<Long>());
      if (instrumentDays.size() >= MAX_OFFICIAL_CLOSE_WINDOW_DAYS
          || !instrumentDays.add(Long.valueOf(gameDay))) {
        throw envelopeFailure("official close daily snapshot identity is duplicated");
      }
      java.util.TreeMap<Long, java.util.TreeSet<Long>> pendingDays = observedDays.get(instrument);
      if (pendingDays != null
          && pendingDays.headMap(Long.valueOf(gameDay), true).values().stream()
              .anyMatch(values -> !values.isEmpty())) {
        throw envelopeFailure("official close keeps pending ticks at or before a certified day");
      }
      previousSnapshotInstrument = instrument;
      previousSnapshotDay = gameDay;
    }
  }

  /**
   * 仅供同包协议测试调用完整快照信封校验。
   *
   * <p>该入口不加载 DLL，也不把测试快照写入任何运行时；生产代码仍通过 transport 响应调用。
   */
  static void validateSnapshotDocumentForTest(
      String snapshotJson, String generation, long dayId, long tick, String stateHash) {
    validateSnapshotDocument(
        snapshotJson,
        new ObservationV1(
            0L,
            new org.sectorbourse.contracts.persistence.GenerationId(generation),
            dayId,
            tick,
            tick,
            stateHash),
        stateHash);
  }

  static Set<String> snapshotFieldsV7(
      boolean hasMargin, boolean hasTermination, boolean hasBorrow, boolean hasShort) {
    LinkedHashSet<String> fields =
        new LinkedHashSet<String>(
            Arrays.asList(
                "schema_version",
                "canonical_encoding_version",
                "generation_id",
                "day_id",
                "tick",
                "ticks_per_day",
                "max_active_orders",
                "reservation_policy",
                "quotes",
                "account_ids",
                "ledger",
                "positions",
                "orders"));
    if (hasMargin) {
      fields.add("margin_capacity");
    }
    if (hasBorrow) {
      fields.add("stock_borrow_pools");
    }
    if (hasShort) {
      fields.add("short_position_books");
    }
    fields.add("risk_confirmation_states");
    fields.add("tick_consumed");
    fields.add("day_consumed");
    fields.add("tick_receipts");
    if (hasTermination) {
      fields.add("termination_receipts");
    }
    fields.add("state_hash");
    return Collections.unmodifiableSet(fields);
  }

  static Set<String> snapshotFieldsV8(
      boolean hasMargin,
      boolean hasTermination,
      boolean hasBorrow,
      boolean hasShort,
      boolean hasRisk) {
    LinkedHashSet<String> fields =
        new LinkedHashSet<String>(snapshotFieldsV7(hasMargin, hasTermination, hasBorrow, hasShort));
    if (!hasRisk) {
      fields.remove("risk_confirmation_states");
    }
    fields.add("circuit_breaker_states");
    return Collections.unmodifiableSet(fields);
  }

  static Set<String> snapshotFieldsV9(
      boolean hasMargin,
      boolean hasTermination,
      boolean hasBorrow,
      boolean hasShort,
      boolean hasRisk) {
    LinkedHashSet<String> fields =
        new LinkedHashSet<String>(
            snapshotFieldsV8(hasMargin, hasTermination, hasBorrow, hasShort, hasRisk));
    fields.add("liquidation_plans");
    return Collections.unmodifiableSet(fields);
  }

  static Set<String> snapshotFieldsV10(
      boolean hasMargin,
      boolean hasTermination,
      boolean hasBorrow,
      boolean hasShort,
      boolean hasRisk,
      boolean hasCircuitBreakers,
      boolean hasLiquidationPlans) {
    LinkedHashSet<String> fields =
        new LinkedHashSet<String>(
            snapshotFieldsV9(hasMargin, hasTermination, hasBorrow, hasShort, hasRisk));
    if (!hasCircuitBreakers) {
      fields.remove("circuit_breaker_states");
    }
    if (!hasLiquidationPlans) {
      fields.remove("liquidation_plans");
    }
    fields.add("commodity_contract_policy");
    fields.add("commodity_margin_policy");
    fields.add("commodity_contract_book");
    fields.add("commodity_contract_book_state_hash");
    return Collections.unmodifiableSet(fields);
  }

  static Set<String> snapshotFieldsV11(
      boolean hasMargin,
      boolean hasTermination,
      boolean hasBorrow,
      boolean hasShort,
      boolean hasRisk,
      boolean hasCircuitBreakers,
      boolean hasLiquidationPlans,
      boolean hasCommodity) {
    LinkedHashSet<String> fields =
        new LinkedHashSet<String>(
            snapshotFieldsV9(hasMargin, hasTermination, hasBorrow, hasShort, hasRisk));
    if (!hasCircuitBreakers) {
      fields.remove("circuit_breaker_states");
    }
    if (!hasLiquidationPlans) {
      fields.remove("liquidation_plans");
    }
    if (hasCommodity) {
      fields.add("commodity_contract_policy");
      fields.add("commodity_margin_policy");
      fields.add("commodity_contract_book");
      fields.add("commodity_contract_book_state_hash");
    }
    fields.add("official_close_history");
    return Collections.unmodifiableSet(fields);
  }

  /**
   * 校验当前快照中的终止回执 envelope。
   *
   * <p>Java 只确认回执外部身份、金额与持仓证据范围；内嵌账本交易的规范编码、字段完整性和 owner 一致性由 Rust snapshot decoder 与恢复路径负责。
   */
  private static void validateTerminationReceiptSnapshot(
      Map<String, Object> receipt, String snapshotGeneration) {
    requireExactKeys(
        receipt, TERMINATION_RECEIPT_SNAPSHOT_FIELDS_V3, "snapshot termination receipt");
    String idempotencyKey = requiredText(receipt, "idempotency_key");
    String accountId = requiredText(receipt, "account_id");
    String instrumentId = requiredText(receipt, "instrument_id");
    String transactionId = requiredText(receipt, "transaction_id");
    // 持久化快照中的交易文本由 Rust decoder 负责语义；Java 只确认该字段为非空字符串。
    requiredText(receipt, "ledger_transaction_json");
    String termsHash = requiredText(receipt, "terms_hash");
    String auditBatchIdentityHash =
        receipt.containsKey("audit_batch_identity_hash")
            ? requiredText(receipt, "audit_batch_identity_hash")
            : termsHash;
    if (idempotencyKey.isEmpty()
        || accountId.isEmpty()
        || instrumentId.isEmpty()
        || transactionId.isEmpty()
        || !isLowerHex64(requiredText(receipt, "quote_hash"))
        || !isLowerHex64(requiredText(receipt, "expected_company_state_hash"))
        || !isLowerHex64(requiredText(receipt, "expected_market_evidence_hash"))
        || !isLowerHex64(termsHash)
        || !isLowerHex64(auditBatchIdentityHash)
        || !isLowerHex64(requiredText(receipt, "before_position_hash"))
        || !isLowerHex64(requiredText(receipt, "after_position_hash"))) {
      throw envelopeFailure("snapshot termination receipt identity is invalid");
    }
    try {
      new GenerationId(requiredText(receipt, "expected_generation_id"));
    } catch (RuntimeException failure) {
      throw envelopeFailure("snapshot termination receipt generation is invalid");
    }
    if (!snapshotGeneration.equals(requiredText(receipt, "expected_generation_id"))) {
      throw envelopeFailure("snapshot termination receipt generation differs from snapshot");
    }
    long beforeVersion = requiredPositiveLong(receipt, "before_position_version");
    long afterVersion = requiredPositiveLong(receipt, "after_position_version");
    if (afterVersion != Math.addExact(beforeVersion, 1L)) {
      throw envelopeFailure("snapshot termination receipt position range is invalid");
    }
    long settledQuantity = requiredPositiveLong(receipt, "settled_quantity_units");
    long referencePrice = requiredPositiveLong(receipt, "reference_price_raw");
    long feeRatePpm = requiredNonNegativeLong(receipt, "fee_rate_ppm");
    requiredNonNegativeLong(receipt, "fixed_fee_minor_units");
    requiredNonNegativeLong(receipt, "explicit_haircut_bps");
    long grossNotional = requiredNonNegativeLong(receipt, "gross_notional_minor_units");
    long explicitHaircut = requiredNonNegativeLong(receipt, "explicit_haircut_minor_units");
    long grossCashflow = requiredPositiveLong(receipt, "gross_cashflow_minor_units");
    long carryingAmount = requiredNonNegativeLong(receipt, "carrying_amount_minor_units");
    long terminationFee = requiredNonNegativeLong(receipt, "termination_fee_minor_units");
    long netCashflow = requiredLong(receipt, "net_cashflow_minor_units");
    long cashIncrease = requiredNonNegativeLong(receipt, "cash_increase_minor_units");
    long cashDecrease = requiredNonNegativeLong(receipt, "cash_decrease_minor_units");
    long debtIncrease = requiredNonNegativeLong(receipt, "debt_increase_minor_units");
    long realizedPnl = requiredLong(receipt, "realized_pnl_minor_units");
    requiredNonNegativeLong(receipt, "state_generation");
    if (feeRatePpm > RatePpm.UNIT_INTERVAL_MAX_PPM
        || grossNotional != Math.multiplyExact(settledQuantity, referencePrice)
        || grossCashflow != Math.subtractExact(grossNotional, explicitHaircut)
        || netCashflow != Math.subtractExact(grossCashflow, terminationFee)
        || realizedPnl != Math.subtractExact(grossCashflow, carryingAmount)) {
      throw envelopeFailure("snapshot termination receipt gross notional is invalid");
    }
    long obligation = netCashflow < 0L ? Math.negateExact(netCashflow) : 0L;
    if (cashIncrease != Math.max(netCashflow, 0L)
        || Math.addExact(cashDecrease, debtIncrease) != obligation) {
      throw envelopeFailure("snapshot termination receipt cash waterfall is invalid");
    }
    if (!transactionId.equals("term-tx-" + auditBatchIdentityHash)) {
      throw envelopeFailure("snapshot termination receipt transaction identity disagrees");
    }
  }

  private static void validateCircuitBreakerStates(Map<String, Object> snapshot) {
    List<Map<String, Object>> states =
        requiredObjectList(snapshot, "circuit_breaker_states", "snapshot circuit breaker states");
    List<Map<String, Object>> quotes = requiredObjectList(snapshot, "quotes", "snapshot quotes");
    long snapshotTick = requiredNonNegativeLong(snapshot, "tick");
    long snapshotDay = requiredNonNegativeLong(snapshot, "day_id");
    if (states.isEmpty() || states.size() != quotes.size()) {
      throw envelopeFailure("snapshot circuit breaker state count is invalid");
    }
    Set<String> instruments = new java.util.LinkedHashSet<String>();
    for (Map<String, Object> quote : quotes) {
      if (!instruments.add(requiredText(quote, "instrument_id"))) {
        throw envelopeFailure("snapshot quote instrument is duplicated");
      }
    }
    Set<String> breakerInstruments = new java.util.LinkedHashSet<String>();
    Set<String> stateFields =
        keys(
            "schemaVersion",
            "instrumentId",
            "policy",
            "lastTick",
            "lastDay",
            "lastAcceptedTick",
            "lastAcceptedRiskPrice",
            "lastAcceptedBid",
            "lastAcceptedAsk",
            "lastObservedPrice",
            "currentDayReferencePrice",
            "dayReferencePrices",
            "recentAbsoluteMovesBps",
            "pausedUntilTick",
            "dailyLimitDay",
            "cooldownUntilDay");
    Set<String> policyFields =
        keys(
            "schemaVersion",
            "abnormalTickMoveBps",
            "volatilityMultiple",
            "volatilityLookbackTicks",
            "pauseTicks",
            "dailyLimitMoveBps",
            "multiDayLimitMoveBps",
            "cooldownDays");
    for (Map<String, Object> state : states) {
      requireExactKeys(state, stateFields, "snapshot circuit breaker state");
      String instrumentId = requiredText(state, "instrumentId");
      if (!instruments.contains(instrumentId) || !breakerInstruments.add(instrumentId)) {
        throw envelopeFailure("snapshot circuit breaker instrument is outside its runtime");
      }
      if (requiredNonNegativeLong(state, "schemaVersion") != 1L) {
        throw envelopeFailure("snapshot circuit breaker schema version is invalid");
      }
      Map<String, Object> policy = strictObject(state.get("policy"), "circuit breaker policy");
      requireExactKeys(policy, policyFields, "snapshot circuit breaker policy");
      if (requiredNonNegativeLong(policy, "schemaVersion") != 1L
          || requiredPositiveLong(policy, "abnormalTickMoveBps") != 6_000_000L
          || requiredPositiveLong(policy, "volatilityMultiple") != 3L
          || requiredPositiveLong(policy, "volatilityLookbackTicks") != 20L
          || requiredPositiveLong(policy, "pauseTicks") != 3L
          || requiredPositiveLong(policy, "dailyLimitMoveBps") != 12_000_000L
          || requiredPositiveLong(policy, "multiDayLimitMoveBps") != 25_000_000L
          || requiredPositiveLong(policy, "cooldownDays") != 3L) {
        throw envelopeFailure("snapshot circuit breaker policy is invalid");
      }
      Long lastTick = nullableLong(state, "lastTick");
      Long lastDay = nullableLong(state, "lastDay");
      Long acceptedTick = nullableLong(state, "lastAcceptedTick");
      Long acceptedPrice = nullableLong(state, "lastAcceptedRiskPrice");
      Long acceptedBid = nullableLong(state, "lastAcceptedBid");
      Long acceptedAsk = nullableLong(state, "lastAcceptedAsk");
      Long observedPrice = nullableLong(state, "lastObservedPrice");
      Long currentDayReference = nullableLong(state, "currentDayReferencePrice");
      Long pausedUntilTick = nullableLong(state, "pausedUntilTick");
      Long dailyLimitDay = nullableLong(state, "dailyLimitDay");
      Long cooldownUntilDay = nullableLong(state, "cooldownUntilDay");
      boolean acceptedPresent = acceptedPrice != null;
      if (acceptedPresent != (acceptedTick != null)
          || acceptedPresent != (acceptedBid != null)
          || acceptedPresent != (acceptedAsk != null)
          || acceptedPresent != (observedPrice != null)
          || (lastTick != null) != (lastDay != null)
          || (lastTick != null && lastDay != null && (lastTick < 0L || lastDay < 0L))
          || (lastTick != null && lastTick > snapshotTick)
          || (lastDay != null && lastDay > snapshotDay)
          || (acceptedTick != null && acceptedTick < 0L)
          || (acceptedTick != null && lastTick != null && acceptedTick > lastTick)
          || (pausedUntilTick != null && pausedUntilTick < 0L)
          || (pausedUntilTick != null && lastTick != null && pausedUntilTick < lastTick)
          || (acceptedPrice != null && acceptedPrice <= 0L)
          || (acceptedBid != null && acceptedBid <= 0L)
          || (acceptedAsk != null && acceptedAsk <= 0L)
          || (currentDayReference != null && currentDayReference <= 0L)
          || (dailyLimitDay != null && dailyLimitDay < 0L)
          || (cooldownUntilDay != null && cooldownUntilDay < 0L)
          || (acceptedBid != null && acceptedAsk != null && acceptedAsk < acceptedBid)) {
        throw envelopeFailure("snapshot circuit breaker state coupling is invalid");
      }
      if (!(state.get("dayReferencePrices") instanceof Map)
          || !(state.get("recentAbsoluteMovesBps") instanceof List)) {
        throw envelopeFailure("snapshot circuit breaker history types are invalid");
      }
      Map<?, ?> dayReferences = (Map<?, ?>) state.get("dayReferencePrices");
      if (lastDay == null && (!dayReferences.isEmpty() || currentDayReference != null)) {
        throw envelopeFailure("snapshot circuit breaker empty-day coupling is invalid");
      }
      if (lastDay != null
          && (currentDayReference == null
              || !currentDayReference.equals(dayReferences.get(Long.toString(lastDay))))) {
        throw envelopeFailure("snapshot circuit breaker day reference is invalid");
      }
      for (Map.Entry<?, ?> entry : dayReferences.entrySet()) {
        if (!(entry.getKey() instanceof String)
            || !(entry.getValue() instanceof Number)
            || ((Number) entry.getValue()).longValue() <= 0L) {
          throw envelopeFailure("snapshot circuit breaker day history is invalid");
        }
        try {
          long day = Long.parseLong((String) entry.getKey());
          if (day < 0L || day > snapshotDay) {
            throw envelopeFailure("snapshot circuit breaker day history is invalid");
          }
        } catch (NumberFormatException exception) {
          throw envelopeFailure("snapshot circuit breaker day history is invalid", exception);
        }
      }
      List<?> moves = (List<?>) state.get("recentAbsoluteMovesBps");
      if (moves.size() > 20) {
        throw envelopeFailure("snapshot circuit breaker history is oversized");
      }
      for (Object move : moves) {
        if (!(move instanceof Number) || ((Number) move).longValue() < 0L) {
          throw envelopeFailure("snapshot circuit breaker history is invalid");
        }
      }
    }
  }

  private static void validateLiquidationPlanSnapshots(
      Map<String, Object> snapshot, List<String> accountIds) {
    List<Map<String, Object>> plans =
        requiredObjectList(snapshot, "liquidation_plans", "snapshot liquidation plans");
    if (plans.isEmpty() || plans.size() > accountIds.size()) {
      throw envelopeFailure("snapshot liquidation plan count is invalid");
    }
    Set<String> quoteInstruments = new java.util.LinkedHashSet<String>();
    for (Map<String, Object> quote : requiredObjectList(snapshot, "quotes", "snapshot quotes")) {
      quoteInstruments.add(requiredText(quote, "instrument_id"));
    }
    Set<String> planAccounts = new java.util.LinkedHashSet<String>();
    String previousAccount = null;
    Set<String> wrapperFields = keys("schemaVersion", "plan", "stateHash");
    Set<String> activeStatuses = keys("PLANNED", "APPROVED", "EXECUTING", "PARTIALLY_FILLED");
    Set<String> terminalStatuses = keys("COMPLETED", "DEFICIT", "ABORTED_FOR_AUDIT");
    Set<String> planCauses = keys("MARGIN_CALL", "USER_FULL_LIQUIDATION", "SAFETY_UNLOAD");
    for (Map<String, Object> wrapper : plans) {
      requireExactKeys(wrapper, wrapperFields, "snapshot liquidation plan wrapper");
      if (requiredNonNegativeLong(wrapper, "schemaVersion") != 1L
          || !isLowerHex64(requiredText(wrapper, "stateHash"))) {
        throw envelopeFailure("snapshot liquidation plan wrapper is invalid");
      }
      Map<String, Object> plan = strictObject(wrapper.get("plan"), "snapshot liquidation plan");
      String accountId = requiredText(plan, "accountId");
      String planId = requiredText(plan, "planId");
      requiredText(plan, "riskPolicyId");
      String status = requiredText(plan, "status");
      String cause = requiredText(plan, "cause");
      if (!accountIds.contains(accountId)
          || !planAccounts.add(accountId)
          || (previousAccount != null && previousAccount.compareTo(accountId) >= 0)
          || (!activeStatuses.contains(status) && !terminalStatuses.contains(status))
          || !planCauses.contains(cause)) {
        throw envelopeFailure("snapshot liquidation plan identity or status is invalid");
      }
      if (requiredNonNegativeLong(plan, "schemaVersion") != 1L
          || requiredNonNegativeLong(plan, "triggerTick") < 0L
          || !(plan.get("lastRiskEvidence") instanceof Map)
          || requiredObjectList(plan, "entries", "snapshot liquidation entries").isEmpty()) {
        throw envelopeFailure("snapshot liquidation plan core evidence is invalid");
      }
      Map<String, Object> riskEvidence =
          strictObject(plan.get("lastRiskEvidence"), "snapshot liquidation risk evidence");
      if (requiredNonNegativeLong(riskEvidence, "asOfTick") < 0L
          || !isLowerHex64(requiredText(riskEvidence, "snapshotHash"))) {
        throw envelopeFailure("snapshot liquidation risk evidence is invalid");
      }
      try {
        new org.sectorbourse.contracts.persistence.GenerationId(
            requiredText(riskEvidence, "stateGeneration"));
      } catch (RuntimeException exception) {
        throw envelopeFailure("snapshot liquidation generation is invalid", exception);
      }
      Map<String, Object> pending =
          nullableObject(plan, "pendingBatch", "snapshot liquidation pending batch");
      if (pending != null) {
        if (!requiredText(pending, "planId").equals(planId)
            || !requiredText(pending, "accountId").equals(accountId)
            || !quoteInstruments.contains(requiredText(pending, "instrumentId"))
            || !isLowerHex64(requiredText(pending, "riskSnapshotHash"))
            || !isLowerHex64(requiredText(pending, "budgetSnapshotHash"))) {
          throw envelopeFailure("snapshot liquidation pending batch is invalid");
        }
      }
      previousAccount = accountId;
    }
  }

  /**
   * 解析只读终止回执，并重新校验交易围栏、经济闭合和持仓证据。
   *
   * <p>该解析不依赖原 UI 命令仍在内存中，因此可用于完全重启后的 Java audit 重建。
   */
  private MarginCapacityMutationResultV1 parseMarginCapacityMutation(
      LiveRuntimeEnvelopeV1 response,
      long expectedSequence,
      String expectedAccountId,
      MarginCapacityReserveCommandV1 reserveCommand,
      MarginCapacitySettleCommandV1 settleCommand) {
    if (response.status != LiveRuntimeEnvelopeV1.StatusV1.APPLIED
        && response.status != LiveRuntimeEnvelopeV1.StatusV1.REPLAYED) {
      throw unexpectedStatus(
          response, reserveCommand != null ? "reserveMarginCapacity" : "settleMarginCapacity");
    }
    if (response.snapshotJson != null) {
      throw envelopeFailure("margin capacity response contains a snapshot");
    }
    boolean applied = response.status == LiveRuntimeEnvelopeV1.StatusV1.APPLIED;
    if (applied) {
      if (expectedSequence != observation.sequence) {
        throw stateFenceFailure("applied margin capacity command used a stale sequence fence");
      }
      requireMutationObservation(response.observation, true, false);
    } else {
      requireMarginCapacityReplayObservation(response.observation, expectedSequence);
    }
    Map<String, Object> result = requireResult(response);
    requireExactKeys(result, MARGIN_CAPACITY_RESULT_FIELDS, "margin capacity result");
    String accountId = requiredText(result, "accountId");
    if (!accountId.equals(expectedAccountId)) {
      throw envelopeFailure("margin capacity result belongs to another account");
    }
    MarginCapacityMutationStatusV1 resultStatus =
        enumValue(
            MarginCapacityMutationStatusV1.class,
            requiredText(result, "status"),
            "margin capacity status");
    if (applied) {
      boolean validApplied =
          reserveCommand != null
              ? resultStatus == MarginCapacityMutationStatusV1.RESERVED
              : resultStatus == MarginCapacityMutationStatusV1.RELEASED
                  || resultStatus == MarginCapacityMutationStatusV1.CONSUMED;
      if (!validApplied) {
        throw envelopeFailure("APPLIED margin capacity result status is inconsistent");
      }
    } else if (resultStatus != MarginCapacityMutationStatusV1.REPLAYED) {
      throw envelopeFailure("REPLAYED margin capacity result status is inconsistent");
    }
    long totalHeldMinorUnits = requiredNonNegativeLong(result, "totalHeldMinorUnits");
    String journalStateHash = requiredText(result, "journalStateHash");
    if (!isLowerHex64(journalStateHash)) {
      throw formatFailure("margin capacity journalStateHash is not lower-case SHA-256");
    }
    MarginCapacityEntryV1 entry =
        parseMarginCapacityEntry(requiredObject(result, "entry", "margin capacity entry"));
    if (reserveCommand != null) {
      requireReserveMarginCapacityEntry(reserveCommand, entry, resultStatus, totalHeldMinorUnits);
    } else {
      requireSettleMarginCapacityEntry(settleCommand, entry, resultStatus);
    }
    observation = response.observation;
    return new MarginCapacityMutationResultV1(
        applied ? MutationStatusV1.APPLIED : MutationStatusV1.REPLAYED,
        response.observation,
        accountId,
        resultStatus,
        entry,
        Money.ofMinorUnits(totalHeldMinorUnits),
        journalStateHash);
  }

  private static void requireReserveMarginCapacityEntry(
      MarginCapacityReserveCommandV1 command,
      MarginCapacityEntryV1 entry,
      MarginCapacityMutationStatusV1 resultStatus,
      long totalHeldMinorUnits) {
    if (!entry.reservationId().equals(command.reservationId())
        || !entry.orderId().equals(command.orderId())
        || !entry.instrumentId().equals(command.instrumentId())
        || !entry.amount().equals(command.amount())
        || entry.accountLedgerVersion() != command.accountLedgerVersion()
        || entry.createdTick() != command.createdTick()
        || !entry.reserveCommandId().equals(command.commandId())) {
      throw envelopeFailure("margin reserve entry does not match the submitted command");
    }
    if (entry.status() == MarginCapacityEntryStatusV1.HELD
        && entry.amount().minorUnits() > totalHeldMinorUnits) {
      throw envelopeFailure("margin total held is smaller than the held entry amount");
    }
    if (resultStatus == MarginCapacityMutationStatusV1.RESERVED) {
      if (entry.status() != MarginCapacityEntryStatusV1.HELD) {
        throw envelopeFailure("RESERVED margin result requires a HELD entry");
      }
    }
  }

  private static void requireSettleMarginCapacityEntry(
      MarginCapacitySettleCommandV1 command,
      MarginCapacityEntryV1 entry,
      MarginCapacityMutationStatusV1 resultStatus) {
    Objects.requireNonNull(command, "settleCommand");
    if (!entry.reservationId().equals(command.reservationId())
        || !entry.settleCommandId().orElse("").equals(command.commandId())
        || !entry.settlementTick().isPresent()
        || entry.settlementTick().getAsLong() != command.settlementTick()
        || !entry.consumedAmount().equals(command.consumedAmount())) {
      throw envelopeFailure("margin settle entry does not match the submitted command");
    }
    if (resultStatus == MarginCapacityMutationStatusV1.RELEASED
        && entry.status() != MarginCapacityEntryStatusV1.RELEASED) {
      throw envelopeFailure("RELEASED margin result requires a RELEASED entry");
    }
    if (resultStatus == MarginCapacityMutationStatusV1.CONSUMED
        && entry.status() != MarginCapacityEntryStatusV1.CONSUMED) {
      throw envelopeFailure("CONSUMED margin result requires a CONSUMED entry");
    }
  }

  private static MarginCapacityEntryV1 parseMarginCapacityEntry(Map<String, Object> entry) {
    requireExactKeys(entry, MARGIN_CAPACITY_ENTRY_FIELDS, "margin capacity entry");
    MarginCapacityEntryStatusV1 status =
        enumValue(
            MarginCapacityEntryStatusV1.class,
            requiredText(entry, "status"),
            "margin capacity entry status");
    Long settlementTick = nullableLong(entry, "settlementTick");
    if (settlementTick != null && settlementTick.longValue() < 0L) {
      throw formatFailure("margin capacity settlementTick must be non-negative");
    }
    String settleCommandId = nullableNonBlankText(entry, "settleCommandId");
    return new MarginCapacityEntryV1(
        requiredText(entry, "reservationId"),
        requiredText(entry, "orderId"),
        requiredText(entry, "instrumentId"),
        Money.ofMinorUnits(requiredPositiveLong(entry, "amountMinorUnits")),
        requiredNonNegativeLong(entry, "accountLedgerVersion"),
        requiredNonNegativeLong(entry, "createdTick"),
        status,
        Money.ofMinorUnits(requiredNonNegativeLong(entry, "consumedAmountMinorUnits")),
        Money.ofMinorUnits(requiredNonNegativeLong(entry, "releasedAmountMinorUnits")),
        settlementTick,
        requiredNonNegativeLong(entry, "version"),
        requiredText(entry, "reserveCommandId"),
        settleCommandId);
  }

  private static TerminationReceiptViewV1 parseTerminationReceiptView(
      Map<String, Object> result, ObservationV1 responseObservation, String expectedAccountId) {
    requireExactKeys(result, TERMINATION_SETTLEMENT_RESULT_FIELDS, "termination receipt");
    if (requiredBoolean(result, "replayed")) {
      throw envelopeFailure("persisted termination receipt must not report replay");
    }
    String transactionId = requiredText(result, "transactionId");
    String auditBatchIdentityHash = requiredText(result, "auditBatchIdentityHash");
    if (!isLowerHex64(auditBatchIdentityHash)) {
      throw envelopeFailure("termination receipt audit batch identity is invalid");
    }
    LedgerTransaction transaction =
        parseLedgerTransactionWireV1(
            result.get("ledgerTransaction"), "termination receipt ledgerTransaction");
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
        positiveQuantity(requiredNonNegativeLong(result, "settledQuantityUnits")).units();
    Price referencePrice = positivePrice(requiredPositiveLong(result, "referencePriceRaw"));
    long grossNotional = requiredNonNegativeLong(result, "grossNotionalMinorUnits");
    long haircut = requiredNonNegativeLong(result, "explicitHaircutMinorUnits");
    long grossCashflow = requiredPositiveLong(result, "grossCashflowMinorUnits");
    long carryingAmount = requiredNonNegativeLong(result, "carryingAmountMinorUnits");
    long fee = requiredNonNegativeLong(result, "terminationFeeMinorUnits");
    long netCashflow = requiredLong(result, "netCashflowMinorUnits");
    long cashIncrease = requiredNonNegativeLong(result, "cashIncreaseMinorUnits");
    long cashDecrease = requiredNonNegativeLong(result, "cashDecreaseMinorUnits");
    long debtIncrease = requiredNonNegativeLong(result, "debtIncreaseMinorUnits");
    long realizedPnl = requiredLong(result, "realizedPnlMinorUnits");
    long beforeVersion = requiredPositiveLong(result, "beforePositionVersion");
    long afterVersion = requiredPositiveLong(result, "afterPositionVersion");
    String beforeHash = requiredText(result, "beforePositionHash");
    String afterHash = requiredText(result, "afterPositionHash");
    if (!isLowerHex64(beforeHash)
        || !isLowerHex64(afterHash)
        || afterVersion != Math.addExact(beforeVersion, 1L)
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

  private void requireUnchangedObservation(ObservationV1 next) {
    requireHandleAndObservation(next);
    if (!observation.equals(next)) {
      throw stateFenceFailure("non-mutating response changed sequence, tick, or state hash");
    }
  }

  private void requireMutationObservation(
      ObservationV1 next, boolean applied, boolean allowClockAdvance) {
    requireHandleAndObservation(next);
    if (!observation.generation.equals(next.generation)) {
      throw stateFenceFailure("response generation changed");
    }
    if (!allowClockAdvance && (observation.dayId != next.dayId || observation.tick != next.tick)) {
      throw stateFenceFailure("non-advance command changed day or tick");
    }
    if (!allowClockAdvance && observation.ledgerTick != next.ledgerTick) {
      throw stateFenceFailure("non-advance command changed the global ledger tick");
    }
    if (next.ledgerTick < observation.ledgerTick) {
      throw stateFenceFailure("global ledger tick regressed");
    }
    long expectedSequence;
    if (applied) {
      if (observation.sequence == Long.MAX_VALUE) {
        throw stateFenceFailure("sequence exhausted");
      }
      expectedSequence = observation.sequence + 1L;
      if (observation.stateHash.equals(next.stateHash)) {
        throw stateFenceFailure("applied mutation did not change state hash");
      }
    } else {
      expectedSequence = observation.sequence;
      if (!observation.stateHash.equals(next.stateHash)
          || observation.dayId != next.dayId
          || observation.tick != next.tick) {
        throw stateFenceFailure("non-applied command changed authoritative state");
      }
    }
    if (next.sequence != expectedSequence) {
      throw stateFenceFailure("response sequence does not match mutation status");
    }
  }

  /**
   * 校验丢失响应后的市场推进重放观察。
   *
   * <p>重放可以返回原观察，也可以返回同一次推进已经提交后的更新观察；后者允许 sequence、日期、 tick、ledgerTick 与 stateHash 前进，但不允许
   * generation 变化或任何时间坐标回退。
   */
  private void requireMarketAdvanceReplayObservation(ObservationV1 next) {
    requireHandleAndObservation(next);
    if (!observation.generation.equals(next.generation)
        || next.sequence < observation.sequence
        || next.ledgerTick < observation.ledgerTick
        || next.dayId < observation.dayId
        || (next.dayId == observation.dayId && next.tick < observation.tick)) {
      throw stateFenceFailure("market advance replay observation regressed or changed generation");
    }
    if (next.sequence == observation.sequence
        && (!observation.stateHash.equals(next.stateHash)
            || observation.dayId != next.dayId
            || observation.tick != next.tick
            || observation.ledgerTick != next.ledgerTick)) {
      throw stateFenceFailure("market advance replay changed state without sequence progress");
    }
    if (next.sequence > observation.sequence && observation.stateHash.equals(next.stateHash)) {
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

  private void requireMarginCapacityReplayObservation(ObservationV1 next, long expectedSequence) {
    requireHandleAndObservation(next);
    if (!observation.generation.equals(next.generation)
        || expectedSequence > observation.sequence
        || next.sequence < observation.sequence) {
      throw stateFenceFailure("margin capacity replay observation is inconsistent");
    }
    if (next.sequence == observation.sequence
        && (!observation.stateHash.equals(next.stateHash)
            || observation.dayId != next.dayId
            || observation.tick != next.tick)) {
      throw stateFenceFailure("margin capacity replay changed state without sequence progress");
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

  private void requireHandleAndObservation(ObservationV1 next) {
    if (next == null) {
      throw envelopeFailure("response observation is missing");
    }
  }

  private static String requireStrictJsonObjectText(String source, String label) {
    Objects.requireNonNull(source, label);
    strictObject(source, label);
    return source;
  }

  private static String requireHostViewRequestAccountId(String requestJson) {
    Map<String, Object> request = strictObject(requestJson, "readCommittedHostView request");
    requireAllowedKeys(request, HOST_VIEW_REQUEST_FIELDS, "readCommittedHostView request");
    requireRequiredKeys(
        request, HOST_VIEW_REQUEST_REQUIRED_FIELDS, "readCommittedHostView request");
    if (requiredPositiveU32(request, "schemaVersion") != 1L) {
      throw formatFailure("readCommittedHostView schemaVersion must be 1");
    }
    String accountId = requireText(requiredText(request, "accountId"), "accountId");
    String expectedGeneration = nullableText(request, "expectedGeneration");
    Long expectedSequence = nullableLong(request, "expectedSequence");
    if ((expectedGeneration == null) != (expectedSequence == null)) {
      throw formatFailure(
          "readCommittedHostView expectedGeneration and expectedSequence must be paired");
    }
    if (expectedGeneration != null) {
      requireText(expectedGeneration, "expectedGeneration");
    }
    if (expectedSequence != null && expectedSequence.longValue() < 0L) {
      throw formatFailure("readCommittedHostView expectedSequence must be non-negative");
    }
    return accountId;
  }

  private static HostEnvelopeV1 invokeHostTransport(Invocation invocation, String operation) {
    String source;
    try {
      source = invocation.call();
    } catch (LiveRuntimeClientException exception) {
      throw exception;
    } catch (RuntimeException exception) {
      throw new LiveRuntimeClientException(
          TRANSPORT_DIAGNOSTIC,
          "",
          operation + " transport failed: " + exception.getMessage(),
          null,
          exception,
          LiveRuntimeErrorContractV1.hostTransportFailure());
    }
    HostEnvelopeV1 response = parseHostEnvelope(source);
    if (response.status == HostStatusV1.ERROR) {
      throw new LiveRuntimeClientException(
          response.diagnosticCode,
          response.status.name(),
          response.diagnostic,
          response.observation,
          null,
          response.errorContract);
    }
    return response;
  }

  private HostEnvelopeV1 invokeHost(Invocation invocation, String operation) {
    HostEnvelopeV1 response = invokeHostTransport(invocation, operation);
    if (response.handleId == null || response.handleId.longValue() != handleId) {
      throw envelopeFailure(operation + " response handle id differs");
    }
    return response;
  }

  private static HostEnvelopeV1 parseHostEnvelope(String source) {
    Map<String, Object> root = strictObject(source, "live response");
    requireAllowedKeys(root, ENVELOPE_ALL_FIELDS, "live response");
    requireRequiredKeys(root, ENVELOPE_FIELDS, "live response");
    HostStatusV1 status =
        enumValue(HostStatusV1.class, requiredText(root, "status"), "host live status");
    String diagnosticCode = nullableNonBlankText(root, "diagnosticCode");
    String diagnostic = nullableText(root, "diagnostic");
    Long handleId = nullablePositiveLong(root, "handleId");
    ObservationV1 observation =
        parseNullableObservation(
            nullableLong(root, "sequence"),
            nullableText(root, "generation"),
            nullableLong(root, "dayId"),
            nullableLong(root, "tick"),
            nullableLong(root, "ledgerTick"),
            nullableText(root, "stateHash"));
    Object resultValue = root.get("result");
    Map<String, Object> result = resultValue == null ? null : strictObject(resultValue, "result");
    String snapshotJson = nullableNonBlankText(root, "snapshotJson");
    LiveRuntimeErrorContractV1 errorContract = null;
    if (status == HostStatusV1.ERROR) {
      if (diagnosticCode == null) {
        throw envelopeFailure("ERROR requires diagnosticCode");
      }
      if (result != null || snapshotJson != null) {
        throw envelopeFailure("ERROR must not carry success payload");
      }
      errorContract = parseErrorContract(root);
    } else {
      for (String field : ERROR_CONTRACT_FIELDS) {
        if (root.containsKey(field)) {
          throw envelopeFailure(status + " must not carry error contract field " + field);
        }
      }
      if (handleId == null || handleId.longValue() <= 0L || observation == null) {
        throw envelopeFailure(status + " requires a positive handle id and observation");
      }
      if (diagnosticCode != null || diagnostic != null) {
        throw envelopeFailure(status + " must not carry diagnostic fields");
      }
      if (result == null) {
        throw envelopeFailure(status + " requires a result object");
      }
      if (snapshotJson != null) {
        throw envelopeFailure(status + " must not carry snapshotJson");
      }
    }
    return new HostEnvelopeV1(
        status, diagnosticCode, diagnostic, handleId, observation, result, errorContract);
  }

  private static Map<String, Object> requireHostResult(HostEnvelopeV1 response) {
    if (response.result == null) {
      throw envelopeFailure(response.status + " requires a result object");
    }
    return response.result;
  }

  private static void requireHostStatus(HostEnvelopeV1 response, HostStatusV1 expected) {
    if (response.status != expected) {
      throw new LiveRuntimeClientException(
          ENVELOPE_DIAGNOSTIC,
          response.status.name(),
          "expected " + expected + " but received " + response.status,
          response.observation,
          null,
          LiveRuntimeErrorContractV1.hostProtocolFailure());
    }
  }

  private static BootstrapHostRuntimeResultV1 parseBootstrapHostRuntimeResult(
      HostEnvelopeV1 response) {
    Map<String, Object> result = requireHostResult(response);
    requireExactKeys(result, BOOTSTRAP_HOST_RUNTIME_RESULT_FIELDS, "bootstrap host runtime result");
    long bootstrapVersion = requiredPositiveU32(result, "bootstrapVersion");
    if (bootstrapVersion != 1L) {
      throw envelopeFailure("bootstrapVersion must be 1");
    }
    if (response.observation.sequence() != 0L) {
      throw envelopeFailure("bootstrap observation must start at sequence zero");
    }
    return new BootstrapHostRuntimeResultV1(
        response.handleId.longValue(),
        response.observation,
        bootstrapVersion,
        requireText(requiredText(result, "primaryInstrumentId"), "primaryInstrumentId"),
        requiredPositiveLong(result, "marketCount"),
        requiredPositiveLong(result, "accountCount"),
        requiredSha256(result, "configurationHash"),
        requiredSha256(result, "compositionHash"),
        requiredSha256(result, "bootstrapHash"));
  }

  private static CommittedHostViewResultV1 parseCommittedHostViewResult(
      HostEnvelopeV1 response, String requestedAccountId) {
    Map<String, Object> result = requireHostResult(response);
    requireExactKeys(result, COMMITTED_HOST_VIEW_RESULT_FIELDS, "committed host view result");
    long schemaVersion = requiredPositiveU32(result, "schemaVersion");
    if (schemaVersion != 1L) {
      throw envelopeFailure("committed host view schemaVersion must be 1");
    }
    Map<String, Object> observationValue =
        requiredObject(result, "observation", "committed host view observation");
    requireExactKeys(observationValue, HOST_OBSERVATION_VIEW_FIELDS, "host observation");
    ObservationV1 embeddedObservation =
        parseNullableObservation(
            Long.valueOf(requiredNonNegativeLong(observationValue, "sequence")),
            requiredText(observationValue, "generation"),
            Long.valueOf(requiredNonNegativeLong(observationValue, "dayId")),
            Long.valueOf(requiredNonNegativeLong(observationValue, "tick")),
            Long.valueOf(requiredNonNegativeLong(observationValue, "ledgerTick")),
            requiredText(observationValue, "stateHash"));
    if (embeddedObservation == null || !embeddedObservation.equals(response.observation)) {
      throw envelopeFailure("host view observation differs from its envelope observation");
    }
    String runtimeStateHash = requiredSha256(observationValue, "runtimeStateHash");
    Map<String, Object> marketObject =
        requiredObject(result, "market", "committed host market view");
    HostMarketViewV1 market = parseHostMarketView(marketObject, response.observation);
    Map<String, Object> accountObject =
        requiredObject(result, "account", "committed host account view");
    String accountId = requireText(requiredText(accountObject, "accountId"), "accountId");
    if (requestedAccountId != null && !requestedAccountId.equals(accountId)) {
      throw envelopeFailure("host view account differs from its request");
    }
    CashTradingAccountReadViewV1 account =
        parseAccountSnapshot(accountObject, response.observation, accountId);
    Map<String, Object> orderObject = requiredObject(result, "orders", "committed host order view");
    CashTradingOrderReadViewV1 orders =
        parseOrderSnapshot(
            orderObject, response.observation, accountId, null, null, CashTradingOrderScopeV1.ALL);
    Map<String, Object> riskWrapper = requiredObject(result, "risk", "committed host risk view");
    requireExactKeys(riskWrapper, HOST_RISK_VIEW_FIELDS, "committed host risk view");
    boolean riskAvailable = requiredBoolean(riskWrapper, "available");
    Map<String, Object> riskView =
        requiredObject(riskWrapper, "view", "committed host risk payload");
    String riskPolicyId = requireText(requiredText(riskView, "riskPolicyId"), "riskPolicyId");
    RiskReadResultV1 risk =
        parseRiskRead(
            riskAvailable
                ? LiveRuntimeEnvelopeV1.StatusV1.RISK_AVAILABLE
                : LiveRuntimeEnvelopeV1.StatusV1.RISK_UNAVAILABLE,
            riskView,
            response.observation,
            accountId,
            riskPolicyId,
            true,
            null);
    Map<String, Object> sideDomainsObject =
        requiredObject(result, "sideDomains", "committed host side domains");
    HostSideDomainsViewV1 sideDomains = parseHostSideDomains(sideDomainsObject);
    return new CommittedHostViewResultV1(
        (int) schemaVersion,
        response.observation,
        runtimeStateHash,
        market,
        account,
        orders,
        risk,
        sideDomains,
        JsonWrite.write(marketObject),
        JsonWrite.write(accountObject),
        JsonWrite.write(orderObject),
        JsonWrite.write(riskWrapper),
        JsonWrite.write(sideDomainsObject));
  }

  private static HostRuntimeSnapshotResultV1 parseHostRuntimeSnapshotResult(
      LiveRuntimeEnvelopeV1 response, String accountId, String riskPolicyId) {
    Map<String, Object> result = requireResult(response);
    requireExactKeys(
        result,
        keys(
            "schemaVersion",
            "revisionKey",
            "campaignStartConfigurationJson",
            "market",
            "previousCleanMarks",
            "recentCleanMarks",
            "account",
            "orders",
            "risk",
            "accountSummary",
            "companies"),
        "host runtime snapshot result");
    if (requiredPositiveU32(result, "schemaVersion") != 1L) {
      throw envelopeFailure("host runtime snapshot schemaVersion must be 1");
    }
    String revisionKey = requiredText(result, "revisionKey");
    Object campaignStartConfigurationRaw = result.get("campaignStartConfigurationJson");
    String campaignStartConfigurationJson =
        campaignStartConfigurationRaw == null
            ? null
            : requireBoundedCanonicalJson(
                campaignStartConfigurationRaw,
                "host runtime campaignStartConfigurationJson",
                SectorBourseNativeBridge.MAX_LIVE_RUNTIME_JSON_UTF8_BYTES);
    Map<String, Object> marketObject = requiredObject(result, "market", "host runtime market");
    requireExactKeys(
        marketObject, keys("stateHash", "primaryInstrumentId", "lanes"), "host runtime market");
    String marketStateHash = requiredSha256(marketObject, "stateHash");
    String primaryInstrumentId = requiredText(marketObject, "primaryInstrumentId");
    TreeMap<String, FillStagedCommitMarketStateV1> markets =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    for (Map<String, Object> lane :
        requiredObjectList(marketObject, "lanes", "host runtime market lanes")) {
      HostMarketLaneV1 parsed = parseHostMarketLane(lane);
      if (markets.put(parsed.instrumentId(), parsed.state()) != null) {
        throw envelopeFailure("host runtime market contains a duplicate lane");
      }
    }
    FillStagedCommitMarketStateV1 primary = markets.get(primaryInstrumentId);
    if (primary == null) {
      throw envelopeFailure("host runtime primary instrument is absent from markets");
    }
    Map<String, Price> previousMarks =
        parsePriceMap(requiredObject(result, "previousCleanMarks", "previous clean marks"));
    Map<String, List<Price>> recentMarks =
        parsePriceListMap(requiredObject(result, "recentCleanMarks", "recent clean marks"));
    CashTradingAccountReadViewV1 account =
        parseAccountSnapshot(
            requiredObject(result, "account", "host runtime account"),
            response.observation,
            accountId);
    CashTradingOrderReadViewV1 orders =
        parseOrderSnapshot(
            requiredObject(result, "orders", "host runtime orders"),
            response.observation,
            accountId,
            null,
            null,
            CashTradingOrderScopeV1.ALL);
    Map<String, Object> riskObject = requiredObject(result, "risk", "host runtime risk");
    requireExactKeys(riskObject, keys("available", "view"), "host runtime risk");
    boolean riskAvailable = requiredBoolean(riskObject, "available");
    RiskReadResultV1 risk =
        parseRiskRead(
            riskAvailable
                ? LiveRuntimeEnvelopeV1.StatusV1.RISK_AVAILABLE
                : LiveRuntimeEnvelopeV1.StatusV1.RISK_UNAVAILABLE,
            requiredObject(riskObject, "view", "host runtime risk payload"),
            response.observation,
            accountId,
            riskPolicyId,
            true,
            null);
    Map<String, Object> summary =
        requiredObject(result, "accountSummary", "host runtime account summary");
    requireExactKeys(
        summary,
        keys("positionValueMinorUnits", "availableToWithdrawMinorUnits"),
        "host runtime account summary");
    long positionValueMinorUnits = requiredNonNegativeLong(summary, "positionValueMinorUnits");
    long availableToWithdrawMinorUnits =
        requiredNonNegativeLong(summary, "availableToWithdrawMinorUnits");
    ParsedCompanyProjection companies =
        parseCompanyProjection(requiredObject(result, "companies", "host runtime companies"));
    return new HostRuntimeSnapshotResultV1(
        response.observation,
        revisionKey,
        campaignStartConfigurationJson,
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

  private static HostRuntimePriceHistoryResultV1 parseHostRuntimePriceHistoryResult(
      LiveRuntimeEnvelopeV1 response, String instrumentId, int maximumSamples) {
    Map<String, Object> result = requireResult(response);
    requireExactKeys(
        result,
        keys("schemaVersion", "instrumentId", "samples"),
        "host runtime price history result");
    if (requiredPositiveU32(result, "schemaVersion") != 1L) {
      throw envelopeFailure("host runtime price history schemaVersion must be 1");
    }
    if (!instrumentId.equals(requiredText(result, "instrumentId"))) {
      throw envelopeFailure("host runtime price history instrument differs from request");
    }
    List<CommittedPriceSampleV1> samples = new ArrayList<CommittedPriceSampleV1>();
    for (Map<String, Object> value :
        requiredObjectList(result, "samples", "host runtime price history samples")) {
      requireExactKeys(
          value,
          keys(
              "dayId",
              "tick",
              "priceRaw",
              "marketActivityVolumeUnits",
              "sessionHighRaw",
              "sessionLowRaw"),
          "host runtime price sample");
      Long sessionHigh = nullablePositiveLong(value, "sessionHighRaw");
      Long sessionLow = nullablePositiveLong(value, "sessionLowRaw");
      if ((sessionHigh == null) != (sessionLow == null)) {
        throw envelopeFailure(
            "host runtime price sample session high and low must be provided together");
      }
      samples.add(
          new CommittedPriceSampleV1(
              requiredNonNegativeLong(value, "dayId"),
              requiredNonNegativeLong(value, "tick"),
              Price.ofRaw(requiredPositiveLong(value, "priceRaw")),
              requiredNonNegativeLong(value, "marketActivityVolumeUnits"),
              sessionHigh == null ? 0L : sessionHigh.longValue(),
              sessionLow == null ? 0L : sessionLow.longValue()));
    }
    if (samples.size() > maximumSamples) {
      throw envelopeFailure("host runtime price history returned more than requested");
    }
    return new HostRuntimePriceHistoryResultV1(
        response.observation, Collections.unmodifiableList(samples));
  }

  private static ParsedCompanyProjection parseCompanyProjection(Map<String, Object> value) {
    requireExactKeys(
        value,
        keys("bound", "states", "newsEntries", "industryDisruption"),
        "host runtime companies");
    boolean bound = requiredBoolean(value, "bound");
    List<CompanyLifecycleStateV1> states = new ArrayList<CompanyLifecycleStateV1>();
    TreeMap<String, CompanyLifecycleStateV1> byInstrument =
        new TreeMap<String, CompanyLifecycleStateV1>();
    for (Map<String, Object> item :
        requiredObjectList(value, "states", "host runtime company states")) {
      ParsedCompanyState parsed = parseCompanyLifecycleState(item);
      states.add(parsed.state());
      byInstrument.put(parsed.instrumentId(), parsed.state());
    }
    List<CompanyNewsArchiveEntryV1> news = new ArrayList<CompanyNewsArchiveEntryV1>();
    for (Map<String, Object> item :
        requiredObjectList(value, "newsEntries", "host runtime company news")) {
      news.add(parseCompanyNewsEntry(item));
    }
    Map<String, Object> ledgerObject =
        nullableObject(value, "industryDisruption", "host runtime industry disruption");
    Optional<IndustryDisruptionLedgerSnapshotV1> ledger =
        ledgerObject == null
            ? Optional.<IndustryDisruptionLedgerSnapshotV1>empty()
            : Optional.of(parseIndustryDisruptionLedger(ledgerObject));
    return new ParsedCompanyProjection(
        Collections.unmodifiableList(states),
        Collections.unmodifiableMap(byInstrument),
        bound
            ? Optional.of(new CompanyNewsArchiveSnapshotV1(news))
            : Optional.<CompanyNewsArchiveSnapshotV1>empty(),
        ledger);
  }

  private static ParsedCompanyState parseCompanyLifecycleState(Map<String, Object> value) {
    requireExactKeys(
        value,
        keys(
            "instrumentId",
            "identity",
            "marketExistence",
            "observationQuality",
            "historyMaturity",
            "ownershipReview",
            "instrumentLifecycle",
            "listed",
            "lifecycleVersion",
            "validObservationWindows",
            "consecutiveCompletePresentScans",
            "consecutiveCompleteMissingScans",
            "consecutiveRebirthScans",
            "consecutiveOwnershipStableScans",
            "consecutiveBelowDelistScans",
            "lastValidObservationGameDay",
            "lastSourceObservationHash",
            "marketFingerprintSetHash",
            "ownershipEvidenceHash",
            "coveragePpm",
            "economicFlowProxy",
            "assetProxy",
            "coveredMarketIds",
            "marketObservations",
            "missingMarketIds",
            "blockers",
            "policyHash"),
        "host runtime company lifecycle state");
    String instrumentId = requiredText(value, "instrumentId");
    Map<String, Object> identityObject =
        requiredObject(value, "identity", "host runtime company identity");
    requireExactKeys(
        identityObject,
        keys(
            "companyId",
            "aggregationKind",
            "factionId",
            "normalizedSector",
            "independentMarketId",
            "generation",
            "displayNameKey",
            "catalogOrigin"),
        "host runtime company identity");
    Map<String, Object> originObject =
        nullableObject(identityObject, "catalogOrigin", "host runtime company catalog origin");
    Optional<CompanyCatalogOriginV1> origin =
        originObject == null
            ? Optional.<CompanyCatalogOriginV1>empty()
            : Optional.of(
                new CompanyCatalogOriginV1(
                    requiredText(originObject, "sourceModId"),
                    requiredText(originObject, "factionId"),
                    requiredText(originObject, "categoryId"),
                    requiredText(originObject, "profileId")));
    CompanyIdentityV1 identity =
        CompanyIdentityV1.fromCanonicalFields(
            requiredText(identityObject, "companyId"),
            enumValue(
                CompanyAggregationKindV1.class,
                requiredText(identityObject, "aggregationKind"),
                "host runtime company aggregation kind"),
            requiredText(identityObject, "factionId"),
            requiredText(identityObject, "normalizedSector"),
            Optional.ofNullable(nullableNonBlankText(identityObject, "independentMarketId")),
            requiredNonNegativeLong(identityObject, "generation"),
            requiredText(identityObject, "displayNameKey"),
            origin);
    List<String> coveredMarketIds = requiredStringList(value, "coveredMarketIds");
    List<String> missingMarketIds = requiredStringList(value, "missingMarketIds");
    List<CompanyMarketObservationV1> observations = new ArrayList<CompanyMarketObservationV1>();
    for (Map<String, Object> item :
        requiredObjectList(value, "marketObservations", "host runtime company observations")) {
      requireExactKeys(
          item,
          keys(
              "marketId",
              "marketInstanceId",
              "marketFingerprintHash",
              "ownerFactionId",
              "ownership",
              "visibility",
              "normalizedSector",
              "sectorClassified",
              "coveragePpm",
              "economicFlowProxy",
              "assetProxy",
              "readable",
              "activeEconomy",
              "marketGeneration",
              "replacementEvidence"),
          "host runtime company market observation");
      observations.add(
          new CompanyMarketObservationV1(
              requiredText(item, "marketId"),
              requiredText(item, "marketInstanceId"),
              requiredText(item, "marketFingerprintHash"),
              Optional.ofNullable(nullableNonBlankText(item, "ownerFactionId")),
              enumValue(
                  CompanyMarketOwnership.class,
                  requiredText(item, "ownership"),
                  "company market ownership"),
              enumValue(
                  CompanyMarketVisibility.class,
                  requiredText(item, "visibility"),
                  "company market visibility"),
              requiredText(item, "normalizedSector"),
              requiredBoolean(item, "sectorClassified"),
              RatePpm.ofUnitInterval(requiredNonNegativeLong(item, "coveragePpm")),
              requiredNonNegativeLong(item, "economicFlowProxy"),
              requiredNonNegativeLong(item, "assetProxy"),
              requiredBoolean(item, "readable"),
              requiredBoolean(item, "activeEconomy"),
              requiredNonNegativeLong(item, "marketGeneration"),
              requiredBoolean(item, "replacementEvidence")));
    }
    Set<CompanyLifecycleBlockerV1> blockers = new LinkedHashSet<CompanyLifecycleBlockerV1>();
    for (String blocker : requiredStringList(value, "blockers")) {
      blockers.add(
          enumValue(CompanyLifecycleBlockerV1.class, blocker, "company lifecycle blocker"));
    }
    CompanyLifecycleStateV1 state =
        new CompanyLifecycleStateV1(
            identity,
            enumValue(
                MarketExistence.class,
                requiredText(value, "marketExistence"),
                "company market existence"),
            enumValue(
                ObservationQuality.class,
                requiredText(value, "observationQuality"),
                "company observation quality"),
            enumValue(
                HistoryMaturity.class,
                requiredText(value, "historyMaturity"),
                "company history maturity"),
            enumValue(
                OwnershipReview.class,
                requiredText(value, "ownershipReview"),
                "company ownership review"),
            enumValue(
                InstrumentLifecycle.class,
                requiredText(value, "instrumentLifecycle"),
                "company instrument lifecycle"),
            requiredBoolean(value, "listed"),
            requiredNonNegativeLong(value, "lifecycleVersion"),
            preciseInt(
                requiredNonNegativeU32(value, "validObservationWindows"),
                "validObservationWindows"),
            preciseInt(
                requiredNonNegativeU32(value, "consecutiveCompletePresentScans"),
                "consecutiveCompletePresentScans"),
            preciseInt(
                requiredNonNegativeU32(value, "consecutiveCompleteMissingScans"),
                "consecutiveCompleteMissingScans"),
            preciseInt(
                requiredNonNegativeU32(value, "consecutiveRebirthScans"),
                "consecutiveRebirthScans"),
            preciseInt(
                requiredNonNegativeU32(value, "consecutiveOwnershipStableScans"),
                "consecutiveOwnershipStableScans"),
            preciseInt(
                requiredNonNegativeU32(value, "consecutiveBelowDelistScans"),
                "consecutiveBelowDelistScans"),
            requiredLong(value, "lastValidObservationGameDay"),
            Optional.ofNullable(nullableNonBlankText(value, "lastSourceObservationHash")),
            requiredText(value, "marketFingerprintSetHash"),
            requiredText(value, "ownershipEvidenceHash"),
            RatePpm.ofUnitInterval(requiredNonNegativeLong(value, "coveragePpm")),
            requiredNonNegativeLong(value, "economicFlowProxy"),
            requiredNonNegativeLong(value, "assetProxy"),
            coveredMarketIds,
            observations,
            new java.util.TreeSet<String>(missingMarketIds),
            blockers,
            requiredText(value, "policyHash"));
    return new ParsedCompanyState(instrumentId, state);
  }

  private static CompanyNewsArchiveEntryV1 parseCompanyNewsEntry(Map<String, Object> value) {
    requireExactKeys(
        value,
        keys(
            "companyId",
            "marketId",
            "gameDay",
            "tick",
            "kind",
            "sourceId",
            "sourceHash",
            "signalKind",
            "effectivePressureDeltaBps",
            "lifecycleReason"),
        "host runtime company news entry");
    String signalKind = nullableNonBlankText(value, "signalKind");
    Long pressure = nullableLong(value, "effectivePressureDeltaBps");
    String lifecycleReason = nullableNonBlankText(value, "lifecycleReason");
    return CompanyNewsArchiveEntryV1.restore(
        requiredText(value, "companyId"),
        Optional.ofNullable(nullableNonBlankText(value, "marketId")),
        requiredNonNegativeLong(value, "gameDay"),
        requiredNonNegativeLong(value, "tick"),
        enumValue(
            CompanyNewsArchiveEntryV1.KindV1.class,
            requiredText(value, "kind"),
            "company news kind"),
        requiredText(value, "sourceId"),
        requiredText(value, "sourceHash"),
        signalKind == null
            ? Optional.<PublicMarketSignalKindV1>empty()
            : Optional.of(
                enumValue(PublicMarketSignalKindV1.class, signalKind, "company news signal kind")),
        pressure == null ? OptionalLong.empty() : OptionalLong.of(pressure.longValue()),
        lifecycleReason == null
            ? Optional.<org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1>empty()
            : Optional.of(
                enumValue(
                    org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1.class,
                    lifecycleReason,
                    "company news lifecycle reason")));
  }

  private static IndustryDisruptionLedgerSnapshotV1 parseIndustryDisruptionLedger(
      Map<String, Object> value) {
    requireExactKeys(
        value, keys("lastGameDay", "facilities"), "host runtime industry disruption ledger");
    long lastGameDay = requiredLong(value, "lastGameDay");
    List<IndustryDisruptionFacilityEvidenceV1> facilities =
        new ArrayList<IndustryDisruptionFacilityEvidenceV1>();
    for (Map<String, Object> item :
        requiredObjectList(value, "facilities", "host runtime disruption facilities")) {
      requireExactKeys(
          item,
          keys(
              "facilityId",
              "monthlyIncomeMinorUnits",
              "remainingDisruptedDaysMilli",
              "permanentDamageMinorUnits",
              "restartCostMinorUnits",
              "functional",
              "disrupted"),
          "host runtime disruption facility");
      facilities.add(
          IndustryDisruptionFacilityEvidenceV1.of(
              requiredText(item, "facilityId"),
              optionalLong(item, "monthlyIncomeMinorUnits"),
              optionalLong(item, "remainingDisruptedDaysMilli"),
              optionalLong(item, "permanentDamageMinorUnits"),
              optionalLong(item, "restartCostMinorUnits"),
              requiredBoolean(item, "functional"),
              requiredBoolean(item, "disrupted")));
    }
    return new IndustryDisruptionLedgerSnapshotV1(lastGameDay, facilities);
  }

  private static OptionalLong optionalLong(Map<String, Object> value, String field) {
    Long parsed = nullableLong(value, field);
    return parsed == null ? OptionalLong.empty() : OptionalLong.of(parsed.longValue());
  }

  private static TerminationPriceSampleWireV1 decodeNpcTerminationPriceSample(
      Map<String, Object> value) {
    requireExactKeys(value, TERMINATION_PRICE_SAMPLE_FIELDS, "NPC termination price sample");
    return new TerminationPriceSampleWireV1(
        requiredText(value, "snapshot_id"),
        requiredLong(value, "game_day"),
        requiredLong(value, "raw_value"),
        requiredLong(value, "adjusted_value"),
        requiredLong(value, "effective_weight_ppm"),
        requiredSha256(value, "source_hash"),
        enumValue(
            TerminationPriceSampleStatusV1.class,
            requiredText(value, "certification_status"),
            "NPC termination price sample status"));
  }

  private static TerminationPriceRecordWireV1 decodeNpcTerminationPriceRecord(
      String source, String label) {
    Map<String, Object> value = canonicalTerminationWireObject(source, label);
    requireExactKeys(value, TERMINATION_PRICE_RECORD_FIELDS, label);
    List<TerminationPriceSampleWireV1> samples = new ArrayList<TerminationPriceSampleWireV1>();
    for (Map<String, Object> sample : requiredObjectList(value, "samples", label + " samples")) {
      samples.add(decodeNpcTerminationPriceSample(sample));
    }
    return new TerminationPriceRecordWireV1(
        source,
        requiredLong(value, "record_version"),
        requiredText(value, "record_series_id"),
        requiredText(value, "record_id"),
        requiredText(value, "idempotency_key"),
        requiredText(value, "instrument_id"),
        requiredText(value, "termination_event_id"),
        enumValue(
            TerminationKindV1.class,
            requiredText(value, "termination_kind"),
            "NPC termination kind"),
        enumValue(
            TerminationValueKindV1.class,
            requiredText(value, "value_kind"),
            "NPC termination value kind"),
        requiredLong(value, "game_day"),
        requiredLong(value, "collection_end_game_day"),
        requiredLong(value, "target_window_days"),
        requiredLong(value, "minimum_certified_days"),
        requiredLong(value, "max_latest_snapshot_age_days"),
        requiredLong(value, "max_deferred_collection_days"),
        requiredLong(value, "price_quantum_raw"),
        requiredText(value, "policy_id"),
        requiredLong(value, "policy_version"),
        requiredSha256(value, "policy_hash"),
        requiredText(value, "algorithm_version"),
        enumValue(
            TerminationMedianRuleV1.class,
            requiredText(value, "median_rule"),
            "NPC termination median rule"),
        samples,
        requiredSha256(value, "sample_window_hash"),
        nullableLong(value, "certified_median_raw"),
        nullableEnumValue(
            TerminationReferenceBasisV1.class,
            value,
            "reference_basis",
            "NPC termination reference basis"),
        requiredLong(value, "state_generation"),
        enumValue(
            TerminationPriceStatusV1.class,
            requiredText(value, "status"),
            "NPC termination price status"),
        enumValue(
            TerminationPriceReasonCodeV1.class,
            requiredText(value, "reason_code"),
            "NPC termination price reason"),
        nullableNonBlankText(value, "supersedes_record_id"),
        requiredLong(value, "created_tick"),
        nullableLong(value, "certified_tick"),
        requiredSha256(value, "record_hash"));
  }

  private static TerminationExecutionPlanWireV1 decodeNpcTerminationExecutionPlan(
      String source, String label) {
    Map<String, Object> value = canonicalTerminationWireObject(source, label);
    requireExactKeys(value, TERMINATION_EXECUTION_PLAN_FIELDS, label);
    return new TerminationExecutionPlanWireV1(
        source,
        requiredText(value, "plan_id"),
        requiredText(value, "idempotency_key"),
        requiredLong(value, "plan_policy_version"),
        requiredText(value, "termination_price_record_id"),
        requiredText(value, "fee_policy_id"),
        requiredLong(value, "fee_policy_version"),
        requiredSha256(value, "fee_policy_hash"),
        requiredLong(value, "settlement_fee_rate_ppm"),
        requiredLong(value, "fixed_fee_minor_units"),
        requiredLong(value, "explicit_haircut_minor_units"),
        requiredText(value, "settlement_budget_policy_id"),
        requiredLong(value, "settlement_queue_policy_version"),
        requiredSha256(value, "settlement_budget_policy_hash"),
        requiredLong(value, "issued_tick"),
        requiredLong(value, "state_generation"),
        requiredSha256(value, "plan_hash"));
  }

  private static TerminationLiquidityQuoteWireV1 decodeNpcTerminationLiquidityQuote(
      String source, String label) {
    Map<String, Object> value = canonicalTerminationWireObject(source, label);
    requireExactKeys(value, TERMINATION_LIQUIDITY_QUOTE_FIELDS, label);
    return new TerminationLiquidityQuoteWireV1(
        source,
        requiredText(value, "quote_id"),
        requiredText(value, "idempotency_key"),
        requiredText(value, "plan_id"),
        requiredSha256(value, "plan_hash"),
        requiredText(value, "account_id"),
        requiredText(value, "instrument_id"),
        requiredText(value, "termination_event_id"),
        requiredSha256(value, "termination_event_hash"),
        requiredText(value, "termination_price_record_id"),
        requiredText(value, "record_series_id"),
        requiredLong(value, "record_version"),
        requiredSha256(value, "record_hash"),
        requiredLong(value, "game_day"),
        requiredLong(value, "collection_end_game_day"),
        requiredSha256(value, "sample_window_hash"),
        requiredLong(value, "record_state_generation"),
        requiredLong(value, "settlement_game_day"),
        requiredLong(value, "state_generation"),
        requiredSha256(value, "market_evidence_hash"),
        requiredLong(value, "notional_budget_minor_units"),
        requiredLong(value, "remaining_daily_notional_minor_units"),
        requiredSha256(value, "fee_policy_hash"),
        requiredLong(value, "fee_policy_version"),
        requiredLong(value, "settlement_fee_rate_ppm"),
        requiredLong(value, "fixed_fee_minor_units"),
        requiredLong(value, "explicit_haircut_minor_units"),
        enumValue(
            TerminationSettlementModeV1.class,
            requiredText(value, "settlement_mode"),
            "NPC termination settlement mode"),
        requiredLong(value, "budget_policy_version"),
        requiredSha256(value, "budget_policy_hash"),
        requiredLong(value, "liquidity_policy_version"),
        requiredSha256(value, "liquidity_policy_hash"),
        requiredLong(value, "expires_at_tick"),
        enumValue(
            TerminationLiquidityQuoteStatusV1.class,
            requiredText(value, "status"),
            "NPC termination quote status"),
        requiredText(value, "reason_code"),
        requiredSha256(value, "quote_hash"));
  }

  private static TerminationExecutionBatchWireV1 decodeNpcTerminationExecutionBatch(
      String source, String label) {
    Map<String, Object> value = canonicalTerminationWireObject(source, label);
    requireExactKeys(value, TERMINATION_EXECUTION_BATCH_FIELDS, label);
    return new TerminationExecutionBatchWireV1(
        source,
        requiredText(value, "batch_id"),
        requiredText(value, "plan_id"),
        requiredText(value, "quote_id"),
        requiredSha256(value, "quote_hash"),
        requiredText(value, "account_id"),
        requiredLong(value, "batch_sequence"),
        requiredLong(value, "settlement_game_day"),
        requiredLong(value, "state_generation"),
        requiredSha256(value, "market_evidence_hash"),
        requiredSha256(value, "termination_batch_identity_hash"),
        requiredLong(value, "batch_quantity_units"),
        requiredLong(value, "batch_notional_minor_units"),
        requiredLong(value, "reference_price_raw"),
        requiredLong(value, "cashflow_version"),
        requiredSha256(value, "cashflow_payload_hash"),
        requiredText(value, "settlement_cashflow_id"),
        requiredText(value, "ledger_transaction_id"),
        requiredText(value, "idempotency_key"),
        enumValue(
            TerminationExecutionBatchStatusV1.class,
            requiredText(value, "status"),
            "NPC termination batch status"),
        requiredSha256(value, "batch_hash"));
  }

  /** 解析 NPC 终止现金流并使用独立 Rust typed 交易字段闭合终止围栏，不解析嵌套交易 JSON。 */
  private static TerminationSettlementCashflowWireV1 decodeNpcTerminationSettlementCashflow(
      String source, LedgerTransaction ledgerTransaction, String label) {
    Map<String, Object> value = canonicalTerminationWireObject(source, label);
    requireExactKeys(value, TERMINATION_SETTLEMENT_CASHFLOW_FIELDS, label);
    requiredText(value, "ledger_transaction");
    Objects.requireNonNull(ledgerTransaction, "ledgerTransaction");
    return new TerminationSettlementCashflowWireV1(
        source,
        requiredText(value, "cashflow_id"),
        requiredText(value, "idempotency_key"),
        requiredText(value, "plan_id"),
        requiredText(value, "quote_id"),
        requiredText(value, "account_id"),
        requiredText(value, "termination_price_record_id"),
        requiredSha256(value, "plan_hash"),
        requiredSha256(value, "quote_hash"),
        requiredSha256(value, "termination_batch_identity_hash"),
        requiredLong(value, "batch_sequence"),
        requiredLong(value, "cashflow_version"),
        requiredLong(value, "settlement_game_day"),
        requiredLong(value, "state_generation"),
        requiredLong(value, "settled_quantity_units"),
        requiredLong(value, "reference_price_raw"),
        requiredLong(value, "gross_notional_minor_units"),
        requiredLong(value, "explicit_haircut_minor_units"),
        requiredLong(value, "gross_cashflow_minor_units"),
        requiredLong(value, "carrying_amount_minor_units"),
        requiredLong(value, "termination_fee_minor_units"),
        requiredLong(value, "cash_decrease_minor_units"),
        requiredLong(value, "debt_increase_minor_units"),
        requiredLong(value, "before_position_version"),
        requiredSha256(value, "before_position_hash"),
        requiredLong(value, "after_position_version"),
        requiredSha256(value, "after_position_hash"),
        ledgerTransaction,
        requiredSha256(value, "cashflow_payload_hash"));
  }

  private static TerminationExecutionQueueWireV1 decodeNpcTerminationExecutionQueue(
      String source, String label) {
    Map<String, Object> value = canonicalTerminationWireObject(source, label);
    requireExactKeys(value, TERMINATION_EXECUTION_QUEUE_FIELDS, label);
    return new TerminationExecutionQueueWireV1(
        source,
        requiredText(value, "queue_id"),
        requiredText(value, "plan_id"),
        requiredText(value, "account_id"),
        requiredText(value, "price_record_id"),
        requiredLong(value, "last_quote_state_generation"),
        requiredLong(value, "last_committed_state_generation"),
        requiredLong(value, "pre_settlement_remaining_units"),
        requiredLong(value, "settled_quantity_units"),
        requiredLong(value, "remaining_quantity_units"),
        requiredLong(value, "next_batch_sequence"),
        requiredLong(value, "last_committed_batch_sequence"),
        nullableNonBlankText(value, "last_quote_id"),
        enumValue(
            TerminationQueueStatusV1.class,
            requiredText(value, "status"),
            "NPC termination queue status"),
        requiredSha256(value, "queue_hash"));
  }

  private static TerminationSettlementResultWireV1 decodeNpcTerminationSettlementResult(
      String source, String label) {
    Map<String, Object> value = canonicalTerminationWireObject(source, label);
    requireExactKeys(value, TERMINATION_SETTLEMENT_WIRE_RESULT_FIELDS, label);
    return new TerminationSettlementResultWireV1(
        source,
        enumValue(
            TerminationSettlementStatusV1.class,
            requiredText(value, "status"),
            "NPC termination settlement status"),
        nullableNonBlankText(value, "batch_id"),
        nullableNonBlankText(value, "cashflow_id"),
        nullableNonBlankText(value, "queue_id"),
        nullableEnumValue(
            TerminationSettlementReasonCodeV1.class,
            value,
            "reason_code",
            "NPC termination settlement reason"),
        nullableNonBlankText(value, "recovery_evidence"));
  }

  private static TerminationSettlementResultV1 parseNpcTerminationReceipt(
      LiveRuntimeEnvelopeV1 response,
      LiveRuntimeEnvelopeV1.StatusV1 envelopeStatus,
      String accountId,
      String instrumentId,
      String idempotencyKey) {
    Map<String, Object> result = requireResult(response);
    requireExactKeys(
        result,
        keys(
            "schemaVersion",
            "status",
            "reasonCode",
            "recoveryEvidence",
            "accountId",
            "instrumentId",
            "idempotencyKey",
            "settlementResultJson",
            "priceRecordJson",
            "planJson",
            "quoteJson",
            "batchJson",
            "cashflowJson",
            "ledgerTransaction",
            "queueJson",
            "companySettlement",
            "terminationEventsStateHash",
            "terminationStoreStateHash",
            "companyDayStateHash"),
        "NPC termination receipt");
    if (requiredPositiveU32(result, "schemaVersion") != 1L
        || !envelopeStatus.name().equals(requiredText(result, "status"))
        || !accountId.equals(requiredText(result, "accountId"))
        || !instrumentId.equals(requiredText(result, "instrumentId"))
        || !idempotencyKey.equals(requiredText(result, "idempotencyKey"))) {
      throw envelopeFailure("NPC termination receipt differs from its request");
    }
    TerminationSettlementResultWireV1 wireResult =
        decodeNpcTerminationSettlementResult(
            requiredText(result, "settlementResultJson"), "NPC termination settlementResultJson");
    if (!wireResult.status().name().equals(envelopeStatus.name())) {
      throw envelopeFailure("NPC termination receipt status differs from envelope");
    }
    Map<String, Object> companySettlement =
        nullableObject(result, "companySettlement", "NPC termination companySettlement");
    if (companySettlement != null) {
      requireExactKeys(
          companySettlement,
          keys(
              "companyId",
              "expectedCompanyStateHash",
              "cashflowId",
              "cashflowPayloadHash",
              "settlementGameDay"),
          "NPC termination company settlement");
    }
    nullableSha256(result, "terminationEventsStateHash");
    nullableSha256(result, "terminationStoreStateHash");
    nullableSha256(result, "companyDayStateHash");
    boolean ledgerTransactionExpected =
        envelopeStatus == LiveRuntimeEnvelopeV1.StatusV1.APPLIED
            || envelopeStatus == LiveRuntimeEnvelopeV1.StatusV1.REPLAYED;
    Object rawLedgerTransaction = result.get("ledgerTransaction");
    // 只有 APPLIED/REPLAYED 携带 typed 交易；失败态若携带对象则视为协议漂移。
    if (ledgerTransactionExpected != (rawLedgerTransaction != null)) {
      throw envelopeFailure(
          "NPC termination receipt ledgerTransaction presence differs from status");
    }
    LedgerTransaction ledgerTransaction =
        ledgerTransactionExpected
            ? parseLedgerTransactionWireV1(
                rawLedgerTransaction, "NPC termination receipt ledgerTransaction")
            : null;
    if (ledgerTransactionExpected) {
      TerminationPriceRecordV1 record =
          toTerminationPriceRecord(
              decodeNpcTerminationPriceRecord(
                  requiredText(result, "priceRecordJson"), "NPC termination priceRecordJson"));
      TerminationExecutionPlanV1 plan =
          toTerminationExecutionPlan(
              decodeNpcTerminationExecutionPlan(
                  requiredText(result, "planJson"), "NPC termination planJson"),
              record);
      TerminationLiquidityQuoteV1 quote =
          toTerminationLiquidityQuote(
              decodeNpcTerminationLiquidityQuote(
                  requiredText(result, "quoteJson"), "NPC termination quoteJson"));
      TerminationExecutionBatchV1 batch =
          toTerminationExecutionBatch(
              decodeNpcTerminationExecutionBatch(
                  requiredText(result, "batchJson"), "NPC termination batchJson"),
              plan,
              quote);
      SettlementCashflowV1 cashflow =
          toSettlementCashflow(
              decodeNpcTerminationSettlementCashflow(
                  requiredText(result, "cashflowJson"),
                  ledgerTransaction,
                  "NPC termination cashflowJson"),
              record,
              plan,
              quote);
      TerminationExecutionQueueV1 queue =
          toTerminationExecutionQueue(
              decodeNpcTerminationExecutionQueue(
                  requiredText(result, "queueJson"), "NPC termination queueJson"),
              record,
              plan);
      return envelopeStatus == LiveRuntimeEnvelopeV1.StatusV1.APPLIED
          ? TerminationSettlementResultV1.applied(batch, cashflow, queue)
          : TerminationSettlementResultV1.replayed(batch, cashflow, queue);
    }
    if (envelopeStatus == LiveRuntimeEnvelopeV1.StatusV1.CONFLICT) {
      return TerminationSettlementResultV1.conflict();
    }
    if (envelopeStatus == LiveRuntimeEnvelopeV1.StatusV1.RECOVERY_REQUIRED) {
      String evidence =
          wireResult
              .recoveryEvidence()
              .orElseThrow(() -> envelopeFailure("NPC termination recovery evidence is missing"));
      return TerminationSettlementResultV1.recoveryRequired(evidence);
    }
    TerminationSettlementReasonCodeV1 reason =
        wireResult
            .reasonCode()
            .orElseThrow(() -> envelopeFailure("NPC termination failure reasonCode is missing"));
    org.sectorbourse.contracts.settlement.TerminationSettlementReasonCodeV1 contractReason =
        org.sectorbourse.contracts.settlement.TerminationSettlementReasonCodeV1.valueOf(
            reason.name());
    return envelopeStatus == LiveRuntimeEnvelopeV1.StatusV1.DEFERRED
        ? TerminationSettlementResultV1.deferred(contractReason)
        : TerminationSettlementResultV1.rejected(contractReason);
  }

  private static TerminationPriceRecordV1 toTerminationPriceRecord(
      TerminationPriceRecordWireV1 wire) {
    List<TerminationPriceSampleV1> samples =
        new ArrayList<TerminationPriceSampleV1>(wire.samples().size());
    for (TerminationPriceSampleWireV1 sample : wire.samples()) {
      samples.add(
          new TerminationPriceSampleV1(
              sample.snapshotId(),
              sample.gameDay(),
              Price.ofRaw(sample.rawValue()),
              Price.ofRaw(sample.adjustedValue()),
              RatePpm.ofUnitInterval(sample.effectiveWeightPpm()),
              sample.sourceHash(),
              org.sectorbourse.contracts.settlement.TerminationPriceSampleStatusV1.valueOf(
                  sample.certificationStatus().name())));
    }
    Price median =
        wire.certifiedMedianRaw().isPresent()
            ? Price.ofRaw(wire.certifiedMedianRaw().getAsLong())
            : null;
    org.sectorbourse.contracts.settlement.TerminationReferenceBasisV1 basis =
        wire.referenceBasis().isPresent()
            ? org.sectorbourse.contracts.settlement.TerminationReferenceBasisV1.valueOf(
                wire.referenceBasis().get().name())
            : null;
    return new TerminationPriceRecordV1(
        wire.recordSeriesId(),
        Math.toIntExact(wire.recordVersion()),
        wire.recordId(),
        wire.idempotencyKey(),
        wire.instrumentId(),
        wire.terminationEventId(),
        org.sectorbourse.contracts.settlement.TerminationKindV1.valueOf(
            wire.terminationKind().name()),
        org.sectorbourse.contracts.settlement.TerminationValueKindV1.valueOf(
            wire.valueKind().name()),
        wire.gameDay(),
        wire.collectionEndGameDay(),
        Math.toIntExact(wire.targetWindowDays()),
        Math.toIntExact(wire.minimumCertifiedDays()),
        Math.toIntExact(wire.maxLatestSnapshotAgeDays()),
        Math.toIntExact(wire.maxDeferredCollectionDays()),
        Price.ofRaw(wire.priceQuantumRaw()),
        wire.policyId(),
        Math.toIntExact(wire.policyVersion()),
        wire.policyHash(),
        wire.algorithmVersion(),
        org.sectorbourse.contracts.settlement.TerminationMedianRuleV1.valueOf(
            wire.medianRule().name()),
        samples,
        wire.sampleWindowHash(),
        median,
        basis,
        wire.stateGeneration(),
        org.sectorbourse.contracts.settlement.TerminationPriceStatusV1.valueOf(
            wire.status().name()),
        org.sectorbourse.contracts.settlement.TerminationPriceReasonCodeV1.valueOf(
            wire.reasonCode().name()),
        wire.supersedesRecordId().orElse(null),
        wire.createdTick(),
        wire.certifiedTick().orElse(-1L));
  }

  private static TerminationExecutionPlanV1 toTerminationExecutionPlan(
      TerminationExecutionPlanWireV1 wire, TerminationPriceRecordV1 record) {
    TerminationFeePolicyV1 feePolicy =
        new TerminationFeePolicyV1(
            wire.feePolicyId(),
            Math.toIntExact(wire.feePolicyVersion()),
            RatePpm.ofUnitInterval(wire.settlementFeeRatePpm()),
            Money.ofMinorUnits(wire.fixedFeeMinorUnits()),
            RateBps.ofMinorUnits(wire.explicitHaircutMinorUnits()));
    return new TerminationExecutionPlanV1(
        wire.planId(),
        wire.idempotencyKey(),
        Math.toIntExact(wire.planPolicyVersion()),
        record,
        feePolicy,
        wire.settlementBudgetPolicyId(),
        Math.toIntExact(wire.settlementQueuePolicyVersion()),
        wire.settlementBudgetPolicyHash(),
        wire.issuedTick(),
        wire.stateGeneration());
  }

  private static TerminationLiquidityQuoteV1 toTerminationLiquidityQuote(
      TerminationLiquidityQuoteWireV1 wire) {
    return new TerminationLiquidityQuoteV1(
        wire.quoteId(),
        wire.idempotencyKey(),
        wire.planId(),
        wire.planHash(),
        wire.accountId(),
        wire.instrumentId(),
        wire.terminationEventId(),
        wire.terminationEventHash(),
        wire.terminationPriceRecordId(),
        wire.recordSeriesId(),
        Math.toIntExact(wire.recordVersion()),
        wire.recordHash(),
        wire.gameDay(),
        wire.collectionEndGameDay(),
        wire.sampleWindowHash(),
        wire.recordStateGeneration(),
        wire.settlementGameDay(),
        wire.stateGeneration(),
        wire.marketEvidenceHash(),
        Money.ofMinorUnits(wire.notionalBudgetMinorUnits()),
        Money.ofMinorUnits(wire.remainingDailyNotionalMinorUnits()),
        wire.feePolicyHash(),
        Math.toIntExact(wire.feePolicyVersion()),
        RatePpm.ofUnitInterval(wire.settlementFeeRatePpm()),
        Money.ofMinorUnits(wire.fixedFeeMinorUnits()),
        RateBps.ofMinorUnits(wire.explicitHaircutMinorUnits()),
        org.sectorbourse.contracts.settlement.TerminationSettlementModeV1.valueOf(
            wire.settlementMode().name()),
        Math.toIntExact(wire.budgetPolicyVersion()),
        wire.budgetPolicyHash(),
        Math.toIntExact(wire.liquidityPolicyVersion()),
        wire.liquidityPolicyHash(),
        wire.expiresAtTick(),
        org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteStatusV1.valueOf(
            wire.status().name()),
        wire.reasonCode());
  }

  private static TerminationExecutionBatchV1 toTerminationExecutionBatch(
      TerminationExecutionBatchWireV1 wire,
      TerminationExecutionPlanV1 plan,
      TerminationLiquidityQuoteV1 quote) {
    return new TerminationExecutionBatchV1(
        wire.batchId(),
        plan.reference(),
        quote,
        wire.accountId(),
        Math.toIntExact(wire.batchSequence()),
        wire.settlementGameDay(),
        wire.stateGeneration(),
        wire.marketEvidenceHash(),
        wire.terminationBatchIdentityHash(),
        Quantity.ofUnits(wire.batchQuantityUnits()),
        Money.ofMinorUnits(wire.batchNotionalMinorUnits()),
        Price.ofRaw(wire.referencePriceRaw()),
        Math.toIntExact(wire.cashflowVersion()),
        wire.cashflowPayloadHash(),
        wire.settlementCashflowId(),
        wire.ledgerTransactionId(),
        wire.idempotencyKey(),
        org.sectorbourse.contracts.settlement.TerminationExecutionBatchStatusV1.valueOf(
            wire.status().name()));
  }

  private static SettlementCashflowV1 toSettlementCashflow(
      TerminationSettlementCashflowWireV1 wire,
      TerminationPriceRecordV1 record,
      TerminationExecutionPlanV1 plan,
      TerminationLiquidityQuoteV1 quote) {
    return new SettlementCashflowV1(
        wire.cashflowId(),
        wire.idempotencyKey(),
        wire.terminationBatchIdentityHash(),
        plan.reference(),
        record,
        quote,
        wire.accountId(),
        Math.toIntExact(wire.batchSequence()),
        Math.toIntExact(wire.cashflowVersion()),
        wire.settlementGameDay(),
        wire.stateGeneration(),
        Quantity.ofUnits(wire.settledQuantityUnits()),
        Price.ofRaw(wire.referencePriceRaw()),
        Money.ofMinorUnits(wire.grossNotionalMinorUnits()),
        Money.ofMinorUnits(wire.explicitHaircutMinorUnits()),
        Money.ofMinorUnits(wire.grossCashflowMinorUnits()),
        Money.ofMinorUnits(wire.carryingAmountMinorUnits()),
        Money.ofMinorUnits(wire.terminationFeeMinorUnits()),
        Money.ofMinorUnits(wire.cashDecreaseMinorUnits()),
        Money.ofMinorUnits(wire.debtIncreaseMinorUnits()),
        wire.beforePositionVersion(),
        wire.beforePositionHash(),
        wire.afterPositionVersion(),
        wire.afterPositionHash(),
        wire.ledgerTransaction());
  }

  private static TerminationExecutionQueueV1 toTerminationExecutionQueue(
      TerminationExecutionQueueWireV1 wire,
      TerminationPriceRecordV1 record,
      TerminationExecutionPlanV1 plan) {
    return new TerminationExecutionQueueV1(
        wire.queueId(),
        plan.reference(),
        wire.accountId(),
        record,
        wire.lastQuoteStateGeneration(),
        wire.lastCommittedStateGeneration(),
        Quantity.ofUnits(wire.preSettlementRemainingUnits()),
        Quantity.ofUnits(wire.settledQuantityUnits()),
        Quantity.ofUnits(wire.remainingQuantityUnits()),
        Math.toIntExact(wire.nextBatchSequence()),
        Math.toIntExact(wire.lastCommittedBatchSequence()),
        wire.lastQuoteId().orElse(null),
        org.sectorbourse.contracts.settlement.TerminationQueueStatusV1.valueOf(
            wire.status().name()));
  }

  private static HostMarketLaneV1 parseHostMarketLane(Map<String, Object> value) {
    requireExactKeys(
        value,
        keys(
            "instrumentId",
            "instrumentStatus",
            "availability",
            "executablePriceRaw",
            "snapshot",
            "dayState",
            "impactState"),
        "host runtime market lane");
    String instrumentId = requiredText(value, "instrumentId");
    InstrumentStatus status =
        enumValue(
            InstrumentStatus.class,
            requiredText(value, "instrumentStatus"),
            "host runtime instrument status");
    InstrumentAvailability availability =
        enumValue(
            InstrumentAvailability.class,
            requiredText(value, "availability"),
            "host runtime instrument availability");
    Price executablePrice = Price.ofRaw(requiredPositiveLong(value, "executablePriceRaw"));
    LiquiditySnapshot snapshot =
        parseLiquiditySnapshot(
            requiredObject(value, "snapshot", "host runtime liquidity snapshot"));
    LiquidityDayState dayState =
        parseLiquidityDayState(requiredObject(value, "dayState", "host runtime liquidity day"));
    ImpactState impactState =
        parseImpactState(requiredObject(value, "impactState", "host runtime impact state"));
    FillStagedCommitMarketStateV1 state =
        new FillStagedCommitMarketStateV1(
            snapshot,
            dayState,
            impactState,
            status,
            availability,
            executablePrice,
            Optional.empty());
    return new HostMarketLaneV1(instrumentId, state);
  }

  private static LiquiditySnapshot parseLiquiditySnapshot(Map<String, Object> value) {
    requireExactKeys(
        value,
        keys(
            "schemaVersion",
            "canonicalEncodingVersion",
            "instrumentId",
            "tick",
            "dayId",
            "generationId",
            "cleanMarkRaw",
            "bidRaw",
            "askRaw",
            "spreadBps",
            "effectiveSpreadBps",
            "lotSizeUnits",
            "baseVolumeAtOpenUnits",
            "tickBudgetUnits",
            "dailyPlayerBudgetUnits",
            "dailyPlayerConsumedUnits",
            "permanentImpact",
            "temporaryImpactCapBps",
            "permanentImpactCapBps",
            "inventoryPressureBps",
            "inventoryPressureCapBps",
            "impactStateVersion",
            "impactStateHash",
            "liquidityPolicyVersion",
            "liquidityPolicyHash",
            "marketBaseSnapshotHash",
            "participantOpenInputId",
            "participantOpenInputHash",
            "participantLiquidityInputId",
            "participantLiquidityInputHash",
            "stateVersion"),
        "host runtime liquidity snapshot");
    return LiquiditySnapshot.create(
        preciseInt(requiredPositiveU32(value, "schemaVersion"), "schemaVersion"),
        preciseInt(
            requiredPositiveU32(value, "canonicalEncodingVersion"), "canonicalEncodingVersion"),
        requiredText(value, "instrumentId"),
        requiredNonNegativeLong(value, "tick"),
        requiredNonNegativeLong(value, "dayId"),
        requiredText(value, "generationId"),
        Price.ofRaw(requiredPositiveLong(value, "cleanMarkRaw")),
        Price.ofRaw(requiredPositiveLong(value, "bidRaw")),
        Price.ofRaw(requiredPositiveLong(value, "askRaw")),
        RateBps.ofMinorUnits(requiredNonNegativeLong(value, "spreadBps")),
        RateBps.ofMinorUnits(requiredNonNegativeLong(value, "effectiveSpreadBps")),
        Quantity.ofUnits(requiredPositiveLong(value, "lotSizeUnits")),
        Quantity.ofUnits(requiredNonNegativeLong(value, "baseVolumeAtOpenUnits")),
        Quantity.ofUnits(requiredNonNegativeLong(value, "tickBudgetUnits")),
        Quantity.ofUnits(requiredNonNegativeLong(value, "dailyPlayerBudgetUnits")),
        Quantity.ofUnits(requiredNonNegativeLong(value, "dailyPlayerConsumedUnits")),
        RateBps.ofMinorUnits(requiredLong(value, "permanentImpact")),
        RateBps.ofMinorUnits(requiredNonNegativeLong(value, "temporaryImpactCapBps")),
        RateBps.ofMinorUnits(requiredNonNegativeLong(value, "permanentImpactCapBps")),
        RateBps.ofMinorUnits(requiredLong(value, "inventoryPressureBps")),
        RateBps.ofMinorUnits(requiredNonNegativeLong(value, "inventoryPressureCapBps")),
        requiredNonNegativeLong(value, "impactStateVersion"),
        requiredText(value, "impactStateHash"),
        requiredNonNegativeLong(value, "liquidityPolicyVersion"),
        requiredText(value, "liquidityPolicyHash"),
        requiredText(value, "marketBaseSnapshotHash"),
        requiredText(value, "participantOpenInputId"),
        requiredText(value, "participantOpenInputHash"),
        requiredText(value, "participantLiquidityInputId"),
        requiredText(value, "participantLiquidityInputHash"),
        requiredNonNegativeLong(value, "stateVersion"));
  }

  private static LiquidityDayState parseLiquidityDayState(Map<String, Object> value) {
    requireExactKeys(
        value,
        keys(
            "schemaVersion",
            "canonicalEncodingVersion",
            "instrumentId",
            "dayId",
            "generationId",
            "liquidityPolicyVersion",
            "liquidityPolicyHash",
            "participantOpenInputId",
            "participantOpenInputHash",
            "baseVolumeAtOpenUnits",
            "ticksPerDay",
            "tickAllocationPolicyVersion",
            "tickAllocationPolicyHash",
            "tickCumulativeBudgetUnits",
            "tickBudgetUnits",
            "tickAllocationCurveHash",
            "effectivePlayerParticipationPpm",
            "dailyPlayerBudgetUnits",
            "dailyPlayerConsumedUnits",
            "tickConsumedUnits",
            "tickCursor",
            "lastCommittedFillSeq",
            "stateVersion"),
        "host runtime liquidity day state");
    return LiquidityDayState.create(
        preciseInt(requiredPositiveU32(value, "schemaVersion"), "schemaVersion"),
        preciseInt(
            requiredPositiveU32(value, "canonicalEncodingVersion"), "canonicalEncodingVersion"),
        requiredText(value, "instrumentId"),
        requiredNonNegativeLong(value, "dayId"),
        requiredText(value, "generationId"),
        requiredNonNegativeLong(value, "liquidityPolicyVersion"),
        requiredText(value, "liquidityPolicyHash"),
        requiredText(value, "participantOpenInputId"),
        requiredText(value, "participantOpenInputHash"),
        Quantity.ofUnits(requiredNonNegativeLong(value, "baseVolumeAtOpenUnits")),
        preciseInt(requiredPositiveU32(value, "ticksPerDay"), "ticksPerDay"),
        requiredNonNegativeLong(value, "tickAllocationPolicyVersion"),
        requiredText(value, "tickAllocationPolicyHash"),
        quantities(requiredLongList(value, "tickCumulativeBudgetUnits")),
        quantities(requiredLongList(value, "tickBudgetUnits")),
        requiredText(value, "tickAllocationCurveHash"),
        RatePpm.ofUnitInterval(requiredNonNegativeLong(value, "effectivePlayerParticipationPpm")),
        Quantity.ofUnits(requiredNonNegativeLong(value, "dailyPlayerBudgetUnits")),
        Quantity.ofUnits(requiredNonNegativeLong(value, "dailyPlayerConsumedUnits")),
        quantities(requiredLongList(value, "tickConsumedUnits")),
        requiredNonNegativeLong(value, "tickCursor"),
        requiredNonNegativeLong(value, "lastCommittedFillSeq"),
        requiredNonNegativeLong(value, "stateVersion"));
  }

  private static ImpactState parseImpactState(Map<String, Object> value) {
    requireExactKeys(
        value,
        keys(
            "schemaVersion",
            "canonicalEncodingVersion",
            "instrumentId",
            "permanentImpact",
            "permanentImpactCapBps",
            "inventoryPressureBps",
            "inventoryPressureCapBps",
            "lastPressureInputHash",
            "lastPressureFillId",
            "lastDecayTick",
            "lastFillSeq",
            "mathAlgorithmVersion",
            "stateVersion"),
        "host runtime impact state");
    return ImpactState.create(
        preciseInt(requiredPositiveU32(value, "schemaVersion"), "schemaVersion"),
        preciseInt(
            requiredPositiveU32(value, "canonicalEncodingVersion"), "canonicalEncodingVersion"),
        requiredText(value, "instrumentId"),
        RateBps.ofMinorUnits(requiredLong(value, "permanentImpact")),
        RateBps.ofMinorUnits(requiredNonNegativeLong(value, "permanentImpactCapBps")),
        RateBps.ofMinorUnits(requiredLong(value, "inventoryPressureBps")),
        RateBps.ofMinorUnits(requiredNonNegativeLong(value, "inventoryPressureCapBps")),
        Optional.ofNullable(nullableNonBlankText(value, "lastPressureInputHash")),
        Optional.ofNullable(nullableNonBlankText(value, "lastPressureFillId")),
        requiredNonNegativeLong(value, "lastDecayTick"),
        requiredNonNegativeLong(value, "lastFillSeq"),
        requiredText(value, "mathAlgorithmVersion"),
        requiredNonNegativeLong(value, "stateVersion"));
  }

  private static Map<String, Price> parsePriceMap(Map<String, Object> value) {
    TreeMap<String, Price> result = new TreeMap<String, Price>();
    for (Map.Entry<String, Object> entry : value.entrySet()) {
      Object raw = entry.getValue();
      if (!(raw instanceof Long) || ((Long) raw).longValue() <= 0L) {
        throw envelopeFailure("price map values must be positive integers");
      }
      result.put(entry.getKey(), Price.ofRaw(((Long) raw).longValue()));
    }
    return Collections.unmodifiableMap(result);
  }

  private static Map<String, List<Price>> parsePriceListMap(Map<String, Object> value) {
    TreeMap<String, List<Price>> result = new TreeMap<String, List<Price>>();
    for (Map.Entry<String, Object> entry : value.entrySet()) {
      Object raw = entry.getValue();
      if (!(raw instanceof List)) {
        throw envelopeFailure("recent clean marks must be an array");
      }
      List<Price> prices = new ArrayList<Price>();
      for (Object item : (List<?>) raw) {
        if (!(item instanceof Long) || ((Long) item).longValue() <= 0L) {
          throw envelopeFailure("recent clean marks must contain positive integers");
        }
        prices.add(Price.ofRaw(((Long) item).longValue()));
      }
      result.put(entry.getKey(), Collections.unmodifiableList(prices));
    }
    return Collections.unmodifiableMap(result);
  }

  private static List<Quantity> quantities(List<Long> values) {
    List<Quantity> result = new ArrayList<Quantity>(values.size());
    for (Long value : values) {
      result.add(Quantity.ofUnits(value.longValue()));
    }
    return result;
  }

  private static List<Long> requiredLongList(Map<String, Object> object, String field) {
    Object raw = object.get(field);
    if (!(raw instanceof List)) {
      throw formatFailure(field + " must be a JSON array");
    }
    List<Long> result = new ArrayList<Long>();
    for (Object item : (List<?>) raw) {
      if (!(item instanceof Long) || ((Long) item).longValue() < 0L) {
        throw formatFailure(field + " must contain non-negative integers");
      }
      result.add((Long) item);
    }
    return result;
  }

  private static int preciseInt(long value, String field) {
    try {
      return Math.toIntExact(value);
    } catch (ArithmeticException overflow) {
      throw formatFailure(field + " exceeds int", overflow);
    }
  }

  private static HostMarketViewV1 parseHostMarketView(
      Map<String, Object> value, ObservationV1 observation) {
    requireExactKeys(value, HOST_MARKET_VIEW_FIELDS, "committed host market view");
    String primaryInstrumentId = nullableText(value, "primaryInstrumentId");
    if (primaryInstrumentId != null) {
      primaryInstrumentId = requireText(primaryInstrumentId, "host market primaryInstrumentId");
    }
    long dayId = requiredNonNegativeLong(value, "dayId");
    long tick = requiredNonNegativeLong(value, "tick");
    long ledgerTick = requiredNonNegativeLong(value, "ledgerTick");
    if (dayId != observation.dayId()
        || tick != observation.tick()
        || ledgerTick != observation.ledgerTick()) {
      throw envelopeFailure("host market cursor differs from the observation");
    }
    List<HostMarketQuoteViewV1> quotes = new ArrayList<HostMarketQuoteViewV1>();
    String previousInstrumentId = null;
    boolean primaryPresent = false;
    for (Map<String, Object> encoded :
        requiredObjectList(value, "quotes", "committed host market quotes")) {
      HostMarketQuoteViewV1 quote = parseHostMarketQuoteView(encoded, observation);
      if (previousInstrumentId != null
          && previousInstrumentId.compareTo(quote.instrumentId()) >= 0) {
        throw envelopeFailure("host market quotes are duplicated or unsorted");
      }
      previousInstrumentId = quote.instrumentId();
      if (quote.instrumentId().equals(primaryInstrumentId)) {
        primaryPresent = true;
      }
      quotes.add(quote);
    }
    if (primaryInstrumentId != null && !primaryPresent) {
      throw envelopeFailure("host market primaryInstrumentId is absent from quotes");
    }
    Map<String, Long> tickConsumed =
        parseInstrumentConsumedUnits(value, "tickConsumed", "host market tickConsumed");
    Map<String, Long> dayConsumed =
        parseInstrumentConsumedUnits(value, "dayConsumed", "host market dayConsumed");
    return new HostMarketViewV1(
        primaryInstrumentId,
        dayId,
        tick,
        ledgerTick,
        quotes,
        tickConsumed,
        dayConsumed,
        JsonWrite.write(value));
  }

  private static HostMarketQuoteViewV1 parseHostMarketQuoteView(
      Map<String, Object> value, ObservationV1 observation) {
    requireExactKeys(value, HOST_QUOTE_VIEW_FIELDS, "committed host market quote");
    if (requiredPositiveU32(value, "schemaVersion") != 1L
        || requiredPositiveU32(value, "canonicalEncodingVersion") != 1L) {
      throw envelopeFailure("host market quote schema versions must be 1");
    }
    String instrumentId = requireText(requiredText(value, "instrumentId"), "instrumentId");
    long tick = requiredNonNegativeLong(value, "tick");
    long dayId = requiredNonNegativeLong(value, "dayId");
    String generationId = requireText(requiredText(value, "generationId"), "generationId");
    if (tick != observation.tick()
        || dayId != observation.dayId()
        || !generationId.equals(observation.generation().value())) {
      throw envelopeFailure("host market quote identity differs from the observation");
    }
    requiredPositiveLong(value, "cleanMarkRaw");
    long bidRaw = requiredPositiveLong(value, "bidRaw");
    long askRaw = requiredPositiveLong(value, "askRaw");
    if (askRaw < bidRaw) {
      throw envelopeFailure("host market quote ask must not be below bid");
    }
    requiredNonNegativeLong(value, "spreadBps");
    requiredNonNegativeLong(value, "effectiveSpreadBps");
    requiredPositiveLong(value, "lotSizeUnits");
    long baseVolume = requiredNonNegativeLong(value, "baseVolumeAtOpenUnits");
    long tickBudget = requiredNonNegativeLong(value, "tickBudgetUnits");
    long dailyBudget = requiredNonNegativeLong(value, "dailyPlayerBudgetUnits");
    long dailyConsumed = requiredNonNegativeLong(value, "dailyPlayerConsumedUnits");
    if (dailyBudget > baseVolume || tickBudget > dailyBudget || dailyConsumed > dailyBudget) {
      throw envelopeFailure("host market quote liquidity budgets are inconsistent");
    }
    long permanentImpact = requiredLong(value, "permanentImpact");
    requiredNonNegativeLong(value, "temporaryImpactCapBps");
    long permanentCap = requiredNonNegativeLong(value, "permanentImpactCapBps");
    long inventoryPressure = requiredLong(value, "inventoryPressureBps");
    long inventoryCap = requiredNonNegativeLong(value, "inventoryPressureCapBps");
    if (!withinAbsoluteCap(permanentImpact, permanentCap)
        || !withinAbsoluteCap(inventoryPressure, inventoryCap)) {
      throw envelopeFailure("host market quote impact exceeds its cap");
    }
    requiredNonNegativeLong(value, "impactStateVersion");
    requiredSha256(value, "impactStateHash");
    requiredNonNegativeLong(value, "liquidityPolicyVersion");
    requiredSha256(value, "liquidityPolicyHash");
    requiredSha256(value, "marketBaseSnapshotHash");
    requireText(requiredText(value, "participantOpenInputId"), "participantOpenInputId");
    requiredSha256(value, "participantOpenInputHash");
    requireText(requiredText(value, "participantLiquidityInputId"), "participantLiquidityInputId");
    requiredSha256(value, "participantLiquidityInputHash");
    requiredNonNegativeLong(value, "stateVersion");
    String snapshotHash = requiredSha256(value, "snapshotHash");
    return new HostMarketQuoteViewV1(
        instrumentId, tick, dayId, generationId, snapshotHash, JsonWrite.write(value));
  }

  private static boolean withinAbsoluteCap(long value, long cap) {
    return value != Long.MIN_VALUE && Math.abs(value) <= cap;
  }

  private static Map<String, Long> parseInstrumentConsumedUnits(
      Map<String, Object> value, String field, String label) {
    Object raw = value.get(field);
    if (!(raw instanceof Map)) {
      throw formatFailure(label + " must be a JSON object");
    }
    @SuppressWarnings("unchecked")
    Map<String, Object> encoded = (Map<String, Object>) raw;
    Map<String, Long> result = new LinkedHashMap<String, Long>();
    for (Map.Entry<String, Object> entry : encoded.entrySet()) {
      String instrumentId = requireText(entry.getKey(), label + " instrumentId");
      Object amount = entry.getValue();
      if (!(amount instanceof Long) || ((Long) amount).longValue() < 0L) {
        throw formatFailure(label + " values must be non-negative integers");
      }
      result.put(instrumentId, (Long) amount);
    }
    return Collections.unmodifiableMap(result);
  }

  private static HostSideDomainsViewV1 parseHostSideDomains(Map<String, Object> value) {
    requireExactKeys(value, HOST_SIDE_DOMAINS_FIELDS, "committed host side domains");
    HostSideDomainViewV1 productCatalog =
        parseHostSideDomain(
            requiredObject(value, "productCatalog", "host side domain productCatalog"),
            "productCatalog");
    HostSideDomainViewV1 productQuotes =
        parseHostSideDomain(
            requiredObject(value, "productQuotes", "host side domain productQuotes"),
            "productQuotes");
    HostSideDomainViewV1 fundRuntime =
        parseHostSideDomain(
            requiredObject(value, "fundRuntime", "host side domain fundRuntime"), "fundRuntime");
    HostSideDomainViewV1 dividendRuntime =
        parseHostSideDomain(
            requiredObject(value, "dividendRuntime", "host side domain dividendRuntime"),
            "dividendRuntime");
    HostSideDomainViewV1 campaignStartConfiguration =
        parseHostSideDomain(
            requiredObject(
                value, "campaignStartConfiguration", "host side domain campaignStartConfiguration"),
            "campaignStartConfiguration");
    HostSideDomainViewV1 companyLifecycle =
        parseHostSideDomain(
            requiredObject(value, "companyLifecycle", "host side domain companyLifecycle"),
            "companyLifecycle");
    HostSideDomainViewV1 companyDay =
        parseHostSideDomain(
            requiredObject(value, "companyDay", "host side domain companyDay"), "companyDay");
    HostSideDomainViewV1 industryDisruption =
        parseHostSideDomain(
            requiredObject(value, "industryDisruption", "host side domain industryDisruption"),
            "industryDisruption");
    HostSideDomainViewV1 terminationEvents =
        parseHostSideDomain(
            requiredObject(value, "terminationEvents", "host side domain terminationEvents"),
            "terminationEvents");
    HostSideDomainViewV1 terminationStore =
        parseHostSideDomain(
            requiredObject(value, "terminationStore", "host side domain terminationStore"),
            "terminationStore");
    if ((productQuotes.isBound() && !productCatalog.isBound())
        || (fundRuntime.isBound() && (!productCatalog.isBound() || !productQuotes.isBound()))) {
      throw envelopeFailure("host product side-domain dependencies are not bound");
    }
    boolean companyBound = companyDay.isBound();
    if (companyLifecycle.isBound() != companyBound
        || industryDisruption.isBound() != companyBound) {
      throw envelopeFailure("host company side domains must be bound together");
    }
    if (terminationEvents.isBound() != terminationStore.isBound()
        || (terminationEvents.isBound() && !companyBound)) {
      throw envelopeFailure("host termination side domains must be paired with company day");
    }
    return new HostSideDomainsViewV1(
        productCatalog,
        productQuotes,
        fundRuntime,
        dividendRuntime,
        campaignStartConfiguration,
        companyLifecycle,
        companyDay,
        industryDisruption,
        terminationEvents,
        terminationStore,
        JsonWrite.write(value));
  }

  private static HostSideDomainViewV1 parseHostSideDomain(Map<String, Object> value, String label) {
    requireExactKeys(value, HOST_SIDE_DOMAIN_FIELDS, "host side domain " + label);
    SideDomainStatusV1 status =
        enumValue(
            SideDomainStatusV1.class, requiredText(value, "status"), label + " side domain status");
    String stateHash = nullableText(value, "stateHash");
    if (stateHash != null && !isLowerHex64(stateHash)) {
      throw envelopeFailure("host side domain " + label + " stateHash is invalid");
    }
    String snapshotJson = optionalSnapshotPayload(value, "snapshotJson");
    Long itemCount = nullableLong(value, "itemCount");
    if (itemCount != null && itemCount.longValue() < 0L) {
      throw envelopeFailure("host side domain " + label + " itemCount must be non-negative");
    }
    String reasonCode = nullableNonBlankText(value, "reasonCode");
    boolean boundPayload = stateHash != null && snapshotJson != null && itemCount != null;
    switch (status) {
      case UNBOUND:
        if (stateHash != null || snapshotJson != null || itemCount != null || reasonCode == null) {
          throw envelopeFailure("UNBOUND side domain " + label + " has an invalid payload");
        }
        break;
      case UNAVAILABLE:
        if (snapshotJson != null || reasonCode == null) {
          throw envelopeFailure("UNAVAILABLE side domain " + label + " has an invalid payload");
        }
        break;
      case STALE:
        if (!boundPayload || reasonCode == null) {
          throw envelopeFailure("STALE side domain " + label + " has an invalid payload");
        }
        break;
      case AVAILABLE:
      case EMPTY:
        if (!boundPayload || reasonCode != null) {
          throw envelopeFailure(status + " side domain " + label + " has an invalid payload");
        }
        break;
      default:
        throw envelopeFailure("unsupported side domain status " + status);
    }
    return new HostSideDomainViewV1(
        status, stateHash, snapshotJson, itemCount, reasonCode, JsonWrite.write(value));
  }

  private static CompanyDayResultV1 parseCompanyDayResult(HostEnvelopeV1 response) {
    Map<String, Object> result = requireHostResult(response);
    requireExactKeys(result, COMPANY_DAY_RESULT_FIELDS, "company day result");
    CompanyDayMutationStatusV1 status =
        enumValue(
            CompanyDayMutationStatusV1.class, requiredText(result, "status"), "company day status");
    String reasonText = nullableNonBlankText(result, "reasonCode");
    CompanyDayReasonCodeV1 reasonCode =
        reasonText == null
            ? null
            : enumValue(CompanyDayReasonCodeV1.class, reasonText, "company day reasonCode");
    String lifecycleStatusText = nullableNonBlankText(result, "lifecycleStatus");
    CompanyLifecycleMutationStatusV1 lifecycleStatus =
        lifecycleStatusText == null
            ? null
            : enumValue(
                CompanyLifecycleMutationStatusV1.class,
                lifecycleStatusText,
                "company lifecycle status");
    String lifecycleReasonText = nullableNonBlankText(result, "lifecycleReasonCode");
    CompanyLifecycleReasonCodeV1 lifecycleReasonCode =
        lifecycleReasonText == null
            ? null
            : enumValue(
                CompanyLifecycleReasonCodeV1.class,
                lifecycleReasonText,
                "company lifecycle reasonCode");
    ShutdownBaselineDispositionV1 shutdownBaseline =
        enumValue(
            ShutdownBaselineDispositionV1.class,
            requiredText(result, "shutdownBaseline"),
            "shutdown baseline disposition");
    List<String> eventKeys = requiredStringList(result, "eventKeys");
    Set<String> uniqueEventKeys = new LinkedHashSet<String>();
    for (String eventKey : eventKeys) {
      String checked = requireText(eventKey, "eventKey");
      if (!uniqueEventKeys.add(checked)) {
        throw envelopeFailure("company day result repeats an eventKey");
      }
    }
    String snapshotJson =
        requireBoundedCanonicalJson(
            result.get("snapshotJson"),
            "company day snapshotJson",
            SectorBourseNativeBridge.MAX_LIVE_RUNTIME_JSON_UTF8_BYTES);
    String snapshotStateHash = requiredSha256(result, "snapshotStateHash");
    String lifecycleSnapshotJson =
        requireBoundedCanonicalJson(
            result.get("lifecycleSnapshotJson"),
            "company lifecycle snapshotJson",
            SectorBourseNativeBridge.MAX_LIVE_RUNTIME_JSON_UTF8_BYTES);
    String lifecycleStateHash = requiredSha256(result, "lifecycleStateHash");
    String shutdownBaselineJson =
        requireBoundedCanonicalJson(
            result.get("shutdownBaselineJson"),
            "shutdown baseline JSON",
            SectorBourseNativeBridge.MAX_LIVE_RUNTIME_JSON_UTF8_BYTES);
    String shutdownBaselineStateHash = requiredSha256(result, "shutdownBaselineStateHash");
    long shutdownLastGameDay = requiredLong(result, "shutdownLastGameDay");
    if (shutdownLastGameDay < -1L) {
      throw envelopeFailure("shutdownLastGameDay must be -1 or non-negative");
    }
    if (shutdownLastGameDay > response.observation.dayId()) {
      throw envelopeFailure("shutdownLastGameDay exceeds the committed observation day");
    }
    long shutdownFacilityCount = requiredNonNegativeLong(result, "shutdownFacilityCount");
    if (shutdownLastGameDay < 0L && shutdownFacilityCount != 0L) {
      throw envelopeFailure("empty shutdown baseline must not contain facilities");
    }
    validateCompanyDayStatusClosure(
        status, reasonCode, lifecycleStatus, lifecycleReasonCode, shutdownBaseline, eventKeys);
    return new CompanyDayResultV1(
        response.observation,
        status,
        reasonCode,
        lifecycleStatus,
        lifecycleReasonCode,
        shutdownBaseline,
        eventKeys,
        snapshotJson,
        snapshotStateHash,
        lifecycleSnapshotJson,
        lifecycleStateHash,
        shutdownBaselineJson,
        shutdownBaselineStateHash,
        shutdownLastGameDay,
        shutdownFacilityCount);
  }

  private static void validateCompanyDayStatusClosure(
      CompanyDayMutationStatusV1 status,
      CompanyDayReasonCodeV1 reasonCode,
      CompanyLifecycleMutationStatusV1 lifecycleStatus,
      CompanyLifecycleReasonCodeV1 lifecycleReasonCode,
      ShutdownBaselineDispositionV1 shutdownBaseline,
      List<String> eventKeys) {
    boolean rejected = status == CompanyDayMutationStatusV1.REJECTED;
    boolean conflict = status == CompanyDayMutationStatusV1.CONFLICT;
    boolean applied = status == CompanyDayMutationStatusV1.APPLIED;
    boolean replayed = status == CompanyDayMutationStatusV1.REPLAYED;
    if ((applied || replayed) && reasonCode != null) {
      throw envelopeFailure("company day success must not carry reasonCode");
    }
    if (conflict
        && (reasonCode != CompanyDayReasonCodeV1.IDEMPOTENCY_CONFLICT
            || lifecycleStatus != CompanyLifecycleMutationStatusV1.CONFLICT
            || lifecycleReasonCode != CompanyLifecycleReasonCodeV1.IDEMPOTENCY_CONFLICT)) {
      throw envelopeFailure("company day conflict status codes are inconsistent");
    }
    if (rejected
        && (reasonCode == null || reasonCode == CompanyDayReasonCodeV1.IDEMPOTENCY_CONFLICT)) {
      throw envelopeFailure("company day rejected status requires a non-conflict reason");
    }
    if ((rejected || conflict)
        && (!eventKeys.isEmpty() || shutdownBaseline != ShutdownBaselineDispositionV1.UNCHANGED)) {
      throw envelopeFailure("company day rejection must not publish events or shutdown baseline");
    }
    if (applied
        && (shutdownBaseline == ShutdownBaselineDispositionV1.REPLAYED
            || lifecycleStatus == null
            || lifecycleStatus == CompanyLifecycleMutationStatusV1.CONFLICT
            || lifecycleStatus == CompanyLifecycleMutationStatusV1.REJECTED)) {
      throw envelopeFailure("company day applied status is inconsistent");
    }
    if ((applied || replayed)
        && (lifecycleReasonCode != null
            || (lifecycleStatus != CompanyLifecycleMutationStatusV1.APPLIED
                && lifecycleStatus != CompanyLifecycleMutationStatusV1.REPLAYED))) {
      throw envelopeFailure("company day success lifecycle status is inconsistent");
    }
    if (replayed
        && (shutdownBaseline == ShutdownBaselineDispositionV1.APPLIED
            || lifecycleStatus != CompanyLifecycleMutationStatusV1.REPLAYED)) {
      throw envelopeFailure("company day replayed status is inconsistent");
    }
    if (rejected) {
      if (lifecycleStatus == CompanyLifecycleMutationStatusV1.CONFLICT
          || lifecycleStatus == CompanyLifecycleMutationStatusV1.APPLIED) {
        throw envelopeFailure("company day rejection lifecycle status is inconsistent");
      }
      if (lifecycleStatus == CompanyLifecycleMutationStatusV1.REPLAYED
          && lifecycleReasonCode != null) {
        throw envelopeFailure("replayed lifecycle rejection must not carry reasonCode");
      }
      if (lifecycleStatus == CompanyLifecycleMutationStatusV1.REJECTED
          && lifecycleReasonCode == null) {
        throw envelopeFailure("rejected lifecycle requires a lifecycle reasonCode");
      }
      if (lifecycleStatus == null && lifecycleReasonCode != null) {
        throw envelopeFailure("lifecycle reasonCode requires a lifecycle status");
      }
    }
    if (lifecycleStatus == CompanyLifecycleMutationStatusV1.CONFLICT
        && lifecycleReasonCode != CompanyLifecycleReasonCodeV1.IDEMPOTENCY_CONFLICT) {
      throw envelopeFailure("conflicting lifecycle requires IDEMPOTENCY_CONFLICT");
    }
  }

  private static LiveRuntimeEnvelopeV1 parseEnvelope(String source) {
    Map<String, Object> root = strictObject(source, "live response");
    requireAllowedKeys(root, ENVELOPE_ALL_FIELDS, "live response");
    requireRequiredKeys(root, ENVELOPE_FIELDS, "live response");
    LiveRuntimeEnvelopeV1.StatusV1 status =
        enumValue(
            LiveRuntimeEnvelopeV1.StatusV1.class, requiredText(root, "status"), "live status");
    String diagnosticCode = nullableNonBlankText(root, "diagnosticCode");
    String diagnostic = nullableText(root, "diagnostic");
    Long handleId = nullablePositiveLong(root, "handleId");
    ObservationV1 observation =
        parseNullableObservation(
            nullableLong(root, "sequence"),
            nullableText(root, "generation"),
            nullableLong(root, "dayId"),
            nullableLong(root, "tick"),
            nullableLong(root, "ledgerTick"),
            nullableText(root, "stateHash"));
    Object resultValue = root.get("result");
    Map<String, Object> result = resultValue == null ? null : strictObject(resultValue, "result");
    String snapshotJson = nullableNonBlankText(root, "snapshotJson");
    LiveRuntimeErrorContractV1 errorContract = null;
    if (status == LiveRuntimeEnvelopeV1.StatusV1.ERROR) {
      if (diagnosticCode == null) {
        throw envelopeFailure("ERROR requires diagnosticCode");
      }
      if (result != null || snapshotJson != null) {
        throw envelopeFailure("ERROR must not carry success payload");
      }
      errorContract = parseErrorContract(root);
    } else {
      for (String field : ERROR_CONTRACT_FIELDS) {
        if (root.containsKey(field)) {
          throw envelopeFailure(status + " must not carry error contract field " + field);
        }
      }
      if (handleId == null || observation == null) {
        throw envelopeFailure(status + " requires handle id and observation");
      }
      if (status == LiveRuntimeEnvelopeV1.StatusV1.REJECTED) {
        if (diagnosticCode == null || diagnostic != null || result == null) {
          throw envelopeFailure("REJECTED diagnostic payload is invalid");
        }
      } else if (diagnosticCode != null || diagnostic != null) {
        throw envelopeFailure(status + " must not carry diagnostic fields");
      }
    }
    return new LiveRuntimeEnvelopeV1(
        status,
        diagnosticCode,
        diagnostic,
        handleId,
        observation,
        result,
        snapshotJson,
        errorContract);
  }

  private static LiveRuntimeErrorContractV1 parseErrorContract(Map<String, Object> root) {
    try {
      return new LiveRuntimeErrorContractV1(
          enumValue(
              LiveRuntimeErrorContractV1.Severity.class,
              requiredText(root, "severity"),
              "error severity"),
          enumValue(
              LiveRuntimeErrorContractV1.Recoverability.class,
              requiredText(root, "recoverability"),
              "error recoverability"),
          requiredBoolean(root, "retryable"),
          requiredText(root, "playerMessageKey"),
          requiredText(root, "operationId"),
          nullableNonBlankText(root, "domainReasonCode"));
    } catch (IllegalArgumentException failure) {
      throw formatFailure("invalid error contract: " + failure.getMessage(), failure);
    }
  }

  private static ObservationV1 parseNullableObservation(
      Long sequence, String generation, Long dayId, Long tick, Long ledgerTick, String stateHash) {
    boolean none =
        sequence == null
            && generation == null
            && dayId == null
            && tick == null
            && ledgerTick == null
            && stateHash == null;
    boolean all =
        sequence != null
            && generation != null
            && dayId != null
            && tick != null
            && ledgerTick != null
            && stateHash != null;
    if (none) {
      return null;
    }
    if (!all) {
      throw envelopeFailure("observation fields must be all present or all null");
    }
    if (sequence.longValue() < 0L
        || dayId.longValue() < 0L
        || tick.longValue() < 0L
        || ledgerTick.longValue() < 0L) {
      throw envelopeFailure("observation counters must be non-negative");
    }
    try {
      return new ObservationV1(
          sequence.longValue(),
          new GenerationId(generation),
          dayId.longValue(),
          tick.longValue(),
          ledgerTick.longValue(),
          stateHash);
    } catch (IllegalArgumentException exception) {
      throw formatFailure("observation identity is invalid", exception);
    }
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

  private LiveRuntimeEnvelopeV1 invoke(Invocation invocation, String operation) {
    LiveRuntimeEnvelopeV1 response = invokeTransport(invocation, operation);
    if (response.handleId == null || response.handleId.longValue() != handleId) {
      throw envelopeFailure(operation + " response handle id differs");
    }
    return response;
  }

  private static LiveRuntimeEnvelopeV1 invokeTransport(Invocation invocation, String operation) {
    String source;
    try {
      source = invocation.call();
    } catch (LiveRuntimeClientException exception) {
      throw exception;
    } catch (RuntimeException exception) {
      throw new LiveRuntimeClientException(
          TRANSPORT_DIAGNOSTIC,
          "",
          operation + " transport failed: " + exception.getMessage(),
          null,
          exception,
          LiveRuntimeErrorContractV1.hostTransportFailure());
    }
    LiveRuntimeEnvelopeV1 response = parseEnvelope(source);
    if (response.status == LiveRuntimeEnvelopeV1.StatusV1.ERROR) {
      throw new LiveRuntimeClientException(
          response.diagnosticCode,
          response.status.name(),
          response.diagnostic,
          response.observation,
          null,
          response.errorContract);
    }
    return response;
  }

  private static void requireStatus(
      LiveRuntimeEnvelopeV1 response, LiveRuntimeEnvelopeV1.StatusV1 expected) {
    if (response.status != expected) {
      throw unexpectedStatus(response, expected.name());
    }
  }

  private static LiveRuntimeClientException unexpectedStatus(
      LiveRuntimeEnvelopeV1 response, String expected) {
    return new LiveRuntimeClientException(
        ENVELOPE_DIAGNOSTIC,
        response.status.name(),
        "expected " + expected + " but received " + response.status,
        response.observation,
        null,
        LiveRuntimeErrorContractV1.hostProtocolFailure());
  }

  private static Map<String, Object> requireResult(LiveRuntimeEnvelopeV1 response) {
    if (response.result == null) {
      throw envelopeFailure(response.status + " requires a result object");
    }
    return response.result;
  }

  private static Map<String, Object> strictObject(String source, String label) {
    return strictObject(strictParse(source, label), label);
  }

  private static Map<String, Object> strictObject(Object value, String label) {
    if (!(value instanceof Map)) {
      throw formatFailure(label + " must be a JSON object");
    }
    @SuppressWarnings("unchecked")
    Map<String, Object> result = (Map<String, Object>) value;
    return result;
  }

  private static Object strictParse(String source, String label) {
    try {
      return StrictJson.parse(source);
    } catch (RuntimeException exception) {
      throw new LiveRuntimeClientException(
          FORMAT_DIAGNOSTIC,
          "",
          label + " is not strict JSON: " + exception.getMessage(),
          null,
          exception,
          LiveRuntimeErrorContractV1.hostProtocolFailure());
    }
  }

  private static Set<String> keys(String... values) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(values)));
  }

  private static ProductCatalogJson requireProductCatalogJson(Object value, String label) {
    if (!(value instanceof String)) {
      throw formatFailure(label + " must be a canonical JSON string");
    }
    String source = (String) value;
    if (source.isEmpty()
        || !source.equals(source.trim())
        || source.getBytes(StandardCharsets.UTF_8).length
            > SectorBourseNativeBridge.MAX_PRODUCT_CATALOG_JSON_UTF8_BYTES) {
      throw formatFailure(label + " must be bounded canonical JSON without outer whitespace");
    }
    Map<String, Object> catalog = strictObject(source, label);
    requireExactKeys(catalog, PRODUCT_CATALOG_FIELDS, label);
    requireOrderedFields(catalog, PRODUCT_CATALOG_FIELD_ORDER, label);
    long schemaVersion = requiredPositiveU32(catalog, "schemaVersion");
    long jsonSchemaVersion = requiredPositiveU32(catalog, "jsonSchemaVersion");
    if (schemaVersion != jsonSchemaVersion || (schemaVersion != 1L && schemaVersion != 2L)) {
      throw formatFailure(label + " schema versions must match 1 or 2");
    }
    requireProductPolicy(requiredObject(catalog, "policy", label + " policy"), label);
    requireProductVenue(requiredObject(catalog, "venue", label + " venue"), label);
    requireProductCommodities(
        requiredObjectList(catalog, "commodities", label + " commodities"),
        label,
        (int) schemaVersion);
    requireProductIndices(
        requiredObjectList(catalog, "indices", label + " indices"), label, (int) schemaVersion);
    String stateHash = requiredSha256(catalog, "stateHash");
    if (!JsonWrite.write(catalog).equals(source)) {
      throw formatFailure(label + " must use canonical JSON spelling");
    }
    return new ProductCatalogJson(source, stateHash, (int) schemaVersion);
  }

  private static void requireProductPolicy(Map<String, Object> policy, String label) {
    String policyLabel = label + " policy";
    requireOrderedFields(policy, PRODUCT_POLICY_FIELD_ORDER, policyLabel);
    requireLowerIdentifier(policy, "policyId", 96, policyLabel);
    long minimumHistoryDays = requiredPositiveU32(policy, "minimumHistoryGameDays");
    long minimumActiveDays = requiredPositiveU32(policy, "minimumActiveTradeDays");
    requiredPositiveU32(policy, "minimumProductionMarkets");
    requiredPositiveU32(policy, "minimumDemandMarkets");
    if (requiredNonNegativeLong(policy, "minimumEconomicScale") == 0L
        || minimumActiveDays > minimumHistoryDays) {
      throw formatFailure(policyLabel + " thresholds must be positive and ordered");
    }
  }

  private static void requireProductVenue(Map<String, Object> venue, String label) {
    String venueLabel = label + " venue";
    requireOrderedFields(venue, PRODUCT_VENUE_FIELD_ORDER, venueLabel);
    requireLowerIdentifier(venue, "venueId", 96, venueLabel);
    requireLowerIdentifier(venue, "jurisdictionId", 96, venueLabel);
    Map<String, Object> previousKey = null;
    for (Map<String, Object> prohibited :
        requiredObjectList(
            venue, "prohibitedCommodities", venueLabel + " prohibited commodities")) {
      requireProductKey(prohibited, venueLabel + " prohibited commodity");
      if (previousKey != null && compareProductKeys(previousKey, prohibited) >= 0) {
        throw formatFailure(venueLabel + " prohibited commodities must be sorted and unique");
      }
      previousKey = prohibited;
    }
    requiredSha256(venue, "policyHash");
  }

  private static void requireProductCatalogObservationBody(Map<String, Object> body) {
    String label = "product catalog observation body";
    requireProductPolicy(requiredObject(body, "policy", label + " policy"), label);
    requireProductVenueInput(requiredObject(body, "venue", label + " venue"), label);

    List<Map<String, Object>> observations =
        requiredObjectList(body, "observations", label + " observations");
    Map<String, Object> previousObservationKey = null;
    Set<String> observedKeys = new LinkedHashSet<String>();
    for (Map<String, Object> observation : observations) {
      requireOrderedFields(observation, PRODUCT_CATALOG_OBSERVATION_FIELD_ORDER, label);
      Map<String, Object> key = requiredObject(observation, "key", label + " observation key");
      requireProductKey(key, label + " observation key");
      if (previousObservationKey != null && compareProductKeys(previousObservationKey, key) >= 0) {
        throw formatFailure(label + " observations must be sorted and unique");
      }
      previousObservationKey = key;
      observedKeys.add(productKeyCanonicalText(key));
      requiredNonNegativeLong(observation, "asOfGameDay");
      long productionMarkets = requiredNonNegativeU32(observation, "productionMarketCount");
      long demandMarkets = requiredNonNegativeU32(observation, "demandMarketCount");
      long economicScale = requiredNonNegativeLong(observation, "economicScale");
      boolean hasSample = requiredBoolean(observation, "hasEconomicSample");
      requiredBoolean(observation, "positiveReferencePrice");
      requiredBoolean(observation, "stableIdentity");
      requiredBoolean(observation, "nonEconomic");
      requiredBoolean(observation, "meta");
      requiredBoolean(observation, "personnel");
      requiredBoolean(observation, "storyOnlyMarket");
      if (hasSample && productionMarkets == 0L && demandMarkets == 0L && economicScale == 0L) {
        throw formatFailure(label + " economic sample has no supporting quantity");
      }
    }

    List<Map<String, Object>> missing =
        requiredObjectList(body, "sourceMissingCommodityKeys", label + " source-missing keys");
    Map<String, Object> previousMissingKey = null;
    Set<String> missingKeys = new LinkedHashSet<String>();
    for (Map<String, Object> key : missing) {
      requireProductKey(key, label + " source-missing key");
      if (previousMissingKey != null && compareProductKeys(previousMissingKey, key) >= 0) {
        throw formatFailure(label + " source-missing keys must be sorted and unique");
      }
      previousMissingKey = key;
      String identity = productKeyCanonicalText(key);
      if (!missingKeys.add(identity) || observedKeys.contains(identity)) {
        throw formatFailure(label + " source-missing and observed keys must not overlap");
      }
    }
    Long missingAsOf = nullableLong(body, "sourceMissingAsOfGameDay");
    if (missingAsOf != null && missingAsOf.longValue() < 0L) {
      throw formatFailure(label + " source-missing day must be non-negative");
    }
    if ((!missing.isEmpty() && missingAsOf == null) || (missing.isEmpty() && missingAsOf != null)) {
      throw formatFailure(label + " source-missing day and keys must be present together");
    }
  }

  private static String requireBoundedCanonicalJson(
      Object value, String label, int maximumUtf8Bytes) {
    if (!(value instanceof String)) {
      throw formatFailure(label + " must be a canonical JSON string");
    }
    String source = (String) value;
    if (source.isEmpty()
        || !source.equals(source.trim())
        || source.getBytes(StandardCharsets.UTF_8).length > maximumUtf8Bytes) {
      throw formatFailure(label + " must be bounded canonical JSON without outer whitespace");
    }
    Object parsed = strictParse(source, label);
    if (!(parsed instanceof Map) || !JsonWrite.write(parsed).equals(source)) {
      throw formatFailure(label + " must be a canonical JSON object");
    }
    return source;
  }

  private static void requireProductQuoteObservationBody(Map<String, Object> body) {
    String label = "product quote observation body";
    requiredSha256(body, "catalogStateHash");
    List<Map<String, Object>> observations =
        requiredObjectList(body, "observations", label + " observations");
    if (observations.size() > 65_536) {
      throw formatFailure(label + " observation count exceeds 65536");
    }
    Map<String, Object> previousKey = null;
    String previousMarketId = null;
    for (Map<String, Object> observation : observations) {
      requireOrderedFields(observation, PRODUCT_MARKET_QUOTE_FIELD_ORDER, label + " row");
      String marketId = requiredText(observation, "marketId");
      if (marketId.isEmpty() || marketId.length() > 160) {
        throw formatFailure(label + " marketId is outside the supported range");
      }
      Map<String, Object> key = requiredObject(observation, "key", label + " row key");
      requireProductKey(key, label + " row key");
      if (previousKey != null) {
        int comparison = compareProductKeys(previousKey, key);
        if (comparison > 0
            || (comparison == 0
                && previousMarketId != null
                && previousMarketId.compareTo(marketId) >= 0)) {
          throw formatFailure(label + " rows must be sorted and unique");
        }
      }
      previousKey = key;
      previousMarketId = marketId;
      requiredNonNegativeLong(observation, "gameDay");
      requiredNonNegativeLong(observation, "tick");
      Long supplyPrice = nullableLong(observation, "supplyPriceRaw");
      Long demandPrice = nullableLong(observation, "demandPriceRaw");
      long supplyUnits = requiredNonNegativeLong(observation, "supplyUnits");
      long demandUnits = requiredNonNegativeLong(observation, "demandUnits");
      if ((supplyPrice != null && supplyPrice.longValue() <= 0L)
          || (demandPrice != null && demandPrice.longValue() <= 0L)) {
        throw formatFailure(label + " positive prices must be null or strictly positive");
      }
      if (supplyPrice == null && demandPrice == null && supplyUnits == 0L && demandUnits == 0L) {
        throw formatFailure(label + " row contains no price or quantity");
      }
    }
  }

  private static List<CommodityQuoteViewV1> requireCommodityQuotes(
      List<Map<String, Object>> values, String label) {
    List<CommodityQuoteViewV1> result = new ArrayList<CommodityQuoteViewV1>(values.size());
    Map<String, Object> previousKey = null;
    for (Map<String, Object> value : values) {
      requireOrderedFields(value, COMMODITY_QUOTE_VIEW_FIELD_ORDER, label + " quote");
      Map<String, Object> key =
          requiredObject(value, "commodityKey", label + " quote commodityKey");
      requireRustProductKey(key, label + " quote commodityKey");
      if (previousKey != null && compareProductKeys(previousKey, key) >= 0) {
        throw formatFailure(label + " quotes must be sorted and unique");
      }
      previousKey = key;
      long gameDay = requiredNonNegativeLong(value, "gameDay");
      long tick = requiredNonNegativeLong(value, "tick");
      Long bid = nullableLong(value, "bidRaw");
      Long ask = nullableLong(value, "askRaw");
      long mid = requiredPositiveLong(value, "midRaw");
      if ((bid != null && bid.longValue() <= 0L) || (ask != null && ask.longValue() <= 0L)) {
        throw formatFailure(label + " quote bid/ask must be null or positive");
      }
      long expectedMid;
      if (bid != null && ask != null) {
        expectedMid = Math.floorDiv(Math.addExact(bid.longValue(), ask.longValue()) + 1L, 2L);
      } else if (bid != null) {
        expectedMid = bid.longValue();
      } else if (ask != null) {
        expectedMid = ask.longValue();
      } else {
        throw formatFailure(label + " quote must carry bid or ask");
      }
      if (expectedMid != mid) {
        throw formatFailure(label + " quote midpoint differs from bid/ask");
      }
      long supplyUnits = requiredNonNegativeLong(value, "supplyUnits");
      long demandUnits = requiredNonNegativeLong(value, "demandUnits");
      long marketCount = requiredPositiveLong(value, "marketCount");
      String sourceHash = requiredSha256(value, "sourceHash");
      result.add(
          new CommodityQuoteViewV1(
              requiredText(key, "sourceModId"),
              requiredText(key, "commodityId"),
              gameDay,
              tick,
              bid,
              ask,
              mid,
              supplyUnits,
              demandUnits,
              Math.toIntExact(marketCount),
              sourceHash));
    }
    return Collections.unmodifiableList(result);
  }

  private static List<CommodityDailyBarViewV1> requireCommodityDailyBars(
      List<Map<String, Object>> values, String label) {
    if (values.size() > 8_192) {
      throw formatFailure(label + " daily bar count exceeds 8192");
    }
    List<CommodityDailyBarViewV1> result = new ArrayList<CommodityDailyBarViewV1>(values.size());
    long previousDay = -1L;
    for (Map<String, Object> value : values) {
      requireOrderedFields(value, COMMODITY_DAILY_BAR_VIEW_FIELD_ORDER, label + " daily bar");
      long day = requiredNonNegativeLong(value, "gameDay");
      if (previousDay >= 0L && day <= previousDay) {
        throw formatFailure(label + " daily bars must be strictly ordered");
      }
      previousDay = day;
      long open = requiredPositiveLong(value, "openRaw");
      long high = requiredPositiveLong(value, "highRaw");
      long low = requiredPositiveLong(value, "lowRaw");
      long close = requiredPositiveLong(value, "closeRaw");
      long firstTick = requiredNonNegativeLong(value, "firstTick");
      long lastTick = requiredNonNegativeLong(value, "lastTick");
      long observationCount = requiredPositiveLong(value, "observationCount");
      if (high < open
          || high < close
          || low > open
          || low > close
          || high < low
          || firstTick > lastTick) {
        throw formatFailure(label + " daily bar is internally inconsistent");
      }
      result.add(
          new CommodityDailyBarViewV1(
              day, open, high, low, close, firstTick, lastTick, Math.toIntExact(observationCount)));
    }
    return Collections.unmodifiableList(result);
  }

  private static List<ProductIndexLevelViewV1> requireProductIndexLevels(
      List<Map<String, Object>> values, String label) {
    List<ProductIndexLevelViewV1> result = new ArrayList<ProductIndexLevelViewV1>(values.size());
    String previousId = null;
    for (Map<String, Object> value : values) {
      requireOrderedFields(value, PRODUCT_INDEX_LEVEL_VIEW_FIELD_ORDER, label + " index");
      String indexId = requiredText(value, "indexId");
      if (previousId != null && previousId.compareTo(indexId) >= 0) {
        throw formatFailure(label + " indices must be sorted and unique");
      }
      previousId = indexId;
      String kind = requiredText(value, "kind");
      String status = requiredText(value, "status");
      if (!(status.equals("AVAILABLE") || status.equals("UNAVAILABLE"))) {
        throw formatFailure(label + " index status is invalid");
      }
      String definitionHash = requiredSha256(value, "definitionHash");
      Long level = nullableLong(value, "levelRaw");
      List<String> missing = requiredStringList(value, "missingComponentIds");
      if ((status.equals("AVAILABLE")
              && (level == null || level.longValue() <= 0L || !missing.isEmpty()))
          || (status.equals("UNAVAILABLE") && (level != null || missing.isEmpty()))) {
        throw formatFailure(label + " index level/status is inconsistent");
      }
      String previousMissing = null;
      for (String component : missing) {
        if (component == null
            || component.isEmpty()
            || (previousMissing != null && previousMissing.compareTo(component) >= 0)) {
          throw formatFailure(label + " missing index components must be sorted and unique");
        }
        previousMissing = component;
      }
      result.add(
          new ProductIndexLevelViewV1(indexId, kind, definitionHash, status, level, missing));
    }
    return Collections.unmodifiableList(result);
  }

  private static void requireProductVenueInput(Map<String, Object> venue, String label) {
    String venueLabel = label + " venue";
    requireExactKeys(venue, keys("venueId", "jurisdictionId", "prohibitedCommodities"), venueLabel);
    requireOrderedFields(venue, PRODUCT_VENUE_INPUT_FIELD_ORDER, venueLabel);
    requireLowerIdentifier(venue, "venueId", 96, venueLabel);
    requireLowerIdentifier(venue, "jurisdictionId", 96, venueLabel);
    Map<String, Object> previousKey = null;
    for (Map<String, Object> prohibited :
        requiredObjectList(
            venue, "prohibitedCommodities", venueLabel + " prohibited commodities")) {
      requireProductKey(prohibited, venueLabel + " prohibited commodity");
      if (previousKey != null && compareProductKeys(previousKey, prohibited) >= 0) {
        throw formatFailure(venueLabel + " prohibited commodities must be sorted and unique");
      }
      previousKey = prohibited;
    }
  }

  private static void requireProductCommodities(
      List<Map<String, Object>> commodities, String label, int schemaVersion) {
    String commoditiesLabel = label + " commodities";
    Map<String, Object> previousKey = null;
    for (Map<String, Object> commodity : commodities) {
      requireOrderedFields(
          commodity,
          schemaVersion == 1 ? PRODUCT_COMMODITY_FIELD_ORDER_V1 : PRODUCT_COMMODITY_FIELD_ORDER,
          commoditiesLabel);
      if (requiredPositiveU32(commodity, "schemaVersion") != schemaVersion) {
        throw formatFailure(commoditiesLabel + " schemaVersion differs from catalog");
      }
      Map<String, Object> key = requiredObject(commodity, "key", commoditiesLabel + " key");
      requireProductKey(key, commoditiesLabel + " key");
      if (previousKey != null && compareProductKeys(previousKey, key) >= 0) {
        throw formatFailure(commoditiesLabel + " must be sorted and unique");
      }
      previousKey = key;
      String state = requiredText(commodity, "state");
      if (!PRODUCT_COMMODITY_STATES.contains(state)) {
        throw formatFailure(commoditiesLabel + " has an unknown state " + state);
      }
      long firstSeenGameDay = requiredNonNegativeLong(commodity, "firstSeenGameDay");
      long lastEvaluatedGameDay = requiredNonNegativeLong(commodity, "lastEvaluatedGameDay");
      long activeTradeGameDays =
          schemaVersion == 1 ? 0L : requiredNonNegativeU32(commodity, "activeTradeGameDays");
      if (firstSeenGameDay > lastEvaluatedGameDay) {
        throw formatFailure(commoditiesLabel + " observed day range is inverted");
      }
      try {
        long elapsedDays =
            Math.addExact(Math.subtractExact(lastEvaluatedGameDay, firstSeenGameDay), 1L);
        if (activeTradeGameDays > elapsedDays) {
          throw formatFailure(commoditiesLabel + " active trade days exceed elapsed days");
        }
      } catch (ArithmeticException exception) {
        throw formatFailure(commoditiesLabel + " observed day range overflow", exception);
      }
      List<String> reasons = requiredStringList(commodity, "reasons");
      if (reasons.isEmpty()) {
        throw formatFailure(commoditiesLabel + " reasons must not be empty");
      }
      String previousReason = null;
      for (String reason : reasons) {
        if (!PRODUCT_COMMODITY_REASON_ORDER.contains(reason)
            || (previousReason != null && previousReason.compareTo(reason) >= 0)) {
          throw formatFailure(commoditiesLabel + " reasons must be sorted and unique");
        }
        previousReason = reason;
      }
    }
  }

  private static void requireProductIndices(
      List<Map<String, Object>> indices, String label, int schemaVersion) {
    String indicesLabel = label + " indices";
    String previousIndexId = null;
    for (Map<String, Object> index : indices) {
      requireOrderedFields(index, PRODUCT_INDEX_FIELD_ORDER, indicesLabel);
      if (requiredPositiveU32(index, "schemaVersion") != schemaVersion) {
        throw formatFailure(indicesLabel + " schemaVersion differs from catalog");
      }
      String indexId = requireLowerIdentifier(index, "indexId", 96, indicesLabel);
      if (previousIndexId != null && previousIndexId.compareTo(indexId) >= 0) {
        throw formatFailure(indicesLabel + " must be sorted and unique");
      }
      previousIndexId = indexId;
      requireVisibleIdentifier(index, "displayNameKey", 160, indicesLabel);
      String kind = requiredText(index, "kind");
      if (!PRODUCT_INDEX_KINDS.contains(kind)) {
        throw formatFailure(indicesLabel + " has an unknown kind " + kind);
      }
      List<Map<String, Object>> components =
          requiredObjectList(index, "components", indicesLabel + " components");
      if (components.isEmpty() || components.size() > 256) {
        throw formatFailure(indicesLabel + " component count is outside 1..256");
      }
      String previousInstrumentId = null;
      long totalWeightPpm = 0L;
      for (Map<String, Object> component : components) {
        requireOrderedFields(
            component, PRODUCT_INDEX_COMPONENT_FIELD_ORDER, indicesLabel + " component");
        String instrumentId =
            requireVisibleIdentifier(component, "instrumentId", 128, indicesLabel + " component");
        if (previousInstrumentId != null && previousInstrumentId.compareTo(instrumentId) >= 0) {
          throw formatFailure(indicesLabel + " components must be sorted and unique");
        }
        previousInstrumentId = instrumentId;
        long weightPpm = requiredPositiveU32(component, "weightPpm");
        if (weightPpm > 1_000_000L) {
          throw formatFailure(indicesLabel + " component weight exceeds one million ppm");
        }
        try {
          totalWeightPpm = Math.addExact(totalWeightPpm, weightPpm);
        } catch (ArithmeticException exception) {
          throw formatFailure(indicesLabel + " component weight overflow", exception);
        }
      }
      if (totalWeightPpm != 1_000_000L) {
        throw formatFailure(indicesLabel + " component weights must sum to one million ppm");
      }
      requiredSha256(index, "definitionHash");
    }
  }

  private static void requireProductIndexDefinitions(
      List<Map<String, Object>> indices, String label) {
    if (indices.size() > 64) {
      throw formatFailure(label + " index count exceeds 64");
    }
    String previousIndexId = null;
    for (Map<String, Object> index : indices) {
      String indexLabel = label + " index";
      requireExactKeys(index, keys("indexId", "displayNameKey", "kind", "components"), indexLabel);
      requireOrderedFields(index, PRODUCT_INDEX_INPUT_FIELD_ORDER, indexLabel);
      String indexId = requireLowerIdentifier(index, "indexId", 96, indexLabel);
      if (previousIndexId != null && previousIndexId.compareTo(indexId) >= 0) {
        throw formatFailure(label + " indices must be sorted and unique");
      }
      previousIndexId = indexId;
      requireVisibleIdentifier(index, "displayNameKey", 160, indexLabel);
      String kind = requiredText(index, "kind");
      if (!PRODUCT_INDEX_KINDS.contains(kind)) {
        throw formatFailure(indexLabel + " has an unknown kind " + kind);
      }
      List<Map<String, Object>> components =
          requiredObjectList(index, "components", indexLabel + " components");
      if (components.isEmpty() || components.size() > 256) {
        throw formatFailure(indexLabel + " component count is outside 1..256");
      }
      String previousInstrumentId = null;
      long totalWeightPpm = 0L;
      for (Map<String, Object> component : components) {
        String componentLabel = indexLabel + " component";
        requireExactKeys(component, keys("instrumentId", "weightPpm"), componentLabel);
        requireOrderedFields(component, PRODUCT_INDEX_COMPONENT_FIELD_ORDER, componentLabel);
        String instrumentId =
            requireVisibleIdentifier(component, "instrumentId", 128, componentLabel);
        if (previousInstrumentId != null && previousInstrumentId.compareTo(instrumentId) >= 0) {
          throw formatFailure(indexLabel + " components must be sorted and unique");
        }
        previousInstrumentId = instrumentId;
        long weightPpm = requiredPositiveU32(component, "weightPpm");
        if (weightPpm > 1_000_000L) {
          throw formatFailure(indexLabel + " component weight exceeds one million ppm");
        }
        try {
          totalWeightPpm = Math.addExact(totalWeightPpm, weightPpm);
        } catch (ArithmeticException exception) {
          throw formatFailure(indexLabel + " component weight overflow", exception);
        }
      }
      if (totalWeightPpm != 1_000_000L) {
        throw formatFailure(indexLabel + " component weights must sum to one million ppm");
      }
    }
  }

  private static void requireCommodityContractPolicy(Map<String, Object> policy) {
    String label = "commodity contract policy";
    requireLowerIdentifier(policy, "policyId", 96, label);
    long cycleGameDays = requiredPositiveU32(policy, "cycleGameDays");
    long settlementWindowGameDays = requiredPositiveU32(policy, "settlementWindowGameDays");
    if (cycleGameDays < 2L || settlementWindowGameDays >= cycleGameDays) {
      throw formatFailure(label + " settlement window must be shorter than a positive cycle");
    }
    requiredPositiveU32(policy, "multiplierUnits");
    requireLowerIdentifier(policy, "marginPolicyId", 96, label);
  }

  private static List<CommodityContractViewV1> requireCurrentCommodityContracts(
      List<Map<String, Object>> contracts, String label) {
    if (contracts.size() > 4096) {
      throw formatFailure(label + " exceeds 4096 contracts");
    }
    List<CommodityContractViewV1> result = new ArrayList<CommodityContractViewV1>(contracts.size());
    Map<String, Object> previousKey = null;
    Set<String> seriesIds = new LinkedHashSet<String>();
    Set<String> contractInstrumentIds = new LinkedHashSet<String>();
    for (Map<String, Object> contract : contracts) {
      String contractLabel = label + " contract";
      requireExactKeys(
          contract,
          keys(
              "commodityKey",
              "seriesId",
              "contractInstrumentId",
              "lastTradeGameDay",
              "expiryGameDay",
              "multiplierUnits",
              "marginPolicyId"),
          contractLabel);
      Map<String, Object> key =
          requiredObject(contract, "commodityKey", contractLabel + " commodity key");
      requireExactKeys(key, keys("sourceModId", "commodityId"), contractLabel + " commodity key");
      requireVisibleIdentifier(key, "sourceModId", 128, contractLabel + " commodity key");
      requireVisibleIdentifier(key, "commodityId", 160, contractLabel + " commodity key");
      if (previousKey != null && compareProductKeys(previousKey, key) >= 0) {
        throw formatFailure(label + " must be sorted by unique commodity key");
      }
      previousKey = key;
      String seriesId = requireLowerIdentifier(contract, "seriesId", 96, contractLabel);
      String contractInstrumentId =
          requireVisibleIdentifier(contract, "contractInstrumentId", 160, contractLabel);
      if (!seriesIds.add(seriesId) || !contractInstrumentIds.add(contractInstrumentId)) {
        throw formatFailure(label + " contains duplicate series or instrument identity");
      }
      long lastTradeGameDay = requiredNonNegativeLong(contract, "lastTradeGameDay");
      long expiryGameDay = requiredNonNegativeLong(contract, "expiryGameDay");
      if (lastTradeGameDay >= expiryGameDay) {
        throw formatFailure(contractLabel + " last-trade day must precede expiry");
      }
      long multiplierUnits = requiredPositiveU32(contract, "multiplierUnits");
      String marginPolicyId = requireLowerIdentifier(contract, "marginPolicyId", 96, contractLabel);
      result.add(
          new CommodityContractViewV1(
              requiredText(key, "sourceModId"),
              requiredText(key, "commodityId"),
              seriesId,
              contractInstrumentId,
              lastTradeGameDay,
              expiryGameDay,
              Quantity.ofUnits(multiplierUnits),
              marginPolicyId));
    }
    return Collections.unmodifiableList(result);
  }

  private static void requireProductKey(Map<String, Object> key, String label) {
    requireExactKeys(key, keys("sourceModId", "commodityId"), label);
    requireOrderedFields(key, PRODUCT_KEY_FIELD_ORDER, label);
    requireVisibleIdentifier(key, "sourceModId", 128, label);
    requireVisibleIdentifier(key, "commodityId", 160, label);
  }

  private static void requireRustProductKey(Map<String, Object> key, String label) {
    requireExactKeys(key, keys("sourceModId", "commodityId"), label);
    requireOrderedFields(key, RUST_PRODUCT_KEY_FIELD_ORDER, label);
    requireVisibleIdentifier(key, "sourceModId", 128, label);
    requireVisibleIdentifier(key, "commodityId", 160, label);
  }

  private static int compareProductKeys(Map<String, Object> left, Map<String, Object> right) {
    int sourceComparison =
        requiredText(left, "sourceModId").compareTo(requiredText(right, "sourceModId"));
    if (sourceComparison != 0) {
      return sourceComparison;
    }
    return requiredText(left, "commodityId").compareTo(requiredText(right, "commodityId"));
  }

  private static String productKeyCanonicalText(Map<String, Object> key) {
    return requiredText(key, "sourceModId") + '\u0000' + requiredText(key, "commodityId");
  }

  private static String requireLowerIdentifier(
      Map<String, Object> object, String field, int maximumLength, String label) {
    String value = requiredText(object, field);
    if (value.length() > maximumLength || !value.matches("[a-z0-9._-]+")) {
      throw formatFailure(label + " " + field + " must be a bounded lower-case identifier");
    }
    return value;
  }

  private static String requireVisibleIdentifier(
      Map<String, Object> object, String field, int maximumLength, String label) {
    String value = requiredText(object, field);
    if (value.length() > maximumLength) {
      throw formatFailure(label + " " + field + " exceeds its character limit");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        throw formatFailure(label + " " + field + " must be visible ASCII without spaces");
      }
    }
    return value;
  }

  private static void requireOrderedFields(
      Map<String, Object> object, List<String> expectedOrder, String label) {
    if (!new ArrayList<String>(object.keySet()).equals(expectedOrder)) {
      throw formatFailure(label + " fields are not in canonical order");
    }
  }

  private static long requiredNonNegativeU32(Map<String, Object> object, String field) {
    long value = requiredNonNegativeLong(object, field);
    if (value > 4_294_967_295L) {
      throw formatFailure(field + " exceeds unsigned 32-bit range");
    }
    return value;
  }

  private static long requiredPositiveU32(Map<String, Object> object, String field) {
    long value = requiredNonNegativeU32(object, field);
    if (value == 0L) {
      throw formatFailure(field + " must be positive");
    }
    return value;
  }

  private static String requiredSha256(Map<String, Object> object, String field) {
    String value = requiredText(object, field);
    if (!value.matches("[0-9a-f]{64}")) {
      throw formatFailure(field + " must be a lower-case SHA-256");
    }
    return value;
  }

  private static void requireExactKeys(
      Map<String, Object> object, Set<String> expected, String label) {
    if (!object.keySet().equals(expected)) {
      Set<String> unknown = new java.util.TreeSet<String>(object.keySet());
      unknown.removeAll(expected);
      Set<String> missing = new java.util.TreeSet<String>(expected);
      missing.removeAll(object.keySet());
      throw formatFailure(label + " fields differ; missing=" + missing + " unknown=" + unknown);
    }
  }

  private static void requireRequiredKeys(
      Map<String, Object> object, Set<String> required, String label) {
    if (!object.keySet().containsAll(required)) {
      Set<String> missing = new java.util.TreeSet<String>(required);
      missing.removeAll(object.keySet());
      throw formatFailure(label + " is missing fields: " + missing);
    }
  }

  private static void requireAllowedKeys(
      Map<String, Object> object, Set<String> allowed, String label) {
    Set<String> unknown = new java.util.TreeSet<String>(object.keySet());
    unknown.removeAll(allowed);
    if (!unknown.isEmpty()) {
      throw formatFailure(label + " contains unknown fields: " + unknown);
    }
  }

  private static String requiredText(Map<String, Object> object, String field) {
    Object value = object.get(field);
    if (!(value instanceof String) || ((String) value).isEmpty()) {
      throw formatFailure(field + " must be a non-empty string");
    }
    return (String) value;
  }

  private static Map<String, Object> requiredObject(
      Map<String, Object> object, String field, String label) {
    Object value = object.get(field);
    if (!(value instanceof Map)) {
      throw formatFailure(label + " must be a JSON object");
    }
    @SuppressWarnings("unchecked")
    Map<String, Object> result = (Map<String, Object>) value;
    return result;
  }

  private static Map<String, Object> nullableObject(
      Map<String, Object> object, String field, String label) {
    Object value = object.get(field);
    if (value == null) {
      return null;
    }
    if (!(value instanceof Map)) {
      throw formatFailure(label + " must be a JSON object or null");
    }
    @SuppressWarnings("unchecked")
    Map<String, Object> result = (Map<String, Object>) value;
    return result;
  }

  private static List<Map<String, Object>> requiredObjectList(
      Map<String, Object> object, String field, String label) {
    Object value = object.get(field);
    if (!(value instanceof List)) {
      throw formatFailure(label + " must be a JSON array");
    }
    List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
    for (Object element : (List<?>) value) {
      if (!(element instanceof Map)) {
        throw formatFailure(label + " must contain JSON objects");
      }
      @SuppressWarnings("unchecked")
      Map<String, Object> mapped = (Map<String, Object>) element;
      result.add(mapped);
    }
    return result;
  }

  private static String nullableText(Map<String, Object> object, String field) {
    Object value = object.get(field);
    if (value == null) {
      return null;
    }
    if (!(value instanceof String)) {
      throw formatFailure(field + " must be a string or null");
    }
    return (String) value;
  }

  private static String nullableNonBlankText(Map<String, Object> object, String field) {
    String value = nullableText(object, field);
    if (value != null && value.trim().isEmpty()) {
      throw formatFailure(field + " must be non-blank when present");
    }
    return value;
  }

  private static Long nullableLong(Map<String, Object> object, String field) {
    Object value = object.get(field);
    if (value == null) {
      return null;
    }
    if (!(value instanceof Long)) {
      throw formatFailure(field + " must be an integer or null");
    }
    return (Long) value;
  }

  private static Long nullablePositiveLong(Map<String, Object> object, String field) {
    Long value = nullableLong(object, field);
    if (value != null && value.longValue() <= 0L) {
      throw formatFailure(field + " must be positive when present");
    }
    return value;
  }

  private static long requiredLong(Map<String, Object> object, String field) {
    Object value = object.get(field);
    if (!(value instanceof Long)) {
      throw formatFailure(field + " must be an integer");
    }
    return ((Long) value).longValue();
  }

  private static long requiredNonNegativeLong(Map<String, Object> object, String field) {
    long value = requiredLong(object, field);
    if (value < 0L) {
      throw formatFailure(field + " must be non-negative");
    }
    return value;
  }

  private static long requiredPositiveLong(Map<String, Object> object, String field) {
    long value = requiredLong(object, field);
    if (value <= 0L) {
      throw formatFailure(field + " must be positive");
    }
    return value;
  }

  private static int requiredNonNegativeInt(Map<String, Object> object, String field) {
    long value = requiredNonNegativeLong(object, field);
    if (value > Integer.MAX_VALUE) {
      throw formatFailure(field + " exceeds the Java integer range");
    }
    return (int) value;
  }

  private static long optionalRaw(Map<String, Object> object, String field) {
    Long value = nullableLong(object, field);
    if (value == null) {
      return -1L;
    }
    if (value.longValue() < 0L) {
      throw formatFailure(field + " must be non-negative when present");
    }
    return value.longValue();
  }

  private static boolean requiredBoolean(Map<String, Object> object, String field) {
    Object value = object.get(field);
    if (!(value instanceof Boolean)) {
      throw formatFailure(field + " must be a boolean");
    }
    return ((Boolean) value).booleanValue();
  }

  private static Optional<Boolean> nullableBoolean(Map<String, Object> object, String field) {
    Object value = object.get(field);
    if (value == null) {
      return Optional.empty();
    }
    if (!(value instanceof Boolean)) {
      throw formatFailure(field + " must be a boolean or null");
    }
    return Optional.of((Boolean) value);
  }

  private static Price nullablePrice(Map<String, Object> object, String field) {
    Long value = nullableLong(object, field);
    return value == null ? null : positivePrice(value.longValue());
  }

  private static RateBps nullableRateBps(Map<String, Object> object, String field) {
    Long value = nullableLong(object, field);
    if (value == null) {
      return null;
    }
    try {
      return RateBps.ofMinorUnits(value.longValue());
    } catch (IllegalArgumentException exception) {
      throw formatFailure("rate is outside the domain range", exception);
    }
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

  private static OrderReasonCode nullableReason(Map<String, Object> object, String field) {
    String value = nullableText(object, field);
    return value == null ? null : parseOrderReasonOrRecovery(value);
  }

  /** 未知原因码保留可读快照，不让单个扩展字段打断整页订单读取。 */
  static OrderReasonCode parseOrderReasonOrRecovery(String value) {
    try {
      return OrderReasonCode.valueOf(Objects.requireNonNull(value, "value").trim());
    } catch (IllegalArgumentException unknownReason) {
      return OrderReasonCode.RECOVERY_REQUIRED;
    }
  }

  private static OrderStatus nullableOrderStatus(Map<String, Object> object, String field) {
    String value = nullableText(object, field);
    return value == null ? null : enumValue(OrderStatus.class, value, field);
  }

  private static RiskStatusV1 nullableRiskStatus(Map<String, Object> object, String field) {
    String value = nullableText(object, field);
    return value == null ? null : enumValue(RiskStatusV1.class, value, field);
  }

  private static RiskReasonCodeV1 nullableRiskReason(Map<String, Object> object, String field) {
    String value = nullableText(object, field);
    return value == null ? null : enumValue(RiskReasonCodeV1.class, value, field);
  }

  private static List<String> requiredStringList(Map<String, Object> object, String field) {
    Object value = object.get(field);
    if (!(value instanceof List)) {
      throw formatFailure(field + " must be an array");
    }
    List<String> result = new ArrayList<String>();
    for (Object element : (List<?>) value) {
      if (!(element instanceof String) || ((String) element).isEmpty()) {
        throw formatFailure(field + " must contain non-empty strings");
      }
      result.add((String) element);
    }
    return result;
  }

  private static void requireFundNavCursors(List<Map<String, Object>> cursors) {
    Set<String> fundIds = new java.util.TreeSet<String>();
    for (Map<String, Object> cursor : cursors) {
      requireExactKeys(cursor, FUND_NAV_CURSOR_FIELDS, "fund NAV cursor");
      String fundId = requireVisibleIdentifier(cursor, "fundId", 128, "fund NAV cursor");
      if (!fundIds.add(fundId)) {
        throw formatFailure("fund NAV cursor contains duplicate fundId");
      }
      long lastCutoffTick = requiredNonNegativeLong(cursor, "lastCutoffTick");
      long lastPublishedTick = requiredNonNegativeLong(cursor, "lastPublishedTick");
      if (lastPublishedTick < lastCutoffTick) {
        throw formatFailure("fund NAV cursor published tick precedes its cutoff");
      }
      requireVisibleIdentifier(cursor, "lastSnapshotId", 128, "fund NAV cursor");
      requiredSha256(cursor, "lastSnapshotHash");
      requiredSha256(cursor, "cursorHash");
    }
  }

  private static <T extends Enum<T>> T enumValue(Class<T> type, String value, String label) {
    try {
      return Enum.valueOf(type, value);
    } catch (IllegalArgumentException exception) {
      throw formatFailure(label + " has unknown value " + value, exception);
    }
  }

  private static String submissionRequest(OrderSubmissionCommandV1 command, long expectedSequence) {
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("accountId", command.accountId());
    body.put("instrumentId", command.instrumentId());
    body.put("orderType", command.orderType().name());
    body.put("side", command.side().name());
    body.put("requestedQuantityUnits", Long.valueOf(command.requestedQuantity().units()));
    body.put(
        "limitPriceRaw",
        command.limitPrice().isPresent() ? Long.valueOf(command.limitPrice().get().raw()) : null);
    body.put(
        "triggerPriceRaw",
        command.triggerPrice().isPresent()
            ? Long.valueOf(command.triggerPrice().get().raw())
            : null);
    body.put(
        "protectionBps",
        command.protectionBps().isPresent()
            ? Long.valueOf(command.protectionBps().get().minorUnits())
            : null);
    body.put("timeInForce", command.timeInForce().name());
    body.put("fillPolicy", command.fillPolicy().name());
    body.put("idempotencyKey", command.idempotencyKey());
    body.put("createdMoment", Long.valueOf(command.createdMoment()));
    body.put("globalSequenceNo", Long.valueOf(command.globalSequenceNo()));
    body.put("marginLeverageHalfUnits", Integer.valueOf(command.marginLeverage().halfUnits()));
    if (command.advancedSpec().isPresent()) {
      body.put("advancedSpec", advancedSpec(command.advancedSpec().get()));
    }
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", command.generationId().value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.put("command", body);
    return JsonWrite.write(request);
  }

  private static Map<String, Object> advancedSpec(
      org.sectorbourse.contracts.order.AdvancedOrderSpecV1 spec) {
    Map<String, Object> value = new LinkedHashMap<String, Object>();
    if (spec.kind() != null) {
      value.put("kind", spec.kind().name());
    }
    if (spec.expiresAtMoment() != null) {
      value.put("expiresAtMoment", spec.expiresAtMoment());
    }
    if (spec.ocoGroupId() != null) {
      value.put("ocoGroupId", spec.ocoGroupId());
    }
    if (spec.trailing() != null) {
      Map<String, Object> trailing = new LinkedHashMap<String, Object>();
      trailing.put("activationPriceRaw", Long.valueOf(spec.trailing().activationPrice().raw()));
      trailing.put(
          "trailingDistanceBps", Long.valueOf(spec.trailing().trailingDistanceBps().minorUnits()));
      trailing.put("minimumStepBps", Long.valueOf(spec.trailing().minimumStepBps().minorUnits()));
      value.put("trailing", trailing);
    }
    return value;
  }

  private static String cancellationRequest(OrderCancelCommandV1 command, long expectedSequence) {
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("accountId", command.accountId());
    body.put("orderId", command.orderId());
    body.put("expectedVersion", Long.valueOf(command.expectedVersion()));
    body.put("targetStatus", command.targetStatus().name());
    body.put("reasonCode", command.reasonCode().name());
    body.put("tick", Long.valueOf(command.tick()));
    body.put("idempotencyKey", command.idempotencyKey());
    body.put("globalSequenceNo", Long.valueOf(command.globalSequenceNo()));
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("expectedGeneration", command.generationId().value());
    request.put("expectedSequence", Long.valueOf(expectedSequence));
    request.put("command", body);
    return JsonWrite.write(request);
  }

  private Map<String, Object> commodityFenceRequest(
      CommodityMarketReferenceV1 market, String accountId) {
    requireOwnerThread();
    requireOpen();
    CommodityMarketReferenceV1 reference = Objects.requireNonNull(market, "market");
    if (!observation.equals(reference.observation())) {
      throw stateFenceFailure("commodity market reference is stale");
    }
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("schemaVersion", Integer.valueOf(COMMODITY_ABI_SCHEMA_VERSION));
    request.put("expectedGeneration", observation.generation.value());
    request.put("expectedSequence", Long.valueOf(observation.sequence));
    request.put("expectedDayId", Long.valueOf(observation.dayId));
    request.put("expectedTick", Long.valueOf(observation.tick));
    request.put("expectedCatalogStateHash", reference.catalogStateHash());
    request.put("expectedQuoteStateHash", reference.quoteStateHash());
    if (accountId != null) {
      request.put("accountId", accountId);
    }
    return request;
  }

  private static Map<String, Object> commodityKey(String sourceModId, String commodityId) {
    Map<String, Object> key = new LinkedHashMap<String, Object>();
    key.put("sourceModId", requireText(sourceModId, "sourceModId"));
    key.put("commodityId", requireText(commodityId, "commodityId"));
    return key;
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

  /** ABI114-116 共享的 host 协议信封状态。 */
  private enum HostStatusV1 {
    BOOTSTRAPPED,
    COMMITTED_HOST_VIEW,
    COMPANY_DAY_RESULT,
    ERROR
  }

  /** 只由严格协议解析器构造的不可变 host wire envelope。 */
  private static final class HostEnvelopeV1 {
    private final HostStatusV1 status;
    private final String diagnosticCode;
    private final String diagnostic;
    private final Long handleId;
    private final ObservationV1 observation;
    private final Map<String, Object> result;
    private final LiveRuntimeErrorContractV1 errorContract;

    private HostEnvelopeV1(
        HostStatusV1 status,
        String diagnosticCode,
        String diagnostic,
        Long handleId,
        ObservationV1 observation,
        Map<String, Object> result,
        LiveRuntimeErrorContractV1 errorContract) {
      this.status = Objects.requireNonNull(status, "status");
      this.diagnosticCode = diagnosticCode;
      this.diagnostic = diagnostic;
      this.handleId = handleId;
      this.observation = observation;
      this.result = result;
      this.errorContract = errorContract;
    }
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

  /** 生产环境与确定性契约测试共用的传输接口。 */
  interface Transport {
    String initialize(String requestJson);

    String restore(String requestJson);

    /** ABI114 宿主 bootstrap；生产 native 传输直接透传，测试替身可覆盖。 */
    default String bootstrapHostRuntime(String requestJson) {
      if (this instanceof LiveRuntimeNativeTransportV1) {
        return SectorBourseNativeBridge.bootstrapHostRuntimeBuffered(requestJson);
      }
      throw new UnsupportedOperationException("host runtime bootstrap transport is not configured");
    }

    /** ABI115 同一 observation 的 committed 宿主视图读取。 */
    default String readCommittedHostView(long handleId, String requestJson) {
      if (this instanceof LiveRuntimeNativeTransportV1) {
        return SectorBourseNativeBridge.readCommittedHostViewLiveCashStock(handleId, requestJson);
      }
      throw new UnsupportedOperationException("committed host view transport is not configured");
    }

    /** ABI116 原子公司日观察。 */
    default String observeCompanyDay(long handleId, String requestJson) {
      if (this instanceof LiveRuntimeNativeTransportV1) {
        return SectorBourseNativeBridge.observeCompanyDayLiveCashStock(handleId, requestJson);
      }
      throw new UnsupportedOperationException("company day transport is not configured");
    }

    /** ABI117 单一市场会话原子推进。 */
    default String advanceMarketSession(long handleId, String requestJson) {
      if (this instanceof LiveRuntimeNativeTransportV1) {
        return SectorBourseNativeBridge.advanceMarketSessionLiveCashStock(handleId, requestJson);
      }
      throw new UnsupportedOperationException("market session advance transport is not configured");
    }

    /** ABI118 committed 终止工作流原子写命令。 */
    default String terminationCommand(long handleId, String requestJson) {
      if (this instanceof LiveRuntimeNativeTransportV1) {
        return SectorBourseNativeBridge.terminationCommandLiveCashStock(handleId, requestJson);
      }
      throw new UnsupportedOperationException("termination command transport is not configured");
    }

    /** ABI119 committed 终止状态摘要、快照和按身份查询。 */
    default String readTerminationState(long handleId, String requestJson) {
      if (this instanceof LiveRuntimeNativeTransportV1) {
        return SectorBourseNativeBridge.readTerminationStateLiveCashStock(handleId, requestJson);
      }
      throw new UnsupportedOperationException("termination state transport is not configured");
    }

    /** ABI122 同一 observation 的闭合宿主快照读取。 */
    default String readHostRuntimeSnapshot(long handleId, String requestJson) {
      if (this instanceof LiveRuntimeNativeTransportV1) {
        return SectorBourseNativeBridge.readHostRuntimeSnapshotLiveCashStock(handleId, requestJson);
      }
      throw new UnsupportedOperationException("host runtime snapshot transport is not configured");
    }

    /** ABI123 单命令 NPC 终止执行。 */
    default String executeNpcTermination(long handleId, String requestJson) {
      if (this instanceof LiveRuntimeNativeTransportV1) {
        return SectorBourseNativeBridge.executeNpcTerminationLiveCashStock(handleId, requestJson);
      }
      throw new UnsupportedOperationException("NPC termination transport is not configured");
    }

    /** ABI124 Rust 价格历史分页读取。 */
    default String readHostRuntimePriceHistory(long handleId, String requestJson) {
      if (this instanceof LiveRuntimeNativeTransportV1) {
        return SectorBourseNativeBridge.readHostRuntimePriceHistoryLiveCashStock(
            handleId, requestJson);
      }
      throw new UnsupportedOperationException(
          "host runtime price history transport is not configured");
    }

    /** ABI120 committed 单 key 不透明快照导出。 */
    default String exportCommittedSnapshot(long handleId) {
      if (this instanceof LiveRuntimeNativeTransportV1) {
        return SectorBourseNativeBridge.exportCommittedSnapshotLiveCashStock(handleId);
      }
      throw new UnsupportedOperationException(
          "committed snapshot export transport is not configured");
    }

    /** ABI121 以 handle 0 恢复单个 SXB1 文本。 */
    default String restoreCommittedSnapshot(long handleId, String singleKeySnapshot) {
      if (this instanceof LiveRuntimeNativeTransportV1) {
        if (handleId != 0L) {
          throw new IllegalArgumentException("ABI121 restore requires handleId 0");
        }
        return SectorBourseNativeBridge.restoreCommittedSnapshotLiveCashStock(singleKeySnapshot);
      }
      throw new UnsupportedOperationException(
          "committed snapshot restore transport is not configured");
    }

    String preview(long handleId, String requestJson);

    String submit(long handleId, String requestJson);

    /** 预览一笔保证金多头订单。测试 fake 可保留默认拒绝实现。 */
    default String previewMarginLong(long handleId, String requestJson) {
      throw new UnsupportedOperationException("margin-long preview transport is not configured");
    }

    /** 提交一笔保证金多头订单。测试 fake 可保留默认拒绝实现。 */
    default String submitMarginLong(long handleId, String requestJson) {
      throw new UnsupportedOperationException("margin-long submit transport is not configured");
    }

    /** 预览一笔空头开仓；测试 fake 可保留默认拒绝实现。 */
    default String previewOpenShort(long handleId, String requestJson) {
      throw new UnsupportedOperationException("short-preview transport is not configured");
    }

    /** 提交一笔股票空头开仓委托；测试 fake 可保留默认拒绝实现。 */
    default String submitOpenShort(long handleId, String requestJson) {
      throw new UnsupportedOperationException("short-submit transport is not configured");
    }

    /** 预览一笔股票空头买入回补；测试 fake 可保留默认拒绝实现。 */
    default String previewCloseShort(long handleId, String requestJson) {
      throw new UnsupportedOperationException("short-cover preview transport is not configured");
    }

    /** 提交一笔股票空头买入回补；测试 fake 可保留默认拒绝实现。 */
    default String submitCloseShort(long handleId, String requestJson) {
      throw new UnsupportedOperationException("short-cover submit transport is not configured");
    }

    /** 召回借券合同；测试 fake 可保留默认拒绝实现。 */
    default String recallBorrow(long handleId, String requestJson) {
      throw new UnsupportedOperationException("borrow recall transport is not configured");
    }

    /** 执行强制买券；测试 fake 可保留默认拒绝实现。 */
    default String executeBuyIn(long handleId, String requestJson) {
      throw new UnsupportedOperationException("buy-in transport is not configured");
    }

    /** 计提借券费；测试 fake 可保留默认拒绝实现。 */
    default String accrueBorrowFee(long handleId, String requestJson) {
      throw new UnsupportedOperationException("borrow-fee transport is not configured");
    }

    /** 偿还债务；测试 fake 可保留默认拒绝实现。 */
    default String repayDebt(long handleId, String requestJson) {
      throw new UnsupportedOperationException("debt-repayment transport is not configured");
    }

    /** 安装产品目录；测试 fake 可保留默认拒绝实现。 */
    default String installProductCatalog(long handleId, String requestJson) {
      throw new UnsupportedOperationException(
          "product catalog install transport is not configured");
    }

    /** 读取产品目录；测试 fake 可保留默认拒绝实现。 */
    default String readProductCatalog(long handleId, String requestJson) {
      throw new UnsupportedOperationException("product catalog read transport is not configured");
    }

    /** 应用产品目录观测；测试 fake 可保留默认拒绝实现。 */
    default String observeProductCatalog(long handleId, String requestJson) {
      throw new UnsupportedOperationException(
          "product catalog observation transport is not configured");
    }

    /** 替换产品目录指数定义；测试传输可覆盖。 */
    default String replaceProductIndices(long handleId, String requestJson) {
      throw new UnsupportedOperationException(
          "product index replacement transport is not configured");
    }

    /** 读取当前商品主力合约；测试传输可覆盖。 */
    default String readCurrentCommodityContracts(long handleId, String requestJson) {
      throw new UnsupportedOperationException(
          "current commodity contract transport is not configured");
    }

    /** 应用商品公开报价观测；测试传输可覆盖。 */
    default String observeProductQuotes(long handleId, String requestJson) {
      throw new UnsupportedOperationException(
          "product quote observation transport is not configured");
    }

    /** 读取商品报价和日线；测试传输可覆盖。 */
    default String readProductQuotes(long handleId, String requestJson) {
      throw new UnsupportedOperationException("product quote read transport is not configured");
    }

    /** 安装商品报价快照；测试传输可覆盖。 */
    default String installProductQuotes(long handleId, String requestJson) {
      throw new UnsupportedOperationException(
          "product quote snapshot install transport is not configured");
    }

    /** 读取商品报价快照；测试传输可覆盖。 */
    default String readProductQuoteSnapshot(long handleId, String requestJson) {
      throw new UnsupportedOperationException(
          "product quote snapshot read transport is not configured");
    }

    /** 读取产品目录指数水平；测试传输可覆盖。 */
    default String readProductIndexLevels(long handleId, String requestJson) {
      throw new UnsupportedOperationException("product index level transport is not configured");
    }

    /** 执行基金领域命令；测试传输可覆盖。 */
    default String fundCommand(long handleId, String requestJson) {
      throw new UnsupportedOperationException("fund command transport is not configured");
    }

    /** 读取基金 canonical 快照；测试传输可覆盖。 */
    default String readFundSnapshot(long handleId, String requestJson) {
      throw new UnsupportedOperationException("fund snapshot transport is not configured");
    }

    /** 读取基金视图；测试传输可覆盖。 */
    default String readFundView(long handleId, String requestJson) {
      throw new UnsupportedOperationException("fund view transport is not configured");
    }

    /** 执行分红领域命令；测试传输可覆盖。 */
    default String dividendCommand(long handleId, String requestJson) {
      throw new UnsupportedOperationException("dividend command transport is not configured");
    }

    /** 读取分红 canonical 快照；测试传输可覆盖。 */
    default String readDividendSnapshot(long handleId, String requestJson) {
      throw new UnsupportedOperationException("dividend snapshot transport is not configured");
    }

    /** 读取分红视图；测试传输可覆盖。 */
    default String readDividendView(long handleId, String requestJson) {
      throw new UnsupportedOperationException("dividend view transport is not configured");
    }

    /** 执行公司生命周期命令；测试传输可覆盖。 */
    default String companyLifecycleCommand(long handleId, String requestJson) {
      throw new UnsupportedOperationException(
          "company lifecycle command transport is not configured");
    }

    /** 读取公司生命周期快照；测试传输可覆盖。 */
    default String readCompanyLifecycleSnapshot(long handleId, String requestJson) {
      throw new UnsupportedOperationException(
          "company lifecycle snapshot transport is not configured");
    }

    /** 预览商品现金订单；测试传输可覆盖。 */
    default String previewCommodityOrder(long handleId, String requestJson) {
      throw new UnsupportedOperationException("commodity preview transport is not configured");
    }

    /** 提交商品现金开仓；测试传输可覆盖。 */
    default String openCommodityPosition(long handleId, String requestJson) {
      throw new UnsupportedOperationException("commodity open transport is not configured");
    }

    /** 提交商品现金 FIFO 平仓；测试传输可覆盖。 */
    default String closeCommodityPosition(long handleId, String requestJson) {
      throw new UnsupportedOperationException("commodity close transport is not configured");
    }

    /** 标记商品合约；测试传输可覆盖。 */
    default String markCommodityContracts(long handleId, String requestJson) {
      throw new UnsupportedOperationException("commodity mark transport is not configured");
    }

    /** 结算到期商品合约；测试传输可覆盖。 */
    default String settleCommodityExpiry(long handleId, String requestJson) {
      throw new UnsupportedOperationException("commodity expiry transport is not configured");
    }

    /** 读取商品 book；测试传输可覆盖。 */
    default String readCommodityBook(long handleId, String requestJson) {
      throw new UnsupportedOperationException("commodity book transport is not configured");
    }

    /** 读取官方收盘认证历史；测试传输可覆盖。 */
    default String readOfficialCloseHistory(long handleId, String requestJson) {
      throw new UnsupportedOperationException("official close history transport is not configured");
    }

    /** 读取轻量 day-consumed 投影；测试传输可覆盖。 */
    default String readDayConsumed(long handleId, String requestJson) {
      throw new UnsupportedOperationException("day-consumed transport is not configured");
    }

    /** 查询账户级已提交交易；测试传输可覆盖。 */
    default String hasCommittedTransaction(long handleId, String requestJson) {
      throw new UnsupportedOperationException("transaction status transport is not configured");
    }

    String cancel(long handleId, String requestJson);

    /** 提交一笔 canonical ledger transaction。测试 fake 可保留默认拒绝实现。 */
    default String commitLedger(long handleId, String requestJson) {
      throw new UnsupportedOperationException("ledger commit transport is not configured");
    }

    /** 执行一次钱包 short-transaction 阶段；生产 native 传输直接透传。 */
    default String walletShortTransaction(long handleId, String requestJson) {
      if (this instanceof LiveRuntimeNativeTransportV1) {
        return SectorBourseNativeBridge.walletShortTransactionLiveCashStock(handleId, requestJson);
      }
      throw new UnsupportedOperationException(
          "wallet short transaction transport is not configured");
    }

    /** 执行一次 fenced 终止结算。测试 fake 可保留默认拒绝实现。 */
    default String settleTermination(long handleId, String requestJson) {
      throw new UnsupportedOperationException("termination settlement transport is not configured");
    }

    /** 按身份读取持久化终止回执。测试 fake 可保留默认拒绝实现。 */
    default String readTerminationReceipt(long handleId, String requestJson) {
      throw new UnsupportedOperationException("termination receipt transport is not configured");
    }

    /** 为账户预留影子保证金容量。测试 fake 可保留默认拒绝实现。 */
    default String reserveMarginCapacity(long handleId, String requestJson) {
      throw new UnsupportedOperationException("margin reserve transport is not configured");
    }

    /** 结算影子保证金容量预占。测试 fake 可保留默认拒绝实现。 */
    default String settleMarginCapacity(long handleId, String requestJson) {
      throw new UnsupportedOperationException("margin settle transport is not configured");
    }

    String readView(long handleId, String requestJson);

    String readRisk(long handleId, String requestJson);

    /** 读取 Rust 计算的公司财务与估值投影；测试 fake 可保留默认拒绝实现。 */
    default String readCompanyValuation(long handleId, String requestJson) {
      throw new UnsupportedOperationException("company valuation transport is not configured");
    }

    /** 读取股票借券池和合同视图。测试 fake 可保留默认拒绝实现。 */
    default String readBorrowPools(long handleId, String requestJson) {
      throw new UnsupportedOperationException("borrow-pool transport is not configured");
    }

    String accountSnapshot(long handleId, String requestJson);

    String orderSnapshot(long handleId, String requestJson);

    String snapshot(long handleId);

    String close(long handleId);
  }

  /** 一个已完整校验的不可变 observation。 */
  public static final class ObservationV1 {
    private final long sequence;
    private final GenerationId generation;
    private final long dayId;
    private final long tick;
    private final long ledgerTick;
    private final String stateHash;

    private ObservationV1(
        long sequence,
        GenerationId generation,
        long dayId,
        long tick,
        long ledgerTick,
        String stateHash) {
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

    private Map<String, Object> toJsonMap() {
      Map<String, Object> result = new LinkedHashMap<String, Object>();
      for (Map.Entry<String, Map<String, Long>> instrument : positions.entrySet()) {
        result.put(instrument.getKey(), new LinkedHashMap<String, Object>(instrument.getValue()));
      }
      return result;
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
    private final String runtimeJson;
    private final String runtimeStateHash;
    private final OptionalLong serviceDay;
    private final long runtimeSchemaVersion;

    private DividendSnapshotViewV1(
        ObservationV1 observation,
        String runtimeJson,
        String runtimeStateHash,
        Long serviceDay,
        long runtimeSchemaVersion) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.runtimeJson =
          requireBoundedCanonicalJson(
              runtimeJson,
              "dividend runtime",
              SectorBourseNativeBridge.MAX_DIVIDEND_RUNTIME_JSON_UTF8_BYTES);
      this.runtimeStateHash = requireSha256Text(runtimeStateHash, "runtimeStateHash");
      this.serviceDay =
          serviceDay == null ? OptionalLong.empty() : OptionalLong.of(serviceDay.longValue());
      if (runtimeSchemaVersion != 2L) {
        throw new IllegalArgumentException("dividend runtime schema is unsupported");
      }
      this.runtimeSchemaVersion = runtimeSchemaVersion;
    }

    public ObservationV1 observation() {
      return observation;
    }

    public String runtimeJson() {
      return runtimeJson;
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
    private final String resultJson;

    private FundCommandResultV1(
        MutationStatusV1 status,
        ObservationV1 observation,
        String bookStateHash,
        String runtimeStateHash,
        long runtimeSchemaVersion,
        long serviceTick,
        long serviceDay,
        String resultJson) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.bookStateHash = requireSha256Text(bookStateHash, "bookStateHash");
      this.runtimeStateHash = runtimeStateHash;
      this.runtimeSchemaVersion = runtimeSchemaVersion;
      this.serviceTick = serviceTick;
      this.serviceDay = serviceDay;
      this.resultJson =
          requireBoundedCanonicalJson(
              resultJson, "fund result", SectorBourseNativeBridge.MAX_FUND_RUNTIME_JSON_UTF8_BYTES);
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

    /** 返回 canonical 原始结果对象。 */
    public String resultJson() {
      return resultJson;
    }
  }

  /** canonical 基金 runtime 快照。 */
  public static final class FundSnapshotViewV1 {
    private final ObservationV1 observation;
    private final String runtimeJson;
    private final String runtimeStateHash;
    private final String bookStateHash;
    private final long runtimeSchemaVersion;
    private final long serviceTick;
    private final long serviceDay;

    private FundSnapshotViewV1(
        ObservationV1 observation,
        String runtimeJson,
        String runtimeStateHash,
        String bookStateHash,
        long runtimeSchemaVersion,
        long serviceTick,
        long serviceDay) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.runtimeJson =
          requireBoundedCanonicalJson(
              runtimeJson,
              "runtimeJson",
              SectorBourseNativeBridge.MAX_FUND_RUNTIME_JSON_UTF8_BYTES);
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

    /** 返回 canonical 基金 runtime JSON。 */
    public String runtimeJson() {
      return runtimeJson;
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
    private final String viewJson;

    private FundViewV1(
        ObservationV1 observation,
        String bookStateHash,
        String runtimeStateHash,
        long runtimeSchemaVersion,
        long serviceTick,
        long serviceDay,
        String viewJson) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.bookStateHash = requireSha256Text(bookStateHash, "bookStateHash");
      this.runtimeStateHash = runtimeStateHash;
      this.runtimeSchemaVersion = runtimeSchemaVersion;
      this.serviceTick = serviceTick;
      this.serviceDay = serviceDay;
      this.viewJson =
          requireBoundedCanonicalJson(
              viewJson, "fund view", SectorBourseNativeBridge.MAX_FUND_RUNTIME_JSON_UTF8_BYTES);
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

    /** 返回 canonical 基金视图 JSON。 */
    public String viewJson() {
      return viewJson;
    }
  }

  /** 商品报价安装或观测结果。 */
  public static final class ProductQuoteMutationResultV1 {
    private final MutationStatusV1 status;
    private final ObservationV1 observation;
    private final String quoteJson;
    private final String quoteStateHash;
    private final int changedCount;
    private final int matchedCount;
    private final List<CommodityQuoteViewV1> quotes;

    private ProductQuoteMutationResultV1(
        MutationStatusV1 status,
        ObservationV1 observation,
        String quoteJson,
        String quoteStateHash,
        int changedCount,
        int matchedCount,
        List<CommodityQuoteViewV1> quotes) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.quoteJson =
          requireText(
              requireBoundedCanonicalJson(
                  quoteJson,
                  "quoteJson",
                  SectorBourseNativeBridge.MAX_PRODUCT_QUOTE_JSON_UTF8_BYTES),
              "quoteJson");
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

    /** 返回 canonical 商品报价快照 JSON。 */
    public String quoteJson() {
      return quoteJson;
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
    private final String quoteJson;
    private final String quoteStateHash;

    private ProductQuoteSnapshotViewV1(
        ObservationV1 observation, String quoteJson, String quoteStateHash) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.quoteJson =
          requireBoundedCanonicalJson(
              quoteJson, "quoteJson", SectorBourseNativeBridge.MAX_PRODUCT_QUOTE_JSON_UTF8_BYTES);
      this.quoteStateHash = requireSha256Text(quoteStateHash, "quoteStateHash");
    }

    /** 返回读取时绑定的权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 canonical 报价快照 JSON。 */
    public String quoteJson() {
      return quoteJson;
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
      if (throughGameDay < 0L
          || targetWindowDays < 1
          || targetWindowDays > MAX_OFFICIAL_CLOSE_WINDOW_DAYS) {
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
    private final String catalogJson;
    private final String catalogStateHash;

    private ProductCatalogMutationResultV1(
        MutationStatusV1 status,
        ObservationV1 observation,
        String catalogJson,
        String catalogStateHash) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.catalogJson = requireText(catalogJson, "catalogJson");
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

    /** 返回原生确认的 canonical 产品目录 JSON。 */
    public String catalogJson() {
      return catalogJson;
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
    private final String catalogJson;
    private final String catalogStateHash;

    private ProductCatalogViewV1(
        ObservationV1 observation, String catalogJson, String catalogStateHash) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.catalogJson = requireText(catalogJson, "catalogJson");
      this.catalogStateHash = requireSha256Text(catalogStateHash, "catalogStateHash");
    }

    /** 返回读取时绑定的权威 handle observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 canonical 产品目录 JSON。 */
    public String catalogJson() {
      return catalogJson;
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
  public enum TerminationCommandStatusV1 {
    APPLIED,
    REPLAYED,
    DEFERRED,
    REJECTED
  }

  /** ABI118 支持的终止工作流动作。 */
  public enum TerminationActionV1 {
    RECORD_EVENT,
    EVALUATE_PRICE,
    ISSUE_PLAN,
    REGISTER_QUOTE,
    SETTLE
  }

  /** 终止种类 wire 枚举。 */
  public enum TerminationKindV1 {
    STOCK_DELIST
  }

  /** 终止参考价取值类型。 */
  public enum TerminationValueKindV1 {
    OFFICIAL_CLOSE
  }

  /** 终止参考价中位数规则。 */
  public enum TerminationMedianRuleV1 {
    LOWER_CENTER,
    AVERAGE_CENTER
  }

  /** 终止价格样本认证状态。 */
  public enum TerminationPriceSampleStatusV1 {
    CERTIFIED
  }

  /** 终止价格记录状态。 */
  public enum TerminationPriceStatusV1 {
    CERTIFIED,
    DEFERRED
  }

  /** 终止价格评估原因码。 */
  public enum TerminationPriceReasonCodeV1 {
    CERTIFIED,
    INVALID_REQUEST,
    HISTORY_UNAVAILABLE,
    HISTORY_PARTIAL,
    HISTORY_GAPPED,
    HISTORY_STALE,
    SAMPLE_INSUFFICIENT,
    SAMPLE_STALE,
    CONFLICT,
    HASH_MISMATCH
  }

  /** 已认证终止价格的参考窗口分类。 */
  public enum TerminationReferenceBasisV1 {
    OBSERVED_WINDOW,
    POST_CUTOFF_DEFERRED_MEDIAN
  }

  /** 终止价格评估结果类别。 */
  public enum TerminationPriceRecordOutcomeV1 {
    CREATED,
    EXISTING,
    DEFERRED,
    REJECTED
  }

  /** 终止执行计划签发结果类别。 */
  public enum TerminationExecutionPlanOutcomeV1 {
    CREATED,
    EXISTING,
    REJECTED
  }

  /** 终止结算模式。 */
  public enum TerminationSettlementModeV1 {
    CASH_ONLY
  }

  /** 终止流动性报价状态。 */
  public enum TerminationLiquidityQuoteStatusV1 {
    CERTIFIED,
    DEFERRED,
    STALE
  }

  /** 终止报价注册结果类别。 */
  public enum TerminationQuoteRegistrationOutcomeV1 {
    CREATED,
    EXISTING
  }

  /** 终止执行队列状态。 */
  public enum TerminationQueueStatusV1 {
    QUEUED,
    PARTIALLY_SETTLED,
    SETTLED,
    DEFERRED,
    FENCED
  }

  /** 终止执行批次状态。 */
  public enum TerminationExecutionBatchStatusV1 {
    COMMITTED
  }

  /** 终止结算结果状态。 */
  public enum TerminationSettlementStatusV1 {
    APPLIED,
    REPLAYED,
    DEFERRED,
    REJECTED,
    CONFLICT,
    RECOVERY_REQUIRED
  }

  /** 终止结算稳定原因码。 */
  public enum TerminationSettlementReasonCodeV1 {
    INVALID_COMMAND,
    STALE_GENERATION,
    COMPANY_UNAVAILABLE,
    ILLEGAL_LIFECYCLE,
    COMPANY_STATE_MISMATCH,
    TERMINATION_EVENT_UNAVAILABLE,
    TERMINATION_EVENT_MISMATCH,
    PLAN_UNAVAILABLE,
    PLAN_NOT_ISSUED,
    PRICE_RECORD_MISMATCH,
    STALE_MARKET_CLOCK,
    TERMINATION_QUOTE_MISMATCH,
    STALE_TERMINATION_QUOTE,
    SETTLEMENT_DAY_MISMATCH,
    ACTIVE_ORDERS,
    NO_POSITION,
    POSITION_EVIDENCE_MISMATCH,
    CASH_EVIDENCE_MISMATCH,
    QUEUE_MISMATCH,
    NO_LIQUIDITY,
    OVERFLOW,
    IDEMPOTENCY_CONFLICT,
    LEDGER_REJECTED,
    RECOVERY_REQUIRED
  }

  /** 终止事件写入结果类别。 */
  public enum TerminationRecordEventOutcomeV1 {
    CREATED,
    EXISTING
  }

  /** 终止域 committed 状态摘要的可用性。 */
  public enum TerminationStateDomainStatusV1 {
    AVAILABLE,
    EMPTY
  }

  /** 一条 ABI118 写命令的不可变强类型结果。 */
  public static final class TerminationCommandResultV1 {
    private final ObservationV1 observation;
    private final TerminationCommandStatusV1 status;
    private final TerminationActionV1 action;
    private final TerminationCommandPayloadV1 payload;
    private final String resultJson;

    private TerminationCommandResultV1(
        ObservationV1 observation,
        TerminationCommandStatusV1 status,
        TerminationActionV1 action,
        TerminationCommandPayloadV1 payload,
        String resultJson) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.status = Objects.requireNonNull(status, "status");
      this.action = Objects.requireNonNull(action, "action");
      this.payload = Objects.requireNonNull(payload, "payload");
      this.resultJson = requireText(resultJson, "resultJson");
      if (payload.action() != action) {
        throw new IllegalArgumentException(
            "termination payload action differs from envelope action");
      }
    }

    public ObservationV1 observation() {
      return observation;
    }

    public TerminationCommandStatusV1 status() {
      return status;
    }

    public TerminationActionV1 action() {
      return action;
    }

    public TerminationCommandPayloadV1 payload() {
      return payload;
    }

    /** 返回协议结果对象的规范 JSON 文本。 */
    public String resultJson() {
      return resultJson;
    }

    public boolean applied() {
      return status == TerminationCommandStatusV1.APPLIED;
    }

    public boolean replayed() {
      return status == TerminationCommandStatusV1.REPLAYED;
    }

    public boolean deferred() {
      return status == TerminationCommandStatusV1.DEFERRED;
    }

    public boolean rejected() {
      return status == TerminationCommandStatusV1.REJECTED;
    }
  }

  /** ABI118 写动作结果载荷的共同接口。 */
  public interface TerminationCommandPayloadV1 {
    TerminationActionV1 action();
  }

  /** RECORD_EVENT 的不可变强类型结果。 */
  public static final class TerminationRecordEventResultV1 implements TerminationCommandPayloadV1 {
    private final TerminationRecordEventOutcomeV1 outcome;
    private final TerminationEventWireV1 event;
    private final String terminationEventsStateHash;
    private final String terminationStoreStateHash;

    private TerminationRecordEventResultV1(
        TerminationRecordEventOutcomeV1 outcome,
        TerminationEventWireV1 event,
        String terminationEventsStateHash,
        String terminationStoreStateHash) {
      this.outcome = Objects.requireNonNull(outcome, "outcome");
      this.event = Objects.requireNonNull(event, "event");
      this.terminationEventsStateHash =
          requireSha256Text(terminationEventsStateHash, "terminationEventsStateHash");
      this.terminationStoreStateHash =
          terminationStoreStateHash == null
              ? null
              : requireSha256Text(terminationStoreStateHash, "terminationStoreStateHash");
    }

    @Override
    public TerminationActionV1 action() {
      return TerminationActionV1.RECORD_EVENT;
    }

    public TerminationRecordEventOutcomeV1 outcome() {
      return outcome;
    }

    public TerminationEventWireV1 event() {
      return event;
    }

    public String terminationEventsStateHash() {
      return terminationEventsStateHash;
    }

    public Optional<String> terminationStoreStateHash() {
      return Optional.ofNullable(terminationStoreStateHash);
    }
  }

  /** EVALUATE_PRICE 的不可变强类型结果。 */
  public static final class TerminationEvaluatePriceResultV1
      implements TerminationCommandPayloadV1 {
    private final TerminationPriceRecordOutcomeV1 outcome;
    private final TerminationPriceReasonCodeV1 reasonCode;
    private final String recordId;
    private final String recordHash;
    private final Long recordVersion;
    private final TerminationPriceStatusV1 recordStatus;
    private final String exactCandidateKey;
    private final TerminationPriceRecordWireV1 priceRecord;
    private final String terminationStoreStateHash;

    private TerminationEvaluatePriceResultV1(
        TerminationPriceRecordOutcomeV1 outcome,
        TerminationPriceReasonCodeV1 reasonCode,
        String recordId,
        String recordHash,
        Long recordVersion,
        TerminationPriceStatusV1 recordStatus,
        String exactCandidateKey,
        TerminationPriceRecordWireV1 priceRecord,
        String terminationStoreStateHash) {
      this.outcome = Objects.requireNonNull(outcome, "outcome");
      this.reasonCode = reasonCode;
      this.recordId = recordId;
      this.recordHash = recordHash;
      this.recordVersion = recordVersion;
      this.recordStatus = recordStatus;
      this.exactCandidateKey = exactCandidateKey;
      this.priceRecord = priceRecord;
      this.terminationStoreStateHash =
          requireSha256Text(terminationStoreStateHash, "terminationStoreStateHash");
    }

    @Override
    public TerminationActionV1 action() {
      return TerminationActionV1.EVALUATE_PRICE;
    }

    public TerminationPriceRecordOutcomeV1 outcome() {
      return outcome;
    }

    public Optional<TerminationPriceReasonCodeV1> reasonCode() {
      return Optional.ofNullable(reasonCode);
    }

    public Optional<String> recordId() {
      return Optional.ofNullable(recordId);
    }

    public Optional<String> recordHash() {
      return Optional.ofNullable(recordHash);
    }

    public OptionalLong recordVersion() {
      return recordVersion == null
          ? OptionalLong.empty()
          : OptionalLong.of(recordVersion.longValue());
    }

    public Optional<TerminationPriceStatusV1> recordStatus() {
      return Optional.ofNullable(recordStatus);
    }

    public Optional<String> exactCandidateKey() {
      return Optional.ofNullable(exactCandidateKey);
    }

    public Optional<TerminationPriceRecordWireV1> priceRecord() {
      return Optional.ofNullable(priceRecord);
    }

    public Optional<String> priceRecordJson() {
      return priceRecord == null ? Optional.<String>empty() : Optional.of(priceRecord.json());
    }

    public String terminationStoreStateHash() {
      return terminationStoreStateHash;
    }
  }

  /** ISSUE_PLAN 的不可变强类型结果。 */
  public static final class TerminationIssuePlanResultV1 implements TerminationCommandPayloadV1 {
    private final TerminationExecutionPlanOutcomeV1 outcome;
    private final String planId;
    private final String planHash;
    private final TerminationExecutionPlanWireV1 plan;
    private final TerminationPriceRecordWireV1 priceRecord;
    private final String terminationStoreStateHash;

    private TerminationIssuePlanResultV1(
        TerminationExecutionPlanOutcomeV1 outcome,
        String planId,
        String planHash,
        TerminationExecutionPlanWireV1 plan,
        TerminationPriceRecordWireV1 priceRecord,
        String terminationStoreStateHash) {
      this.outcome = Objects.requireNonNull(outcome, "outcome");
      this.planId = planId;
      this.planHash = planHash;
      this.plan = plan;
      this.priceRecord = priceRecord;
      this.terminationStoreStateHash =
          requireSha256Text(terminationStoreStateHash, "terminationStoreStateHash");
    }

    @Override
    public TerminationActionV1 action() {
      return TerminationActionV1.ISSUE_PLAN;
    }

    public TerminationExecutionPlanOutcomeV1 outcome() {
      return outcome;
    }

    public Optional<String> planId() {
      return Optional.ofNullable(planId);
    }

    public Optional<String> planHash() {
      return Optional.ofNullable(planHash);
    }

    public Optional<TerminationExecutionPlanWireV1> plan() {
      return Optional.ofNullable(plan);
    }

    public Optional<TerminationPriceRecordWireV1> priceRecord() {
      return Optional.ofNullable(priceRecord);
    }

    public Optional<String> planJson() {
      return plan == null ? Optional.<String>empty() : Optional.of(plan.json());
    }

    public Optional<String> priceRecordJson() {
      return priceRecord == null ? Optional.<String>empty() : Optional.of(priceRecord.json());
    }

    public String terminationStoreStateHash() {
      return terminationStoreStateHash;
    }
  }

  /** REGISTER_QUOTE 的不可变强类型结果。 */
  public static final class TerminationRegisterQuoteResultV1
      implements TerminationCommandPayloadV1 {
    private final TerminationQuoteRegistrationOutcomeV1 outcome;
    private final String quoteId;
    private final String quoteHash;
    private final String planId;
    private final TerminationLiquidityQuoteWireV1 quote;
    private final String terminationStoreStateHash;

    private TerminationRegisterQuoteResultV1(
        TerminationQuoteRegistrationOutcomeV1 outcome,
        String quoteId,
        String quoteHash,
        String planId,
        TerminationLiquidityQuoteWireV1 quote,
        String terminationStoreStateHash) {
      this.outcome = Objects.requireNonNull(outcome, "outcome");
      this.quoteId = requireText(quoteId, "quoteId");
      this.quoteHash = requireSha256Text(quoteHash, "quoteHash");
      this.planId = requireText(planId, "planId");
      this.quote = Objects.requireNonNull(quote, "quote");
      this.terminationStoreStateHash =
          requireSha256Text(terminationStoreStateHash, "terminationStoreStateHash");
    }

    @Override
    public TerminationActionV1 action() {
      return TerminationActionV1.REGISTER_QUOTE;
    }

    public TerminationQuoteRegistrationOutcomeV1 outcome() {
      return outcome;
    }

    public String quoteId() {
      return quoteId;
    }

    public String quoteHash() {
      return quoteHash;
    }

    public String planId() {
      return planId;
    }

    public TerminationLiquidityQuoteWireV1 quote() {
      return quote;
    }

    public String quoteJson() {
      return quote.json();
    }

    public String terminationStoreStateHash() {
      return terminationStoreStateHash;
    }
  }

  /** SETTLE 的不可变强类型结果。 */
  public static final class TerminationSettleCommandResultV1
      implements TerminationCommandPayloadV1 {
    private final TerminationSettlementStatusV1 status;
    private final TerminationSettlementReasonCodeV1 reasonCode;
    private final String recoveryEvidence;
    private final String commandIdempotencyKey;
    private final TerminationSettlementCommandWireV1 command;
    private final TerminationSettlementResultWireV1 settlementResult;
    private final String batchId;
    private final String cashflowId;
    private final String queueId;
    private final String ledgerTransactionId;
    private final TerminationExecutionBatchWireV1 batch;
    private final TerminationSettlementCashflowWireV1 cashflow;
    private final TerminationExecutionQueueWireV1 queue;
    private final TerminationCompanySettlementWireV1 companySettlement;
    private final String companyDayStateHash;
    private final String terminationStoreStateHash;

    private TerminationSettleCommandResultV1(
        TerminationSettlementStatusV1 status,
        TerminationSettlementReasonCodeV1 reasonCode,
        String recoveryEvidence,
        String commandIdempotencyKey,
        TerminationSettlementCommandWireV1 command,
        TerminationSettlementResultWireV1 settlementResult,
        String batchId,
        String cashflowId,
        String queueId,
        String ledgerTransactionId,
        TerminationExecutionBatchWireV1 batch,
        TerminationSettlementCashflowWireV1 cashflow,
        TerminationExecutionQueueWireV1 queue,
        TerminationCompanySettlementWireV1 companySettlement,
        String companyDayStateHash,
        String terminationStoreStateHash) {
      this.status = Objects.requireNonNull(status, "status");
      this.reasonCode = reasonCode;
      this.recoveryEvidence = recoveryEvidence;
      this.commandIdempotencyKey = requireText(commandIdempotencyKey, "commandIdempotencyKey");
      this.command = Objects.requireNonNull(command, "command");
      this.settlementResult = Objects.requireNonNull(settlementResult, "settlementResult");
      this.batchId = batchId;
      this.cashflowId = cashflowId;
      this.queueId = queueId;
      this.ledgerTransactionId = ledgerTransactionId;
      this.batch = batch;
      this.cashflow = cashflow;
      this.queue = queue;
      this.companySettlement = companySettlement;
      this.companyDayStateHash =
          companyDayStateHash == null
              ? null
              : requireSha256Text(companyDayStateHash, "companyDayStateHash");
      this.terminationStoreStateHash =
          requireSha256Text(terminationStoreStateHash, "terminationStoreStateHash");
    }

    @Override
    public TerminationActionV1 action() {
      return TerminationActionV1.SETTLE;
    }

    public TerminationSettlementStatusV1 status() {
      return status;
    }

    public Optional<TerminationSettlementReasonCodeV1> reasonCode() {
      return Optional.ofNullable(reasonCode);
    }

    public Optional<String> recoveryEvidence() {
      return Optional.ofNullable(recoveryEvidence);
    }

    public String commandIdempotencyKey() {
      return commandIdempotencyKey;
    }

    public TerminationSettlementCommandWireV1 command() {
      return command;
    }

    public String settlementCommandJson() {
      return command.json();
    }

    public TerminationSettlementResultWireV1 settlementResult() {
      return settlementResult;
    }

    public String settlementResultJson() {
      return settlementResult.json();
    }

    public Optional<String> batchId() {
      return Optional.ofNullable(batchId);
    }

    public Optional<String> cashflowId() {
      return Optional.ofNullable(cashflowId);
    }

    public Optional<String> queueId() {
      return Optional.ofNullable(queueId);
    }

    public Optional<String> ledgerTransactionId() {
      return Optional.ofNullable(ledgerTransactionId);
    }

    public Optional<TerminationExecutionBatchWireV1> batch() {
      return Optional.ofNullable(batch);
    }

    public Optional<TerminationSettlementCashflowWireV1> cashflow() {
      return Optional.ofNullable(cashflow);
    }

    public Optional<TerminationExecutionQueueWireV1> queue() {
      return Optional.ofNullable(queue);
    }

    public Optional<String> batchJson() {
      return batch == null ? Optional.<String>empty() : Optional.of(batch.json());
    }

    public Optional<String> cashflowJson() {
      return cashflow == null ? Optional.<String>empty() : Optional.of(cashflow.json());
    }

    public Optional<String> queueJson() {
      return queue == null ? Optional.<String>empty() : Optional.of(queue.json());
    }

    public Optional<TerminationCompanySettlementWireV1> companySettlement() {
      return Optional.ofNullable(companySettlement);
    }

    public Optional<String> companyDayStateHash() {
      return Optional.ofNullable(companyDayStateHash);
    }

    public String terminationStoreStateHash() {
      return terminationStoreStateHash;
    }
  }

  /** 终止结算触发的公司生命周期结算引用。 */
  public static final class TerminationCompanySettlementWireV1 {
    private final String companyId;
    private final String expectedCompanyStateHash;
    private final String cashflowId;
    private final String cashflowPayloadHash;
    private final long settlementGameDay;
    private final String json;

    private TerminationCompanySettlementWireV1(
        String companyId,
        String expectedCompanyStateHash,
        String cashflowId,
        String cashflowPayloadHash,
        long settlementGameDay,
        String json) {
      this.companyId = requireText(companyId, "companyId");
      this.expectedCompanyStateHash =
          requireSha256Text(expectedCompanyStateHash, "expectedCompanyStateHash");
      this.cashflowId = requireText(cashflowId, "cashflowId");
      this.cashflowPayloadHash = requireSha256Text(cashflowPayloadHash, "cashflowPayloadHash");
      if (settlementGameDay < 0L) {
        throw new IllegalArgumentException("settlementGameDay must be non-negative");
      }
      this.settlementGameDay = settlementGameDay;
      this.json = requireText(json, "company settlement json");
    }

    public String companyId() {
      return companyId;
    }

    public String expectedCompanyStateHash() {
      return expectedCompanyStateHash;
    }

    public String cashflowId() {
      return cashflowId;
    }

    public String cashflowPayloadHash() {
      return cashflowPayloadHash;
    }

    public long settlementGameDay() {
      return settlementGameDay;
    }

    public String json() {
      return json;
    }
  }

  /** 已提交终止事件的不可变 wire DTO。 */
  public static final class TerminationEventWireV1 {
    private final String eventId;
    private final String idempotencyKey;
    private final String companyId;
    private final String instrumentId;
    private final TerminationKindV1 kind;
    private final long gameDay;
    private final String companyStateHash;
    private final String sourceEvidenceHash;
    private final String feePolicyHash;
    private final long terminationFeeMinorUnits;
    private final String eventHash;
    private final String json;

    private TerminationEventWireV1(
        String eventId,
        String idempotencyKey,
        String companyId,
        String instrumentId,
        TerminationKindV1 kind,
        long gameDay,
        String companyStateHash,
        String sourceEvidenceHash,
        String feePolicyHash,
        long terminationFeeMinorUnits,
        String eventHash,
        String json) {
      this.eventId = requireText(eventId, "eventId");
      this.idempotencyKey = requireText(idempotencyKey, "idempotencyKey");
      this.companyId = requireText(companyId, "companyId");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.kind = Objects.requireNonNull(kind, "kind");
      if (gameDay < 0L || terminationFeeMinorUnits < 0L) {
        throw new IllegalArgumentException("termination event counters are invalid");
      }
      this.gameDay = gameDay;
      this.companyStateHash = requireSha256Text(companyStateHash, "companyStateHash");
      this.sourceEvidenceHash = requireSha256Text(sourceEvidenceHash, "sourceEvidenceHash");
      this.feePolicyHash = requireSha256Text(feePolicyHash, "feePolicyHash");
      this.terminationFeeMinorUnits = terminationFeeMinorUnits;
      this.eventHash = requireSha256Text(eventHash, "eventHash");
      this.json = requireText(json, "termination event json");
    }

    public String eventId() {
      return eventId;
    }

    public String idempotencyKey() {
      return idempotencyKey;
    }

    public String companyId() {
      return companyId;
    }

    public String instrumentId() {
      return instrumentId;
    }

    public TerminationKindV1 kind() {
      return kind;
    }

    public long gameDay() {
      return gameDay;
    }

    public String companyStateHash() {
      return companyStateHash;
    }

    public String sourceEvidenceHash() {
      return sourceEvidenceHash;
    }

    public String feePolicyHash() {
      return feePolicyHash;
    }

    public long terminationFeeMinorUnits() {
      return terminationFeeMinorUnits;
    }

    public String eventHash() {
      return eventHash;
    }

    public String json() {
      return json;
    }
  }

  /** 终止价格记录中的已认证样本。 */
  public static final class TerminationPriceSampleWireV1 {
    private final String snapshotId;
    private final long gameDay;
    private final long rawValue;
    private final long adjustedValue;
    private final long effectiveWeightPpm;
    private final String sourceHash;
    private final TerminationPriceSampleStatusV1 certificationStatus;

    private TerminationPriceSampleWireV1(
        String snapshotId,
        long gameDay,
        long rawValue,
        long adjustedValue,
        long effectiveWeightPpm,
        String sourceHash,
        TerminationPriceSampleStatusV1 certificationStatus) {
      this.snapshotId = requireText(snapshotId, "snapshotId");
      if (gameDay < 0L || rawValue <= 0L || adjustedValue <= 0L) {
        throw new IllegalArgumentException("termination sample values are invalid");
      }
      if (effectiveWeightPpm < 0L || effectiveWeightPpm > 1_000_000L) {
        throw new IllegalArgumentException("termination sample weight is invalid");
      }
      this.gameDay = gameDay;
      this.rawValue = rawValue;
      this.adjustedValue = adjustedValue;
      this.effectiveWeightPpm = effectiveWeightPpm;
      this.sourceHash = requireSha256Text(sourceHash, "sourceHash");
      this.certificationStatus = Objects.requireNonNull(certificationStatus, "certificationStatus");
    }

    public String snapshotId() {
      return snapshotId;
    }

    public long gameDay() {
      return gameDay;
    }

    public long rawValue() {
      return rawValue;
    }

    public long adjustedValue() {
      return adjustedValue;
    }

    public long effectiveWeightPpm() {
      return effectiveWeightPpm;
    }

    public String sourceHash() {
      return sourceHash;
    }

    public TerminationPriceSampleStatusV1 certificationStatus() {
      return certificationStatus;
    }
  }

  /** 终止价格记录的不可变 wire DTO。 */
  public static final class TerminationPriceRecordWireV1 {
    private final String json;
    private final long recordVersion;
    private final String recordSeriesId;
    private final String recordId;
    private final String idempotencyKey;
    private final String instrumentId;
    private final String terminationEventId;
    private final TerminationKindV1 terminationKind;
    private final TerminationValueKindV1 valueKind;
    private final long gameDay;
    private final long collectionEndGameDay;
    private final long targetWindowDays;
    private final long minimumCertifiedDays;
    private final long maxLatestSnapshotAgeDays;
    private final long maxDeferredCollectionDays;
    private final long priceQuantumRaw;
    private final String policyId;
    private final long policyVersion;
    private final String policyHash;
    private final String algorithmVersion;
    private final TerminationMedianRuleV1 medianRule;
    private final List<TerminationPriceSampleWireV1> samples;
    private final String sampleWindowHash;
    private final Long certifiedMedianRaw;
    private final TerminationReferenceBasisV1 referenceBasis;
    private final long stateGeneration;
    private final TerminationPriceStatusV1 status;
    private final TerminationPriceReasonCodeV1 reasonCode;
    private final String supersedesRecordId;
    private final long createdTick;
    private final Long certifiedTick;
    private final String recordHash;

    private TerminationPriceRecordWireV1(
        String json,
        long recordVersion,
        String recordSeriesId,
        String recordId,
        String idempotencyKey,
        String instrumentId,
        String terminationEventId,
        TerminationKindV1 terminationKind,
        TerminationValueKindV1 valueKind,
        long gameDay,
        long collectionEndGameDay,
        long targetWindowDays,
        long minimumCertifiedDays,
        long maxLatestSnapshotAgeDays,
        long maxDeferredCollectionDays,
        long priceQuantumRaw,
        String policyId,
        long policyVersion,
        String policyHash,
        String algorithmVersion,
        TerminationMedianRuleV1 medianRule,
        List<TerminationPriceSampleWireV1> samples,
        String sampleWindowHash,
        Long certifiedMedianRaw,
        TerminationReferenceBasisV1 referenceBasis,
        long stateGeneration,
        TerminationPriceStatusV1 status,
        TerminationPriceReasonCodeV1 reasonCode,
        String supersedesRecordId,
        long createdTick,
        Long certifiedTick,
        String recordHash) {
      this.json = requireText(json, "termination price record json");
      this.recordVersion = recordVersion;
      this.recordSeriesId = requireText(recordSeriesId, "recordSeriesId");
      this.recordId = requireText(recordId, "recordId");
      this.idempotencyKey = requireText(idempotencyKey, "idempotencyKey");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.terminationEventId = requireText(terminationEventId, "terminationEventId");
      this.terminationKind = Objects.requireNonNull(terminationKind, "terminationKind");
      this.valueKind = Objects.requireNonNull(valueKind, "valueKind");
      this.gameDay = gameDay;
      this.collectionEndGameDay = collectionEndGameDay;
      this.targetWindowDays = targetWindowDays;
      this.minimumCertifiedDays = minimumCertifiedDays;
      this.maxLatestSnapshotAgeDays = maxLatestSnapshotAgeDays;
      this.maxDeferredCollectionDays = maxDeferredCollectionDays;
      this.priceQuantumRaw = priceQuantumRaw;
      this.policyId = requireText(policyId, "policyId");
      this.policyVersion = policyVersion;
      this.policyHash = requireSha256Text(policyHash, "policyHash");
      this.algorithmVersion = requireText(algorithmVersion, "algorithmVersion");
      this.medianRule = Objects.requireNonNull(medianRule, "medianRule");
      this.samples =
          Collections.unmodifiableList(
              new ArrayList<TerminationPriceSampleWireV1>(
                  Objects.requireNonNull(samples, "samples")));
      this.sampleWindowHash = requireSha256Text(sampleWindowHash, "sampleWindowHash");
      this.certifiedMedianRaw = certifiedMedianRaw;
      this.referenceBasis = referenceBasis;
      this.stateGeneration = stateGeneration;
      this.status = Objects.requireNonNull(status, "status");
      this.reasonCode = Objects.requireNonNull(reasonCode, "reasonCode");
      this.supersedesRecordId = supersedesRecordId;
      this.createdTick = createdTick;
      this.certifiedTick = certifiedTick;
      this.recordHash = requireSha256Text(recordHash, "recordHash");
    }

    public String json() {
      return json;
    }

    public long recordVersion() {
      return recordVersion;
    }

    public String recordSeriesId() {
      return recordSeriesId;
    }

    public String recordId() {
      return recordId;
    }

    public String idempotencyKey() {
      return idempotencyKey;
    }

    public String instrumentId() {
      return instrumentId;
    }

    public String terminationEventId() {
      return terminationEventId;
    }

    public TerminationKindV1 terminationKind() {
      return terminationKind;
    }

    public TerminationValueKindV1 valueKind() {
      return valueKind;
    }

    public long gameDay() {
      return gameDay;
    }

    public long collectionEndGameDay() {
      return collectionEndGameDay;
    }

    public long targetWindowDays() {
      return targetWindowDays;
    }

    public long minimumCertifiedDays() {
      return minimumCertifiedDays;
    }

    public long maxLatestSnapshotAgeDays() {
      return maxLatestSnapshotAgeDays;
    }

    public long maxDeferredCollectionDays() {
      return maxDeferredCollectionDays;
    }

    public long priceQuantumRaw() {
      return priceQuantumRaw;
    }

    public String policyId() {
      return policyId;
    }

    public long policyVersion() {
      return policyVersion;
    }

    public String policyHash() {
      return policyHash;
    }

    public String algorithmVersion() {
      return algorithmVersion;
    }

    public TerminationMedianRuleV1 medianRule() {
      return medianRule;
    }

    public List<TerminationPriceSampleWireV1> samples() {
      return Collections.unmodifiableList(new ArrayList<TerminationPriceSampleWireV1>(samples));
    }

    public String sampleWindowHash() {
      return sampleWindowHash;
    }

    public OptionalLong certifiedMedianRaw() {
      return certifiedMedianRaw == null
          ? OptionalLong.empty()
          : OptionalLong.of(certifiedMedianRaw.longValue());
    }

    public Optional<TerminationReferenceBasisV1> referenceBasis() {
      return Optional.ofNullable(referenceBasis);
    }

    public long stateGeneration() {
      return stateGeneration;
    }

    public TerminationPriceStatusV1 status() {
      return status;
    }

    public TerminationPriceReasonCodeV1 reasonCode() {
      return reasonCode;
    }

    public Optional<String> supersedesRecordId() {
      return Optional.ofNullable(supersedesRecordId);
    }

    public long createdTick() {
      return createdTick;
    }

    public OptionalLong certifiedTick() {
      return certifiedTick == null
          ? OptionalLong.empty()
          : OptionalLong.of(certifiedTick.longValue());
    }

    public String recordHash() {
      return recordHash;
    }
  }

  /** 已签发终止执行计划的不可变 wire DTO。 */
  public static final class TerminationExecutionPlanWireV1 {
    private final String json;
    private final String planId;
    private final String idempotencyKey;
    private final long planPolicyVersion;
    private final String terminationPriceRecordId;
    private final String feePolicyId;
    private final long feePolicyVersion;
    private final String feePolicyHash;
    private final long settlementFeeRatePpm;
    private final long fixedFeeMinorUnits;
    private final long explicitHaircutMinorUnits;
    private final String settlementBudgetPolicyId;
    private final long settlementQueuePolicyVersion;
    private final String settlementBudgetPolicyHash;
    private final long issuedTick;
    private final long stateGeneration;
    private final String planHash;

    private TerminationExecutionPlanWireV1(
        String json,
        String planId,
        String idempotencyKey,
        long planPolicyVersion,
        String terminationPriceRecordId,
        String feePolicyId,
        long feePolicyVersion,
        String feePolicyHash,
        long settlementFeeRatePpm,
        long fixedFeeMinorUnits,
        long explicitHaircutMinorUnits,
        String settlementBudgetPolicyId,
        long settlementQueuePolicyVersion,
        String settlementBudgetPolicyHash,
        long issuedTick,
        long stateGeneration,
        String planHash) {
      this.json = requireText(json, "termination execution plan json");
      this.planId = requireText(planId, "planId");
      this.idempotencyKey = requireText(idempotencyKey, "idempotencyKey");
      this.planPolicyVersion = planPolicyVersion;
      this.terminationPriceRecordId =
          requireText(terminationPriceRecordId, "terminationPriceRecordId");
      this.feePolicyId = requireText(feePolicyId, "feePolicyId");
      this.feePolicyVersion = feePolicyVersion;
      this.feePolicyHash = requireSha256Text(feePolicyHash, "feePolicyHash");
      this.settlementFeeRatePpm = settlementFeeRatePpm;
      this.fixedFeeMinorUnits = fixedFeeMinorUnits;
      this.explicitHaircutMinorUnits = explicitHaircutMinorUnits;
      this.settlementBudgetPolicyId =
          requireText(settlementBudgetPolicyId, "settlementBudgetPolicyId");
      this.settlementQueuePolicyVersion = settlementQueuePolicyVersion;
      this.settlementBudgetPolicyHash =
          requireSha256Text(settlementBudgetPolicyHash, "settlementBudgetPolicyHash");
      this.issuedTick = issuedTick;
      this.stateGeneration = stateGeneration;
      this.planHash = requireSha256Text(planHash, "planHash");
    }

    public String json() {
      return json;
    }

    public String planId() {
      return planId;
    }

    public String idempotencyKey() {
      return idempotencyKey;
    }

    public long planPolicyVersion() {
      return planPolicyVersion;
    }

    public String terminationPriceRecordId() {
      return terminationPriceRecordId;
    }

    public String feePolicyId() {
      return feePolicyId;
    }

    public long feePolicyVersion() {
      return feePolicyVersion;
    }

    public String feePolicyHash() {
      return feePolicyHash;
    }

    public long settlementFeeRatePpm() {
      return settlementFeeRatePpm;
    }

    public long fixedFeeMinorUnits() {
      return fixedFeeMinorUnits;
    }

    public long explicitHaircutMinorUnits() {
      return explicitHaircutMinorUnits;
    }

    public String settlementBudgetPolicyId() {
      return settlementBudgetPolicyId;
    }

    public long settlementQueuePolicyVersion() {
      return settlementQueuePolicyVersion;
    }

    public String settlementBudgetPolicyHash() {
      return settlementBudgetPolicyHash;
    }

    public long issuedTick() {
      return issuedTick;
    }

    public long stateGeneration() {
      return stateGeneration;
    }

    public String planHash() {
      return planHash;
    }
  }

  /** 已提交终止流动性报价的不可变 wire DTO。 */
  public static final class TerminationLiquidityQuoteWireV1 {
    private final String json;
    private final String quoteId;
    private final String idempotencyKey;
    private final String planId;
    private final String planHash;
    private final String accountId;
    private final String instrumentId;
    private final String terminationEventId;
    private final String terminationEventHash;
    private final String terminationPriceRecordId;
    private final String recordSeriesId;
    private final long recordVersion;
    private final String recordHash;
    private final long gameDay;
    private final long collectionEndGameDay;
    private final String sampleWindowHash;
    private final long recordStateGeneration;
    private final long settlementGameDay;
    private final long stateGeneration;
    private final String marketEvidenceHash;
    private final long notionalBudgetMinorUnits;
    private final long remainingDailyNotionalMinorUnits;
    private final String feePolicyHash;
    private final long feePolicyVersion;
    private final long settlementFeeRatePpm;
    private final long fixedFeeMinorUnits;
    private final long explicitHaircutMinorUnits;
    private final TerminationSettlementModeV1 settlementMode;
    private final long budgetPolicyVersion;
    private final String budgetPolicyHash;
    private final long liquidityPolicyVersion;
    private final String liquidityPolicyHash;
    private final long expiresAtTick;
    private final TerminationLiquidityQuoteStatusV1 status;
    private final String reasonCode;
    private final String quoteHash;

    private TerminationLiquidityQuoteWireV1(
        String json,
        String quoteId,
        String idempotencyKey,
        String planId,
        String planHash,
        String accountId,
        String instrumentId,
        String terminationEventId,
        String terminationEventHash,
        String terminationPriceRecordId,
        String recordSeriesId,
        long recordVersion,
        String recordHash,
        long gameDay,
        long collectionEndGameDay,
        String sampleWindowHash,
        long recordStateGeneration,
        long settlementGameDay,
        long stateGeneration,
        String marketEvidenceHash,
        long notionalBudgetMinorUnits,
        long remainingDailyNotionalMinorUnits,
        String feePolicyHash,
        long feePolicyVersion,
        long settlementFeeRatePpm,
        long fixedFeeMinorUnits,
        long explicitHaircutMinorUnits,
        TerminationSettlementModeV1 settlementMode,
        long budgetPolicyVersion,
        String budgetPolicyHash,
        long liquidityPolicyVersion,
        String liquidityPolicyHash,
        long expiresAtTick,
        TerminationLiquidityQuoteStatusV1 status,
        String reasonCode,
        String quoteHash) {
      this.json = requireText(json, "termination quote json");
      this.quoteId = requireText(quoteId, "quoteId");
      this.idempotencyKey = requireText(idempotencyKey, "idempotencyKey");
      this.planId = requireText(planId, "planId");
      this.planHash = requireSha256Text(planHash, "planHash");
      this.accountId = requireText(accountId, "accountId");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.terminationEventId = requireText(terminationEventId, "terminationEventId");
      this.terminationEventHash = requireSha256Text(terminationEventHash, "terminationEventHash");
      this.terminationPriceRecordId =
          requireText(terminationPriceRecordId, "terminationPriceRecordId");
      this.recordSeriesId = requireText(recordSeriesId, "recordSeriesId");
      this.recordVersion = recordVersion;
      this.recordHash = requireSha256Text(recordHash, "recordHash");
      this.gameDay = gameDay;
      this.collectionEndGameDay = collectionEndGameDay;
      this.sampleWindowHash = requireSha256Text(sampleWindowHash, "sampleWindowHash");
      this.recordStateGeneration = recordStateGeneration;
      this.settlementGameDay = settlementGameDay;
      this.stateGeneration = stateGeneration;
      this.marketEvidenceHash = requireSha256Text(marketEvidenceHash, "marketEvidenceHash");
      this.notionalBudgetMinorUnits = notionalBudgetMinorUnits;
      this.remainingDailyNotionalMinorUnits = remainingDailyNotionalMinorUnits;
      this.feePolicyHash = requireSha256Text(feePolicyHash, "feePolicyHash");
      this.feePolicyVersion = feePolicyVersion;
      this.settlementFeeRatePpm = settlementFeeRatePpm;
      this.fixedFeeMinorUnits = fixedFeeMinorUnits;
      this.explicitHaircutMinorUnits = explicitHaircutMinorUnits;
      this.settlementMode = Objects.requireNonNull(settlementMode, "settlementMode");
      this.budgetPolicyVersion = budgetPolicyVersion;
      this.budgetPolicyHash = requireSha256Text(budgetPolicyHash, "budgetPolicyHash");
      this.liquidityPolicyVersion = liquidityPolicyVersion;
      this.liquidityPolicyHash = requireSha256Text(liquidityPolicyHash, "liquidityPolicyHash");
      this.expiresAtTick = expiresAtTick;
      this.status = Objects.requireNonNull(status, "status");
      this.reasonCode = requireText(reasonCode, "reasonCode");
      this.quoteHash = requireSha256Text(quoteHash, "quoteHash");
    }

    public String json() {
      return json;
    }

    public String quoteId() {
      return quoteId;
    }

    public String idempotencyKey() {
      return idempotencyKey;
    }

    public String planId() {
      return planId;
    }

    public String planHash() {
      return planHash;
    }

    public String accountId() {
      return accountId;
    }

    public String instrumentId() {
      return instrumentId;
    }

    public String terminationEventId() {
      return terminationEventId;
    }

    public String terminationEventHash() {
      return terminationEventHash;
    }

    public String terminationPriceRecordId() {
      return terminationPriceRecordId;
    }

    public String recordSeriesId() {
      return recordSeriesId;
    }

    public long recordVersion() {
      return recordVersion;
    }

    public String recordHash() {
      return recordHash;
    }

    public long gameDay() {
      return gameDay;
    }

    public long collectionEndGameDay() {
      return collectionEndGameDay;
    }

    public String sampleWindowHash() {
      return sampleWindowHash;
    }

    public long recordStateGeneration() {
      return recordStateGeneration;
    }

    public long settlementGameDay() {
      return settlementGameDay;
    }

    public long stateGeneration() {
      return stateGeneration;
    }

    public String marketEvidenceHash() {
      return marketEvidenceHash;
    }

    public long notionalBudgetMinorUnits() {
      return notionalBudgetMinorUnits;
    }

    public long remainingDailyNotionalMinorUnits() {
      return remainingDailyNotionalMinorUnits;
    }

    public String feePolicyHash() {
      return feePolicyHash;
    }

    public long feePolicyVersion() {
      return feePolicyVersion;
    }

    public long settlementFeeRatePpm() {
      return settlementFeeRatePpm;
    }

    public long fixedFeeMinorUnits() {
      return fixedFeeMinorUnits;
    }

    public long explicitHaircutMinorUnits() {
      return explicitHaircutMinorUnits;
    }

    public TerminationSettlementModeV1 settlementMode() {
      return settlementMode;
    }

    public long budgetPolicyVersion() {
      return budgetPolicyVersion;
    }

    public String budgetPolicyHash() {
      return budgetPolicyHash;
    }

    public long liquidityPolicyVersion() {
      return liquidityPolicyVersion;
    }

    public String liquidityPolicyHash() {
      return liquidityPolicyHash;
    }

    public long expiresAtTick() {
      return expiresAtTick;
    }

    public TerminationLiquidityQuoteStatusV1 status() {
      return status;
    }

    public String reasonCode() {
      return reasonCode;
    }

    public String quoteHash() {
      return quoteHash;
    }
  }

  /** 终止结算命令的不可变 wire DTO。 */
  public static final class TerminationSettlementCommandWireV1 {
    private final String json;
    private final String idempotencyKey;
    private final String accountId;
    private final String companyId;
    private final String instrumentId;
    private final String planId;
    private final String quoteId;
    private final String quoteHash;
    private final String expectedCompanyStateHash;
    private final String expectedMarketEvidenceHash;
    private final GenerationId expectedGenerationId;
    private final long settlementGameDay;
    private final long stateGeneration;
    private final String commandHash;

    private TerminationSettlementCommandWireV1(
        String json,
        String idempotencyKey,
        String accountId,
        String companyId,
        String instrumentId,
        String planId,
        String quoteId,
        String quoteHash,
        String expectedCompanyStateHash,
        String expectedMarketEvidenceHash,
        GenerationId expectedGenerationId,
        long settlementGameDay,
        long stateGeneration,
        String commandHash) {
      this.json = requireText(json, "termination settlement command json");
      this.idempotencyKey = requireText(idempotencyKey, "idempotencyKey");
      this.accountId = requireText(accountId, "accountId");
      this.companyId = requireText(companyId, "companyId");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.planId = requireText(planId, "planId");
      this.quoteId = requireText(quoteId, "quoteId");
      this.quoteHash = requireSha256Text(quoteHash, "quoteHash");
      this.expectedCompanyStateHash =
          requireSha256Text(expectedCompanyStateHash, "expectedCompanyStateHash");
      this.expectedMarketEvidenceHash =
          requireSha256Text(expectedMarketEvidenceHash, "expectedMarketEvidenceHash");
      this.expectedGenerationId =
          Objects.requireNonNull(expectedGenerationId, "expectedGenerationId");
      if (settlementGameDay < 0L || stateGeneration < 0L) {
        throw new IllegalArgumentException("settlement command day or generation is invalid");
      }
      this.settlementGameDay = settlementGameDay;
      this.stateGeneration = stateGeneration;
      this.commandHash = requireSha256Text(commandHash, "commandHash");
    }

    public String json() {
      return json;
    }

    public String idempotencyKey() {
      return idempotencyKey;
    }

    public String accountId() {
      return accountId;
    }

    public String companyId() {
      return companyId;
    }

    public String instrumentId() {
      return instrumentId;
    }

    public String planId() {
      return planId;
    }

    public String quoteId() {
      return quoteId;
    }

    public String quoteHash() {
      return quoteHash;
    }

    public String expectedCompanyStateHash() {
      return expectedCompanyStateHash;
    }

    public String expectedMarketEvidenceHash() {
      return expectedMarketEvidenceHash;
    }

    public GenerationId expectedGenerationId() {
      return expectedGenerationId;
    }

    public long settlementGameDay() {
      return settlementGameDay;
    }

    public long stateGeneration() {
      return stateGeneration;
    }

    public String commandHash() {
      return commandHash;
    }
  }

  /** 终止结算结果的不可变 wire DTO。 */
  public static final class TerminationSettlementResultWireV1 {
    private final String json;
    private final TerminationSettlementStatusV1 status;
    private final String batchId;
    private final String cashflowId;
    private final String queueId;
    private final TerminationSettlementReasonCodeV1 reasonCode;
    private final String recoveryEvidence;

    private TerminationSettlementResultWireV1(
        String json,
        TerminationSettlementStatusV1 status,
        String batchId,
        String cashflowId,
        String queueId,
        TerminationSettlementReasonCodeV1 reasonCode,
        String recoveryEvidence) {
      this.json = requireText(json, "termination settlement result json");
      this.status = Objects.requireNonNull(status, "status");
      this.batchId = batchId;
      this.cashflowId = cashflowId;
      this.queueId = queueId;
      this.reasonCode = reasonCode;
      this.recoveryEvidence = recoveryEvidence;
    }

    public String json() {
      return json;
    }

    public TerminationSettlementStatusV1 status() {
      return status;
    }

    public Optional<String> batchId() {
      return Optional.ofNullable(batchId);
    }

    public Optional<String> cashflowId() {
      return Optional.ofNullable(cashflowId);
    }

    public Optional<String> queueId() {
      return Optional.ofNullable(queueId);
    }

    public Optional<TerminationSettlementReasonCodeV1> reasonCode() {
      return Optional.ofNullable(reasonCode);
    }

    public Optional<String> recoveryEvidence() {
      return Optional.ofNullable(recoveryEvidence);
    }
  }

  /** 终止执行队列的不可变 wire DTO。 */
  public static final class TerminationExecutionQueueWireV1 {
    private final String json;
    private final String queueId;
    private final String planId;
    private final String accountId;
    private final String priceRecordId;
    private final long lastQuoteStateGeneration;
    private final long lastCommittedStateGeneration;
    private final long preSettlementRemainingUnits;
    private final long settledQuantityUnits;
    private final long remainingQuantityUnits;
    private final long nextBatchSequence;
    private final long lastCommittedBatchSequence;
    private final String lastQuoteId;
    private final TerminationQueueStatusV1 status;
    private final String queueHash;

    private TerminationExecutionQueueWireV1(
        String json,
        String queueId,
        String planId,
        String accountId,
        String priceRecordId,
        long lastQuoteStateGeneration,
        long lastCommittedStateGeneration,
        long preSettlementRemainingUnits,
        long settledQuantityUnits,
        long remainingQuantityUnits,
        long nextBatchSequence,
        long lastCommittedBatchSequence,
        String lastQuoteId,
        TerminationQueueStatusV1 status,
        String queueHash) {
      this.json = requireText(json, "termination queue json");
      this.queueId = requireText(queueId, "queueId");
      this.planId = requireText(planId, "planId");
      this.accountId = requireText(accountId, "accountId");
      this.priceRecordId = requireText(priceRecordId, "priceRecordId");
      this.lastQuoteStateGeneration = lastQuoteStateGeneration;
      this.lastCommittedStateGeneration = lastCommittedStateGeneration;
      this.preSettlementRemainingUnits = preSettlementRemainingUnits;
      this.settledQuantityUnits = settledQuantityUnits;
      this.remainingQuantityUnits = remainingQuantityUnits;
      this.nextBatchSequence = nextBatchSequence;
      this.lastCommittedBatchSequence = lastCommittedBatchSequence;
      this.lastQuoteId = lastQuoteId;
      this.status = Objects.requireNonNull(status, "status");
      this.queueHash = requireSha256Text(queueHash, "queueHash");
    }

    public String json() {
      return json;
    }

    public String queueId() {
      return queueId;
    }

    public String planId() {
      return planId;
    }

    public String accountId() {
      return accountId;
    }

    public String priceRecordId() {
      return priceRecordId;
    }

    public long lastQuoteStateGeneration() {
      return lastQuoteStateGeneration;
    }

    public long lastCommittedStateGeneration() {
      return lastCommittedStateGeneration;
    }

    public long preSettlementRemainingUnits() {
      return preSettlementRemainingUnits;
    }

    public long settledQuantityUnits() {
      return settledQuantityUnits;
    }

    public long remainingQuantityUnits() {
      return remainingQuantityUnits;
    }

    public long nextBatchSequence() {
      return nextBatchSequence;
    }

    public long lastCommittedBatchSequence() {
      return lastCommittedBatchSequence;
    }

    public Optional<String> lastQuoteId() {
      return Optional.ofNullable(lastQuoteId);
    }

    public TerminationQueueStatusV1 status() {
      return status;
    }

    public String queueHash() {
      return queueHash;
    }
  }

  /** 已提交终止执行批次的不可变 wire DTO。 */
  public static final class TerminationExecutionBatchWireV1 {
    private final String json;
    private final String batchId;
    private final String planId;
    private final String quoteId;
    private final String quoteHash;
    private final String accountId;
    private final long batchSequence;
    private final long settlementGameDay;
    private final long stateGeneration;
    private final String marketEvidenceHash;
    private final String terminationBatchIdentityHash;
    private final long batchQuantityUnits;
    private final long batchNotionalMinorUnits;
    private final long referencePriceRaw;
    private final long cashflowVersion;
    private final String cashflowPayloadHash;
    private final String settlementCashflowId;
    private final String ledgerTransactionId;
    private final String idempotencyKey;
    private final TerminationExecutionBatchStatusV1 status;
    private final String batchHash;

    private TerminationExecutionBatchWireV1(
        String json,
        String batchId,
        String planId,
        String quoteId,
        String quoteHash,
        String accountId,
        long batchSequence,
        long settlementGameDay,
        long stateGeneration,
        String marketEvidenceHash,
        String terminationBatchIdentityHash,
        long batchQuantityUnits,
        long batchNotionalMinorUnits,
        long referencePriceRaw,
        long cashflowVersion,
        String cashflowPayloadHash,
        String settlementCashflowId,
        String ledgerTransactionId,
        String idempotencyKey,
        TerminationExecutionBatchStatusV1 status,
        String batchHash) {
      this.json = requireText(json, "termination batch json");
      this.batchId = requireText(batchId, "batchId");
      this.planId = requireText(planId, "planId");
      this.quoteId = requireText(quoteId, "quoteId");
      this.quoteHash = requireSha256Text(quoteHash, "quoteHash");
      this.accountId = requireText(accountId, "accountId");
      this.batchSequence = batchSequence;
      this.settlementGameDay = settlementGameDay;
      this.stateGeneration = stateGeneration;
      this.marketEvidenceHash = requireSha256Text(marketEvidenceHash, "marketEvidenceHash");
      this.terminationBatchIdentityHash =
          requireSha256Text(terminationBatchIdentityHash, "terminationBatchIdentityHash");
      this.batchQuantityUnits = batchQuantityUnits;
      this.batchNotionalMinorUnits = batchNotionalMinorUnits;
      this.referencePriceRaw = referencePriceRaw;
      this.cashflowVersion = cashflowVersion;
      this.cashflowPayloadHash = requireSha256Text(cashflowPayloadHash, "cashflowPayloadHash");
      this.settlementCashflowId = requireText(settlementCashflowId, "settlementCashflowId");
      this.ledgerTransactionId = requireText(ledgerTransactionId, "ledgerTransactionId");
      this.idempotencyKey = requireText(idempotencyKey, "idempotencyKey");
      this.status = Objects.requireNonNull(status, "status");
      this.batchHash = requireSha256Text(batchHash, "batchHash");
    }

    public String json() {
      return json;
    }

    public String batchId() {
      return batchId;
    }

    public String planId() {
      return planId;
    }

    public String quoteId() {
      return quoteId;
    }

    public String quoteHash() {
      return quoteHash;
    }

    public String accountId() {
      return accountId;
    }

    public long batchSequence() {
      return batchSequence;
    }

    public long settlementGameDay() {
      return settlementGameDay;
    }

    public long stateGeneration() {
      return stateGeneration;
    }

    public String marketEvidenceHash() {
      return marketEvidenceHash;
    }

    public String terminationBatchIdentityHash() {
      return terminationBatchIdentityHash;
    }

    public long batchQuantityUnits() {
      return batchQuantityUnits;
    }

    public long batchNotionalMinorUnits() {
      return batchNotionalMinorUnits;
    }

    public long referencePriceRaw() {
      return referencePriceRaw;
    }

    public long cashflowVersion() {
      return cashflowVersion;
    }

    public String cashflowPayloadHash() {
      return cashflowPayloadHash;
    }

    public String settlementCashflowId() {
      return settlementCashflowId;
    }

    public String ledgerTransactionId() {
      return ledgerTransactionId;
    }

    public String idempotencyKey() {
      return idempotencyKey;
    }

    public TerminationExecutionBatchStatusV1 status() {
      return status;
    }

    public String batchHash() {
      return batchHash;
    }
  }

  /** 已提交终止结算现金流的不可变 wire DTO；保留 Rust 发布文本并以独立 typed 交易闭合围栏。 */
  public static final class TerminationSettlementCashflowWireV1 {
    private final String json;
    private final String cashflowId;
    private final String idempotencyKey;
    private final String planId;
    private final String quoteId;
    private final String accountId;
    private final String terminationPriceRecordId;
    private final String planHash;
    private final String quoteHash;
    private final String terminationBatchIdentityHash;
    private final long batchSequence;
    private final long cashflowVersion;
    private final long settlementGameDay;
    private final long stateGeneration;
    private final long settledQuantityUnits;
    private final long referencePriceRaw;
    private final long grossNotionalMinorUnits;
    private final long explicitHaircutMinorUnits;
    private final long grossCashflowMinorUnits;
    private final long carryingAmountMinorUnits;
    private final long terminationFeeMinorUnits;
    private final long cashDecreaseMinorUnits;
    private final long debtIncreaseMinorUnits;
    private final long beforePositionVersion;
    private final String beforePositionHash;
    private final long afterPositionVersion;
    private final String afterPositionHash;
    private final LedgerTransaction ledgerTransaction;
    private final String cashflowPayloadHash;

    private TerminationSettlementCashflowWireV1(
        String json,
        String cashflowId,
        String idempotencyKey,
        String planId,
        String quoteId,
        String accountId,
        String terminationPriceRecordId,
        String planHash,
        String quoteHash,
        String terminationBatchIdentityHash,
        long batchSequence,
        long cashflowVersion,
        long settlementGameDay,
        long stateGeneration,
        long settledQuantityUnits,
        long referencePriceRaw,
        long grossNotionalMinorUnits,
        long explicitHaircutMinorUnits,
        long grossCashflowMinorUnits,
        long carryingAmountMinorUnits,
        long terminationFeeMinorUnits,
        long cashDecreaseMinorUnits,
        long debtIncreaseMinorUnits,
        long beforePositionVersion,
        String beforePositionHash,
        long afterPositionVersion,
        String afterPositionHash,
        LedgerTransaction ledgerTransaction,
        String cashflowPayloadHash) {
      this.json = requireText(json, "termination cashflow json");
      this.cashflowId = requireText(cashflowId, "cashflowId");
      this.idempotencyKey = requireText(idempotencyKey, "idempotencyKey");
      this.planId = requireText(planId, "planId");
      this.quoteId = requireText(quoteId, "quoteId");
      this.accountId = requireText(accountId, "accountId");
      this.terminationPriceRecordId =
          requireText(terminationPriceRecordId, "terminationPriceRecordId");
      this.planHash = requireSha256Text(planHash, "planHash");
      this.quoteHash = requireSha256Text(quoteHash, "quoteHash");
      this.terminationBatchIdentityHash =
          requireSha256Text(terminationBatchIdentityHash, "terminationBatchIdentityHash");
      this.batchSequence = batchSequence;
      this.cashflowVersion = cashflowVersion;
      this.settlementGameDay = settlementGameDay;
      this.stateGeneration = stateGeneration;
      this.settledQuantityUnits = settledQuantityUnits;
      this.referencePriceRaw = referencePriceRaw;
      this.grossNotionalMinorUnits = grossNotionalMinorUnits;
      this.explicitHaircutMinorUnits = explicitHaircutMinorUnits;
      this.grossCashflowMinorUnits = grossCashflowMinorUnits;
      this.carryingAmountMinorUnits = carryingAmountMinorUnits;
      this.terminationFeeMinorUnits = terminationFeeMinorUnits;
      this.cashDecreaseMinorUnits = cashDecreaseMinorUnits;
      this.debtIncreaseMinorUnits = debtIncreaseMinorUnits;
      this.beforePositionVersion = beforePositionVersion;
      this.beforePositionHash = requireSha256Text(beforePositionHash, "beforePositionHash");
      this.afterPositionVersion = afterPositionVersion;
      this.afterPositionHash = requireSha256Text(afterPositionHash, "afterPositionHash");
      this.ledgerTransaction = Objects.requireNonNull(ledgerTransaction, "ledgerTransaction");
      this.cashflowPayloadHash = requireSha256Text(cashflowPayloadHash, "cashflowPayloadHash");
    }

    public String json() {
      return json;
    }

    public String cashflowId() {
      return cashflowId;
    }

    public String idempotencyKey() {
      return idempotencyKey;
    }

    public String planId() {
      return planId;
    }

    public String quoteId() {
      return quoteId;
    }

    public String accountId() {
      return accountId;
    }

    public String terminationPriceRecordId() {
      return terminationPriceRecordId;
    }

    public String planHash() {
      return planHash;
    }

    public String quoteHash() {
      return quoteHash;
    }

    public String terminationBatchIdentityHash() {
      return terminationBatchIdentityHash;
    }

    public long batchSequence() {
      return batchSequence;
    }

    public long cashflowVersion() {
      return cashflowVersion;
    }

    public long settlementGameDay() {
      return settlementGameDay;
    }

    public long stateGeneration() {
      return stateGeneration;
    }

    public long settledQuantityUnits() {
      return settledQuantityUnits;
    }

    public long referencePriceRaw() {
      return referencePriceRaw;
    }

    public long grossNotionalMinorUnits() {
      return grossNotionalMinorUnits;
    }

    public long explicitHaircutMinorUnits() {
      return explicitHaircutMinorUnits;
    }

    public long grossCashflowMinorUnits() {
      return grossCashflowMinorUnits;
    }

    public long carryingAmountMinorUnits() {
      return carryingAmountMinorUnits;
    }

    public long terminationFeeMinorUnits() {
      return terminationFeeMinorUnits;
    }

    public long cashDecreaseMinorUnits() {
      return cashDecreaseMinorUnits;
    }

    public long debtIncreaseMinorUnits() {
      return debtIncreaseMinorUnits;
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

    /** 返回 Rust 权威交易的不可变副本，金额保持 minor units、数量保持 units。 */
    public LedgerTransaction ledgerTransaction() {
      return ledgerTransaction.copy();
    }

    public String ledgerTransactionId() {
      return ledgerTransaction.transactionId();
    }

    public String cashflowPayloadHash() {
      return cashflowPayloadHash;
    }
  }

  /** 已提交终止事件快照的不可变 wire DTO。 */
  public static final class TerminationEventSnapshotWireV1 {
    private final String json;
    private final long schemaVersion;
    private final long canonicalEncodingVersion;
    private final List<TerminationEventWireV1> events;
    private final String stateHash;

    private TerminationEventSnapshotWireV1(
        String json,
        long schemaVersion,
        long canonicalEncodingVersion,
        List<TerminationEventWireV1> events,
        String stateHash) {
      this.json = requireText(json, "termination event snapshot json");
      this.schemaVersion = schemaVersion;
      this.canonicalEncodingVersion = canonicalEncodingVersion;
      this.events =
          Collections.unmodifiableList(
              new ArrayList<TerminationEventWireV1>(Objects.requireNonNull(events, "events")));
      this.stateHash = requireSha256Text(stateHash, "stateHash");
    }

    public String json() {
      return json;
    }

    public long schemaVersion() {
      return schemaVersion;
    }

    public long canonicalEncodingVersion() {
      return canonicalEncodingVersion;
    }

    public List<TerminationEventWireV1> events() {
      return Collections.unmodifiableList(new ArrayList<TerminationEventWireV1>(events));
    }

    public String stateHash() {
      return stateHash;
    }
  }

  /** 完整终止存储快照的不可变 wire DTO。 */
  public static final class TerminationStoreSnapshotWireV1 {
    private final String json;
    private final long schemaVersion;
    private final long canonicalEncodingVersion;
    private final List<TerminationLiquidityQuoteWireV1> quotes;
    private final List<TerminationPriceRecordWireV1> priceRecords;
    private final List<TerminationExecutionPlanWireV1> plans;
    private final List<TerminationExecutionQueueWireV1> queues;
    private final List<TerminationExecutionBatchWireV1> batches;
    private final List<TerminationSettlementCashflowWireV1> cashflows;
    private final List<TerminationSettlementEntryWireV1> settlementEntries;
    private final String stateHash;

    private TerminationStoreSnapshotWireV1(
        String json,
        long schemaVersion,
        long canonicalEncodingVersion,
        List<TerminationLiquidityQuoteWireV1> quotes,
        List<TerminationPriceRecordWireV1> priceRecords,
        List<TerminationExecutionPlanWireV1> plans,
        List<TerminationExecutionQueueWireV1> queues,
        List<TerminationExecutionBatchWireV1> batches,
        List<TerminationSettlementCashflowWireV1> cashflows,
        List<TerminationSettlementEntryWireV1> settlementEntries,
        String stateHash) {
      this.json = requireText(json, "termination store snapshot json");
      this.schemaVersion = schemaVersion;
      this.canonicalEncodingVersion = canonicalEncodingVersion;
      this.quotes =
          Collections.unmodifiableList(
              new ArrayList<TerminationLiquidityQuoteWireV1>(
                  Objects.requireNonNull(quotes, "quotes")));
      this.priceRecords =
          Collections.unmodifiableList(
              new ArrayList<TerminationPriceRecordWireV1>(
                  Objects.requireNonNull(priceRecords, "priceRecords")));
      this.plans =
          Collections.unmodifiableList(
              new ArrayList<TerminationExecutionPlanWireV1>(
                  Objects.requireNonNull(plans, "plans")));
      this.queues =
          Collections.unmodifiableList(
              new ArrayList<TerminationExecutionQueueWireV1>(
                  Objects.requireNonNull(queues, "queues")));
      this.batches =
          Collections.unmodifiableList(
              new ArrayList<TerminationExecutionBatchWireV1>(
                  Objects.requireNonNull(batches, "batches")));
      this.cashflows =
          Collections.unmodifiableList(
              new ArrayList<TerminationSettlementCashflowWireV1>(
                  Objects.requireNonNull(cashflows, "cashflows")));
      this.settlementEntries =
          Collections.unmodifiableList(
              new ArrayList<TerminationSettlementEntryWireV1>(
                  Objects.requireNonNull(settlementEntries, "settlementEntries")));
      this.stateHash = requireSha256Text(stateHash, "stateHash");
    }

    public String json() {
      return json;
    }

    public long schemaVersion() {
      return schemaVersion;
    }

    public long canonicalEncodingVersion() {
      return canonicalEncodingVersion;
    }

    public List<TerminationLiquidityQuoteWireV1> quotes() {
      return Collections.unmodifiableList(new ArrayList<TerminationLiquidityQuoteWireV1>(quotes));
    }

    public List<TerminationPriceRecordWireV1> priceRecords() {
      return Collections.unmodifiableList(
          new ArrayList<TerminationPriceRecordWireV1>(priceRecords));
    }

    public List<TerminationExecutionPlanWireV1> plans() {
      return Collections.unmodifiableList(new ArrayList<TerminationExecutionPlanWireV1>(plans));
    }

    public List<TerminationExecutionQueueWireV1> queues() {
      return Collections.unmodifiableList(new ArrayList<TerminationExecutionQueueWireV1>(queues));
    }

    public List<TerminationExecutionBatchWireV1> batches() {
      return Collections.unmodifiableList(new ArrayList<TerminationExecutionBatchWireV1>(batches));
    }

    public List<TerminationSettlementCashflowWireV1> cashflows() {
      return Collections.unmodifiableList(
          new ArrayList<TerminationSettlementCashflowWireV1>(cashflows));
    }

    public List<TerminationSettlementEntryWireV1> settlementEntries() {
      return Collections.unmodifiableList(
          new ArrayList<TerminationSettlementEntryWireV1>(settlementEntries));
    }

    public String stateHash() {
      return stateHash;
    }
  }

  /** 终止存储中命令与结果配对的不可变 wire DTO。 */
  public static final class TerminationSettlementEntryWireV1 {
    private final String json;
    private final TerminationSettlementCommandWireV1 command;
    private final TerminationSettlementResultWireV1 result;

    private TerminationSettlementEntryWireV1(
        String json,
        TerminationSettlementCommandWireV1 command,
        TerminationSettlementResultWireV1 result) {
      this.json = requireText(json, "termination settlement entry json");
      this.command = Objects.requireNonNull(command, "command");
      this.result = Objects.requireNonNull(result, "result");
    }

    public String json() {
      return json;
    }

    public TerminationSettlementCommandWireV1 command() {
      return command;
    }

    public TerminationSettlementResultWireV1 result() {
      return result;
    }
  }

  /** 终止存储七类子对象计数。 */
  public static final class TerminationStoreCountsV1 {
    private final long priceRecords;
    private final long plans;
    private final long settlementEntries;
    private final long queues;
    private final long batches;
    private final long cashflows;
    private final long quotes;

    private TerminationStoreCountsV1(
        long priceRecords,
        long plans,
        long settlementEntries,
        long queues,
        long batches,
        long cashflows,
        long quotes) {
      if (priceRecords < 0L
          || plans < 0L
          || settlementEntries < 0L
          || queues < 0L
          || batches < 0L
          || cashflows < 0L
          || quotes < 0L) {
        throw new IllegalArgumentException("termination store counts must be non-negative");
      }
      this.priceRecords = priceRecords;
      this.plans = plans;
      this.settlementEntries = settlementEntries;
      this.queues = queues;
      this.batches = batches;
      this.cashflows = cashflows;
      this.quotes = quotes;
    }

    public long priceRecords() {
      return priceRecords;
    }

    public long plans() {
      return plans;
    }

    public long settlementEntries() {
      return settlementEntries;
    }

    public long queues() {
      return queues;
    }

    public long batches() {
      return batches;
    }

    public long cashflows() {
      return cashflows;
    }

    public long quotes() {
      return quotes;
    }

    private boolean isZero() {
      return priceRecords == 0L
          && plans == 0L
          && settlementEntries == 0L
          && queues == 0L
          && batches == 0L
          && cashflows == 0L
          && quotes == 0L;
    }

    private boolean matches(TerminationStoreSnapshotWireV1 snapshot) {
      return priceRecords == snapshot.priceRecords().size()
          && plans == snapshot.plans().size()
          && settlementEntries == snapshot.settlementEntries().size()
          && queues == snapshot.queues().size()
          && batches == snapshot.batches().size()
          && cashflows == snapshot.cashflows().size()
          && quotes == snapshot.quotes().size();
    }
  }

  /** ABI119 终止事件域摘要和可选完整快照。 */
  public static final class TerminationEventStateViewV1 {
    private final TerminationStateDomainStatusV1 status;
    private final String stateHash;
    private final long count;
    private final String snapshotJson;
    private final TerminationEventSnapshotWireV1 snapshot;

    private TerminationEventStateViewV1(
        TerminationStateDomainStatusV1 status,
        String stateHash,
        long count,
        String snapshotJson,
        TerminationEventSnapshotWireV1 snapshot) {
      this.status = Objects.requireNonNull(status, "status");
      this.stateHash = stateHash;
      this.count = count;
      this.snapshotJson = snapshotJson;
      this.snapshot = snapshot;
    }

    public TerminationStateDomainStatusV1 status() {
      return status;
    }

    public Optional<String> stateHash() {
      return Optional.ofNullable(stateHash);
    }

    public long count() {
      return count;
    }

    public Optional<String> snapshotJson() {
      return Optional.ofNullable(snapshotJson);
    }

    public Optional<TerminationEventSnapshotWireV1> snapshot() {
      return Optional.ofNullable(snapshot);
    }
  }

  /** ABI119 终止存储摘要和可选完整快照。 */
  public static final class TerminationStoreStateViewV1 {
    private final TerminationStateDomainStatusV1 status;
    private final String stateHash;
    private final TerminationStoreCountsV1 counts;
    private final String snapshotJson;
    private final TerminationStoreSnapshotWireV1 snapshot;

    private TerminationStoreStateViewV1(
        TerminationStateDomainStatusV1 status,
        String stateHash,
        TerminationStoreCountsV1 counts,
        String snapshotJson,
        TerminationStoreSnapshotWireV1 snapshot) {
      this.status = Objects.requireNonNull(status, "status");
      this.stateHash = stateHash;
      this.counts = Objects.requireNonNull(counts, "counts");
      this.snapshotJson = snapshotJson;
      this.snapshot = snapshot;
    }

    public TerminationStateDomainStatusV1 status() {
      return status;
    }

    public Optional<String> stateHash() {
      return Optional.ofNullable(stateHash);
    }

    public TerminationStoreCountsV1 counts() {
      return counts;
    }

    public Optional<String> snapshotJson() {
      return Optional.ofNullable(snapshotJson);
    }

    public Optional<TerminationStoreSnapshotWireV1> snapshot() {
      return Optional.ofNullable(snapshot);
    }
  }

  /** ABI119 按幂等键查询到的结算命令与结果。 */
  public static final class TerminationSettlementQueryV1 {
    private final boolean found;
    private final TerminationSettlementCommandWireV1 command;
    private final TerminationSettlementResultWireV1 result;
    private final String commandJson;
    private final String resultJson;

    private TerminationSettlementQueryV1(
        boolean found,
        TerminationSettlementCommandWireV1 command,
        TerminationSettlementResultWireV1 result,
        String commandJson,
        String resultJson) {
      this.found = found;
      this.command = command;
      this.result = result;
      this.commandJson = commandJson;
      this.resultJson = resultJson;
    }

    public boolean found() {
      return found;
    }

    public Optional<TerminationSettlementCommandWireV1> command() {
      return Optional.ofNullable(command);
    }

    public Optional<TerminationSettlementResultWireV1> result() {
      return Optional.ofNullable(result);
    }

    public Optional<String> commandJson() {
      return Optional.ofNullable(commandJson);
    }

    public Optional<String> resultJson() {
      return Optional.ofNullable(resultJson);
    }
  }

  /** ABI119 按身份查询返回的强类型集合。 */
  public static final class TerminationStateQueryV1 {
    private final boolean eventRequested;
    private final TerminationEventWireV1 event;
    private final boolean priceRecordRequested;
    private final TerminationPriceRecordWireV1 priceRecord;
    private final boolean planRequested;
    private final TerminationExecutionPlanWireV1 plan;
    private final boolean quoteRequested;
    private final TerminationLiquidityQuoteWireV1 quote;
    private final TerminationSettlementQueryV1 settlement;
    private final boolean executionCollectionsPresent;
    private final List<TerminationExecutionQueueWireV1> queues;
    private final List<TerminationExecutionBatchWireV1> batches;
    private final List<TerminationSettlementCashflowWireV1> cashflows;

    private TerminationStateQueryV1(
        boolean eventRequested,
        TerminationEventWireV1 event,
        boolean priceRecordRequested,
        TerminationPriceRecordWireV1 priceRecord,
        boolean planRequested,
        TerminationExecutionPlanWireV1 plan,
        boolean quoteRequested,
        TerminationLiquidityQuoteWireV1 quote,
        TerminationSettlementQueryV1 settlement,
        boolean executionCollectionsPresent,
        List<TerminationExecutionQueueWireV1> queues,
        List<TerminationExecutionBatchWireV1> batches,
        List<TerminationSettlementCashflowWireV1> cashflows) {
      this.eventRequested = eventRequested;
      this.event = event;
      this.priceRecordRequested = priceRecordRequested;
      this.priceRecord = priceRecord;
      this.planRequested = planRequested;
      this.plan = plan;
      this.quoteRequested = quoteRequested;
      this.quote = quote;
      this.settlement = settlement;
      this.executionCollectionsPresent = executionCollectionsPresent;
      this.queues =
          Collections.unmodifiableList(
              new ArrayList<TerminationExecutionQueueWireV1>(
                  Objects.requireNonNull(queues, "queues")));
      this.batches =
          Collections.unmodifiableList(
              new ArrayList<TerminationExecutionBatchWireV1>(
                  Objects.requireNonNull(batches, "batches")));
      this.cashflows =
          Collections.unmodifiableList(
              new ArrayList<TerminationSettlementCashflowWireV1>(
                  Objects.requireNonNull(cashflows, "cashflows")));
    }

    public boolean eventRequested() {
      return eventRequested;
    }

    public Optional<TerminationEventWireV1> event() {
      return Optional.ofNullable(event);
    }

    public boolean priceRecordRequested() {
      return priceRecordRequested;
    }

    public Optional<TerminationPriceRecordWireV1> priceRecord() {
      return Optional.ofNullable(priceRecord);
    }

    public boolean planRequested() {
      return planRequested;
    }

    public Optional<TerminationExecutionPlanWireV1> plan() {
      return Optional.ofNullable(plan);
    }

    public boolean quoteRequested() {
      return quoteRequested;
    }

    public Optional<TerminationLiquidityQuoteWireV1> quote() {
      return Optional.ofNullable(quote);
    }

    public Optional<TerminationSettlementQueryV1> settlement() {
      return Optional.ofNullable(settlement);
    }

    public boolean executionCollectionsPresent() {
      return executionCollectionsPresent;
    }

    public List<TerminationExecutionQueueWireV1> queues() {
      return Collections.unmodifiableList(new ArrayList<TerminationExecutionQueueWireV1>(queues));
    }

    public List<TerminationExecutionBatchWireV1> batches() {
      return Collections.unmodifiableList(new ArrayList<TerminationExecutionBatchWireV1>(batches));
    }

    public List<TerminationSettlementCashflowWireV1> cashflows() {
      return Collections.unmodifiableList(
          new ArrayList<TerminationSettlementCashflowWireV1>(cashflows));
    }
  }

  /** ABI119 committed 终止状态的不可变强类型结果。 */
  public static final class TerminationStateResultV1 {
    private final ObservationV1 observation;
    private final long schemaVersion;
    private final TerminationEventStateViewV1 terminationEvents;
    private final TerminationStoreStateViewV1 terminationStore;
    private final String companyDayStateHash;
    private final TerminationStateQueryV1 query;
    private final String resultJson;

    private TerminationStateResultV1(
        ObservationV1 observation,
        long schemaVersion,
        TerminationEventStateViewV1 terminationEvents,
        TerminationStoreStateViewV1 terminationStore,
        String companyDayStateHash,
        TerminationStateQueryV1 query,
        String resultJson) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.schemaVersion = schemaVersion;
      this.terminationEvents = Objects.requireNonNull(terminationEvents, "terminationEvents");
      this.terminationStore = Objects.requireNonNull(terminationStore, "terminationStore");
      this.companyDayStateHash =
          companyDayStateHash == null
              ? null
              : requireSha256Text(companyDayStateHash, "companyDayStateHash");
      this.query = Objects.requireNonNull(query, "query");
      this.resultJson = requireText(resultJson, "resultJson");
    }

    public ObservationV1 observation() {
      return observation;
    }

    public long schemaVersion() {
      return schemaVersion;
    }

    public TerminationEventStateViewV1 terminationEvents() {
      return terminationEvents;
    }

    public TerminationStoreStateViewV1 terminationStore() {
      return terminationStore;
    }

    public Optional<String> companyDayStateHash() {
      return Optional.ofNullable(companyDayStateHash);
    }

    public TerminationStateQueryV1 query() {
      return query;
    }

    public String resultJson() {
      return resultJson;
    }
  }

  /** ABI119 请求中用于验证查询闭包的不可变上下文。 */
  private static final class TerminationStateRequestContext {
    private final String eventId;
    private final String priceRecordId;
    private final String planId;
    private final String quoteId;
    private final String accountId;
    private final String settlementKey;
    private final boolean includeSnapshots;

    private TerminationStateRequestContext(
        String eventId,
        String priceRecordId,
        String planId,
        String quoteId,
        String accountId,
        String settlementKey,
        boolean includeSnapshots) {
      this.eventId = eventId;
      this.priceRecordId = priceRecordId;
      this.planId = planId;
      this.quoteId = quoteId;
      this.accountId = accountId;
      this.settlementKey = settlementKey;
      this.includeSnapshots = includeSnapshots;
    }

    private String eventId() {
      return eventId;
    }

    private String priceRecordId() {
      return priceRecordId;
    }

    private String planId() {
      return planId;
    }

    private String quoteId() {
      return quoteId;
    }

    private String accountId() {
      return accountId;
    }

    private String settlementKey() {
      return settlementKey;
    }

    private boolean includeSnapshots() {
      return includeSnapshots;
    }
  }

  /** committed host view 中 side domain 的闭合状态。 */
  public enum SideDomainStatusV1 {
    AVAILABLE,
    EMPTY,
    STALE,
    UNAVAILABLE,
    UNBOUND
  }

  /** 公司日原子事务结果状态。 */
  public enum CompanyDayMutationStatusV1 {
    APPLIED,
    REPLAYED,
    CONFLICT,
    REJECTED
  }

  /** 公司日事务稳定拒绝原因。 */
  public enum CompanyDayReasonCodeV1 {
    GAME_DAY_MISMATCH,
    GAME_DAY_REGRESSED,
    CAPTURE_SEQUENCE_OUT_OF_ORDER,
    INCOMPLETE_OBSERVATION,
    BASELINE_NOT_READY,
    MARKET_COVERAGE_MISSING,
    UNEXPECTED_DELETION_MARKET,
    OVERLAPPING_MARKET_EVIDENCE,
    DUPLICATE_MARKET_OBSERVATION,
    MARKET_IDENTITY_CONFLICT,
    CATALOG_IDENTITY_MISMATCH,
    IDEMPOTENCY_CONFLICT,
    LIFECYCLE_REJECTED,
    SHUTDOWN_GAME_DAY_MISMATCH,
    SHUTDOWN_DAY_REGRESSED,
    SHUTDOWN_DAY_CONFLICT
  }

  /** 公司生命周期层原始变更状态。 */
  public enum CompanyLifecycleMutationStatusV1 {
    APPLIED,
    REPLAYED,
    CONFLICT,
    REJECTED
  }

  /** 公司生命周期层稳定原因码。 */
  public enum CompanyLifecycleReasonCodeV1 {
    COMPANY_REGISTERED,
    COMPANY_LISTED,
    OBSERVATION_UPDATED,
    QUALITY_DEGRADED,
    HISTORY_ADVANCED,
    OWNERSHIP_REVIEW_STARTED,
    OWNERSHIP_REVIEW_RESOLVED,
    MARKET_MISSING_CANDIDATE,
    MARKET_TOMBSTONE_CONFIRMED,
    MARKET_REBIRTH_CANDIDATE,
    MARKET_REBIRTH_CONFIRMED,
    MARKET_REPLACED,
    ENVIRONMENT_RESET,
    INSTRUMENT_SUSPENDED,
    DELIST_REVIEW_STARTED,
    INSTRUMENT_SETTLED,
    POLICY_CHANGED,
    SETTLED_MARKET_IGNORED,
    IDEMPOTENCY_CONFLICT,
    INVALID_OBSERVATION
  }

  /** 停产基线在本次公司日事务中的处置。 */
  public enum ShutdownBaselineDispositionV1 {
    UNCHANGED,
    APPLIED,
    REPLAYED
  }

  /** ABI114 成功结果；只转发 Rust 已提交的元数据。 */
  public static final class BootstrapHostRuntimeResultV1 {
    private final long handleId;
    private final ObservationV1 observation;
    private final long bootstrapVersion;
    private final String primaryInstrumentId;
    private final long marketCount;
    private final long accountCount;
    private final String configurationHash;
    private final String compositionHash;
    private final String bootstrapHash;

    private BootstrapHostRuntimeResultV1(
        long handleId,
        ObservationV1 observation,
        long bootstrapVersion,
        String primaryInstrumentId,
        long marketCount,
        long accountCount,
        String configurationHash,
        String compositionHash,
        String bootstrapHash) {
      if (handleId <= 0L || bootstrapVersion != 1L || marketCount <= 0L || accountCount <= 0L) {
        throw new IllegalArgumentException("bootstrap result counters are invalid");
      }
      this.handleId = handleId;
      this.observation = Objects.requireNonNull(observation, "observation");
      this.bootstrapVersion = bootstrapVersion;
      this.primaryInstrumentId = requireText(primaryInstrumentId, "primaryInstrumentId");
      this.marketCount = marketCount;
      this.accountCount = accountCount;
      this.configurationHash = requireSha256Text(configurationHash, "configurationHash");
      this.compositionHash = requireSha256Text(compositionHash, "compositionHash");
      this.bootstrapHash = requireSha256Text(bootstrapHash, "bootstrapHash");
    }

    public long handleId() {
      return handleId;
    }

    public ObservationV1 observation() {
      return observation;
    }

    public long bootstrapVersion() {
      return bootstrapVersion;
    }

    public String primaryInstrumentId() {
      return primaryInstrumentId;
    }

    public long marketCount() {
      return marketCount;
    }

    public long accountCount() {
      return accountCount;
    }

    public String configurationHash() {
      return configurationHash;
    }

    public String compositionHash() {
      return compositionHash;
    }

    public String bootstrapHash() {
      return bootstrapHash;
    }
  }

  /** ABI122 闭合宿主运行时快照结果。 */
  public static final class HostRuntimeSnapshotResultV1 {
    private final ObservationV1 observation;
    private final String revisionKey;
    private final String campaignStartConfigurationJson;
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
        String campaignStartConfigurationJson,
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
      this.campaignStartConfigurationJson = campaignStartConfigurationJson;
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

    public Optional<String> campaignStartConfigurationJson() {
      return Optional.ofNullable(campaignStartConfigurationJson);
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

  /** committed host market 中的单条报价快照；完整字段由 json() 无损保留。 */
  public static final class HostMarketQuoteViewV1 {
    private final String instrumentId;
    private final long tick;
    private final long dayId;
    private final String generationId;
    private final String snapshotHash;
    private final String json;

    private HostMarketQuoteViewV1(
        String instrumentId,
        long tick,
        long dayId,
        String generationId,
        String snapshotHash,
        String json) {
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.tick = tick;
      this.dayId = dayId;
      this.generationId = requireText(generationId, "generationId");
      this.snapshotHash = requireSha256Text(snapshotHash, "snapshotHash");
      this.json = requireText(json, "quote json");
    }

    public String instrumentId() {
      return instrumentId;
    }

    public long tick() {
      return tick;
    }

    public long dayId() {
      return dayId;
    }

    public String generationId() {
      return generationId;
    }

    public String snapshotHash() {
      return snapshotHash;
    }

    public String json() {
      return json;
    }
  }

  /** committed host market 视图；报价、预算消耗和原始 JSON 均不可变。 */
  public static final class HostMarketViewV1 {
    private final String primaryInstrumentId;
    private final long dayId;
    private final long tick;
    private final long ledgerTick;
    private final List<HostMarketQuoteViewV1> quotes;
    private final Map<String, Long> tickConsumed;
    private final Map<String, Long> dayConsumed;
    private final String json;

    private HostMarketViewV1(
        String primaryInstrumentId,
        long dayId,
        long tick,
        long ledgerTick,
        List<HostMarketQuoteViewV1> quotes,
        Map<String, Long> tickConsumed,
        Map<String, Long> dayConsumed,
        String json) {
      this.primaryInstrumentId = primaryInstrumentId;
      this.dayId = dayId;
      this.tick = tick;
      this.ledgerTick = ledgerTick;
      this.quotes =
          Collections.unmodifiableList(
              new ArrayList<HostMarketQuoteViewV1>(Objects.requireNonNull(quotes, "quotes")));
      this.tickConsumed =
          Collections.unmodifiableMap(
              new LinkedHashMap<String, Long>(
                  Objects.requireNonNull(tickConsumed, "tickConsumed")));
      this.dayConsumed =
          Collections.unmodifiableMap(
              new LinkedHashMap<String, Long>(Objects.requireNonNull(dayConsumed, "dayConsumed")));
      this.json = requireText(json, "market json");
    }

    public Optional<String> primaryInstrumentId() {
      return Optional.ofNullable(primaryInstrumentId);
    }

    public long dayId() {
      return dayId;
    }

    public long tick() {
      return tick;
    }

    public long ledgerTick() {
      return ledgerTick;
    }

    public List<HostMarketQuoteViewV1> quotes() {
      return quotes;
    }

    public Map<String, Long> tickConsumed() {
      return tickConsumed;
    }

    public Map<String, Long> dayConsumed() {
      return dayConsumed;
    }

    public String json() {
      return json;
    }
  }

  /** 单个 committed side domain 的严格状态视图。 */
  public static final class HostSideDomainViewV1 {
    private final SideDomainStatusV1 status;
    private final String stateHash;
    private final String snapshotJson;
    private final Long itemCount;
    private final String reasonCode;
    private final String json;

    private HostSideDomainViewV1(
        SideDomainStatusV1 status,
        String stateHash,
        String snapshotJson,
        Long itemCount,
        String reasonCode,
        String json) {
      this.status = Objects.requireNonNull(status, "status");
      this.stateHash = stateHash;
      this.snapshotJson = snapshotJson;
      this.itemCount = itemCount;
      this.reasonCode = reasonCode;
      this.json = requireText(json, "side domain json");
    }

    public SideDomainStatusV1 status() {
      return status;
    }

    public Optional<String> stateHash() {
      return Optional.ofNullable(stateHash);
    }

    public Optional<String> snapshotJson() {
      return Optional.ofNullable(snapshotJson);
    }

    public OptionalLong itemCount() {
      return itemCount == null ? OptionalLong.empty() : OptionalLong.of(itemCount.longValue());
    }

    public Optional<String> reasonCode() {
      return Optional.ofNullable(reasonCode);
    }

    public String json() {
      return json;
    }

    public boolean isBound() {
      return status != SideDomainStatusV1.UNBOUND;
    }
  }

  /** ABI115 的十个 side domain 状态。 */
  public static final class HostSideDomainsViewV1 {
    private final HostSideDomainViewV1 productCatalog;
    private final HostSideDomainViewV1 productQuotes;
    private final HostSideDomainViewV1 fundRuntime;
    private final HostSideDomainViewV1 dividendRuntime;
    private final HostSideDomainViewV1 campaignStartConfiguration;
    private final HostSideDomainViewV1 companyLifecycle;
    private final HostSideDomainViewV1 companyDay;
    private final HostSideDomainViewV1 industryDisruption;
    private final HostSideDomainViewV1 terminationEvents;
    private final HostSideDomainViewV1 terminationStore;
    private final String json;

    private HostSideDomainsViewV1(
        HostSideDomainViewV1 productCatalog,
        HostSideDomainViewV1 productQuotes,
        HostSideDomainViewV1 fundRuntime,
        HostSideDomainViewV1 dividendRuntime,
        HostSideDomainViewV1 campaignStartConfiguration,
        HostSideDomainViewV1 companyLifecycle,
        HostSideDomainViewV1 companyDay,
        HostSideDomainViewV1 industryDisruption,
        HostSideDomainViewV1 terminationEvents,
        HostSideDomainViewV1 terminationStore,
        String json) {
      this.productCatalog = Objects.requireNonNull(productCatalog, "productCatalog");
      this.productQuotes = Objects.requireNonNull(productQuotes, "productQuotes");
      this.fundRuntime = Objects.requireNonNull(fundRuntime, "fundRuntime");
      this.dividendRuntime = Objects.requireNonNull(dividendRuntime, "dividendRuntime");
      this.campaignStartConfiguration =
          Objects.requireNonNull(campaignStartConfiguration, "campaignStartConfiguration");
      this.companyLifecycle = Objects.requireNonNull(companyLifecycle, "companyLifecycle");
      this.companyDay = Objects.requireNonNull(companyDay, "companyDay");
      this.industryDisruption = Objects.requireNonNull(industryDisruption, "industryDisruption");
      this.terminationEvents = Objects.requireNonNull(terminationEvents, "terminationEvents");
      this.terminationStore = Objects.requireNonNull(terminationStore, "terminationStore");
      this.json = requireText(json, "side domains json");
    }

    public HostSideDomainViewV1 productCatalog() {
      return productCatalog;
    }

    public HostSideDomainViewV1 productQuotes() {
      return productQuotes;
    }

    public HostSideDomainViewV1 fundRuntime() {
      return fundRuntime;
    }

    public HostSideDomainViewV1 dividendRuntime() {
      return dividendRuntime;
    }

    public HostSideDomainViewV1 campaignStartConfiguration() {
      return campaignStartConfiguration;
    }

    public HostSideDomainViewV1 companyLifecycle() {
      return companyLifecycle;
    }

    public HostSideDomainViewV1 companyDay() {
      return companyDay;
    }

    public HostSideDomainViewV1 industryDisruption() {
      return industryDisruption;
    }

    public HostSideDomainViewV1 terminationEvents() {
      return terminationEvents;
    }

    public HostSideDomainViewV1 terminationStore() {
      return terminationStore;
    }

    public String json() {
      return json;
    }
  }

  /** ABI115 committed host view 的完整不可变结果。 */
  public static final class CommittedHostViewResultV1 {
    private final int schemaVersion;
    private final ObservationV1 observation;
    private final String runtimeStateHash;
    private final HostMarketViewV1 market;
    private final CashTradingAccountReadViewV1 account;
    private final CashTradingOrderReadViewV1 orders;
    private final RiskReadResultV1 risk;
    private final HostSideDomainsViewV1 sideDomains;
    private final String marketJson;
    private final String accountJson;
    private final String ordersJson;
    private final String riskJson;
    private final String sideDomainsJson;

    private CommittedHostViewResultV1(
        int schemaVersion,
        ObservationV1 observation,
        String runtimeStateHash,
        HostMarketViewV1 market,
        CashTradingAccountReadViewV1 account,
        CashTradingOrderReadViewV1 orders,
        RiskReadResultV1 risk,
        HostSideDomainsViewV1 sideDomains,
        String marketJson,
        String accountJson,
        String ordersJson,
        String riskJson,
        String sideDomainsJson) {
      if (schemaVersion != 1) {
        throw new IllegalArgumentException("schemaVersion must be 1");
      }
      this.schemaVersion = schemaVersion;
      this.observation = Objects.requireNonNull(observation, "observation");
      this.runtimeStateHash = requireSha256Text(runtimeStateHash, "runtimeStateHash");
      this.market = Objects.requireNonNull(market, "market");
      this.account = Objects.requireNonNull(account, "account");
      this.orders = Objects.requireNonNull(orders, "orders");
      this.risk = Objects.requireNonNull(risk, "risk");
      this.sideDomains = Objects.requireNonNull(sideDomains, "sideDomains");
      this.marketJson = requireText(marketJson, "marketJson");
      this.accountJson = requireText(accountJson, "accountJson");
      this.ordersJson = requireText(ordersJson, "ordersJson");
      this.riskJson = requireText(riskJson, "riskJson");
      this.sideDomainsJson = requireText(sideDomainsJson, "sideDomainsJson");
    }

    public int schemaVersion() {
      return schemaVersion;
    }

    public ObservationV1 observation() {
      return observation;
    }

    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    public HostMarketViewV1 market() {
      return market;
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

    public HostSideDomainsViewV1 sideDomains() {
      return sideDomains;
    }

    public String marketJson() {
      return marketJson;
    }

    public String accountJson() {
      return accountJson;
    }

    public String ordersJson() {
      return ordersJson;
    }

    public String riskJson() {
      return riskJson;
    }

    public String sideDomainsJson() {
      return sideDomainsJson;
    }
  }

  /** ABI116 公司日原子观察的严格结果。 */
  public static final class CompanyDayResultV1 {
    private final ObservationV1 observation;
    private final CompanyDayMutationStatusV1 status;
    private final CompanyDayReasonCodeV1 reasonCode;
    private final CompanyLifecycleMutationStatusV1 lifecycleStatus;
    private final CompanyLifecycleReasonCodeV1 lifecycleReasonCode;
    private final ShutdownBaselineDispositionV1 shutdownBaseline;
    private final List<String> eventKeys;
    private final String snapshotJson;
    private final String snapshotStateHash;
    private final String lifecycleSnapshotJson;
    private final String lifecycleStateHash;
    private final String shutdownBaselineJson;
    private final String shutdownBaselineStateHash;
    private final long shutdownLastGameDay;
    private final long shutdownFacilityCount;

    private CompanyDayResultV1(
        ObservationV1 observation,
        CompanyDayMutationStatusV1 status,
        CompanyDayReasonCodeV1 reasonCode,
        CompanyLifecycleMutationStatusV1 lifecycleStatus,
        CompanyLifecycleReasonCodeV1 lifecycleReasonCode,
        ShutdownBaselineDispositionV1 shutdownBaseline,
        List<String> eventKeys,
        String snapshotJson,
        String snapshotStateHash,
        String lifecycleSnapshotJson,
        String lifecycleStateHash,
        String shutdownBaselineJson,
        String shutdownBaselineStateHash,
        long shutdownLastGameDay,
        long shutdownFacilityCount) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.status = Objects.requireNonNull(status, "status");
      this.reasonCode = reasonCode;
      this.lifecycleStatus = lifecycleStatus;
      this.lifecycleReasonCode = lifecycleReasonCode;
      this.shutdownBaseline = Objects.requireNonNull(shutdownBaseline, "shutdownBaseline");
      this.eventKeys =
          Collections.unmodifiableList(
              new ArrayList<String>(Objects.requireNonNull(eventKeys, "eventKeys")));
      this.snapshotJson = requireText(snapshotJson, "snapshotJson");
      this.snapshotStateHash = requireSha256Text(snapshotStateHash, "snapshotStateHash");
      this.lifecycleSnapshotJson = requireText(lifecycleSnapshotJson, "lifecycleSnapshotJson");
      this.lifecycleStateHash = requireSha256Text(lifecycleStateHash, "lifecycleStateHash");
      this.shutdownBaselineJson = requireText(shutdownBaselineJson, "shutdownBaselineJson");
      this.shutdownBaselineStateHash =
          requireSha256Text(shutdownBaselineStateHash, "shutdownBaselineStateHash");
      if (shutdownLastGameDay < -1L || shutdownFacilityCount < 0L) {
        throw new IllegalArgumentException("shutdown baseline counters are invalid");
      }
      this.shutdownLastGameDay = shutdownLastGameDay;
      this.shutdownFacilityCount = shutdownFacilityCount;
    }

    public ObservationV1 observation() {
      return observation;
    }

    public CompanyDayMutationStatusV1 status() {
      return status;
    }

    public CompanyDayReasonCodeV1 reasonCode() {
      return reasonCode;
    }

    public Optional<CompanyDayReasonCodeV1> reasonCodeOptional() {
      return Optional.ofNullable(reasonCode);
    }

    public CompanyLifecycleMutationStatusV1 lifecycleStatus() {
      return lifecycleStatus;
    }

    public Optional<CompanyLifecycleMutationStatusV1> lifecycleStatusOptional() {
      return Optional.ofNullable(lifecycleStatus);
    }

    public CompanyLifecycleReasonCodeV1 lifecycleReasonCode() {
      return lifecycleReasonCode;
    }

    public Optional<CompanyLifecycleReasonCodeV1> lifecycleReasonCodeOptional() {
      return Optional.ofNullable(lifecycleReasonCode);
    }

    public ShutdownBaselineDispositionV1 shutdownBaseline() {
      return shutdownBaseline;
    }

    public List<String> eventKeys() {
      return eventKeys;
    }

    public String snapshotJson() {
      return snapshotJson;
    }

    public String snapshotStateHash() {
      return snapshotStateHash;
    }

    public String lifecycleSnapshotJson() {
      return lifecycleSnapshotJson;
    }

    public String lifecycleStateHash() {
      return lifecycleStateHash;
    }

    public String shutdownBaselineJson() {
      return shutdownBaselineJson;
    }

    public String shutdownBaselineStateHash() {
      return shutdownBaselineStateHash;
    }

    public long shutdownLastGameDay() {
      return shutdownLastGameDay;
    }

    public long shutdownFacilityCount() {
      return shutdownFacilityCount;
    }
  }

  /** 一条公司生命周期命令的已验证结果；snapshot 为 Rust typed wire 映射的不可变值。 */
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

  /** 强类型 canonical 快照结果。 */
  public static final class SnapshotResultV1 {
    private final ObservationV1 observation;
    private final String snapshotJson;
    private final String runtimeStateHash;
    private final boolean extendedMetadata;
    private final boolean marketMetadata;
    private final String marketStateHash;
    private final String marketStateJson;
    private final String primaryInstrumentId;
    private final String bootstrapHash;
    private final String productCatalogJson;
    private final String productQuoteJson;
    private final String fundRuntimeJson;
    private final String dividendRuntimeJson;
    private final String campaignStartConfigurationJson;
    private final String companyDayJson;
    private final String companyLifecycleJson;
    private final String companyCatalogJson;
    private final String terminationEventsJson;
    private final String terminationStoreJson;

    /** 旧七字段元数据构造入口，保持原有结果形状。 */
    private SnapshotResultV1(
        ObservationV1 observation,
        String snapshotJson,
        String runtimeStateHash,
        String productCatalogJson,
        String productQuoteJson,
        String fundRuntimeJson,
        String dividendRuntimeJson,
        String companyLifecycleJson) {
      this(
          observation,
          snapshotJson,
          runtimeStateHash,
          false,
          false,
          null,
          null,
          null,
          null,
          productCatalogJson,
          productQuoteJson,
          fundRuntimeJson,
          dividendRuntimeJson,
          null,
          null,
          companyLifecycleJson,
          null,
          null,
          null);
    }

    private SnapshotResultV1(
        ObservationV1 observation,
        String snapshotJson,
        String runtimeStateHash,
        boolean extendedMetadata,
        boolean marketMetadata,
        String marketStateHash,
        String marketStateJson,
        String primaryInstrumentId,
        String bootstrapHash,
        String productCatalogJson,
        String productQuoteJson,
        String fundRuntimeJson,
        String dividendRuntimeJson,
        String campaignStartConfigurationJson,
        String companyDayJson,
        String companyLifecycleJson,
        String companyCatalogJson,
        String terminationEventsJson,
        String terminationStoreJson) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.snapshotJson = requireText(snapshotJson, "snapshotJson");
      this.runtimeStateHash = requireText(runtimeStateHash, "runtimeStateHash");
      this.extendedMetadata = extendedMetadata;
      this.marketMetadata = marketMetadata;
      this.marketStateHash = marketStateHash;
      this.marketStateJson = marketStateJson;
      if (marketMetadata != (marketStateHash != null)
          || marketMetadata != (marketStateJson != null)) {
        throw new IllegalArgumentException("market metadata fields must be present as one pair");
      }
      this.primaryInstrumentId = primaryInstrumentId;
      this.bootstrapHash = bootstrapHash;
      this.productCatalogJson = productCatalogJson;
      this.productQuoteJson = productQuoteJson;
      this.fundRuntimeJson = fundRuntimeJson;
      this.dividendRuntimeJson = dividendRuntimeJson;
      this.campaignStartConfigurationJson = campaignStartConfigurationJson;
      this.companyDayJson = companyDayJson;
      this.companyLifecycleJson = companyLifecycleJson;
      this.companyCatalogJson = companyCatalogJson;
      this.terminationEventsJson = terminationEventsJson;
      this.terminationStoreJson = terminationStoreJson;
    }

    public ObservationV1 observation() {
      return observation;
    }

    /**
     * 返回非空 canonical snapshot JSON。 不变量：必须与 observation 的 generation/state hash 一致。 本层只校验顶层
     * envelope，嵌套领域 schema 仍由 Rust owner 负责。
     */
    public String snapshotJson() {
      return snapshotJson;
    }

    /** 返回核心 runtime canonical JSON 自身绑定的哈希。 */
    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    /** 返回与 observation 绑定的 committed 状态哈希。 */
    public String committedStateHash() {
      return observation.stateHash();
    }

    /** 返回可直接交给 Rust RESTORE 的 committed 请求信封。 */
    public String committedRestoreRequestJson() {
      return committedRestoreRequest(this);
    }

    /** 判断元数据是否来自新十三字段 schema。 */
    public boolean hasExtendedMetadata() {
      return extendedMetadata;
    }

    /** 判断元数据是否绑定单一 committed 市场会话 owner。 */
    public boolean hasMarketMetadata() {
      return marketMetadata;
    }

    /** 返回 committed 市场 owner 的规范哈希；旧元数据为空。 */
    public Optional<String> marketStateHash() {
      return Optional.ofNullable(marketStateHash);
    }

    /** 返回 committed 市场 owner 的 canonical JSON；旧元数据为空。 */
    public Optional<String> marketStateJson() {
      return Optional.ofNullable(marketStateJson);
    }

    /** 返回宿主 bootstrap 主标的；旧元数据为空。 */
    public Optional<String> primaryInstrumentId() {
      return Optional.ofNullable(primaryInstrumentId);
    }

    /** 返回宿主 bootstrap 摘要；旧元数据为空。 */
    public Optional<String> bootstrapHash() {
      return Optional.ofNullable(bootstrapHash);
    }

    /** 返回与同一 sequence 绑定的可选产品目录 canonical JSON。 */
    public Optional<String> productCatalogJson() {
      return Optional.ofNullable(productCatalogJson);
    }

    /** 返回与同一 sequence 绑定的可选商品报价 canonical JSON。 */
    public Optional<String> productQuoteJson() {
      return Optional.ofNullable(productQuoteJson);
    }

    /** 返回与同一 sequence 绑定的可选基金 runtime canonical JSON。 */
    public Optional<String> fundRuntimeJson() {
      return Optional.ofNullable(fundRuntimeJson);
    }

    /** 返回与同一 sequence 绑定的可选 NPC 分红 runtime canonical JSON。 */
    public Optional<String> dividendRuntimeJson() {
      return Optional.ofNullable(dividendRuntimeJson);
    }

    /** 返回与同一 sequence 绑定的冻结开局配置 canonical JSON。 */
    public Optional<String> campaignStartConfigurationJson() {
      return Optional.ofNullable(campaignStartConfigurationJson);
    }

    /** 返回与同一 sequence 绑定的可选公司日组合 canonical JSON。 */
    public Optional<String> companyDayJson() {
      return Optional.ofNullable(companyDayJson);
    }

    /** 返回与同一 sequence 绑定的可选公司生命周期 canonical JSON。 */
    public Optional<String> companyLifecycleJson() {
      return Optional.ofNullable(companyLifecycleJson);
    }

    /** 返回与同一 sequence 绑定的可选公司目录 canonical JSON。 */
    public Optional<String> companyCatalogJson() {
      return Optional.ofNullable(companyCatalogJson);
    }

    /** 返回与同一 sequence 绑定的可选终止事件 canonical JSON。 */
    public Optional<String> terminationEventsJson() {
      return Optional.ofNullable(terminationEventsJson);
    }

    /** 返回与同一 sequence 绑定的可选终止账本 canonical JSON。 */
    public Optional<String> terminationStoreJson() {
      return Optional.ofNullable(terminationStoreJson);
    }

    /**
     * 判断指定账户是否已提交某笔账本交易。
     *
     * @param accountId 账户身份
     * @param transactionId 交易身份
     * @return 已在活跃账本中找到时为 {@code true}
     */
    public boolean hasCommittedTransaction(String accountId, String transactionId) {
      return containsCommittedTransaction(
          snapshotJson,
          requireText(accountId, "accountId"),
          requireText(transactionId, "transactionId"));
    }
  }

  /** ABI120 单 key committed snapshot 导出结果。 */
  public static final class CommittedSnapshotExportResultV1 {
    private final ObservationV1 observation;
    private final String singleKeySnapshot;
    private final CommittedSnapshotMetadataV1 metadata;

    private CommittedSnapshotExportResultV1(
        ObservationV1 observation, String singleKeySnapshot, CommittedSnapshotMetadataV1 metadata) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.singleKeySnapshot = requireText(singleKeySnapshot, "singleKeySnapshot");
      this.metadata = Objects.requireNonNull(metadata, "metadata");
    }

    public ObservationV1 observation() {
      return observation;
    }

    public String singleKeySnapshot() {
      return singleKeySnapshot;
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

  /** 仅处理值类型、用于构造确定性请求的 JSON writer。 */
  static final class JsonWrite {
    private JsonWrite() {}

    static String write(Object value) {
      return LiveRuntimeJsonWriteV1.write(value);
    }
  }

  private static final class ProductCatalogJson {
    private final String source;
    private final String stateHash;
    private final int schemaVersion;

    private ProductCatalogJson(String source, String stateHash, int schemaVersion) {
      this.source = source;
      this.stateHash = stateHash;
      this.schemaVersion = schemaVersion;
    }
  }

  /** 一次可重试的传输调用。 */
  @FunctionalInterface
  private interface Invocation {
    String call();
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
