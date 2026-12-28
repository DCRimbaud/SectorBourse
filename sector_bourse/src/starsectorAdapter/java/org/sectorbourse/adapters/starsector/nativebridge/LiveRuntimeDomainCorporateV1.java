/*
 * 职责：编排基金、分红、公司生命周期、公开事件与终止结算映射。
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
import java.util.Optional;
import java.util.OptionalLong;
import java.util.TreeMap;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyDailyObservationContextV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.runtime.MonthlyReportDividendClaimV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementCommandV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;

final class LiveRuntimeDomainCorporateV1 {
  private final LiveRuntimeDomainAdapterV1 owner;

  LiveRuntimeDomainCorporateV1(LiveRuntimeDomainAdapterV1 owner) {
    this.owner = owner;
  }

  /** 通过 ABI162 空追加读取当前 committed 公司目录；不推进 sequence。 */
  CompanyCatalogV1 readCommittedCompanyCatalog() {
    return syncCommittedCompanyCatalog(Collections.<CompanyCatalogEntryV1>emptyList(), true);
  }

  /** 通过 ABI162 严格追加缺失目录；Rust 原子提交后返回新的完整目录。 */
  CompanyCatalogV1 appendCommittedCompanyCatalog(List<CompanyCatalogEntryV1> additions) {
    Objects.requireNonNull(additions, "additions");
    if (additions.isEmpty()) {
      return readCommittedCompanyCatalog();
    }
    return syncCommittedCompanyCatalog(additions, false);
  }

  private CompanyCatalogV1 syncCommittedCompanyCatalog(
      List<CompanyCatalogEntryV1> additions, boolean readOnly) {
    owner.requireOwnerThread();
    owner.requireOpen();
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp162SyncCompanyCatalogRequestV1T request =
        new sxb.protocol.SxbOp162SyncCompanyCatalogRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(before.sequence);
    sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T[] encoded =
        new sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T
            [additions.size()];
    for (int index = 0; index < additions.size(); index++) {
      encoded[index] = CompanyCatalogV1.encodeEntry(additions.get(index));
    }
    request.setAdditions(encoded);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.SYNC_COMPANY_CATALOG,
            request,
            readOnly
                ? LiveRuntimeOperationContextV1.Origin.LOAD
                : LiveRuntimeOperationContextV1.Origin.OBSERVER,
            (readOnly ? "company-catalog-read:" : "company-catalog-append:")
                + before.generation.value()
                + ":"
                + before.sequence);
    boolean applied = response.getStatus() == sxb.protocol.LiveStatus.APPLIED;
    if (!applied && response.getStatus() != sxb.protocol.LiveStatus.UNCHANGED) {
      throw envelopeFailure("company catalog sync returned an unsupported status");
    }
    if (readOnly && applied) {
      throw envelopeFailure("company catalog read unexpectedly mutated state");
    }
    if (!readOnly && !applied) {
      throw envelopeFailure("company catalog append did not apply");
    }
    owner.acceptCompanyCatalogSyncObservation(response, before, applied);
    sxb.protocol.SxbOp162SyncCompanyCatalogResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp162(response);
    return CompanyCatalogV1.fromWireEntries(result.getCatalogEntries());
  }

  /**
   * 执行一条严格 canonical 的基金领域命令。
   *
   * @param request 不包含 generation/sequence 的强类型基金命令
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 基金命令结果
   */
  FundCommandResultV1 executeFundCommand(
      sxb.protocol.SxbOp039FundCommandRequestV1T request, long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    Objects.requireNonNull(request, "request");
    String kind = requireText(request.getKind(), "kind");
    request.setExpectedGeneration(owner.observation.generation.value());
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
  FundCommandResultV1 installFundRuntimeSnapshot(byte[] runtimeSnapshot) {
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
  FundCommandResultV1 initializeStage5FundRuntime(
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
  FundCommandResultV1 advanceFundServiceClock(long serviceTick, long serviceDay) {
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
  FundCommandResultV1 publishCompositeIndexFundNav(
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
  FundCommandResultV1 publishMoneyMarketFundNav(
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
  FundCommandResultV1 submitFundSubscription(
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
  FundCommandResultV1 submitFundRedemption(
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
  FundCommandResultV1 cancelFundOrder(String orderId, String reasonCode) {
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
  FundCommandResultV1 confirmFundWindow(String fundId, long cutoffTick) {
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
  FundCommandResultV1 prepareFundSettlement(String orderId) {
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
  FundCommandResultV1 markFundOrderSettled(String orderId, String ledgerTransactionId) {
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
  FundCommandResultV1 beginFundTermination(String fundId, String terminationId) {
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
  FundCommandResultV1 completeFundTermination(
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
    owner.requireOwnerThread();
    owner.requireOpen();
    long expectedSequence = owner.currentSequence();
    request.setExpectedGeneration(owner.observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    String kind = requireText(request.getKind(), "kind");
    return executeFundTyped(request, expectedSequence, origin, fundLogicalKey(kind, request));
  }

  private FundCommandResultV1 executeFundTyped(
      sxb.protocol.SxbOp039FundCommandRequestV1T request,
      long expectedSequence,
      LiveRuntimeOperationContextV1.Origin origin,
      String logicalKey) {
    ObservationV1 before = owner.observation;
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(sxb.protocol.LiveOperation.FUND_COMMAND, request, origin, logicalKey);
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
    ObservationV1 next = owner.typedCore.observation();
    LiveRuntimeDomainAdapterV1.requireCatalogMutationObservation(
        before, next, changed, expectedSequence);
    owner.observation = next;
    return new FundCommandResultV1(
        changed ? MutationStatusV1.APPLIED : MutationStatusV1.UNCHANGED,
        next,
        bookStateHash,
        runtimeStateHash,
        runtimeSchemaVersion,
        serviceTick,
        serviceDay);
  }

  /**
   * 读取 canonical 基金 runtime 快照。
   *
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 基金 runtime 快照；尚未安装时为空
   */
  Optional<FundSnapshotViewV1> readFundSnapshot(long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp040ReadFundSnapshotRequestV1T request =
        new sxb.protocol.SxbOp040ReadFundSnapshotRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.READ_FUND_SNAPSHOT,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "fund-snapshot:" + before.generation.value() + ":" + expectedSequence);
    owner.requireTypedReadObservation(response, before, "fund snapshot");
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
  Optional<FundViewV1> readFundView(long expectedSequence, String orderId) {
    owner.requireOwnerThread();
    owner.requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp041ReadFundViewRequestV1T request =
        new sxb.protocol.SxbOp041ReadFundViewRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    if (orderId != null) {
      request.setOrderId(requireText(orderId, "orderId"));
    }
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.READ_FUND_VIEW,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "fund-view:"
                + before.generation.value()
                + ":"
                + expectedSequence
                + ":"
                + (orderId == null ? "" : orderId));
    owner.requireTypedReadObservation(response, before, "fund view");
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
  DividendRuntimeMutationV1 installDividendRuntimeSnapshot(byte[] runtimeSnapshot) {
    Objects.requireNonNull(runtimeSnapshot, "runtimeSnapshot");
    if (runtimeSnapshot.length == 0) {
      throw new IllegalArgumentException("runtimeSnapshot must not be empty");
    }
    long expectedSequence = owner.currentSequence();
    sxb.protocol.SxbOp042DividendCommandRequestV1T request =
        new sxb.protocol.SxbOp042DividendCommandRequestV1T();
    request.setKind("INSTALL_SNAPSHOT");
    request.setRuntimeSnapshot(toUnsignedInts(runtimeSnapshot));
    request.setExpectedGeneration(owner.observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    ObservationV1 before = owner.observation;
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
  DividendRuntimeMutationV1 initializeDividendRuntime(String runtimeId, Long serviceDay) {
    long expectedSequence = owner.currentSequence();
    sxb.protocol.SxbOp042DividendCommandRequestV1T request =
        new sxb.protocol.SxbOp042DividendCommandRequestV1T();
    request.setKind("INITIALIZE_RUNTIME");
    request.setRuntimeId(requireText(runtimeId, "runtimeId"));
    if (serviceDay != null) {
      requireNonNegative(serviceDay.longValue(), "serviceDay");
      request.setHasServiceDay(true);
      request.setServiceDay(serviceDay.longValue());
    }
    request.setExpectedGeneration(owner.observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    ObservationV1 before = owner.observation;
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
  DividendActionMutationV1 registerDividendAction(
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
    long expectedSequence = owner.currentSequence();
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
    request.setExpectedGeneration(owner.observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    ObservationV1 before = owner.observation;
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
  DividendActionMutationV1 cancelDividendAction(String actionId) {
    long expectedSequence = owner.currentSequence();
    sxb.protocol.SxbOp042DividendCommandRequestV1T request =
        new sxb.protocol.SxbOp042DividendCommandRequestV1T();
    request.setKind("CANCEL_ACTION");
    request.setActionId(requireText(actionId, "actionId"));
    request.setExpectedGeneration(owner.observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    ObservationV1 before = owner.observation;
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
  DividendAdvanceResultV1 advanceDividendServiceDay(long serviceDay) {
    requireNonNegative(serviceDay, "serviceDay");
    long expectedSequence = owner.currentSequence();
    sxb.protocol.SxbOp042DividendCommandRequestV1T request =
        new sxb.protocol.SxbOp042DividendCommandRequestV1T();
    request.setKind("ADVANCE_TO");
    request.setHasServiceDay(true);
    request.setServiceDay(serviceDay);
    request.setExpectedGeneration(owner.observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    ObservationV1 before = owner.observation;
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
  DividendFreezeResultV1 freezeDividendRecordDay(
      String actionId, long recordDay, DividendPositionSnapshotV1 positions) {
    requireNonNegative(recordDay, "recordDay");
    Objects.requireNonNull(positions, "positions");
    long expectedSequence = owner.currentSequence();
    sxb.protocol.SxbOp042DividendCommandRequestV1T request =
        new sxb.protocol.SxbOp042DividendCommandRequestV1T();
    request.setKind("FREEZE_RECORD_DAY");
    request.setActionId(requireText(actionId, "actionId"));
    request.setHasRecordDay(true);
    request.setRecordDay(recordDay);
    request.setPositions(dividendPositionSnapshot(positions));
    request.setExpectedGeneration(owner.observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    ObservationV1 before = owner.observation;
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
  MonthlyReportDividendClaimV1 claimMonthlyReportDividendIncome(
      long gameDay,
      boolean monthBoundaryObserved,
      String accountId,
      Map<String, Long> signedUnitsByInstrument,
      Map<String, Price> cleanMarksByInstrument) {
    return monthlyReportDividendCommand(
        "CLAIM_MONTHLY_REPORT_INCOME",
        gameDay,
        monthBoundaryObserved,
        accountId,
        signedUnitsByInstrument,
        cleanMarksByInstrument,
        LiveRuntimeOperationContextV1.Origin.MONTHLY_REPORT,
        "dividend:CLAIM_MONTHLY_REPORT_INCOME:"
            + gameDay
            + ":"
            + requireText(accountId, "accountId"));
  }

  /** 仅投影月报股息的相同计算链，不登记 claim、不写账本、不推进 sequence。 */
  MonthlyReportDividendClaimV1 previewMonthlyReportDividendIncome(
      long gameDay,
      String accountId,
      Map<String, Long> signedUnitsByInstrument,
      Map<String, Price> cleanMarksByInstrument) {
    long expectedSequence = owner.currentSequence();
    return monthlyReportDividendCommand(
        "PREVIEW_MONTHLY_REPORT_INCOME",
        gameDay,
        false,
        accountId,
        signedUnitsByInstrument,
        cleanMarksByInstrument,
        LiveRuntimeOperationContextV1.Origin.OBSERVER,
        "dividend:PREVIEW_MONTHLY_REPORT_INCOME:"
            + gameDay
            + ":"
            + requireText(accountId, "accountId")
            + ":"
            + expectedSequence);
  }

  private MonthlyReportDividendClaimV1 monthlyReportDividendCommand(
      String kind,
      long gameDay,
      boolean monthBoundaryObserved,
      String accountId,
      Map<String, Long> signedUnitsByInstrument,
      Map<String, Price> cleanMarksByInstrument,
      LiveRuntimeOperationContextV1.Origin origin,
      String logicalKey) {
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
    long expectedSequence = owner.currentSequence();
    sxb.protocol.SxbOp042DividendCommandRequestV1T request =
        new sxb.protocol.SxbOp042DividendCommandRequestV1T();
    request.setKind(kind);
    request.setHasGameDay(true);
    request.setGameDay(gameDay);
    request.setHasMonthBoundaryObserved(true);
    request.setMonthBoundaryObserved(monthBoundaryObserved);
    request.setAccountId(checkedAccountId);
    request.setSignedUnits(signedUnits);
    request.setCleanMarks(cleanMarks);
    request.setExpectedGeneration(owner.observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    ObservationV1 before = owner.observation;
    return mapMonthlyReportDividendClaim(
        invokeDividendTyped(request, origin, logicalKey), before, expectedSequence);
  }

  /**
   * 读取当前公告的支付批次；不提交账本。
   *
   * @param actionId 公告身份
   * @return 支付批次结果
   */
  DividendPaymentBatchV1 prepareDividendPaymentBatch(String actionId) {
    long expectedSequence = owner.currentSequence();
    sxb.protocol.SxbOp042DividendCommandRequestV1T request =
        new sxb.protocol.SxbOp042DividendCommandRequestV1T();
    request.setKind("PREPARE_PAYMENT_BATCH");
    request.setActionId(requireText(actionId, "actionId"));
    request.setExpectedGeneration(owner.observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    ObservationV1 before = owner.observation;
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
  DividendPaymentSettlementV1 settleDividendPayment(String claimId) {
    long expectedSequence = owner.currentSequence();
    sxb.protocol.SxbOp042DividendCommandRequestV1T request =
        new sxb.protocol.SxbOp042DividendCommandRequestV1T();
    request.setKind("SETTLE_PAYMENT");
    request.setClaimId(requireText(claimId, "claimId"));
    request.setExpectedGeneration(owner.observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    ObservationV1 before = owner.observation;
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
  Optional<DividendSnapshotViewV1> readDividendSnapshot(long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp043ReadDividendSnapshotRequestV1T request =
        new sxb.protocol.SxbOp043ReadDividendSnapshotRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.READ_DIVIDEND_SNAPSHOT,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "dividend-snapshot:" + before.generation.value() + ":" + expectedSequence);
    owner.requireTypedReadObservation(response, before, "dividend snapshot");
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
  Optional<DividendViewV1> readDividendView(long expectedSequence, String activeScenario) {
    owner.requireOwnerThread();
    owner.requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    if (activeScenario != null) {
      requireText(activeScenario, "activeScenario");
    }
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp044ReadDividendViewRequestV1T request =
        new sxb.protocol.SxbOp044ReadDividendViewRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    if (activeScenario != null) {
      request.setActiveScenario(activeScenario);
    }
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.READ_DIVIDEND_VIEW,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "dividend-view:"
                + before.generation.value()
                + ":"
                + expectedSequence
                + ":"
                + (activeScenario == null ? "" : activeScenario));
    owner.requireTypedReadObservation(response, before, "dividend view");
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
  CompanyLifecycleCommandResultV1 invokeCompanyLifecycleCommand(
      sxb.protocol.SxbOp100CompanyLifecycleCommandRequestV1T request) {
    owner.requireOwnerThread();
    owner.requireOpen();
    Objects.requireNonNull(request, "request");
    ObservationV1 before = owner.observation;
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
        owner.invokeTyped(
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
        owner.typedMutationObservation(
            response, before, changed, false, "company lifecycle command");
    owner.observation = next;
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
  Optional<CompanyLifecycleSnapshotResultV1> readCompanyLifecycleSnapshotTyped(
      long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp101ReadCompanyLifecycleSnapshotRequestV1T request =
        new sxb.protocol.SxbOp101ReadCompanyLifecycleSnapshotRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.READ_COMPANY_LIFECYCLE_SNAPSHOT,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "company-lifecycle-read:" + before.generation.value() + ":" + expectedSequence);
    if (response.getStatus() != sxb.protocol.LiveStatus.COMPANY_LIFECYCLE_SNAPSHOT) {
      throw envelopeFailure("company lifecycle snapshot returned an unsupported status");
    }
    owner.requireTypedReadObservation(response, before, "company lifecycle snapshot");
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
    return Optional.of(
        new CompanyLifecycleSnapshotResultV1(owner.observation, snapshot, stateHash));
  }

  /** 以生成 typed ABI159 读取公司日观察所需的最小状态与停产账本。 */
  CompanyDailyObservationContextV1 readCompanyDailyObservationContextTyped(long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp159ReadCompanyObservationContextRequestV1T request =
        new sxb.protocol.SxbOp159ReadCompanyObservationContextRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.READ_COMPANY_OBSERVATION_CONTEXT,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "company-observation-context:" + before.generation.value() + ":" + expectedSequence);
    owner.requireTypedReadObservation(response, before, "company observation context");
    if (response.getStatus() != sxb.protocol.LiveStatus.AVAILABLE) {
      throw envelopeFailure("company observation context returned an unsupported status");
    }
    sxb.protocol.SxbOp159ReadCompanyObservationContextResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp159(response);
    sxb.protocol.SxbCompanyLifecycleWireCompanyLifecycleStateWireV1T[] sourceStates =
        result.getStates();
    if (sourceStates == null) {
      throw envelopeFailure("company observation context states are missing");
    }
    List<CompanyLifecycleStateV1> states =
        new ArrayList<CompanyLifecycleStateV1>(sourceStates.length);
    for (sxb.protocol.SxbCompanyLifecycleWireCompanyLifecycleStateWireV1T source : sourceStates) {
      if (source == null) {
        throw envelopeFailure("company observation context contains a null state");
      }
      states.add(CompanyLifecycleWireCodecV1.decodeState(source, "company observation context"));
    }
    Optional<IndustryDisruptionLedgerSnapshotV1> ledger =
        result.getIndustryDisruption() == null
            ? Optional.<IndustryDisruptionLedgerSnapshotV1>empty()
            : Optional.of(typedIndustryDisruptionLedger(result.getIndustryDisruption()));
    return new CompanyDailyObservationContextV1(states, ledger);
  }

  /** 以生成 typed ABI161 按需读取公司历史新闻档案。 */
  Optional<CompanyNewsArchiveSnapshotV1> readCompanyNewsArchiveTyped(long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp161ReadCompanyNewsArchiveRequestV1T request =
        new sxb.protocol.SxbOp161ReadCompanyNewsArchiveRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.READ_COMPANY_NEWS_ARCHIVE,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "company-news-archive:" + before.generation.value() + ":" + expectedSequence);
    owner.requireTypedReadObservation(response, before, "company news archive");
    if (response.getStatus() != sxb.protocol.LiveStatus.AVAILABLE) {
      throw envelopeFailure("company news archive returned an unsupported status");
    }
    return typedCompanyNewsArchive(GeneratedLiveOperationBindingsV1.requireResultOp161(response));
  }

  private sxb.protocol.ResponseEnvelopeV1T invokeDividendTyped(
      sxb.protocol.SxbOp042DividendCommandRequestV1T request,
      LiveRuntimeOperationContextV1.Origin origin,
      String logicalKey) {
    return owner.invokeTyped(
        sxb.protocol.LiveOperation.DIVIDEND_COMMAND, request, origin, logicalKey);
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
    ObservationV1 next = owner.typedCore.observation();
    LiveRuntimeDomainAdapterV1.requireCatalogMutationObservation(
        before, next, changed, expectedSequence);
    owner.observation = next;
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
    ObservationV1 next = owner.typedCore.observation();
    LiveRuntimeDomainAdapterV1.requireCatalogMutationObservation(
        before, next, changed, expectedSequence);
    owner.observation = next;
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
    ObservationV1 next = owner.typedCore.observation();
    LiveRuntimeDomainAdapterV1.requireCatalogMutationObservation(
        before, next, changed, expectedSequence);
    owner.observation = next;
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
    ObservationV1 next = owner.typedCore.observation();
    LiveRuntimeDomainAdapterV1.requireCatalogMutationObservation(
        before, next, changed, expectedSequence);
    owner.observation = next;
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
    if ((outcome == MonthlyReportDividendClaimV1.OutcomeV1.DEFERRED && result.getWriteReport())
        || (outcome == MonthlyReportDividendClaimV1.OutcomeV1.APPLIED
            && !result.getWriteReport())) {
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
    ObservationV1 next = owner.typedCore.observation();
    LiveRuntimeDomainAdapterV1.requireCatalogMutationObservation(
        before, next, changed, expectedSequence);
    owner.observation = next;
    if ((changed && outcome != MonthlyReportDividendClaimV1.OutcomeV1.APPLIED)
        || (!changed
            && outcome == MonthlyReportDividendClaimV1.OutcomeV1.APPLIED
            && !lines.isEmpty())) {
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
    ObservationV1 next = owner.typedCore.observation();
    LiveRuntimeDomainAdapterV1.requireCatalogMutationObservation(
        before, next, changed, expectedSequence);
    owner.observation = next;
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
    ObservationV1 next = owner.typedCore.observation();
    LiveRuntimeDomainAdapterV1.requireCatalogMutationObservation(
        before, next, changed, expectedSequence);
    owner.observation = next;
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
  TerminationSettlementReceiptV1 settleTermination(
      TerminationSettlementCommandV1 command,
      String auditBatchIdentityHash,
      Price referencePrice,
      RatePpm feeRate,
      Money fixedFee,
      RateBps explicitHaircut) {
    return owner.settleTermination(
        command,
        auditBatchIdentityHash,
        referencePrice,
        feeRate,
        fixedFee,
        explicitHaircut,
        owner.currentSequence());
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
  TerminationSettlementReceiptV1 settleTermination(
      TerminationSettlementCommandV1 command,
      String auditBatchIdentityHash,
      Price referencePrice,
      RatePpm feeRate,
      Money fixedFee,
      RateBps explicitHaircut,
      long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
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
    request.setExpectedGeneration(owner.observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    request.setCommand(payload);
    ObservationV1 before = owner.observation;
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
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
    ObservationV1 next = owner.typedCore.observation();
    owner.requireTerminationObservation(next, applied, expectedSequence);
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
    owner.observation = next;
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
  Optional<TerminationReceiptViewV1> terminationReceiptByIdempotencyKey(
      String accountId, String idempotencyKey) {
    return owner.terminationReceiptByIdempotencyKey(
        accountId, idempotencyKey, owner.currentSequence());
  }

  /**
   * 使用显式 sequence fence 按幂等键读取持久化终止回执。
   *
   * @param accountId 所属账户
   * @param idempotencyKey 原终止命令幂等键
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 回执视图；不存在时为空
   */
  Optional<TerminationReceiptViewV1> terminationReceiptByIdempotencyKey(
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
  Optional<TerminationReceiptViewV1> terminationReceiptByTransactionId(
      String accountId, String transactionId) {
    return owner.terminationReceiptByTransactionId(
        accountId, transactionId, owner.currentSequence());
  }

  /**
   * 使用显式 sequence fence 按交易身份读取持久化终止回执。
   *
   * @param accountId 所属账户
   * @param transactionId 终止账本交易身份
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 回执视图；不存在时为空
   */
  Optional<TerminationReceiptViewV1> terminationReceiptByTransactionId(
      String accountId, String transactionId, long expectedSequence) {
    return readTerminationReceipt(
        accountId, null, requireText(transactionId, "transactionId"), expectedSequence);
  }

  private Optional<TerminationReceiptViewV1> readTerminationReceipt(
      String accountId, String idempotencyKey, String transactionId, long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    String requiredAccountId = requireText(accountId, "accountId");
    requireNonNegative(expectedSequence, "expectedSequence");
    sxb.protocol.SxbOp015ReadTerminationReceiptRequestV1T request =
        new sxb.protocol.SxbOp015ReadTerminationReceiptRequestV1T();
    request.setExpectedGeneration(owner.observation.generation.value());
    request.setExpectedSequence(expectedSequence);
    request.setAccountId(requiredAccountId);
    request.setIdempotencyKey(idempotencyKey);
    request.setTransactionId(transactionId);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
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
    ObservationV1 next = owner.typedCore.observation();
    owner.requireTerminationObservation(next, false, expectedSequence);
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
    owner.observation = next;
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

  /** 将生成 typed ABI132 公开事件事实写入 Rust committed 状态。 */
  PublicEventRecordResultV1 recordPublicEvent(
      sxb.protocol.SxbOp132RecordPublicEventRequestV1T request) {
    owner.requireOwnerThread();
    owner.requireOpen();
    Objects.requireNonNull(request, "request");
    if (request.getSchemaVersion() != 1L || request.getGameDay() < 0L) {
      throw formatFailure("public event record request version or gameDay is invalid");
    }
    ObservationV1 before = owner.observation;
    String eventId = request.getEventId();
    String logicalKey =
        eventId == null || eventId.trim().isEmpty()
            ? "public-event:" + request.getGameDay()
            : "public-event:" + eventId;
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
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
        owner.typedMutationObservation(response, before, recorded, false, "public event record");
    owner.observation = next;
    return typedPublicEventRecordResult(body, next, recorded);
  }

  /**
   * 只读查询当前日与前一游戏日仍可参与市场信号的公开事件事实。
   *
   * @param currentDay 非负当前游戏日
   * @return 已校验的事件窗口；调用前后 observation 必须逐字段一致
   */
  PublicEventsReadResultV1 readPendingPublicEvents(long currentDay) {
    owner.requireOwnerThread();
    owner.requireOpen();
    requireNonNegative(currentDay, "currentDay");
    sxb.protocol.SxbOp133ReadPendingPublicEventsRequestV1T request =
        new sxb.protocol.SxbOp133ReadPendingPublicEventsRequestV1T();
    request.setSchemaVersion(1L);
    request.setCurrentDay(currentDay);
    return owner.readPendingPublicEvents(request);
  }

  /** 读取生成 typed ABI133 请求对应的公开事件窗口。 */
  PublicEventsReadResultV1 readPendingPublicEvents(
      sxb.protocol.SxbOp133ReadPendingPublicEventsRequestV1T request) {
    owner.requireOwnerThread();
    owner.requireOpen();
    Objects.requireNonNull(request, "request");
    if (request.getSchemaVersion() != 1L || request.getCurrentDay() < 0L) {
      throw formatFailure("public events read request version or currentDay is invalid");
    }
    ObservationV1 before = owner.observation;
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.READ_PENDING_PUBLIC_EVENTS,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "public-events:" + request.getCurrentDay());
    owner.requireTypedReadObservation(response, before, "public events read");
    if (response.getStatus() != sxb.protocol.LiveStatus.PUBLIC_EVENTS_READ) {
      throw envelopeFailure("public events read returned an unsupported status");
    }
    sxb.protocol.SxbOp133ReadPendingPublicEventsResultV1T body =
        GeneratedLiveOperationBindingsV1.requireResultOp133(response);
    return typedPublicEventsReadResult(body, owner.observation, request.getCurrentDay());
  }

  /**
   * 以单条 ABI123 命令执行 NPC 终止并映射回既有结算结果 DTO。
   *
   * @param accountId 玩家账户身份
   * @param instrumentId 已退市待结算股票身份
   * @param idempotencyKey 稳定 UI 幂等键
   * @return 已应用、重放、延迟、拒绝、冲突或需要恢复的结算结果
   */
  TerminationSettlementResultV1 executeNpcTermination(
      String accountId, String instrumentId, String idempotencyKey) {
    owner.requireOwnerThread();
    owner.requireOpen();
    String requiredAccount = requireText(accountId, "accountId");
    String requiredInstrument = requireText(instrumentId, "instrumentId");
    String requiredKey = requireText(idempotencyKey, "idempotencyKey");
    sxb.protocol.SxbOp123ExecuteNpcTerminationRequestV1T request =
        new sxb.protocol.SxbOp123ExecuteNpcTerminationRequestV1T();
    request.setSchemaVersion(1L);
    request.setExpectedGeneration(owner.observation.generation.value());
    request.setExpectedSequence(owner.observation.sequence);
    request.setAccountId(requiredAccount);
    request.setInstrumentId(requiredInstrument);
    request.setIdempotencyKey(requiredKey);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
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
    ObservationV1 next = owner.typedCore.observation();
    owner.requireMutationObservation(next, status == sxb.protocol.LiveStatus.APPLIED, false);
    sxb.protocol.SxbOp123ExecuteNpcTerminationResultV1T payload =
        GeneratedLiveOperationBindingsV1.requireResultOp123(response);
    TerminationSettlementResultV1 result =
        typedNpcTerminationReceipt(
            payload, status, requiredAccount, requiredInstrument, requiredKey);
    owner.observation = next;
    return result;
  }
}
