/*
 * 文件职责：把 NPC 股票退市终止的 UI 入口适配到同一 Rust live handle 的 ABI118 写命令与 ABI119 committed 查询。
 * 输入输出：输入为 owner 线程 live client、玩家账户、标的和稳定 UI 幂等键；输出为既有 TerminationSettlementResultV1。
 * 不变量：不读取或写入 Java 终止业务状态；每个写命令使用当前 generation/sequence，并在提交后校验 observation；
 * 成功结果只从 Rust committed 的 settlement、batch、cashflow、queue、plan、price record 与 quote 严格重建。
 * 失败语义：REPLAYED/DEFERRED/REJECTED/CONFLICT/RECOVERY_REQUIRED 映射为现有结果；未知、缺失或畸形响应 fail closed。
 * 线程与生命周期：所有调用必须在创建适配器时的 owner 线程执行；适配器不持有 observation、结算进度或业务缓存。
 * 已知风险：ABI118 的 quote 与 settlement command 需要宿主构造规范 JSON 及市场证据哈希；本类只执行协议编码与闭包校验。
 * 最近修改：2026-12-21。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.sectorbourse.adapters.persistence.memory.CompanyLifecycleSnapshotCodec;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.equity.EquityInstrumentIdentityV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.settlement.SettlementCashflowV1;
import org.sectorbourse.contracts.settlement.SettlementHashV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionBatchStatusV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionBatchV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionQueueV1;
import org.sectorbourse.contracts.settlement.TerminationFeePolicyV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteStatusV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteV1;
import org.sectorbourse.contracts.settlement.TerminationMedianRuleV1;
import org.sectorbourse.contracts.settlement.TerminationPriceReasonCodeV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordV1;
import org.sectorbourse.contracts.settlement.TerminationPriceSampleStatusV1;
import org.sectorbourse.contracts.settlement.TerminationPriceSampleV1;
import org.sectorbourse.contracts.settlement.TerminationPriceStatusV1;
import org.sectorbourse.contracts.settlement.TerminationQueueStatusV1;
import org.sectorbourse.contracts.settlement.TerminationReferenceBasisV1;
import org.sectorbourse.contracts.settlement.TerminationReferencePricePolicyV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementCommandV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementReasonCodeV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementStatusV1;
import org.sectorbourse.contracts.settlement.TerminationValueKindV1;

/** 同一 live handle 上 NPC 终止结算的唯一宿主适配器。 */
public final class RustNpcTerminationHostV1 {
  private static final int MAX_ACCOUNT_LENGTH = 64;
  private static final int MAX_INSTRUMENT_LENGTH = 128;
  private static final int MAX_IDEMPOTENCY_LENGTH = 96;
  private static final long OFFICIAL_CLOSE_WINDOW_DAYS = 10L;
  private static final long QUOTE_LIFETIME_TICKS = 100L;

  private static final String EVENT_ID_DOMAIN = "npc-termination-event";
  private static final String BUDGET_POLICY_ID = "sxb-termination-budget-v1";
  private static final String LIQUIDITY_POLICY_DOMAIN = "sxb-termination-liquidity-v1";
  private static final String QUOTE_ID_DOMAIN = "termination-liquidity-quote";
  private static final String QUOTE_IDEMPOTENCY_DOMAIN = "termination-liquidity-quote-idem";

  private static final TerminationFeePolicyV1 FEE_POLICY =
      new TerminationFeePolicyV1(
          "sxb-termination-fee-v1",
          1,
          RatePpm.ofUnitInterval(0L),
          Money.zero(),
          RateBps.ofMinorUnits(0L));

  private static final TerminationReferencePricePolicyV1 PRICE_POLICY =
      TerminationReferencePricePolicyV1.stockDefaultV1(
          "sxb-stock-termination-v1", 1, Price.ofRaw(1L));

  private static final String BUDGET_POLICY_HASH =
      SettlementHashV1.derivedId(BUDGET_POLICY_ID, "v1");

  private static final String LIQUIDITY_POLICY_HASH =
      SettlementHashV1.derivedId(LIQUIDITY_POLICY_DOMAIN, "v1");

  private final LiveRuntimeClientV1 client;
  private final String accountId;
  private final Thread ownerThread;

  /**
   * 创建绑定到当前 owner 线程与 Rust handle 的终止适配器。
   *
   * @param client 已打开且由当前线程独占的 live runtime 客户端
   * @param accountId 玩家账户身份
   */
  public RustNpcTerminationHostV1(LiveRuntimeClientV1 client, String accountId) {
    this.client = Objects.requireNonNull(client, "client");
    this.accountId = requireIdentifier(accountId, "accountId", MAX_ACCOUNT_LENGTH);
    this.ownerThread = Thread.currentThread();
    client.handleId();
    client.observation();
  }

  /**
   * 为指定股票执行一次完整 NPC 纯现金终止结算。
   *
   * @param instrumentId 已退市待结算股票身份
   * @param idempotencyKey 稳定 UI 尝试身份
   * @return 已应用、重放、递延、拒绝、冲突或需要恢复的结果
   */
  public TerminationSettlementResultV1 settle(String instrumentId, String idempotencyKey) {
    requireOwnerThread();
    String requiredInstrumentId =
        requireIdentifier(instrumentId, "instrumentId", MAX_INSTRUMENT_LENGTH);
    String requiredIdempotencyKey =
        requireIdentifier(idempotencyKey, "idempotencyKey", MAX_IDEMPOTENCY_LENGTH);
    try {
      LiveRuntimeClientV1.ObservationV1 initial = client.observation();
      LiveRuntimeClientV1.TerminationStateResultV1 existing =
          readTerminationState(initial, null, null, null, requiredIdempotencyKey);
      requireUnchanged(initial, existing.observation());
      LiveRuntimeClientV1.TerminationSettlementQueryV1 settlementQuery =
          existing
              .query()
              .settlement()
              .orElseThrow(
                  () -> new CommittedStateException("termination=settlement-query-missing"));
      if (settlementQuery.found()) {
        return replayCommittedSettlement(
            initial,
            settlementQuery,
            requiredAccountId(),
            requiredInstrumentId,
            requiredIdempotencyKey);
      }
      return executeNewSettlement(initial, requiredInstrumentId, requiredIdempotencyKey);
    } catch (ArithmeticException overflow) {
      return TerminationSettlementResultV1.rejected(TerminationSettlementReasonCodeV1.OVERFLOW);
    } catch (PreconditionFailure failure) {
      return failure.result;
    } catch (MappedResultException failure) {
      return failure.result;
    } catch (FenceViolationException stale) {
      return TerminationSettlementResultV1.rejected(
          TerminationSettlementReasonCodeV1.STALE_GENERATION);
    } catch (CommittedStateException invalidCommitted) {
      return TerminationSettlementResultV1.recoveryRequired(invalidCommitted.getMessage());
    } catch (IllegalArgumentException invalidCommitted) {
      return TerminationSettlementResultV1.recoveryRequired("termination=committed-state-invalid");
    } catch (LiveRuntimeClientException failure) {
      TerminationSettlementResultV1 mapped = mapClientFailure(failure, null);
      if (mapped != null) {
        return mapped;
      }
      throw failure;
    }
  }

