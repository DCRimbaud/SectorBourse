/*
 * 职责：编排借券、费用、债务、保证金容量与风险只读投影。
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
import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.StockBorrowPoolViewV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;

final class LiveRuntimeDomainRiskV1 {
  private final LiveRuntimeDomainAdapterV1 owner;

  LiveRuntimeDomainRiskV1(LiveRuntimeDomainAdapterV1 owner) {
    this.owner = owner;
  }

  /** 在当前权威 sequence 下召回借券合同。 */
  BorrowRecallResultV1 recallBorrow(
      String accountId, String borrowId, long recallTick, long buyInWindowTicks) {
    return owner.recallBorrow(
        accountId, borrowId, recallTick, buyInWindowTicks, owner.currentSequence());
  }

  /** 在显式 sequence fence 下召回借券合同。 */
  BorrowRecallResultV1 recallBorrow(
      String accountId,
      String borrowId,
      long recallTick,
      long buyInWindowTicks,
      long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    String account = requireText(accountId, "accountId");
    String borrow = requireText(borrowId, "borrowId");
    requireNonNegative(recallTick, "recallTick");
    if (buyInWindowTicks <= 0L) {
      throw new IllegalArgumentException("buyInWindowTicks must be positive");
    }
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp025RecallBorrowRequestV1T request =
        new sxb.protocol.SxbOp025RecallBorrowRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    request.setAccountId(account);
    request.setBorrowId(borrow);
    request.setRecallTick(recallTick);
    request.setBuyInWindowTicks(buyInWindowTicks);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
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
        owner.typedMutationObservation(
            response, before, status == sxb.protocol.LiveStatus.APPLIED, false, "recallBorrow");
    owner.observation = next;
    return new BorrowRecallResultV1(
        next,
        status == sxb.protocol.LiveStatus.APPLIED
            ? MutationStatusV1.APPLIED
            : MutationStatusV1.REPLAYED,
        recallTick,
        deadline);
  }

  /** 在当前权威 sequence 下执行强制买券。 */
  BuyInResultV1 executeBuyIn(
      String accountId, String borrowId, String evidenceHash, long executionTick) {
    return owner.executeBuyIn(
        accountId, borrowId, evidenceHash, executionTick, owner.currentSequence());
  }

  /** 在显式 sequence fence 下执行强制买券。 */
  BuyInResultV1 executeBuyIn(
      String accountId,
      String borrowId,
      String evidenceHash,
      long executionTick,
      long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    String account = requireText(accountId, "accountId");
    String borrow = requireText(borrowId, "borrowId");
    String evidence = requireSha256Text(evidenceHash, "evidenceHash");
    requireNonNegative(executionTick, "executionTick");
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp026ExecuteBuyInRequestV1T request =
        new sxb.protocol.SxbOp026ExecuteBuyInRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    request.setAccountId(account);
    request.setBorrowId(borrow);
    request.setEvidenceHash(evidence);
    request.setExecutionTick(executionTick);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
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
    ObservationV1 next =
        owner.typedMutationObservation(response, before, true, false, "executeBuyIn");
    owner.observation = next;
    return new BuyInResultV1(next, transactionId);
  }

  /** 在当前权威 sequence 下为一个活动借券合同计提当前游戏日费用。 */
  BorrowFeeAccrualResultV1 accrueBorrowFee(String accountId, String borrowId, long gameDay) {
    return owner.accrueBorrowFee(accountId, borrowId, gameDay, owner.currentSequence());
  }

  /** 在显式 sequence fence 下为一个活动借券合同计提当前游戏日费用。 */
  BorrowFeeAccrualResultV1 accrueBorrowFee(
      String accountId, String borrowId, long gameDay, long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    String account = requireText(accountId, "accountId");
    String borrow = requireText(borrowId, "borrowId");
    requireNonNegative(gameDay, "gameDay");
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp027AccrueBorrowFeeRequestV1T request =
        new sxb.protocol.SxbOp027AccrueBorrowFeeRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    request.setAccountId(account);
    request.setBorrowId(borrow);
    request.setGameDay(gameDay);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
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
        owner.typedMutationObservation(
            response, before, status == sxb.protocol.LiveStatus.APPLIED, false, "accrueBorrowFee");
    owner.observation = next;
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
  DebtRepaymentResultV1 repayDebt(String accountId, Money amount, String idempotencyKey) {
    return owner.repayDebt(accountId, amount, idempotencyKey, owner.currentSequence());
  }

  /** 在显式 sequence fence 下使用自由现金偿还无担保债务。 */
  DebtRepaymentResultV1 repayDebt(
      String accountId, Money amount, String idempotencyKey, long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    String account = requireText(accountId, "accountId");
    Objects.requireNonNull(amount, "amount");
    if (amount.isNegative() || amount.isZero()) {
      throw new IllegalArgumentException("amount must be positive");
    }
    String key = requireText(idempotencyKey, "idempotencyKey");
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp028RepayDebtRequestV1T request =
        new sxb.protocol.SxbOp028RepayDebtRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    request.setAccountId(account);
    request.setAmountMinorUnits(amount.minorUnits());
    request.setIdempotencyKey(key);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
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
        owner.typedMutationObservation(
            response, before, status == sxb.protocol.LiveStatus.APPLIED, false, "repayDebt");
    owner.observation = next;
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
   * 在当前 observation 下读取一个股票风险投影。
   *
   * @param accountId 账户身份
   * @param riskPolicyId 风险策略身份
   * @return 不可变强类型风险投影
   */
  RiskReadResultV1 readRisk(String accountId, String riskPolicyId) {
    return readRisk(
        owner.observation.generation,
        owner.currentSequence(),
        accountId,
        riskPolicyId,
        false,
        null);
  }

  /**
   * 在当前 generation 和显式 sequence 下读取一个股票风险投影。
   *
   * @param accountId 账户身份
   * @param riskPolicyId 风险策略身份
   * @param expectedSequence 显式 sequence fence
   * @return 不可变强类型风险投影
   */
  RiskReadResultV1 readRisk(String accountId, String riskPolicyId, long expectedSequence) {
    return readRisk(
        owner.observation.generation, expectedSequence, accountId, riskPolicyId, false, null);
  }

  /** 在当前 observation 下读取风险结果和 Rust 风险账户投影。 */
  RiskReadResultV1 readRiskWithAccountProjection(
      String accountId, String riskPolicyId, String borrowInstrumentId) {
    return readRisk(
        owner.observation.generation,
        owner.currentSequence(),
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
  RiskReadResultV1 readRisk(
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
    owner.requireOwnerThread();
    owner.requireOpen();
    Objects.requireNonNull(expectedGeneration, "expectedGeneration");
    requireNonNegative(expectedSequence, "expectedSequence");
    requireText(accountId, "accountId");
    requireText(riskPolicyId, "riskPolicyId");
    requireOptionalText(borrowInstrumentId, "borrowInstrumentId");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp010ReadRiskRequestV1T request = new sxb.protocol.SxbOp010ReadRiskRequestV1T();
    request.setExpectedGeneration(expectedGeneration.value());
    request.setExpectedSequence(expectedSequence);
    request.setAccountId(accountId);
    request.setRiskPolicyId(riskPolicyId);
    request.setIncludeRiskAccountProjection(includeRiskAccountProjection);
    request.setBorrowInstrumentId(borrowInstrumentId);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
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
    owner.requireTypedReadObservation(response, before, "readRisk");
    return typedRiskRead(
        response.getStatus(),
        result,
        owner.observation,
        accountId,
        riskPolicyId,
        includeRiskAccountProjection,
        borrowInstrumentId);
  }

  /**
   * 读取当前 observation 下的股票借券池。
   *
   * @param accountId 可选账户过滤，空值表示全部合同
   * @param instrumentId 可选标的过滤，空值表示全部池
   * @return 不可变借券池和合同视图
   */
  List<StockBorrowPoolViewV1> readBorrowPools(String accountId, String instrumentId) {
    return owner.readBorrowPools(
        owner.observation.generation, owner.currentSequence(), accountId, instrumentId);
  }

  /**
   * 在显式 sequence 下读取股票借券池。
   *
   * @param accountId 可选账户过滤
   * @param instrumentId 可选标的过滤
   * @param expectedSequence 显式 sequence fence
   * @return 不可变借券池和合同视图
   */
  List<StockBorrowPoolViewV1> readBorrowPools(
      String accountId, String instrumentId, long expectedSequence) {
    return owner.readBorrowPools(
        owner.observation.generation, expectedSequence, accountId, instrumentId);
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
  List<StockBorrowPoolViewV1> readBorrowPools(
      GenerationId expectedGeneration,
      long expectedSequence,
      String accountId,
      String instrumentId) {
    owner.requireOwnerThread();
    owner.requireOpen();
    Objects.requireNonNull(expectedGeneration, "expectedGeneration");
    requireNonNegative(expectedSequence, "expectedSequence");
    requireOptionalText(accountId, "accountId");
    requireOptionalText(instrumentId, "instrumentId");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp020ReadBorrowPoolsRequestV1T request =
        new sxb.protocol.SxbOp020ReadBorrowPoolsRequestV1T();
    request.setExpectedGeneration(expectedGeneration.value());
    request.setExpectedSequence(expectedSequence);
    request.setAccountId(accountId);
    request.setInstrumentId(instrumentId);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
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
    owner.requireTypedReadObservation(response, before, "borrow-pools read");
    return Collections.unmodifiableList(
        new ArrayList<StockBorrowPoolViewV1>(
            typedBorrowPools(result.getPools(), accountId, instrumentId)));
  }
}
