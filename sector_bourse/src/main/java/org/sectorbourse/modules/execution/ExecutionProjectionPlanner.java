/*
 * 职责：把已提交账户、订单、行情和策略计划为确定的现金成交提案与剩余量处置。
 * 输入输出：输入必须来自同一 observation/fence；输出按稳定优先级排序，失败不得推进 sequence 或生成部分成交。
 * 边界：planner 不拥有订单、账本、持仓或市场状态。
 */

package org.sectorbourse.modules.execution;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.ExecutionIntentV1;
import org.sectorbourse.contracts.execution.ExecutionPlanResultV1;
import org.sectorbourse.contracts.execution.ExecutionProjectionPortV1;
import org.sectorbourse.contracts.execution.ExecutionProjectionReasonCode;
import org.sectorbourse.contracts.execution.FillProposalV1;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.RemainderAction;
import org.sectorbourse.contracts.execution.RemainderInstructionV1;
import org.sectorbourse.contracts.market.FixedPointMath;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.OrderQuantityRulesV1;

/**
 * 用于第 2 阶段执行意图和标记的纯确定性规划器。
 *
 * <p>规划器消耗不可变的订单和市场预测并最多返回一次填充 提案加上一项余数指令。它永远不会改变影响状态、流动性日状态， 账本、预留、持久订单或游戏状态。数量受意向数量限制，
 * 剩余预算和批量大小。限价和基本止损价格被视为保护 界限，不作为保证执行价格。
 */
public final class ExecutionProjectionPlanner implements ExecutionProjectionPortV1 {
  /** 当调用者没有明确的提案投影时使用零影响。 */
  private static final RateBps ZERO_IMPACT = RateBps.ofMinorUnits(0L);

  /** 完全确定性的执行顺序。 */
  private static final Comparator<ExecutionIntentV1> ORDER =
      new Comparator<ExecutionIntentV1>() {
        /** {@inheritDoc} */
        @Override
        public int compare(ExecutionIntentV1 left, ExecutionIntentV1 right) {
          if (left.side() != right.side()) {
            throw new IllegalArgumentException("execution sort requires one side per batch");
          }
          int comparison =
              Integer.compare(
                  left.sortKey().riskPriority().ordinal(),
                  right.sortKey().riskPriority().ordinal());
          if (comparison != 0) {
            return comparison;
          }
          comparison =
              left.side() == OrderSide.BUY
                  ? left.sortKey().pricePriority().compareTo(right.sortKey().pricePriority())
                  : right.sortKey().pricePriority().compareTo(left.sortKey().pricePriority());
          if (comparison != 0) {
            return comparison;
          }
          comparison =
              Long.compare(left.sortKey().createdMoment(), right.sortKey().createdMoment());
          if (comparison != 0) {
            return comparison;
          }
          comparison = Long.compare(left.sortKey().sequenceNo(), right.sortKey().sequenceNo());
          if (comparison != 0) {
            return comparison;
          }
          return left.sortKey().orderId().compareTo(right.sortKey().orderId());
        }
      };

  /** 创建无状态执行投影规划器。 */
  public ExecutionProjectionPlanner() {}

  /**
   * 返回一侧的不可变确定性比较器。
   *
   * @return 执行意图比较器
   * @throws IllegalArgumentException 来自两个意图使用不同方面时的比较
   */
  public Comparator<ExecutionIntentV1> orderComparator() {
    return ORDER;
  }

  /**
   * 返回一个同侧意图批次的确定性副本。
   *
   * @param intents 源意图
   * @return 不可修改的自然排序意图
   * @throws NullPointerException 如果列表或一个元素是 {@code null}
   * @throws IllegalArgumentException 如果双方混合或两个条目相同 价格创建序列审计前缀
   */
  public List<ExecutionIntentV1> sort(List<ExecutionIntentV1> intents) {
    Objects.requireNonNull(intents, "intents");
    OrderSide side = null;
    for (ExecutionIntentV1 intent : intents) {
      ExecutionIntentV1 required = Objects.requireNonNull(intent, "intent");
      if (side == null) {
        side = required.side();
      } else if (side != required.side()) {
        throw new IllegalArgumentException("execution sort requires one side per batch");
      }
    }
    return orderedCopy(intents);
  }

