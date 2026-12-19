/*
 * 职责：保存停牌后终止流动性报价及其幂等身份。
 * 边界：报价必须基于已提交 plan、价格记录、事件和市场时钟，并在共享屏障内发布。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.sectorbourse.contracts.account.CommittedMarketClockV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.settlement.CompanyTerminationEventV1;
import org.sectorbourse.contracts.settlement.SettlementHashV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuotePort;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuotePublisherPort;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteStatusV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordV1;

/** runtime 持有的停牌后终止流动性报价已提交来源。 */
public final class RuntimeTerminationLiquidityQuoteStore
    implements TerminationLiquidityQuotePort, TerminationLiquidityQuotePublisherPort {
  private final MutationBarrierV1 mutationBarrier;
  private final Map<String, TerminationLiquidityQuoteV1> quotes =
      new TreeMap<String, TerminationLiquidityQuoteV1>();
  private final Map<String, String> quoteIdByIdentity = new TreeMap<String, String>();

  /**
   * 在 runtime 屏障上创建空报价存储。
   *
   * @param mutationBarrier 精确共享 runtime 屏障
   */
  public RuntimeTerminationLiquidityQuoteStore(MutationBarrierV1 mutationBarrier) {
    this.mutationBarrier = Objects.requireNonNull(mutationBarrier, "mutationBarrier");
  }

  /** 按稳定 quote id 顺序捕获全部已提交报价。 */
  List<TerminationLiquidityQuoteV1> captureSnapshot() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return Collections.unmodifiableList(
          new ArrayList<TerminationLiquidityQuoteV1>(quotes.values()));
    } finally {
      lease.close();
    }
  }

  /** 恢复已提交报价及其幂等身份。 */
  static RuntimeTerminationLiquidityQuoteStore restoreSnapshot(
      MutationBarrierV1 mutationBarrier, List<TerminationLiquidityQuoteV1> values) {
    RuntimeTerminationLiquidityQuoteStore restored =
        new RuntimeTerminationLiquidityQuoteStore(mutationBarrier);
    for (TerminationLiquidityQuoteV1 quote : values) {
      if (!SettlementHashV1.recomputeLiquidityQuoteHash(quote).equals(quote.quoteHash())) {
        throw new IllegalArgumentException("termination quote snapshot hash mismatch");
      }
      if (restored.quotes.put(quote.quoteId(), quote) != null) {
        throw new IllegalArgumentException("duplicate termination quote identity");
      }
      restored.quoteIdByIdentity.put(
          identity(
              quote.planId(),
              quote.planHash(),
              quote.accountId(),
              quote.settlementGameDay(),
              quote.stateGeneration()),
          quote.quoteId());
    }
    return restored;
  }

  /**
   * 为账户与结算日发布或返回一个已认证报价。
   *
   * @param accountId 正在结算剩余持仓的账户
   * @param plan 已签发终止计划
   * @param record 已认证价格记录
   * @param event 已提交终止事件
   * @param clock 当前已提交市场时钟
   * @param stateGeneration 报价执行 generation
   * @param notionalBudget 每批 notional 预算
   * @param remainingDailyNotional 剩余日 notional 预算
   * @param budgetPolicyVersion 预算策略版本
   * @param budgetPolicyHash 预算策略哈希
   * @param liquidityPolicyVersion 流动性策略版本
   * @param liquidityPolicyHash 流动性策略哈希
   * @param expiresAtTick 包含端点的报价过期 tick
   * @param settlementGameDay 结算游戏日
   * @return 不可变已认证报价
   * @throws IllegalArgumentException 报价身份冲突或报价已过期时抛出
   */
  public TerminationLiquidityQuoteV1 publish(
      String accountId,
      TerminationExecutionPlanV1 plan,
      TerminationPriceRecordV1 record,
      CompanyTerminationEventV1 event,
      CommittedMarketClockV1 clock,
      long stateGeneration,
      Money notionalBudget,
      Money remainingDailyNotional,
      int budgetPolicyVersion,
      String budgetPolicyHash,
      int liquidityPolicyVersion,
      String liquidityPolicyHash,
      long expiresAtTick,
      long settlementGameDay) {
    Objects.requireNonNull(accountId, "accountId");
    Objects.requireNonNull(plan, "plan");
    Objects.requireNonNull(record, "record");
    Objects.requireNonNull(event, "event");
    Objects.requireNonNull(clock, "clock");
    Objects.requireNonNull(notionalBudget, "notionalBudget");
    Objects.requireNonNull(remainingDailyNotional, "remainingDailyNotional");
    String identity =
        identity(plan.planId(), plan.planHash(), accountId, settlementGameDay, stateGeneration);
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      String existingId = quoteIdByIdentity.get(identity);
      if (existingId != null) {
        TerminationLiquidityQuoteV1 existing = quotes.get(existingId);
        if (existing != null
            && existing.planId().equals(plan.planId())
            && existing.planHash().equals(plan.planHash())
            && existing.accountId().equals(accountId)
            && existing.settlementGameDay() == settlementGameDay
            && existing.stateGeneration() == stateGeneration) {
          return existing;
        }
        throw new IllegalArgumentException("termination quote identity conflict");
      }
      String quoteId = SettlementHashV1.derivedId("termination-liquidity-quote", identity);
      String idempotencyKey =
          SettlementHashV1.derivedId("termination-liquidity-quote-idem", identity);
      TerminationLiquidityQuoteV1 quote =
          new TerminationLiquidityQuoteV1(
              quoteId,
              idempotencyKey,
              plan.planId(),
              plan.planHash(),
              accountId,
              plan.instrumentId(),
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
              settlementGameDay,
              stateGeneration,
              clock.marketEvidenceHash(),
              notionalBudget,
              remainingDailyNotional,
              plan.feePolicyHash(),
              plan.feePolicyVersion(),
              plan.settlementFeeRate(),
              plan.fixedFee(),
              plan.explicitTerminationHaircut(),
              plan.settlementMode(),
              budgetPolicyVersion,
              budgetPolicyHash,
              liquidityPolicyVersion,
              liquidityPolicyHash,
              expiresAtTick,
              TerminationLiquidityQuoteStatusV1.CERTIFIED,
              "NONE");
      if (!quote.usableAt(clock.tick())) {
        throw new IllegalArgumentException("termination quote expired at current tick");
      }
      quotes.put(quoteId, quote);
      quoteIdByIdentity.put(identity, quoteId);
      return quote;
    } finally {
      lease.close();
    }
  }

  /** 保存报价快照并校验运行时围栏。 */
  @Override
  public Optional<TerminationLiquidityQuoteV1> quote(String quoteId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return Optional.ofNullable(quotes.get(quoteId));
    } finally {
      lease.close();
    }
  }

  /** 返回 runtime 共享变更屏障。 */
  @Override
  public MutationBarrierV1 mutationBarrier() {
    return mutationBarrier;
  }

  private static String identity(
      String planId,
      String planHash,
      String accountId,
      long settlementGameDay,
      long stateGeneration) {
    return planId
        + "|"
        + planHash
        + "|"
        + accountId
        + "|"
        + settlementGameDay
        + "|"
        + stateGeneration;
  }
}