  private TerminationSettlementResultV1 replayCommittedSettlement(
      LiveRuntimeClientV1.ObservationV1 initial,
      LiveRuntimeClientV1.TerminationSettlementQueryV1 settlementQuery,
      String accountId,
      String instrumentId,
      String idempotencyKey) {
    LiveRuntimeClientV1.TerminationSettlementCommandWireV1 storedCommand =
        settlementQuery
            .command()
            .orElseThrow(() -> new CommittedStateException("termination=command-missing"));
    String storedCommandJson =
        settlementQuery
            .commandJson()
            .orElseThrow(() -> new CommittedStateException("termination=command-json-missing"));
    if (!accountId.equals(storedCommand.accountId())
        || !instrumentId.equals(storedCommand.instrumentId())
        || !idempotencyKey.equals(storedCommand.idempotencyKey())) {
      return TerminationSettlementResultV1.conflict();
    }
    LiveRuntimeClientV1.TerminationCommandResultV1 commandResult =
        runTerminationCommand(
            initial,
            LiveRuntimeClientV1.TerminationActionV1.SETTLE,
            Collections.singletonMap("commandJson", storedCommandJson),
            "SETTLE");
    if (commandResult.status() != LiveRuntimeClientV1.TerminationCommandStatusV1.REPLAYED) {
      throw new CommittedStateException("termination=replay-status-mismatch");
    }
    LiveRuntimeClientV1.TerminationSettleCommandResultV1 payload =
        requireSettlePayload(commandResult);
    if (payload.status() != LiveRuntimeClientV1.TerminationSettlementStatusV1.REPLAYED) {
      throw new CommittedStateException("termination=replay-inner-status-mismatch");
    }
    String priceRecordId =
        payload
            .cashflow()
            .map(LiveRuntimeClientV1.TerminationSettlementCashflowWireV1::terminationPriceRecordId)
            .orElseThrow(() -> new CommittedStateException("termination=replay-cashflow-missing"));
    LiveRuntimeClientV1.TerminationStateResultV1 committed =
        readTerminationState(
            commandResult.observation(),
            priceRecordId,
            storedCommand.planId(),
            storedCommand.quoteId(),
            idempotencyKey);
    requireUnchanged(commandResult.observation(), committed.observation());
    return convertCommittedResult(
        committed, storedCommandJson, payload, TerminationSettlementStatusV1.REPLAYED);
  }

  private TerminationSettlementResultV1 executeNewSettlement(
      LiveRuntimeClientV1.ObservationV1 initial, String instrumentId, String idempotencyKey) {
    LiveRuntimeClientV1.CommittedHostViewResultV1 hostView =
        client.readCommittedHostView(requiredAccountId(), initial.sequence());
    requireUnchanged(initial, hostView.observation());
    CompanyContext company = resolveCompany(hostView, instrumentId);
    MarketContext market = resolveMarket(hostView, instrumentId);

    String eventKey = idempotencyKey + "-event-" + market.dayId + "-" + market.ledgerTick;
    String eventId =
        SettlementHashV1.derivedId(
            EVENT_ID_DOMAIN, eventKey + "|" + company.companyId + "|" + instrumentId);
    Map<String, Object> recordEvent = new LinkedHashMap<String, Object>();
    recordEvent.put("eventId", eventId);
    recordEvent.put("idempotencyKey", eventKey);
    recordEvent.put("companyId", company.companyId);
    recordEvent.put("instrumentId", instrumentId);
    recordEvent.put("kind", "STOCK_DELIST");
    recordEvent.put("gameDay", Long.valueOf(market.dayId));
    recordEvent.put("companyStateHash", company.stateHash);
    recordEvent.put("sourceEvidenceHash", company.stateHash);
    recordEvent.put("feePolicyHash", FEE_POLICY.feePolicyHash());
    recordEvent.put("terminationFeeMinorUnits", Long.valueOf(FEE_POLICY.fixedFee().minorUnits()));
    LiveRuntimeClientV1.TerminationCommandResultV1 recorded =
        runTerminationCommand(
            initial,
            LiveRuntimeClientV1.TerminationActionV1.RECORD_EVENT,
            recordEvent,
            "RECORD_EVENT");
    LiveRuntimeClientV1.TerminationRecordEventResultV1 recordEventResult =
        requireRecordEventPayload(recorded);
    LiveRuntimeClientV1.TerminationEventWireV1 event = recordEventResult.event();
    verifyEvent(
        event,
        eventId,
        eventKey,
        company.companyId,
        instrumentId,
        market.dayId,
        company.stateHash,
        FEE_POLICY);

    LiveRuntimeClientV1.TerminationCommandResultV1 priced =
        runTerminationCommand(
            recorded.observation(),
            LiveRuntimeClientV1.TerminationActionV1.EVALUATE_PRICE,
            priceEvaluationBody(eventId, instrumentId, market),
            "EVALUATE_PRICE");
    LiveRuntimeClientV1.TerminationEvaluatePriceResultV1 priceResult =
        requireEvaluatePricePayload(priced);
    if (priceResult.outcome() == LiveRuntimeClientV1.TerminationPriceRecordOutcomeV1.REJECTED) {
      return TerminationSettlementResultV1.rejected(
          TerminationSettlementReasonCodeV1.PRICE_RECORD_MISMATCH);
    }
    LiveRuntimeClientV1.TerminationPriceRecordWireV1 recordWire =
        priceResult
            .priceRecord()
            .orElseThrow(() -> new CommittedStateException("termination=price-record-missing"));
    if (priceResult.outcome() == LiveRuntimeClientV1.TerminationPriceRecordOutcomeV1.DEFERRED
        || recordWire.status() == LiveRuntimeClientV1.TerminationPriceStatusV1.DEFERRED) {
      return TerminationSettlementResultV1.deferred(TerminationSettlementReasonCodeV1.NO_LIQUIDITY);
    }
    if (recordWire.status() != LiveRuntimeClientV1.TerminationPriceStatusV1.CERTIFIED) {
      return TerminationSettlementResultV1.rejected(
          TerminationSettlementReasonCodeV1.PRICE_RECORD_MISMATCH);
    }
    TerminationPriceRecordV1 priceRecord = toPriceRecord(recordWire);

    LiveRuntimeClientV1.TerminationCommandResultV1 planned =
        runTerminationCommand(
            priced.observation(),
            LiveRuntimeClientV1.TerminationActionV1.ISSUE_PLAN,
            planBody(eventId, priceRecord.recordId(), market.ledgerTick),
            "ISSUE_PLAN");
    LiveRuntimeClientV1.TerminationIssuePlanResultV1 planResult = requireIssuePlanPayload(planned);
    if (planResult.outcome() == LiveRuntimeClientV1.TerminationExecutionPlanOutcomeV1.REJECTED) {
      return TerminationSettlementResultV1.rejected(
          TerminationSettlementReasonCodeV1.PLAN_UNAVAILABLE);
    }
    LiveRuntimeClientV1.TerminationExecutionPlanWireV1 planWire =
        planResult
            .plan()
            .orElseThrow(() -> new CommittedStateException("termination=plan-missing"));
    LiveRuntimeClientV1.TerminationPriceRecordWireV1 planRecordWire =
        planResult
            .priceRecord()
            .orElseThrow(
                () -> new CommittedStateException("termination=plan-price-record-missing"));
    if (!planRecordWire.json().equals(recordWire.json())) {
      throw new CommittedStateException("termination=plan-price-record-changed");
    }
    TerminationExecutionPlanV1 plan = toPlan(planWire, priceRecord);

    TerminationLiquidityQuoteV1 quote =
        buildQuoteInstance(plan, priceRecord, event, market, instrumentId);
    String quoteJson = encodeLiquidityQuote(quote);
    LiveRuntimeClientV1.TerminationCommandResultV1 quoted =
        runTerminationCommand(
            planned.observation(),
            LiveRuntimeClientV1.TerminationActionV1.REGISTER_QUOTE,
            Collections.<String, Object>singletonMap("quoteJson", quoteJson),
            "REGISTER_QUOTE");
    LiveRuntimeClientV1.TerminationRegisterQuoteResultV1 quoteResult =
        requireRegisterQuotePayload(quoted);
    if (!quoteResult.quoteId().equals(quote.quoteId())
        || !quoteResult.quoteHash().equals(quote.quoteHash())
        || !quoteResult.quoteJson().equals(quoteJson)) {
      throw new CommittedStateException("termination=quote-response-mismatch");
    }

    TerminationSettlementCommandV1 command =
        new TerminationSettlementCommandV1(
            idempotencyKey,
            requiredAccountId(),
            company.companyId,
            instrumentId,
            plan.planId(),
            quote.quoteId(),
            quote.quoteHash(),
            company.stateHash,
            market.evidenceHash,
            planned.observation().generation(),
            market.dayId,
            market.ledgerTick);
    String commandJson = encodeSettlementCommand(command);
    LiveRuntimeClientV1.TerminationCommandResultV1 settled =
        runTerminationCommand(
            quoted.observation(),
            LiveRuntimeClientV1.TerminationActionV1.SETTLE,
            Collections.<String, Object>singletonMap("commandJson", commandJson),
            "SETTLE");
    LiveRuntimeClientV1.TerminationSettleCommandResultV1 settlePayload =
        requireSettlePayload(settled);
    if (settlePayload.status() == LiveRuntimeClientV1.TerminationSettlementStatusV1.DEFERRED) {
      return TerminationSettlementResultV1.deferred(TerminationSettlementReasonCodeV1.NO_LIQUIDITY);
    }
    if (settlePayload.status() == LiveRuntimeClientV1.TerminationSettlementStatusV1.REJECTED) {
      LiveRuntimeClientV1.TerminationSettlementReasonCodeV1 wireReason =
          settlePayload
              .reasonCode()
              .orElseThrow(
                  () -> new CommittedStateException("termination=rejected-reason-code-missing"));
      return TerminationSettlementResultV1.rejected(
          TerminationSettlementReasonCodeV1.valueOf(wireReason.name()));
    }
    LiveRuntimeClientV1.TerminationStateResultV1 committed =
        readTerminationState(
            settled.observation(),
            priceRecord.recordId(),
            plan.planId(),
            quote.quoteId(),
            idempotencyKey);
    requireUnchanged(settled.observation(), committed.observation());
    TerminationSettlementStatusV1 resultStatus =
        settled.status() == LiveRuntimeClientV1.TerminationCommandStatusV1.APPLIED
            ? TerminationSettlementStatusV1.APPLIED
            : TerminationSettlementStatusV1.REPLAYED;
    return convertCommittedResult(committed, commandJson, settlePayload, resultStatus);
  }