  /**
   * 返回仅限于一个执行端的确定性副本。
   *
   * @param intents 源意图
   * @param side 所需的买入或卖出方向
   * @return 不可修改的自然排序意图
   * @throws NullPointerException 如果列表、一个元素或边是 {@code null}
   * @throws IllegalArgumentException 如果意图有另一方或两个条目共享相同的内容 价格创建序列审计前缀
   */
  public List<ExecutionIntentV1> sortForSide(List<ExecutionIntentV1> intents, OrderSide side) {
    Objects.requireNonNull(intents, "intents");
    Objects.requireNonNull(side, "side");
    List<ExecutionIntentV1> ordered = new ArrayList<ExecutionIntentV1>(intents.size());
    for (ExecutionIntentV1 intent : intents) {
      ExecutionIntentV1 required = Objects.requireNonNull(intent, "intent");
      if (required.side() != side) {
        throw new IllegalArgumentException("intent side differs from the requested sort side");
      }
      ordered.add(required);
    }
    return orderedCopy(ordered);
  }

  /** 订购并审核已经经过侧面验证的列表。 */
  private static List<ExecutionIntentV1> orderedCopy(List<ExecutionIntentV1> intents) {
    List<ExecutionIntentV1> ordered = new ArrayList<ExecutionIntentV1>(intents.size());
    ordered.addAll(intents);
    Collections.sort(ordered, ORDER);
    Set<AuditPrefix> auditPrefixes = new HashSet<AuditPrefix>();
    for (ExecutionIntentV1 intent : ordered) {
      AuditPrefix prefix =
          new AuditPrefix(
              intent.sortKey().pricePriority(),
              intent.sortKey().createdMoment(),
              intent.sortKey().sequenceNo());
      if (!auditPrefixes.add(prefix)) {
        throw new IllegalArgumentException(
            "duplicate price-created-sequence execution audit prefix");
      }
    }
    return Collections.unmodifiableList(ordered);
  }

  /**
   * 使用零提案影响组件来规划一个意图。
   *
   * @param intent 不可变的执行意图
   * @param currentTick 非负当前执行刻度
   * @param dayTickFence 明确的日内或最后一天的栅栏
   * @param tickBudgetRemaining 剩余当前刻度单位
   * @param dayBudgetRemaining 剩余当日单位
   * @param lotSize 严格正手数
   * @param referencePrice 当前查看参考价格
   * @param executablePrice 用于保护检查的当前侧引号
   * @param participantLiquidityInputHash 小写 SHA-256 参与者输入哈希
   * @param marketBaseSnapshotHash 小写 SHA-256 市场基础哈希
   * @return 不可变执行投影
   */
  public ExecutionPlanResultV1 plan(
      ExecutionIntentV1 intent,
      long currentTick,
      ExecutionDayTickFenceV1 dayTickFence,
      Quantity tickBudgetRemaining,
      Quantity dayBudgetRemaining,
      Quantity lotSize,
      Price referencePrice,
      Price executablePrice,
      String participantLiquidityInputHash,
      String marketBaseSnapshotHash) {
    return plan(
        intent,
        currentTick,
        dayTickFence,
        tickBudgetRemaining,
        dayBudgetRemaining,
        lotSize,
        referencePrice,
        executablePrice,
        ZERO_IMPACT,
        ZERO_IMPACT,
        ZERO_IMPACT,
        participantLiquidityInputHash,
        marketBaseSnapshotHash);
  }

