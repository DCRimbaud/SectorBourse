/*
 * 职责：编排账户、订单、风险、公司估值、市场推进与宿主恢复只读投影。
 * 边界：只做生成 typed DTO 到宿主只读 DTO 的严格映射；业务规则、权威状态与持久化均在 Rust。
 * 线程/生命周期：仅由 LiveRuntimeDomainAdapterV1 的 owner 线程调用，关闭后拒绝新调用。
 * 最近修改：2026-12-24。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeDomainAdapterV1.*;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeDomainTypedMappingV1.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.contracts.market.MarketDayOpenCarryV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderScopeV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.CompanyValuationQueryV1;
import org.sectorbourse.contracts.runtime.CompanyValuationReadViewV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;

final class LiveRuntimeDomainReadV1 {
  private final LiveRuntimeDomainAdapterV1 owner;

  LiveRuntimeDomainReadV1(LiveRuntimeDomainAdapterV1 owner) {
    this.owner = owner;
  }

  /**
   * 在当前 observation 下读取一个账户视图。
   *
   * @param accountId 账户身份
   * @param instrumentId 可选工具过滤条件
   * @param orderId 可选订单过滤条件
   * @return 不可变强类型账户视图
   */
  ReadViewResultV1 readView(String accountId, String instrumentId, String orderId) {
    return owner.readView(
        owner.observation.generation, owner.currentSequence(), accountId, instrumentId, orderId);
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
  ReadViewResultV1 readView(
      String accountId, String instrumentId, String orderId, long expectedSequence) {
    return owner.readView(
        owner.observation.generation, expectedSequence, accountId, instrumentId, orderId);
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
  ReadViewResultV1 readView(
      GenerationId expectedGeneration,
      long expectedSequence,
      String accountId,
      String instrumentId,
      String orderId) {
    owner.requireOwnerThread();
    owner.requireOpen();
    Objects.requireNonNull(expectedGeneration, "expectedGeneration");
    requireNonNegative(expectedSequence, "expectedSequence");
    requireText(accountId, "accountId");
    requireOptionalText(instrumentId, "instrumentId");
    requireOptionalText(orderId, "orderId");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp009ReadViewRequestV1T request = new sxb.protocol.SxbOp009ReadViewRequestV1T();
    request.setExpectedGeneration(expectedGeneration.value());
    request.setExpectedSequence(expectedSequence);
    request.setAccountId(accountId);
    request.setInstrumentId(instrumentId);
    request.setOrderId(orderId);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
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
    owner.requireTypedReadObservation(response, before, "readView");
    return typedReadView(result, owner.observation, accountId, instrumentId, orderId);
  }

  /** 在当前 observation 下读取 Rust 公司财务投影与估值缺口。 */
  CompanyValuationReadViewV1 readCompanyValuation(CompanyValuationQueryV1 query) {
    return owner.readCompanyValuation(owner.observation.generation, owner.currentSequence(), query);
  }

  /** 在显式 generation/sequence 栅栏下读取公司财务投影与估值缺口，不推进 handle。 */
  CompanyValuationReadViewV1 readCompanyValuation(
      GenerationId expectedGeneration, long expectedSequence, CompanyValuationQueryV1 query) {
    owner.requireOwnerThread();
    owner.requireOpen();
    Objects.requireNonNull(expectedGeneration, "expectedGeneration");
    requireNonNegative(expectedSequence, "expectedSequence");
    Objects.requireNonNull(query, "query");
    ObservationV1 before = owner.observation;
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
        owner.invokeTyped(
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
    owner.requireTypedReadObservation(response, before, "company valuation");
    return typedCompanyValuation(result, query);
  }

  /**
   * 在当前 observation 下读取一个完整账户快照。
   *
   * @param accountId 账户身份
   * @return 带 canonical 证据的完整账户视图
   */
  CashTradingAccountReadViewV1 accountSnapshot(String accountId) {
    return owner.accountSnapshot(
        accountId, Collections.<CashTradingAccountReadViewV1.LifecycleMarketContextV1>emptyList());
  }

  /** 在当前 observation 下读取账户快照并附带 Rust 生命周期终止就绪投影。 */
  CashTradingAccountReadViewV1 accountSnapshot(
      String accountId,
      List<CashTradingAccountReadViewV1.LifecycleMarketContextV1> lifecycleMarkets) {
    return owner.accountSnapshot(
        owner.observation.generation, owner.currentSequence(), accountId, lifecycleMarkets);
  }

  /**
   * 读取一个完整账户快照，不修改 handle。
   *
   * @param expectedGeneration 显式 generation fence
   * @param expectedSequence 显式 sequence fence
   * @param accountId 账户身份
   * @return 带 canonical 证据的完整账户视图
   */
  CashTradingAccountReadViewV1 accountSnapshot(
      GenerationId expectedGeneration, long expectedSequence, String accountId) {
    return owner.accountSnapshot(
        expectedGeneration,
        expectedSequence,
        accountId,
        Collections.<CashTradingAccountReadViewV1.LifecycleMarketContextV1>emptyList());
  }

  /** 在显式 generation/sequence 栅栏下读取账户快照和生命周期终止就绪投影。 */
  CashTradingAccountReadViewV1 accountSnapshot(
      GenerationId expectedGeneration,
      long expectedSequence,
      String accountId,
      List<CashTradingAccountReadViewV1.LifecycleMarketContextV1> lifecycleMarkets) {
    owner.requireOwnerThread();
    owner.requireOpen();
    Objects.requireNonNull(expectedGeneration, "expectedGeneration");
    requireNonNegative(expectedSequence, "expectedSequence");
    requireText(accountId, "accountId");
    Objects.requireNonNull(lifecycleMarkets, "lifecycleMarkets");
    ObservationV1 before = owner.observation;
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
        owner.invokeTyped(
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
    owner.requireTypedReadObservation(response, before, "accountSnapshot");
    return typedAccountSnapshot(result, owner.observation, accountId);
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
  CashTradingOrderReadViewV1 orderSnapshot(
      String accountId, String instrumentId, String orderId, CashTradingOrderScopeV1 scope) {
    return owner.orderSnapshot(
        owner.observation.generation,
        owner.currentSequence(),
        accountId,
        instrumentId,
        orderId,
        scope);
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
  CashTradingOrderReadViewV1 orderSnapshot(
      GenerationId expectedGeneration,
      long expectedSequence,
      String accountId,
      String instrumentId,
      String orderId,
      CashTradingOrderScopeV1 scope) {
    owner.requireOwnerThread();
    owner.requireOpen();
    Objects.requireNonNull(expectedGeneration, "expectedGeneration");
    Objects.requireNonNull(scope, "scope");
    requireNonNegative(expectedSequence, "expectedSequence");
    requireText(accountId, "accountId");
    requireOptionalText(instrumentId, "instrumentId");
    requireOptionalText(orderId, "orderId");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp012OrderSnapshotRequestV1T request =
        new sxb.protocol.SxbOp012OrderSnapshotRequestV1T();
    request.setExpectedGeneration(expectedGeneration.value());
    request.setExpectedSequence(expectedSequence);
    request.setAccountId(accountId);
    request.setInstrumentId(instrumentId);
    request.setOrderId(orderId);
    request.setScope(scope.name());
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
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
    owner.requireTypedReadObservation(response, before, "orderSnapshot");
    return typedOrderSnapshot(result, owner.observation, accountId, instrumentId, orderId, scope);
  }

  /**
   * 在单一 committed 市场 owner 上以生成 typed ABI117 DTO 原子推进会话。
   *
   * @param request 生成 typed 市场推进请求
   * @return 已校验的 APPLIED、REPLAYED 或 REJECTED 推进结果
   */
  AdvanceMarketSessionResultV1 advanceMarketSession(
      sxb.protocol.SxbOp117AdvanceMarketSessionRequestV1T request) {
    owner.requireOwnerThread();
    owner.requireOpen();
    Objects.requireNonNull(request, "request");
    if (request.getSchemaVersion() != 1L
        || request.getTarget() == null
        || !Objects.equals(request.getExpectedGeneration(), owner.observation.generation.value())
        || request.getExpectedSequence() != owner.observation.sequence) {
      throw stateFenceFailure("advanceMarketSession request fence is stale or malformed");
    }
    ObservationV1 beforeObservation = owner.observation;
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
        owner.invokeTyped(
            sxb.protocol.LiveOperation.ADVANCE_MARKET_SESSION,
            request,
            LiveRuntimeOperationContextV1.Origin.TICK,
            logicalKey);
    if (response.getObservation() == null) {
      throw envelopeFailure("market advance response observation is missing");
    }
    ObservationV1 nextObservation = owner.typedCore.observation();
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
      owner.observation = nextObservation;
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
    owner.observation = nextObservation;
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

  /**
   * 在同一 committed observation 下读取闭合宿主运行时快照。
   *
   * @param accountId 目标账户身份
   * @param riskPolicyId 风险策略身份
   * @return 只读市场、账户、订单、风险与公司投影
   */
  HostRuntimeSnapshotResultV1 readHostRuntimeSnapshot(String accountId, String riskPolicyId) {
    owner.requireOwnerThread();
    owner.requireOpen();
    String requiredAccountId = requireText(accountId, "accountId");
    String requiredRiskPolicy = requireText(riskPolicyId, "riskPolicyId");
    sxb.protocol.SxbOp122ReadHostRuntimeSnapshotRequestV1T request =
        new sxb.protocol.SxbOp122ReadHostRuntimeSnapshotRequestV1T();
    request.setSchemaVersion(1L);
    request.setAccountId(requiredAccountId);
    request.setRiskPolicyId(requiredRiskPolicy);
    request.setExpectedGeneration(owner.observation.generation.value());
    request.setExpectedSequence(owner.observation.sequence);
    ObservationV1 before = owner.observation;
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.READ_HOST_RUNTIME_SNAPSHOT,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "host-snapshot:" + requiredAccountId + ":" + requiredRiskPolicy);
    owner.requireTypedReadObservation(response, before, "host runtime snapshot");
    if (response.getStatus() != sxb.protocol.LiveStatus.HOST_RUNTIME_SNAPSHOT) {
      throw envelopeFailure("host runtime snapshot returned an unsupported status");
    }
    return typedHostRuntimeSnapshotResult(
        GeneratedLiveOperationBindingsV1.requireResultOp122(response),
        owner.observation,
        requiredAccountId,
        requiredRiskPolicy);
  }

  /** 读取下一市场日原始开盘观察所需的最小 lane carry 投影。 */
  Map<String, MarketDayOpenCarryV1> readMarketDayOpenCarry() {
    owner.requireOwnerThread();
    owner.requireOpen();
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp160ReadMarketDayOpenCarryRequestV1T request =
        new sxb.protocol.SxbOp160ReadMarketDayOpenCarryRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(before.sequence);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.READ_MARKET_DAY_OPEN_CARRY,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "market-day-open-carry:" + before.generation.value() + ":" + before.sequence);
    owner.requireTypedReadObservation(response, before, "market day-open carry");
    if (response.getStatus() != sxb.protocol.LiveStatus.AVAILABLE) {
      throw envelopeFailure("market day-open carry returned an unsupported status");
    }
    return typedMarketDayOpenCarry(GeneratedLiveOperationBindingsV1.requireResultOp160(response));
  }

  /**
   * 以 typed ABI122 读取当前 committed 宿主快照中的战役开局配置二进制快照。
   *
   * @param accountId 目标账户身份
   * @param riskPolicyId 风险策略身份
   * @return Rust 生成的版本化二进制配置快照
   */
  byte[] readCampaignStartConfigurationSnapshot(String accountId, String riskPolicyId) {
    owner.requireOwnerThread();
    owner.requireOpen();
    String requiredAccountId = requireText(accountId, "accountId");
    String requiredRiskPolicy = requireText(riskPolicyId, "riskPolicyId");
    sxb.protocol.SxbOp122ReadHostRuntimeSnapshotRequestV1T request =
        new sxb.protocol.SxbOp122ReadHostRuntimeSnapshotRequestV1T();
    request.setSchemaVersion(1L);
    request.setAccountId(requiredAccountId);
    request.setRiskPolicyId(requiredRiskPolicy);
    request.setExpectedGeneration(owner.observation.generation.value());
    request.setExpectedSequence(owner.observation.sequence);
    ObservationV1 before = owner.observation;
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.READ_HOST_RUNTIME_SNAPSHOT,
            request,
            LiveRuntimeOperationContextV1.Origin.LOAD,
            "host-snapshot:" + requiredAccountId + ":" + requiredRiskPolicy);
    sxb.protocol.SxbOp122ReadHostRuntimeSnapshotResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp122(response);
    owner.requireTypedReadObservation(response, before, "host runtime snapshot");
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
  HostRuntimePriceHistoryResultV1 readHostRuntimePriceHistory(
      String instrumentId, int maximumSamples, Long beforeDayId, Long beforeTick) {
    return readHostRuntimePriceHistory(
        instrumentId, maximumSamples, beforeDayId, beforeTick, false);
  }

  HostRuntimePriceHistoryResultV1 readHostRuntimePriceHistory(
      String instrumentId,
      int maximumSamples,
      Long beforeDayId,
      Long beforeTick,
      boolean includeIntraday) {
    owner.requireOwnerThread();
    owner.requireOpen();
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
    request.setExpectedGeneration(owner.observation.generation.value());
    request.setExpectedSequence(owner.observation.sequence);
    request.setInstrumentId(requiredInstrument);
    request.setMaximumSamples(maximumSamples);
    request.setIncludeIntraday(includeIntraday);
    if (beforeDayId != null) {
      request.setHasBeforeDayId(true);
      request.setBeforeDayId(beforeDayId.longValue());
      request.setHasBeforeTick(true);
      request.setBeforeTick(beforeTick.longValue());
    }
    ObservationV1 before = owner.observation;
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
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
                + Objects.toString(beforeTick, "")
                + ":"
                + includeIntraday);
    owner.requireTypedReadObservation(response, before, "host runtime price history");
    if (response.getStatus() != sxb.protocol.LiveStatus.HOST_RUNTIME_PRICE_HISTORY) {
      throw envelopeFailure("host runtime price history returned an unsupported status");
    }
    sxb.protocol.SxbOp124ReadHostRuntimePriceHistoryResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp124(response);
    return typedHostRuntimePriceHistoryResult(
        result, owner.observation, requiredInstrument, maximumSamples);
  }

  /**
   * 读取最新一页 Rust 已提交价格历史。
   *
   * @param instrumentId 标的身份
   * @param maximumSamples 单页样本数
   * @return 最新价格样本
   */
  List<CommittedPriceSampleV1> readHostRuntimePriceHistory(
      String instrumentId, int maximumSamples) {
    return owner.readHostRuntimePriceHistory(instrumentId, maximumSamples, null, null).samples();
  }

  /**
   * 导出完整 committed 状态的单个 sector_bourse.save 不透明快照文本。
   *
   * <p>该操作只读，不推进本地 observation；只有完整元数据和当前 observation 一致时才返回。
   *
   * @return 单 key 快照文本及其已校验元数据
   */
  CommittedSnapshotExportResultV1 exportCommittedSnapshot() {
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.EXPORT_COMMITTED_SNAPSHOT,
            new sxb.protocol.SxbOp120ExportCommittedSnapshotRequestV1T(),
            LiveRuntimeOperationContextV1.Origin.SAVE,
            "export-committed-" + owner.observation.sequence);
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
        owner.observation, wireBytes(result.getSnapshotEnvelope(), "snapshotEnvelope"), metadata);
  }
}