  private Map<String, Object> priceEvaluationBody(
      String eventId, String instrumentId, MarketContext market) {
    LiveRuntimeClientV1.OfficialCloseHistoryViewV1 history =
        client.readOfficialCloseHistory(
            instrumentId, market.dayId, Math.toIntExact(OFFICIAL_CLOSE_WINDOW_DAYS));
    requireUnchanged(client.observation(), history.observation());
    List<Map<String, Object>> samples = new ArrayList<Map<String, Object>>();
    for (LiveRuntimeClientV1.OfficialCloseSnapshotViewV1 snapshot : history.snapshots()) {
      Map<String, Object> sample = new LinkedHashMap<String, Object>();
      sample.put("snapshotId", snapshot.snapshotId());
      sample.put("gameDay", Long.valueOf(snapshot.gameDay()));
      sample.put("officialCloseRaw", Long.valueOf(snapshot.officialClose().raw()));
      sample.put("committedTick", Long.valueOf(snapshot.capturedTick()));
      sample.put("stateVersion", Long.valueOf(snapshot.sourceStateVersion()));
      sample.put("sourceHash", snapshot.sourceHash());
      sample.put("certified", Boolean.TRUE);
      samples.add(sample);
    }
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("terminationEventId", eventId);
    request.put("instrumentId", instrumentId);
    request.put("gameDay", Long.valueOf(market.dayId));
    request.put("collectionEndGameDay", Long.valueOf(market.dayId));
    request.put("recordStateGeneration", Long.valueOf(market.ledgerTick));
    request.put("createdTick", Long.valueOf(market.ledgerTick));

    Map<String, Object> policy = new LinkedHashMap<String, Object>();
    policy.put("policyId", PRICE_POLICY.policyId());
    policy.put("policyVersion", Long.valueOf(PRICE_POLICY.policyVersion()));
    policy.put("terminationKind", PRICE_POLICY.terminationKind().name());
    policy.put("valueKind", PRICE_POLICY.valueKind().name());
    policy.put("targetWindowDays", Long.valueOf(PRICE_POLICY.targetWindowDays()));
    policy.put("minimumCertifiedDays", Long.valueOf(PRICE_POLICY.minimumCertifiedDays()));
    policy.put("maxLatestSnapshotAgeDays", Long.valueOf(PRICE_POLICY.maxLatestSnapshotAgeDays()));
    policy.put("maxDeferredCollectionDays", Long.valueOf(PRICE_POLICY.maxDeferredCollectionDays()));
    policy.put("medianRule", PRICE_POLICY.medianRule().name());
    policy.put("priceQuantumRaw", Long.valueOf(PRICE_POLICY.priceQuantum().raw()));
    policy.put("fallback", PRICE_POLICY.fallback().name());
    policy.put("algorithmVersion", PRICE_POLICY.algorithmVersion());

    Map<String, Object> historyBody = new LinkedHashMap<String, Object>();
    historyBody.put("instrumentId", instrumentId);
    historyBody.put("throughGameDay", Long.valueOf(market.dayId));
    historyBody.put("status", historyStatus(samples));
    historyBody.put("samples", samples);

    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("request", request);
    body.put("policy", policy);
    body.put("history", historyBody);
    return body;
  }

  private static String historyStatus(List<Map<String, Object>> samples) {
    for (int index = 1; index < samples.size(); index++) {
      long previous = ((Long) samples.get(index - 1).get("gameDay")).longValue();
      long current = ((Long) samples.get(index).get("gameDay")).longValue();
      if (current - previous != 1L) {
        return "GAPPED";
      }
    }
    return samples.size() < OFFICIAL_CLOSE_WINDOW_DAYS ? "PARTIAL" : "COMPLETE";
  }

  private static Map<String, Object> planBody(
      String eventId, String priceRecordId, long ledgerTick) {
    Map<String, Object> feePolicy = new LinkedHashMap<String, Object>();
    feePolicy.put("feePolicyId", FEE_POLICY.feePolicyId());
    feePolicy.put("feePolicyVersion", Long.valueOf(FEE_POLICY.feePolicyVersion()));
    feePolicy.put("settlementFeeRatePpm", Long.valueOf(FEE_POLICY.settlementFeeRate().ppm()));
    feePolicy.put("fixedFeeMinorUnits", Long.valueOf(FEE_POLICY.fixedFee().minorUnits()));
    feePolicy.put(
        "explicitTerminationHaircutMinorUnits",
        Long.valueOf(FEE_POLICY.explicitTerminationHaircut().minorUnits()));

    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("terminationEventId", eventId);
    request.put("priceRecordId", priceRecordId);
    request.put("planPolicyVersion", Long.valueOf(1L));
    request.put("feePolicy", feePolicy);
    request.put("budgetPolicyId", BUDGET_POLICY_ID);
    request.put("budgetPolicyVersion", Long.valueOf(1L));
    request.put("budgetPolicyHash", BUDGET_POLICY_HASH);
    request.put("issuedTick", Long.valueOf(ledgerTick));
    request.put("stateGeneration", Long.valueOf(ledgerTick));
    return Collections.<String, Object>singletonMap("request", request);
  }