  /**
   * 通过明确的冻结影响预测来计划一个意图。
   *
   * @param intent 不可变的执行意图
   * @param currentTick 非负当前执行刻度
   * @param dayTickFence 明确的日内或最后一天的围栏
   * @param tickBudgetRemaining 剩余当前刻度单位
   * @param dayBudgetRemaining 剩余当日单位
   * @param lotSize 严格正手数
   * @param referencePrice 当前查看参考价格
   * @param executablePrice 用于保护检查的当前侧引号
   * @param temporaryImpactBps 非负面临时影响预测
   * @param requestedPermanentImpactBps 请求永久影响预测
   * @param realizedPermanentImpactBps 实现了永久影响投影
   * @param participantLiquidityInputHash 小写 SHA-256 参与者输入哈希
   * @param marketBaseSnapshotHash 小写 SHA-256 市场基础哈希
   * @return 不可变执行投影
   * @throws NullPointerException 如果必需参数是 {@code null}
   * @throws IllegalArgumentException 如果刻度、批次、预算关系或影响预测是 无效
   */
  @Override
  public ExecutionPlanResultV1 plan(
      ExecutionIntentV1 intent,
      long currentTick,
      ExecutionDayTickFenceV1 dayTickFence,
      Quantity tickBudgetRemaining,
      Quantity dayBudgetRemaining,
      Quantity lotSize,
      Price referencePrice,
      Price executablePrice,
      RateBps temporaryImpactBps,
      RateBps requestedPermanentImpactBps,
      RateBps realizedPermanentImpactBps,
      String participantLiquidityInputHash,
      String marketBaseSnapshotHash) {
    Objects.requireNonNull(intent, "intent");
    Objects.requireNonNull(dayTickFence, "dayTickFence");
    Objects.requireNonNull(tickBudgetRemaining, "tickBudgetRemaining");
    Objects.requireNonNull(dayBudgetRemaining, "dayBudgetRemaining");
    Objects.requireNonNull(lotSize, "lotSize");
    Objects.requireNonNull(referencePrice, "referencePrice");
    Objects.requireNonNull(executablePrice, "executablePrice");
    Objects.requireNonNull(temporaryImpactBps, "temporaryImpactBps");
    Objects.requireNonNull(requestedPermanentImpactBps, "requestedPermanentImpactBps");
    Objects.requireNonNull(realizedPermanentImpactBps, "realizedPermanentImpactBps");
    if (currentTick < 0L || currentTick < intent.sortKey().createdMoment()) {
      throw new IllegalArgumentException("currentTick precedes the intent creation moment");
    }
    if (lotSize.units() <= 0L) {
      throw new IllegalArgumentException("lotSize must be strictly positive");
    }
    if (temporaryImpactBps.minorUnits() < 0L) {
      throw new IllegalArgumentException("temporary impact must be non-negative");
    }
    validateOrderDefinition(intent);

    if (intent.orderType() == OrderType.BASIC_STOP && !triggerSatisfied(intent, executablePrice)) {
      return unfilledResult(
          intent,
          currentTick,
          dayTickFence,
          intent.quantity(),
          ExecutionProjectionReasonCode.PENDING_TRIGGER);
    }
    if (outsideProtection(intent, executablePrice)) {
      return unfilledResult(
          intent,
          currentTick,
          dayTickFence,
          intent.quantity(),
          ExecutionProjectionReasonCode.PENDING_PROTECTION);
    }

    long executableUnits =
        OrderQuantityRulesV1.executableQuantity(
            intent.side(),
            intent.quantity().units(),
            tickBudgetRemaining.units(),
            dayBudgetRemaining.units(),
            lotSize.units());
    if (executableUnits == 0L) {
      return unfilledResult(
          intent,
          currentTick,
          dayTickFence,
          intent.quantity(),
          ExecutionProjectionReasonCode.LIQUIDITY_STALL);
    }

    Quantity executableQuantity = Quantity.ofUnits(executableUnits);
    Quantity remainingQuantity = Quantity.ofUnits(intent.quantity().units() - executableUnits);
    if (remainingQuantity.units() == 0L) {
      FillProposalV1 proposal =
          proposal(
              intent,
              currentTick,
              executableQuantity,
              referencePrice,
              executablePrice,
              temporaryImpactBps,
              requestedPermanentImpactBps,
              realizedPermanentImpactBps,
              null,
              participantLiquidityInputHash,
              marketBaseSnapshotHash);
      return new ExecutionPlanResultV1(proposal, null, ExecutionProjectionReasonCode.FILLED);
    }

    RemainderInstructionV1 remainder =
        remainder(
            intent, currentTick, remainingQuantity, remainderDisposition(intent, dayTickFence));
    FillProposalV1 proposal =
        proposal(
            intent,
            currentTick,
            executableQuantity,
            referencePrice,
            executablePrice,
            temporaryImpactBps,
            requestedPermanentImpactBps,
            realizedPermanentImpactBps,
            remainder.remainderInstructionId(),
            participantLiquidityInputHash,
            marketBaseSnapshotHash);
    return new ExecutionPlanResultV1(proposal, remainder, remainder.reasonCode());
  }

  /** 防守上应用窄序型场地合同。 */
  private static void validateOrderDefinition(ExecutionIntentV1 intent) {
    switch (intent.orderType()) {
      case MARKET:
        requirePresence(intent, false, false, false);
        break;
      case LIMIT:
        requirePresence(intent, true, false, false);
        break;
      case BASIC_STOP:
        requirePresence(intent, false, true, true);
        if (intent.protectionBps().get().minorUnits() < 0L) {
          throw new IllegalArgumentException("basic-stop protection must be non-negative");
        }
        break;
      default:
        throw new AssertionError("unreachable order type");
    }
  }

