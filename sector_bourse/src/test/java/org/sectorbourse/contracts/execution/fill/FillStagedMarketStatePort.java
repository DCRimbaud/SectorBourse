// 成交市场状态三元组的窄化内存暂存端口，继承代数围栏感知接口。
// prepare 构造 expected/next 复合对象且不得更改当前公开状态；commit 通过一次引用赋值发布预构建快照，重复 commit 返回原始结果。
// rollback 默认委托 discard；discard 幂等，可返回先前已提交或拒绝。
// containsCommittedState 仅依据已记录的精确 expected/next 转换链判定祖先关系，不得从可变哈希推断或接受链外状态。

package org.sectorbourse.contracts.execution.fill;

import java.util.Map;
import java.util.Optional;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/**
 * 针对参与一次成交的市场状态三元组的窄化内存暂存端口。
 *
 * <p>prepare 不得更改当前公开的复合对象。commit 通过一次引用赋值发布预先构建的 快照/日/影响复合对象。重复 commit 返回 原始结果。
 */
public interface FillStagedMarketStatePort extends MutationBarrierAwareV1 {
  /**
   * 市场 tick 的确定性价格与双边报价转移端口。
   *
   * <p>实现必须由 Rust 单源算法提供；本端口只承载不可变输入和结果，不包含 Java 公式回退。
   */
  interface PriceTransitionPortV1 {
    /**
     * 返回未绑定实现；调用方一旦尝试推进市场 tick 必须 fail-closed。
     *
     * @return 显式未绑定端口
     */
    static PriceTransitionPortV1 unbound() {
      return new PriceTransitionPortV1() {
        @Override
        public PriceTransitionV1 transition(
            String instrumentId,
            String generationId,
            long dayId,
            long nextTick,
            long currentCleanMarkRaw,
            long tickBudgetUnits,
            long spreadBps,
            long effectiveSpreadBps) {
          throw new IllegalStateException("market price transition port is unbound");
        }
      };
    }

    /**
     * 计算下一 tick 的 clean mark 与双边报价。
     *
     * @param instrumentId 标的稳定标识
     * @param generationId 运行时业务代次
     * @param dayId 当前市场日
     * @param nextTick 目标 tick
     * @param currentCleanMarkRaw 上一已提交 clean mark 原始价格
     * @param tickBudgetUnits 目标 tick 基础活动预算
     * @param spreadBps 快照市场价差基点
     * @param effectiveSpreadBps 快照有效价差基点
     * @return 闭合的 clean mark、bid 和 ask 原始价格
     */
    PriceTransitionV1 transition(
        String instrumentId,
        String generationId,
        long dayId,
        long nextTick,
        long currentCleanMarkRaw,
        long tickBudgetUnits,
        long spreadBps,
        long effectiveSpreadBps);

    /**
     * 将完整已提交市场状态推进到下一可执行 tick。
     *
     * @param before 当前完整已提交市场状态
     * @return 新状态；日终或无需推进时为空
     */
    default Optional<FillStagedCommitMarketStateV1> advanceSnapshotToNextTick(
        FillStagedCommitMarketStateV1 before) {
      throw new IllegalStateException("market lane transition port is unbound");
    }

    /**
     * 将位于最后可执行 tick 的完整市场状态切换到闭市游标。
     *
     * @param before 当前完整已提交市场状态
     * @return 闭市状态；已经闭市时为空
     */
    default Optional<FillStagedCommitMarketStateV1> closeDay(FillStagedCommitMarketStateV1 before) {
      throw new IllegalStateException("market lane transition port is unbound");
    }

    /**
     * 按版本化冲击策略推导成交后的完整冲击状态。
     *
     * <p>实现必须由 Rust 单源数学提供；本方法只接收不可变策略和成交输入，不包含 Java 公式回退。
     *
     * @param policy 本次成交冻结的冲击策略
     * @param beforeState 成交前已提交冲击状态
     * @param side 成交方向
     * @param fillQuantity 已实现数量
     * @param baseVolumeAtOpen 开日基础成交量
     * @param participantInputHash 参与者输入哈希
     * @param fillId 成交标识
     * @param tick 当前成交 tick
     * @param fillSequence 下一成交序列号
     * @param realizedPermanentImpact 已实现永久冲击
     * @param nextStateVersion 下一冲击状态版本
     * @return 闭合的成交后冲击状态
     */
    default ImpactState transitionImpact(
        FillImpactTransitionPolicyV1 policy,
        ImpactState beforeState,
        OrderSide side,
        Quantity fillQuantity,
        Quantity baseVolumeAtOpen,
        String participantInputHash,
        String fillId,
        long tick,
        long fillSequence,
        RateBps realizedPermanentImpact,
        long nextStateVersion) {
      throw new IllegalStateException("fill impact transition port is unbound");
    }

    /**
     * 将一次已实现成交的预算消耗、成交序列和冲击投影应用到当前市场 lane。
     *
     * <p>实现必须由 Rust 单源市场状态机提供；本方法只转发不可变输入并返回闭合下一状态。
     *
     * @param before 成交前已提交市场状态
     * @param beforeBudgetTick 成交前预算 tick
     * @param afterTickConsumed 成交后目标 tick 累计消耗
     * @param afterDayConsumed 成交后当日累计消耗
     * @param fillSequence 成交后成交序列
     * @param afterImpactState 成交后已校验冲击状态
     * @return 推进后的不可变市场状态
     */
    default FillStagedCommitMarketStateV1 transitionFillState(
        FillStagedCommitMarketStateV1 before,
        long beforeBudgetTick,
        Quantity afterTickConsumed,
        Quantity afterDayConsumed,
        long fillSequence,
        ImpactState afterImpactState) {
      throw new IllegalStateException("fill market state transition port is unbound");
    }