  private TerminationLiquidityQuoteV1 buildQuoteInstance(
      TerminationExecutionPlanV1 plan,
      TerminationPriceRecordV1 record,
      LiveRuntimeClientV1.TerminationEventWireV1 event,
      MarketContext market,
      String instrumentId) {
    String identity =
        plan.planId()
            + "|"
            + plan.planHash()
            + "|"
            + requiredAccountId()
            + "|"
            + market.dayId
            + "|"
            + market.ledgerTick;
    String quoteId = SettlementHashV1.derivedId(QUOTE_ID_DOMAIN, identity);
    String quoteIdempotency = SettlementHashV1.derivedId(QUOTE_IDEMPOTENCY_DOMAIN, identity);
    return new TerminationLiquidityQuoteV1(
        quoteId,
        quoteIdempotency,
        plan.planId(),
        plan.planHash(),
        requiredAccountId(),
        instrumentId,
        event.eventId(),
        event.eventHash(),
        record.recordId(),
        record.recordSeriesId(),
        record.recordVersion(),
        record.recordHash(),
        record.gameDay(),
        record.collectionEndGameDay(),
        record.sampleWindowHash(),
        record.stateGeneration(),
        market.dayId,
        market.ledgerTick,
        market.evidenceHash,
        Money.ofMinorUnits(Long.MAX_VALUE),
        Money.ofMinorUnits(Long.MAX_VALUE),
        plan.feePolicyHash(),
        plan.feePolicyVersion(),
        plan.settlementFeeRate(),
        plan.fixedFee(),
        plan.explicitTerminationHaircut(),
        plan.settlementMode(),
        plan.settlementQueuePolicyVersion(),
        plan.settlementBudgetPolicyHash(),
        1,
        LIQUIDITY_POLICY_HASH,
        Math.addExact(market.ledgerTick, QUOTE_LIFETIME_TICKS),
        TerminationLiquidityQuoteStatusV1.CERTIFIED,
        "NONE");
  }

  private static String encodeLiquidityQuote(TerminationLiquidityQuoteV1 quote) {
    Map<String, Object> value = new LinkedHashMap<String, Object>();
    value.put("quote_id", quote.quoteId());
    value.put("idempotency_key", quote.idempotencyKey());
    value.put("plan_id", quote.planId());
    value.put("plan_hash", quote.planHash());
    value.put("account_id", quote.accountId());
    value.put("instrument_id", quote.instrumentId());
    value.put("termination_event_id", quote.terminationEventId());
    value.put("termination_event_hash", quote.terminationEventHash());
    value.put("termination_price_record_id", quote.terminationPriceRecordId());
    value.put("record_series_id", quote.recordSeriesId());
    value.put("record_version", Long.valueOf(quote.recordVersion()));
    value.put("record_hash", quote.recordHash());
    value.put("game_day", Long.valueOf(quote.gameDay()));
    value.put("collection_end_game_day", Long.valueOf(quote.collectionEndGameDay()));
    value.put("sample_window_hash", quote.sampleWindowHash());
    value.put("record_state_generation", Long.valueOf(quote.recordStateGeneration()));
    value.put("settlement_game_day", Long.valueOf(quote.settlementGameDay()));
    value.put("state_generation", Long.valueOf(quote.stateGeneration()));
    value.put("market_evidence_hash", quote.marketEvidenceHash());
    value.put("notional_budget_minor_units", Long.valueOf(quote.notionalBudget().minorUnits()));
    value.put(
        "remaining_daily_notional_minor_units",
        Long.valueOf(quote.remainingDailyNotional().minorUnits()));
    value.put("fee_policy_hash", quote.feePolicyHash());
    value.put("fee_policy_version", Long.valueOf(quote.feePolicyVersion()));
    value.put("settlement_fee_rate_ppm", Long.valueOf(quote.settlementFeeRate().ppm()));
    value.put("fixed_fee_minor_units", Long.valueOf(quote.fixedFee().minorUnits()));
    value.put(
        "explicit_haircut_minor_units",
        Long.valueOf(quote.explicitTerminationHaircut().minorUnits()));
    value.put("settlement_mode", quote.settlementMode().name());
    value.put("budget_policy_version", Long.valueOf(quote.budgetPolicyVersion()));
    value.put("budget_policy_hash", quote.budgetPolicyHash());
    value.put("liquidity_policy_version", Long.valueOf(quote.liquidityPolicyVersion()));
    value.put("liquidity_policy_hash", quote.liquidityPolicyHash());
    value.put("expires_at_tick", Long.valueOf(quote.expiresAtTick()));
    value.put("status", quote.status().name());
    value.put("reason_code", quote.reasonCode());
    value.put("quote_hash", quote.quoteHash());
    return LiveRuntimeJsonWriteV1.write(value);
  }

  private static String encodeSettlementCommand(TerminationSettlementCommandV1 command) {
    Map<String, Object> value = new LinkedHashMap<String, Object>();
    value.put("idempotency_key", command.idempotencyKey());
    value.put("account_id", command.accountId());
    value.put("company_id", command.companyId());
    value.put("instrument_id", command.instrumentId());
    value.put("plan_id", command.planId());
    value.put("quote_id", command.quoteId());
    value.put("quote_hash", command.quoteHash());
    value.put("expected_company_state_hash", command.expectedCompanyStateHash());
    value.put("expected_market_evidence_hash", command.expectedMarketEvidenceHash());
    value.put("expected_generation_id", command.expectedGenerationId().value());
    value.put("settlement_game_day", Long.valueOf(command.settlementGameDay()));
    value.put("state_generation", Long.valueOf(command.stateGeneration()));
    value.put("command_hash", command.commandHash());
    return LiveRuntimeJsonWriteV1.write(value);
  }

  private LiveRuntimeClientV1.TerminationCommandResultV1 runTerminationCommand(
      LiveRuntimeClientV1.ObservationV1 before,
      LiveRuntimeClientV1.TerminationActionV1 action,
      Map<String, Object> body,
      String stage) {
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("schemaVersion", Long.valueOf(1L));
    request.put("expectedGeneration", before.generation().value());
    request.put("expectedSequence", Long.valueOf(before.sequence()));
    request.put("action", action.name());
    request.putAll(body);
    LiveRuntimeClientV1.TerminationCommandResultV1 result;
    try {
      result = client.terminationCommand(LiveRuntimeJsonWriteV1.write(request));
    } catch (LiveRuntimeClientException failure) {
      TerminationSettlementResultV1 mapped = mapClientFailure(failure, stage);
      if (mapped != null) {
        if (mapped.status() == TerminationSettlementStatusV1.REJECTED
            && mapped.reasonCode().isPresent()
            && mapped.reasonCode().get() == TerminationSettlementReasonCodeV1.STALE_GENERATION) {
          throw new FenceViolationException();
        }
        throw new MappedResultException(mapped);
      }
      throw failure;
    }
    requireCommandObservation(before, result);
    return result;
  }