  /** 需要精确的可选字段存在组合。 */
  private static void requirePresence(
      ExecutionIntentV1 intent, boolean hasLimit, boolean hasTrigger, boolean hasProtection) {
    if (intent.limitPrice().isPresent() != hasLimit
        || intent.triggerPrice().isPresent() != hasTrigger
        || intent.protectionBps().isPresent() != hasProtection) {
      throw new IllegalArgumentException("intent fields do not match its order type");
    }
  }

  /** 测试限制和基本停止触发/保护界限。 */
  private static boolean outsideProtection(ExecutionIntentV1 intent, Price executablePrice) {
    if (intent.orderType() == OrderType.LIMIT) {
      Price limit = intent.limitPrice().get();
      return intent.side() == OrderSide.BUY
          ? executablePrice.compareTo(limit) > 0
          : executablePrice.compareTo(limit) < 0;
    }
    if (intent.orderType() == OrderType.BASIC_STOP) {
      Price trigger = intent.triggerPrice().get();
      long tolerance =
          FixedPointMath.mulDivHalfAway(
              trigger.raw(), intent.protectionBps().get().minorUnits(), RateBps.RATIO_DENOMINATOR);
      if (intent.side() == OrderSide.BUY) {
        long maximumRaw = FixedPointMath.checkedAdd(trigger.raw(), tolerance);
        return executablePrice.raw() > maximumRaw;
      }
      long minimumRaw = FixedPointMath.checkedSubtract(trigger.raw(), tolerance);
      return minimumRaw > 0L && executablePrice.raw() < minimumRaw;
    }
    return false;
  }

  /** 测试此侧是否满足基本停止触发条件。 */
  private static boolean triggerSatisfied(ExecutionIntentV1 intent, Price executablePrice) {
    Price trigger = intent.triggerPrice().get();
    return intent.side() == OrderSide.BUY
        ? executablePrice.compareTo(trigger) >= 0
        : executablePrice.compareTo(trigger) <= 0;
  }

  /** 通过其常见的到期日或等待结果路由一条零填充路径。 */
  private static ExecutionPlanResultV1 unfilledResult(
      ExecutionIntentV1 intent,
      long currentTick,
      ExecutionDayTickFenceV1 dayTickFence,
      Quantity remainingQuantity,
      ExecutionProjectionReasonCode reasonCode) {
    if (expiresAtDayEnd(intent, dayTickFence)) {
      return expiryResult(intent, currentTick, remainingQuantity);
    }
    return waitingResult(intent, currentTick, remainingQuantity, reasonCode);
  }

  /** 创建没有提案的通用最终日到期结果。 */
  private static ExecutionPlanResultV1 expiryResult(
      ExecutionIntentV1 intent, long currentTick, Quantity remainingQuantity) {
    RemainderInstructionV1 remainder =
        remainder(
            intent,
            currentTick,
            remainingQuantity,
            new RemainderDisposition(
                RemainderAction.EXPIRE, ExecutionProjectionReasonCode.DAY_EXPIRED));
    return new ExecutionPlanResultV1(null, remainder, ExecutionProjectionReasonCode.DAY_EXPIRED);
  }

  /** 创建一个没有提议的等待结果。 */
  private static ExecutionPlanResultV1 waitingResult(
      ExecutionIntentV1 intent,
      long currentTick,
      Quantity remainingQuantity,
      ExecutionProjectionReasonCode reasonCode) {
    RemainderInstructionV1 remainder =
        new RemainderInstructionV1(
            deterministicId("rem", intent.intentId(), currentTick),
            intent.intentId(),
            remainingQuantity,
            RemainderAction.WAIT,
            reasonCode);
    return new ExecutionPlanResultV1(null, remainder, reasonCode);
  }

  /** 用一种处置创建余数。 */
  private static RemainderInstructionV1 remainder(
      ExecutionIntentV1 intent,
      long currentTick,
      Quantity remainingQuantity,
      RemainderDisposition disposition) {
    return new RemainderInstructionV1(
        deterministicId("rem", intent.intentId(), currentTick),
        intent.intentId(),
        remainingQuantity,
        disposition.action,
        disposition.reasonCode);
  }