    /**
     * 将一组同步 lane 作为一个原子结果推进到下一可执行 tick。
     *
     * <p>实现必须由 Rust 单源集合状态机校验时钟并生成全部下一状态；Java 只发布返回结果。
     *
     * @param current 按工具标识索引的当前不可变市场状态
     * @return 全部下一状态；全部 lane 日终时为空
     */
    default Optional<Map<String, FillStagedCommitMarketStateV1>> advanceAllSnapshotsToNextTick(
        Map<String, FillStagedCommitMarketStateV1> current) {
      throw new IllegalStateException("market lane-set transition port is unbound");
    }

    /**
     * 将一组同步 lane 原子切换到完整日终闭市状态。
     *
     * @param current 按工具标识索引的当前不可变市场状态
     * @return 全部闭市状态；全部 lane 已闭市时为空
     */
    default Optional<Map<String, FillStagedCommitMarketStateV1>> closeAllSnapshotsToDayEnd(
        Map<String, FillStagedCommitMarketStateV1> current) {
      throw new IllegalStateException("market lane-set transition port is unbound");
    }

    /**
     * 校验并应用完整次日开盘 bundle。
     *
     * @param current 当前处于完整日终的 lane 集合
     * @param bundle 待应用的下一交易日完整开盘状态
     * @return Rust 校验后的全部开盘状态
     */
    default Map<String, FillStagedCommitMarketStateV1> applyNextDayOpen(
        Map<String, FillStagedCommitMarketStateV1> current,
        org.sectorbourse.contracts.runtime.MarketDayOpenBundleV1 bundle) {
      throw new IllegalStateException("market lane-set transition port is unbound");
    }
  }

  /** 下一 tick 的不可变 clean mark 与双边报价原始值。 */
  final class PriceTransitionV1 {
    private final long cleanMarkRaw;
    private final long bidRaw;
    private final long askRaw;

    /**
     * 创建一个经过协议边界传递的价格转移结果。
     *
     * @param cleanMarkRaw 下一 clean mark 原始价格
     * @param bidRaw 下一 bid 原始价格
     * @param askRaw 下一 ask 原始价格
     */
    public PriceTransitionV1(long cleanMarkRaw, long bidRaw, long askRaw) {
      this.cleanMarkRaw = cleanMarkRaw;
      this.bidRaw = bidRaw;
      this.askRaw = askRaw;
    }

    /** 返回下一 clean mark 原始价格。 */
    public long cleanMarkRaw() {
      return cleanMarkRaw;
    }

    /** 返回下一 bid 原始价格。 */
    public long bidRaw() {
      return bidRaw;
    }

    /** 返回下一 ask 原始价格。 */
    public long askRaw() {
      return askRaw;
    }
  }

  /**
   * 准备一对 expected/current 与 next 复合对象。
   *
   * @param mutation 不可变市场状态变更
   * @return 已准备或已拒绝的组件结果
   */
  FillStagedComponentResultV1 prepare(FillStagedMarketStateMutationV1 mutation);

  /**
   * 发布一个已准备的市场状态候选。
   *
   * @param candidate 不透明的已准备候选
   * @return 已提交、先前已提交或已拒绝的结果
   */
  FillStagedComponentResultV1 commit(FillStagedComponentCandidateV1 candidate);

  /**
   * 将一个已提交的候选恢复到其捕获的先前状态。
   *
   * @param candidate 该所有者先前发布的精确候选
   * @return 已丢弃或已处于丢弃状态的组件结果
   */
  default FillStagedComponentResultV1 rollback(FillStagedComponentCandidateV1 candidate) {
    return discard(candidate);
  }

  /**
   * 丢弃一个已准备的市场状态候选。
   *
   * @param candidate 不透明的已准备候选
   * @return 幂等丢弃、先前提交或拒绝
   */
  FillStagedComponentResultV1 discard(FillStagedComponentCandidateV1 candidate);

  /**
   * 返回当前已提交的市场状态复合对象。
   *
   * @return 可选的当前复合对象
   */
  Optional<FillStagedCommitMarketStateV1> current();

  /**
   * 返回某个状态是否为当前已提交状态或其某个已关闭的祖先。
   *
   * <p>内存所有者记录每次成功转换的精确 expected/next 引用。 实现不得从可变哈希推断祖先关系，也不得接受不在 已提交链中的状态。
   *
   * @param state 候选历史复合对象
   * @return 仅当该状态位于已提交祖先链中时为 {@code true}
   */
  boolean containsCommittedState(FillStagedCommitMarketStateV1 state);

  /**
   * 返回驱动该市场所有者的确定性价格与冲击转移端口。
   *
   * <p>默认返回显式未绑定端口，确保缺少生产注入时 fail-closed，而不在 Java 中重算业务结果。
   *
   * @return 市场价格与冲击转移端口
   */
  default PriceTransitionPortV1 priceTransitionPort() {
    return PriceTransitionPortV1.unbound();
  }
}