  private static void requireCommandObservation(
      LiveRuntimeClientV1.ObservationV1 before,
      LiveRuntimeClientV1.TerminationCommandResultV1 result) {
    LiveRuntimeClientV1.ObservationV1 after = result.observation();
    if (!before.generation().equals(after.generation())
        || before.dayId() != after.dayId()
        || before.tick() != after.tick()
        || before.ledgerTick() != after.ledgerTick()) {
      throw new FenceViolationException();
    }
    if (result.status() == LiveRuntimeClientV1.TerminationCommandStatusV1.APPLIED) {
      if (before.sequence() == Long.MAX_VALUE
          || after.sequence() != before.sequence() + 1L
          || before.stateHash().equals(after.stateHash())) {
        throw new FenceViolationException();
      }
    } else if (!before.equals(after)) {
      throw new FenceViolationException();
    }
  }

  private LiveRuntimeClientV1.TerminationStateResultV1 readTerminationState(
      LiveRuntimeClientV1.ObservationV1 expected,
      String priceRecordId,
      String planId,
      String quoteId,
      String settlementKey) {
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("schemaVersion", Long.valueOf(1L));
    request.put("expectedGeneration", expected.generation().value());
    request.put("expectedSequence", Long.valueOf(expected.sequence()));
    if (priceRecordId != null) {
      request.put("priceRecordId", priceRecordId);
    }
    if (planId != null) {
      request.put("planId", planId);
    }
    if (quoteId != null) {
      request.put("quoteId", quoteId);
    }
    if (settlementKey != null) {
      request.put("settlementIdempotencyKey", settlementKey);
    }
    LiveRuntimeClientV1.TerminationStateResultV1 result =
        client.readTerminationState(LiveRuntimeJsonWriteV1.write(request));
    requireUnchanged(expected, result.observation());
    return result;
  }

  private TerminationSettlementResultV1 convertCommittedResult(
      LiveRuntimeClientV1.TerminationStateResultV1 state,
      String expectedCommandJson,
      LiveRuntimeClientV1.TerminationSettleCommandResultV1 settlePayload,
      TerminationSettlementStatusV1 status) {
    LiveRuntimeClientV1.TerminationStateQueryV1 query = state.query();
    LiveRuntimeClientV1.TerminationPriceRecordWireV1 recordWire =
        query
            .priceRecord()
            .orElseThrow(
                () -> new CommittedStateException("termination=committed-price-record-missing"));
    LiveRuntimeClientV1.TerminationExecutionPlanWireV1 planWire =
        query
            .plan()
            .orElseThrow(() -> new CommittedStateException("termination=committed-plan-missing"));
    LiveRuntimeClientV1.TerminationLiquidityQuoteWireV1 quoteWire =
        query
            .quote()
            .orElseThrow(() -> new CommittedStateException("termination=committed-quote-missing"));
    LiveRuntimeClientV1.TerminationSettlementQueryV1 settlement =
        query
            .settlement()
            .orElseThrow(
                () -> new CommittedStateException("termination=committed-settlement-missing"));
    LiveRuntimeClientV1.TerminationSettlementCommandWireV1 commandWire =
        settlement
            .command()
            .orElseThrow(
                () -> new CommittedStateException("termination=committed-command-missing"));
    LiveRuntimeClientV1.TerminationSettlementResultWireV1 resultWire =
        settlement
            .result()
            .orElseThrow(() -> new CommittedStateException("termination=committed-result-missing"));
    if (!commandWire.json().equals(expectedCommandJson)) {
      throw new CommittedStateException("termination=committed-command-differs");
    }
    TerminationPriceRecordV1 record = toPriceRecord(recordWire);
    TerminationExecutionPlanV1 plan = toPlan(planWire, record);
    TerminationLiquidityQuoteV1 quote = toQuote(quoteWire);
    verifyPlanAndQuoteClosure(commandWire, record, plan, quote);
    LiveRuntimeClientV1.TerminationExecutionBatchWireV1 batchWire =
        findUnique(
            query.batches(),
            resultWire
                .batchId()
                .orElseThrow(() -> new CommittedStateException("termination=batch-id-missing")),
            "termination=batch-selection-invalid",
            LiveRuntimeClientV1.TerminationExecutionBatchWireV1::batchId);
    LiveRuntimeClientV1.TerminationSettlementCashflowWireV1 cashflowWire =
        findUnique(
            query.cashflows(),
            resultWire
                .cashflowId()
                .orElseThrow(() -> new CommittedStateException("termination=cashflow-id-missing")),
            "termination=cashflow-selection-invalid",
            LiveRuntimeClientV1.TerminationSettlementCashflowWireV1::cashflowId);
    LiveRuntimeClientV1.TerminationExecutionQueueWireV1 queueWire =
        findUnique(
            query.queues(),
            resultWire
                .queueId()
                .orElseThrow(() -> new CommittedStateException("termination=queue-id-missing")),
            "termination=queue-selection-invalid",
            LiveRuntimeClientV1.TerminationExecutionQueueWireV1::queueId);
    if (settlePayload.batch().isPresent()
        && !settlePayload.batch().get().json().equals(batchWire.json())) {
      throw new CommittedStateException("termination=committed-batch-differs");
    }
    if (settlePayload.cashflow().isPresent()
        && !settlePayload.cashflow().get().json().equals(cashflowWire.json())) {
      throw new CommittedStateException("termination=committed-cashflow-differs");
    }
    if (settlePayload.queue().isPresent()
        && !settlePayload.queue().get().json().equals(queueWire.json())) {
      throw new CommittedStateException("termination=committed-queue-differs");
    }
    TerminationExecutionBatchV1 batch = toBatch(batchWire, plan, quote);
    SettlementCashflowV1 cashflow = toCashflow(cashflowWire, record, plan, quote);
    TerminationExecutionQueueV1 queue = toQueue(queueWire, record, plan);
    verifyCommittedObjects(
        commandWire, resultWire, batchWire, cashflowWire, queueWire, batch, cashflow, queue);
    if (status == TerminationSettlementStatusV1.APPLIED) {
      return TerminationSettlementResultV1.applied(batch, cashflow, queue);
    }
    return TerminationSettlementResultV1.replayed(batch, cashflow, queue);
  }

  private static <T> T findUnique(
      List<T> values,
      String id,
      String failureEvidence,
      java.util.function.Function<T, String> extractor) {
    T found = null;
    for (T value : values) {
      if (id.equals(extractor.apply(value))) {
        if (found != null) {
          throw new CommittedStateException(failureEvidence);
        }
        found = value;
      }
    }
    if (found == null) {
      throw new CommittedStateException(failureEvidence);
    }
    return found;
  }