  /** 将填充策略映射到部分填充剩余行为。 */
  private static RemainderDisposition remainderDisposition(
      ExecutionIntentV1 intent, ExecutionDayTickFenceV1 dayTickFence) {
    switch (intent.fillPolicy()) {
      case PARTIAL_CANCEL:
        return new RemainderDisposition(
            RemainderAction.CANCEL_REMAINDER, ExecutionProjectionReasonCode.REMAINDER_CANCELLED);
      case REMAINING_ACTIVE:
        return new RemainderDisposition(
            RemainderAction.REMAIN_ACTIVE, ExecutionProjectionReasonCode.REMAINDER_ACTIVE);
      case DAY:
        return expiresAtDayEnd(intent, dayTickFence)
            ? new RemainderDisposition(
                RemainderAction.EXPIRE, ExecutionProjectionReasonCode.DAY_EXPIRED)
            : new RemainderDisposition(
                RemainderAction.REMAIN_ACTIVE, ExecutionProjectionReasonCode.REMAINDER_ACTIVE);
      default:
        throw new AssertionError("unreachable fill policy");
    }
  }

  /** 测试当日有效订单的一个常见最终报价规则。 */
  private static boolean expiresAtDayEnd(
      ExecutionIntentV1 intent, ExecutionDayTickFenceV1 dayTickFence) {
    return intent.fillPolicy() == OrderFillPolicy.DAY
        && dayTickFence == ExecutionDayTickFenceV1.FINAL_TICK_OF_DAY;
  }

  /** 创建一个具有确定性身份的提案。 */
  private static FillProposalV1 proposal(
      ExecutionIntentV1 intent,
      long currentTick,
      Quantity executableQuantity,
      Price referencePrice,
      Price fillPrice,
      RateBps temporaryImpactBps,
      RateBps requestedPermanentImpactBps,
      RateBps realizedPermanentImpactBps,
      String remainderInstructionId,
      String participantLiquidityInputHash,
      String marketBaseSnapshotHash) {
    return new FillProposalV1(
        deterministicId("proposal", intent.intentId(), currentTick),
        intent.intentId(),
        intent.generationId(),
        currentTick,
        executableQuantity,
        referencePrice,
        fillPrice,
        temporaryImpactBps,
        requestedPermanentImpactBps,
        realizedPermanentImpactBps,
        remainderInstructionId,
        participantLiquidityInputHash,
        marketBaseSnapshotHash);
  }

  /** 创建一个稳定的、独立于过程的投影恒等式。 */
  private static String deterministicId(String kind, String intentId, long tick) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] encoded =
          digest.digest(
              (kind + "/" + intentId + "/" + Long.toString(tick)).getBytes(StandardCharsets.UTF_8));
      StringBuilder result = new StringBuilder(kind.length() + 1 + encoded.length * 2);
      result.append(kind).append('-');
      for (byte value : encoded) {
        result.append(String.format("%02x", value & 0xff));
      }
      return result.toString();
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  /** 一种部分填充剩余配置。 */
  private static final class RemainderDisposition {
    /** 显式余数操作。 */
    private final RemainderAction action;

    /** 匹配稳定的原因。 */
    private final ExecutionProjectionReasonCode reasonCode;

    /** 创建一对处置对。 */
    private RemainderDisposition(RemainderAction action, ExecutionProjectionReasonCode reasonCode) {
      this.action = action;
      this.reasonCode = reasonCode;
    }
  }

  /** 非订单 ID 审核前缀在一侧必须是唯一的。 */
  private static final class AuditPrefix {
    /** 有效相反价格。 */
    private final Price price;

    /** 规范创建勾选。 */
    private final long createdMoment;

    /** 稳定的账户序列。 */
    private final long sequenceNo;

    /** 创建一个审核前缀。 */
    private AuditPrefix(Price price, long createdMoment, long sequenceNo) {
      this.price = price;
      this.createdMoment = createdMoment;
      this.sequenceNo = sequenceNo;
    }

    /** {@inheritDoc} */
    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof AuditPrefix)) {
        return false;
      }
      AuditPrefix that = (AuditPrefix) other;
      return createdMoment == that.createdMoment
          && sequenceNo == that.sequenceNo
          && price.equals(that.price);
    }

    /** {@inheritDoc} */
    @Override
    public int hashCode() {
      return Objects.hash(price, createdMoment, sequenceNo);
    }
  }
}