  private static void verifyPlanAndQuoteClosure(
      LiveRuntimeClientV1.TerminationSettlementCommandWireV1 command,
      TerminationPriceRecordV1 record,
      TerminationExecutionPlanV1 plan,
      TerminationLiquidityQuoteV1 quote) {
    if (!record.status().equals(TerminationPriceStatusV1.CERTIFIED)
        || plan.status()
            != org.sectorbourse.contracts.settlement.TerminationExecutionPlanStatusV1.ISSUED
        || !plan.terminationPriceRecordId().equals(record.recordId())
        || !plan.recordHash().equals(record.recordHash())
        || !plan.terminationEventId().equals(record.terminationEventId())
        || !plan.instrumentId().equals(record.instrumentId())
        || plan.gameDay() != record.gameDay()
        || !plan.planId().equals(command.planId())
        || !quote.planId().equals(plan.planId())
        || !quote.planHash().equals(plan.planHash())
        || !quote.accountId().equals(command.accountId())
        || !quote.instrumentId().equals(command.instrumentId())
        || !quote.terminationEventId().equals(plan.terminationEventId())
        || !quote.terminationPriceRecordId().equals(record.recordId())
        || !quote.recordSeriesId().equals(record.recordSeriesId())
        || quote.recordVersion() != record.recordVersion()
        || !quote.recordHash().equals(record.recordHash())
        || quote.gameDay() != record.gameDay()
        || quote.collectionEndGameDay() != record.collectionEndGameDay()
        || !quote.sampleWindowHash().equals(record.sampleWindowHash())
        || quote.recordStateGeneration() != record.stateGeneration()
        || !quote.feePolicyHash().equals(plan.feePolicyHash())
        || quote.feePolicyVersion() != plan.feePolicyVersion()
        || quote.settlementFeeRate().ppm() != plan.settlementFeeRate().ppm()
        || !quote.fixedFee().equals(plan.fixedFee())
        || !quote.explicitTerminationHaircut().equals(plan.explicitTerminationHaircut())
        || quote.settlementMode() != plan.settlementMode()
        || quote.budgetPolicyVersion() != plan.settlementQueuePolicyVersion()
        || !quote.budgetPolicyHash().equals(plan.settlementBudgetPolicyHash())
        || !quote.quoteId().equals(command.quoteId())
        || !quote.quoteHash().equals(command.quoteHash())
        || !quote.marketEvidenceHash().equals(command.expectedMarketEvidenceHash())
        || quote.settlementGameDay() != command.settlementGameDay()
        || quote.stateGeneration() != command.stateGeneration()
        || quote.status() != TerminationLiquidityQuoteStatusV1.CERTIFIED) {
      throw new CommittedStateException("termination=committed-plan-quote-closure-mismatch");
    }
  }

  private static void verifyCommittedObjects(
      LiveRuntimeClientV1.TerminationSettlementCommandWireV1 command,
      LiveRuntimeClientV1.TerminationSettlementResultWireV1 result,
      LiveRuntimeClientV1.TerminationExecutionBatchWireV1 batchWire,
      LiveRuntimeClientV1.TerminationSettlementCashflowWireV1 cashflowWire,
      LiveRuntimeClientV1.TerminationExecutionQueueWireV1 queueWire,
      TerminationExecutionBatchV1 batch,
      SettlementCashflowV1 cashflow,
      TerminationExecutionQueueV1 queue) {
    if (!result.batchId().orElse("").equals(batch.batchId())
        || !result.cashflowId().orElse("").equals(cashflow.cashflowId())
        || !result.queueId().orElse("").equals(queue.queueId())
        || !batch.accountId().equals(command.accountId())
        || !batch.plan().planId().equals(command.planId())
        || !batch.quoteId().equals(command.quoteId())
        || !batch.quoteHash().equals(command.quoteHash())
        || batch.settlementGameDay() != command.settlementGameDay()
        || batch.stateGeneration() != command.stateGeneration()
        || !batch.cashflowPayloadHash().equals(cashflow.cashflowPayloadHash())
        || !batch.settlementCashflowId().equals(cashflow.cashflowId())
        || !batch.ledgerTransactionId().equals(cashflow.ledgerTransactionId())
        || !batch.terminationBatchIdentityHash().equals(cashflow.terminationBatchIdentityHash())
        || batch.batchSequence() != cashflow.batchSequence()
        || batch.settlementGameDay() != cashflow.settlementGameDay()
        || batch.stateGeneration() != cashflow.stateGeneration()
        || !batch.batchQuantity().equals(cashflow.settledQuantity())
        || !batch.batchNotional().equals(cashflow.grossNotional())
        || !batch.referencePrice().equals(cashflow.referencePrice())
        || !cashflow.accountId().equals(command.accountId())
        || !cashflow.planId().equals(command.planId())
        || !cashflow.quoteId().equals(command.quoteId())
        || !cashflow.quoteHash().equals(command.quoteHash())
        || cashflow.settlementGameDay() != command.settlementGameDay()
        || cashflow.stateGeneration() != command.stateGeneration()
        || !queue.accountId().equals(command.accountId())
        || !queue.plan().planId().equals(command.planId())
        || !queue.priceRecordId().equals(cashflow.terminationPriceRecordId())
        || queue.lastQuoteStateGeneration() != command.stateGeneration()
        || queue.lastCommittedStateGeneration() != command.stateGeneration()
        || !queue.lastQuoteId().orElse("").equals(command.quoteId())
        || !batchWire.terminationBatchIdentityHash().equals(batch.terminationBatchIdentityHash())
        || !batchWire.settlementCashflowId().equals(cashflow.cashflowId())
        || !cashflowWire.cashflowPayloadHash().equals(cashflow.cashflowPayloadHash())
        || !queueWire.queueId().equals(queue.queueId())) {
      throw new CommittedStateException("termination=committed-settlement-closure-mismatch");
    }
  }

  private static TerminationPriceRecordV1 toPriceRecord(
      LiveRuntimeClientV1.TerminationPriceRecordWireV1 wire) {
    List<TerminationPriceSampleV1> samples =
        new ArrayList<TerminationPriceSampleV1>(wire.samples().size());
    for (LiveRuntimeClientV1.TerminationPriceSampleWireV1 sample : wire.samples()) {
      samples.add(
          new TerminationPriceSampleV1(
              sample.snapshotId(),
              sample.gameDay(),
              Price.ofRaw(sample.rawValue()),
              Price.ofRaw(sample.adjustedValue()),
              RatePpm.ofUnitInterval(sample.effectiveWeightPpm()),
              sample.sourceHash(),
              TerminationPriceSampleStatusV1.valueOf(sample.certificationStatus().name())));
    }
    Price median =
        wire.certifiedMedianRaw().isPresent()
            ? Price.ofRaw(wire.certifiedMedianRaw().getAsLong())
            : null;
    TerminationReferenceBasisV1 basis =
        wire.referenceBasis().isPresent()
            ? TerminationReferenceBasisV1.valueOf(wire.referenceBasis().get().name())
            : null;
    TerminationPriceRecordV1 result =
        new TerminationPriceRecordV1(
            wire.recordSeriesId(),
            Math.toIntExact(wire.recordVersion()),
            wire.recordId(),
            wire.idempotencyKey(),
            wire.instrumentId(),
            wire.terminationEventId(),
            org.sectorbourse.contracts.settlement.TerminationKindV1.valueOf(
                wire.terminationKind().name()),
            TerminationValueKindV1.valueOf(wire.valueKind().name()),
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
            TerminationMedianRuleV1.valueOf(wire.medianRule().name()),
            samples,
            wire.sampleWindowHash(),
            median,
            basis,
            wire.stateGeneration(),
            TerminationPriceStatusV1.valueOf(wire.status().name()),
            TerminationPriceReasonCodeV1.valueOf(wire.reasonCode().name()),
            wire.supersedesRecordId().orElse(null),
            wire.createdTick(),
            wire.certifiedTick().orElse(-1L));
    if (!result.recordHash().equals(wire.recordHash())) {
      throw new CommittedStateException("termination=price-record-hash-mismatch");
    }
    return result;
  }

  private static TerminationExecutionPlanV1 toPlan(
      LiveRuntimeClientV1.TerminationExecutionPlanWireV1 wire, TerminationPriceRecordV1 record) {
    TerminationFeePolicyV1 feePolicy =
        new TerminationFeePolicyV1(
            wire.feePolicyId(),
            Math.toIntExact(wire.feePolicyVersion()),
            RatePpm.ofUnitInterval(wire.settlementFeeRatePpm()),
            Money.ofMinorUnits(wire.fixedFeeMinorUnits()),
            RateBps.ofMinorUnits(wire.explicitHaircutMinorUnits()));
    if (!feePolicy.feePolicyHash().equals(wire.feePolicyHash())) {
      throw new CommittedStateException("termination=fee-policy-hash-mismatch");
    }
    TerminationExecutionPlanV1 result =
        new TerminationExecutionPlanV1(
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
    if (!result.planHash().equals(wire.planHash())) {
      throw new CommittedStateException("termination=plan-hash-mismatch");
    }
    return result;
  }

  private static TerminationLiquidityQuoteV1 toQuote(
      LiveRuntimeClientV1.TerminationLiquidityQuoteWireV1 wire) {
    TerminationLiquidityQuoteV1 result =
        new TerminationLiquidityQuoteV1(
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
            TerminationLiquidityQuoteStatusV1.valueOf(wire.status().name()),
            wire.reasonCode());
    if (!result.quoteHash().equals(wire.quoteHash())) {
      throw new CommittedStateException("termination=quote-hash-mismatch");
    }
    return result;
  }

  private static TerminationExecutionBatchV1 toBatch(
      LiveRuntimeClientV1.TerminationExecutionBatchWireV1 wire,
      TerminationExecutionPlanV1 plan,
      TerminationLiquidityQuoteV1 quote) {
    TerminationExecutionBatchV1 result =
        new TerminationExecutionBatchV1(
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
            TerminationExecutionBatchStatusV1.valueOf(wire.status().name()));
    if (!result.batchHash().equals(wire.batchHash())) {
      throw new CommittedStateException("termination=batch-hash-mismatch");
    }
    return result;
  }

  private static SettlementCashflowV1 toCashflow(
      LiveRuntimeClientV1.TerminationSettlementCashflowWireV1 wire,
      TerminationPriceRecordV1 record,
      TerminationExecutionPlanV1 plan,
      TerminationLiquidityQuoteV1 quote) {
    SettlementCashflowV1 result =
        new SettlementCashflowV1(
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
    if (!result.cashflowPayloadHash().equals(wire.cashflowPayloadHash())) {
      throw new CommittedStateException("termination=cashflow-hash-mismatch");
    }
    return result;
  }

  private static TerminationExecutionQueueV1 toQueue(
      LiveRuntimeClientV1.TerminationExecutionQueueWireV1 wire,
      TerminationPriceRecordV1 record,
      TerminationExecutionPlanV1 plan) {
    TerminationExecutionQueueV1 result =
        new TerminationExecutionQueueV1(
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
            TerminationQueueStatusV1.valueOf(wire.status().name()));
    if (!result.queueHash().equals(wire.queueHash())) {
      throw new CommittedStateException("termination=queue-hash-mismatch");
    }
    return result;
  }

  private static LiveRuntimeClientV1.TerminationRecordEventResultV1 requireRecordEventPayload(
      LiveRuntimeClientV1.TerminationCommandResultV1 result) {
    if (result.action() != LiveRuntimeClientV1.TerminationActionV1.RECORD_EVENT
        || !(result.payload() instanceof LiveRuntimeClientV1.TerminationRecordEventResultV1)) {
      throw new CommittedStateException("termination=record-event-payload-invalid");
    }
    return (LiveRuntimeClientV1.TerminationRecordEventResultV1) result.payload();
  }

  private static LiveRuntimeClientV1.TerminationEvaluatePriceResultV1 requireEvaluatePricePayload(
      LiveRuntimeClientV1.TerminationCommandResultV1 result) {
    if (result.action() != LiveRuntimeClientV1.TerminationActionV1.EVALUATE_PRICE
        || !(result.payload() instanceof LiveRuntimeClientV1.TerminationEvaluatePriceResultV1)) {
      throw new CommittedStateException("termination=evaluate-price-payload-invalid");
    }
    return (LiveRuntimeClientV1.TerminationEvaluatePriceResultV1) result.payload();
  }

  private static LiveRuntimeClientV1.TerminationIssuePlanResultV1 requireIssuePlanPayload(
      LiveRuntimeClientV1.TerminationCommandResultV1 result) {
    if (result.action() != LiveRuntimeClientV1.TerminationActionV1.ISSUE_PLAN
        || !(result.payload() instanceof LiveRuntimeClientV1.TerminationIssuePlanResultV1)) {
      throw new CommittedStateException("termination=issue-plan-payload-invalid");
    }
    return (LiveRuntimeClientV1.TerminationIssuePlanResultV1) result.payload();
  }

  private static LiveRuntimeClientV1.TerminationRegisterQuoteResultV1 requireRegisterQuotePayload(
      LiveRuntimeClientV1.TerminationCommandResultV1 result) {
    if (result.action() != LiveRuntimeClientV1.TerminationActionV1.REGISTER_QUOTE
        || !(result.payload() instanceof LiveRuntimeClientV1.TerminationRegisterQuoteResultV1)) {
      throw new CommittedStateException("termination=register-quote-payload-invalid");
    }
    return (LiveRuntimeClientV1.TerminationRegisterQuoteResultV1) result.payload();
  }

  private static LiveRuntimeClientV1.TerminationSettleCommandResultV1 requireSettlePayload(
      LiveRuntimeClientV1.TerminationCommandResultV1 result) {
    if (result.action() != LiveRuntimeClientV1.TerminationActionV1.SETTLE
        || !(result.payload() instanceof LiveRuntimeClientV1.TerminationSettleCommandResultV1)) {
      throw new CommittedStateException("termination=settle-payload-invalid");
    }
    return (LiveRuntimeClientV1.TerminationSettleCommandResultV1) result.payload();
  }

  private static void verifyEvent(
      LiveRuntimeClientV1.TerminationEventWireV1 event,
      String eventId,
      String eventKey,
      String companyId,
      String instrumentId,
      long gameDay,
      String companyStateHash,
      TerminationFeePolicyV1 feePolicy) {
    if (!event.eventId().equals(eventId)
        || !event.idempotencyKey().equals(eventKey)
        || !event.companyId().equals(companyId)
        || !event.instrumentId().equals(instrumentId)
        || !event.companyStateHash().equals(companyStateHash)
        || !event.sourceEvidenceHash().equals(companyStateHash)
        || !event.feePolicyHash().equals(feePolicy.feePolicyHash())
        || event.gameDay() != gameDay
        || event.terminationFeeMinorUnits() != feePolicy.fixedFee().minorUnits()) {
      throw new CommittedStateException("termination=event-response-mismatch");
    }
  }

  private TerminationSettlementResultV1 mapClientFailure(
      LiveRuntimeClientException failure, String stage) {
    String code = failure.diagnosticCode();
    if ("SXB-LIVE-REPLAY-CONFLICT".equals(code)) {
      return TerminationSettlementResultV1.conflict();
    }
    if ("SXB-LIVE-RECOVERY-REQUIRED".equals(code)
        || "RECOVERY_REQUIRED".equals(failure.recoverability())) {
      String detail = failure.diagnostic().filter(value -> !value.trim().isEmpty()).orElse(code);
      return TerminationSettlementResultV1.recoveryRequired("termination=" + bounded(detail, 160));
    }
    if ("SXB-JAVA-LIVE-STATE-FENCE".equals(code)
        || "SXB-LIVE-HANDLE-SEQUENCE".equals(code)
        || "SXB-LIVE-HANDLE-GENERATION".equals(code)) {
      return TerminationSettlementResultV1.rejected(
          TerminationSettlementReasonCodeV1.STALE_GENERATION);
    }
    if ("SXB-LIVE-REQUEST".equals(code)) {
      return TerminationSettlementResultV1.rejected(
          TerminationSettlementReasonCodeV1.INVALID_COMMAND);
    }
    if ("SXB-LIVE-OVERFLOW".equals(code)) {
      return TerminationSettlementResultV1.rejected(TerminationSettlementReasonCodeV1.OVERFLOW);
    }
    if ("SXB-LIVE-COMMAND".equals(code)) {
      return TerminationSettlementResultV1.rejected(stageReason(stage, failure));
    }
    if ("SXB-LIVE-SNAPSHOT".equals(code)) {
      return TerminationSettlementResultV1.recoveryRequired("termination=" + bounded(code, 160));
    }
    return null;
  }

  private static TerminationSettlementReasonCodeV1 stageReason(
      String stage, LiveRuntimeClientException failure) {
    String detail = failure.diagnostic().orElse("").toLowerCase(java.util.Locale.ROOT);
    if ("RECORD_EVENT".equals(stage)) {
      if (detail.contains("company day") || detail.contains("company is absent")) {
        return TerminationSettlementReasonCodeV1.COMPANY_UNAVAILABLE;
      }
      if (detail.contains("gameday")
          || detail.contains("instrument")
          || detail.contains("market")) {
        return TerminationSettlementReasonCodeV1.STALE_MARKET_CLOCK;
      }
      return TerminationSettlementReasonCodeV1.ILLEGAL_LIFECYCLE;
    }
    if ("EVALUATE_PRICE".equals(stage)) {
      return TerminationSettlementReasonCodeV1.PRICE_RECORD_MISMATCH;
    }
    if ("ISSUE_PLAN".equals(stage)) {
      return TerminationSettlementReasonCodeV1.PLAN_UNAVAILABLE;
    }
    if ("REGISTER_QUOTE".equals(stage)) {
      if (detail.contains("market clock")) {
        return TerminationSettlementReasonCodeV1.STALE_MARKET_CLOCK;
      }
      return TerminationSettlementReasonCodeV1.TERMINATION_QUOTE_MISMATCH;
    }
    return TerminationSettlementReasonCodeV1.INVALID_COMMAND;
  }

  private CompanyContext resolveCompany(
      LiveRuntimeClientV1.CommittedHostViewResultV1 hostView, String instrumentId) {
    LiveRuntimeClientV1.HostSideDomainViewV1 domain = hostView.sideDomains().companyLifecycle();
    String snapshotJson = domain.snapshotJson().orElse(null);
    if (snapshotJson == null) {
      throw new PreconditionFailure(TerminationSettlementReasonCodeV1.COMPANY_UNAVAILABLE);
    }
    CompanyLifecycleSnapshotV1 snapshot;
    try {
      snapshot = CompanyLifecycleSnapshotCodec.decode(snapshotJson);
    } catch (RuntimeException invalid) {
      throw new CommittedStateException("termination=company-lifecycle-invalid");
    }
    if (domain.stateHash().isPresent() && !domain.stateHash().get().equals(snapshot.stateHash())) {
      throw new PreconditionFailure(TerminationSettlementReasonCodeV1.COMPANY_STATE_MISMATCH);
    }
    CompanyLifecycleStateV1 found = null;
    for (CompanyLifecycleStateV1 state : snapshot.states()) {
      if (EquityInstrumentIdentityV1.forCompany(state.identity()).equals(instrumentId)) {
        if (found != null) {
          throw new PreconditionFailure(TerminationSettlementReasonCodeV1.COMPANY_UNAVAILABLE);
        }
        found = state;
      }
    }
    if (found == null) {
      throw new PreconditionFailure(TerminationSettlementReasonCodeV1.COMPANY_UNAVAILABLE);
    }
    if (found.instrumentLifecycle() != InstrumentLifecycle.DELIST_PENDING || found.listed()) {
      throw new PreconditionFailure(TerminationSettlementReasonCodeV1.ILLEGAL_LIFECYCLE);
    }
    return new CompanyContext(found.identity().companyId(), found.stateHash());
  }

  private static MarketContext resolveMarket(
      LiveRuntimeClientV1.CommittedHostViewResultV1 hostView, String instrumentId) {
    LiveRuntimeClientV1.HostMarketViewV1 market = hostView.market();
    boolean targetPresent = false;
    for (LiveRuntimeClientV1.HostMarketQuoteViewV1 quote : market.quotes()) {
      if (instrumentId.equals(quote.instrumentId())) {
        targetPresent = true;
        break;
      }
    }
    if (!targetPresent || market.quotes().isEmpty()) {
      throw new PreconditionFailure(TerminationSettlementReasonCodeV1.STALE_MARKET_CLOCK);
    }
    return new MarketContext(
        market.dayId(), market.ledgerTick(), terminationMarketEvidenceHash(market));
  }

  private static String terminationMarketEvidenceHash(LiveRuntimeClientV1.HostMarketViewV1 market) {
    MessageDigest digest = sha256();
    updateDigest(digest, "COMMITTED_MARKET_CLOCK_V1");
    updateDigest(digest, Long.toString(market.ledgerTick()));
    updateDigest(digest, Long.toString(market.dayId()));
    updateDigest(digest, Integer.toString(market.quotes().size()));
    for (LiveRuntimeClientV1.HostMarketQuoteViewV1 quote : market.quotes()) {
      updateDigest(digest, quote.instrumentId());
      updateDigest(digest, quote.snapshotHash());
    }
    return hex(digest.digest());
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException("SHA-256 is unavailable", failure);
    }
  }

  private static void updateDigest(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }

  private static String hex(byte[] bytes) {
    StringBuilder result = new StringBuilder(bytes.length * 2);
    for (byte value : bytes) {
      result.append(Character.forDigit((value >>> 4) & 0x0f, 16));
      result.append(Character.forDigit(value & 0x0f, 16));
    }
    return result.toString();
  }

  private void requireOwnerThread() {
    if (Thread.currentThread() != ownerThread) {
      throw new IllegalStateException("Rust NPC termination host is owner-thread only");
    }
  }

  private String requiredAccountId() {
    return accountId;
  }

  private static void requireUnchanged(
      LiveRuntimeClientV1.ObservationV1 expected, LiveRuntimeClientV1.ObservationV1 actual) {
    if (!expected.equals(actual)) {
      throw new FenceViolationException();
    }
  }

  private static String requireIdentifier(String value, String label, int maximumLength) {
    if (value == null || value.isEmpty() || value.length() > maximumLength) {
      throw new IllegalArgumentException(label + " must be non-empty and bounded");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        throw new IllegalArgumentException(label + " must contain visible ASCII only");
      }
    }
    return value;
  }

  private static String bounded(String value, int maximumLength) {
    return value.length() <= maximumLength ? value : value.substring(0, maximumLength);
  }

  private static final class CompanyContext {
    private final String companyId;
    private final String stateHash;

    private CompanyContext(String companyId, String stateHash) {
      this.companyId = companyId;
      this.stateHash = stateHash;
    }
  }

  private static final class MarketContext {
    private final long dayId;
    private final long ledgerTick;
    private final String evidenceHash;

    private MarketContext(long dayId, long ledgerTick, String evidenceHash) {
      this.dayId = dayId;
      this.ledgerTick = ledgerTick;
      this.evidenceHash = evidenceHash;
    }
  }

  private static final class FenceViolationException extends RuntimeException {
    private static final long serialVersionUID = 1L;
  }

  private static final class CommittedStateException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private CommittedStateException(String message) {
      super(message);
    }
  }

  private static final class MappedResultException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final TerminationSettlementResultV1 result;

    private MappedResultException(TerminationSettlementResultV1 result) {
      super();
      this.result = result;
    }
  }

  private static final class PreconditionFailure extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final TerminationSettlementResultV1 result;

    private PreconditionFailure(TerminationSettlementReasonCodeV1 reason) {
      super();
      this.result = TerminationSettlementResultV1.rejected(reason);
    }
  }
}
