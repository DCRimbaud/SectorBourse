// 提供由 Stage 2B 黄金夹具构建的首日离线市场开放图，供相邻契约与适配器包测试共享。
// 不变量：所有访问器返回不可变对象，图内各对象哈希与引用彼此一致且可重复构建。
// 边界：仅暴露只读入口，不承担任何校验或状态变更职责；复用失败应指向底层黄金夹具被改动。

package org.sectorbourse.contracts.market.offlinecycle.probe;

import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.ParticipantLiquidityInput;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCandidateV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandReceiptV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommitHeaderV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDayCloseCommandV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDayCloseInputV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDayOpenCommandV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDayOpenInputV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketIdempotencyEntryV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketIdempotencyIndexV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketOpenContextV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootPublishRequestV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketTickCommandV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketTickInputV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineTickPolicyV1;

/**
 * 供相邻契约与适配器包中测试共享的有效首日开放图。
 *
 * <p>该图由现有的 Stage 2B 黄金夹具构建，仅暴露不可变引用。 复用此入口可避免仓库测试重复底层市场 输入与根。
 */
public final class OfflineMarketOpenGraphFixture {
  private final OfflineInputCommandContractTest.VerificationFixture graph;

  private OfflineMarketOpenGraphFixture(OfflineInputCommandContractTest.VerificationFixture graph) {
    this.graph = graph;
  }

  /**
   * 构建不可变的首日开放图。
   *
   * @return 可复用的开放图夹具
   */
  public static OfflineMarketOpenGraphFixture openDayOne() {
    return new OfflineMarketOpenGraphFixture(
        OfflineInputCommandContractTest.VerificationFixture.d1());
  }

  /**
   * 返回保留的开市上下文。
   *
   * @return 不可变的开市上下文
   */
  public OfflineMarketOpenContextV1 context() {
    return graph.context();
  }

  /**
   * 返回命令头。
   *
   * @return 不可变的命令头
   */
  public OfflineMarketCommitHeaderV1 header() {
    return graph.header();
  }

  /**
   * 返回命令回执。
   *
   * @return 不可变的命令回执
   */
  public OfflineMarketCommandReceiptV1 receipt() {
    return graph.receipt();
  }

  /**
   * 返回幂等条目。
   *
   * @return 不可变的幂等条目
   */
  public OfflineMarketIdempotencyEntryV1 entry() {
    return graph.entry();
  }

  /**
   * 返回幂等索引。
   *
   * @return 不可变的幂等索引
   */
  public OfflineMarketIdempotencyIndexV1 index() {
    return graph.idempotencyIndex();
  }

  /**
   * 返回已发布的根。
   *
   * @return 不可变的已发布根
   */
  public OfflineMarketRootV1 root() {
    return graph.root();
  }

  /**
   * 返回完全哈希后的候选。
   *
   * @return 不可变的候选
   */
  public OfflineMarketCandidateV1 candidate() {
    return graph.candidate();
  }

  /**
   * 返回根发布请求。
   *
   * @return 不可变的根发布请求
   */
  public OfflineMarketRootPublishRequestV1 request() {
    return graph.request();
  }

  /**
   * 返回开日命令。
   *
   * @return 不可变的开日命令
   */
  public OfflineMarketDayOpenCommandV1 openCommand() {
    return graph.openCommand();
  }

  /**
   * 返回完整的开日输入。
   *
   * @return 不可变的开日输入
   */
  public OfflineMarketDayOpenInputV1 openDayInput() {
    return graph.openDayInput();
  }

  /**
   * 返回黄金图所使用的有序 tick 输入。
   *
   * @return 不可变的 tick 输入
   */
  public OfflineMarketTickInputV1 tickInput() {
    return graph.tickInput();
  }

  /**
   * 返回黄金图所使用的有序 tick 命令。
   *
   * @return 不可变的 tick 命令
   */
  public OfflineMarketTickCommandV1 tickCommand() {
    return graph.tickCommand();
  }

  /**
   * 返回黄金图所使用的闭日输入。
   *
   * @return 不可变的闭日输入
   */
  public OfflineMarketDayCloseInputV1 closeInput() {
    return graph.closeInput();
  }

  /**
   * 返回黄金图所使用的闭日命令。
   *
   * @return 不可变的闭日命令
   */
  public OfflineMarketDayCloseCommandV1 closeCommand() {
    return graph.closeCommand();
  }

  /**
   * 返回已解析的 tick 策略。
   *
   * @return 不可变的 tick 策略
   */
  public OfflineTickPolicyV1 policy() {
    return graph.policy();
  }

  /**
   * 返回开日黄金图所使用的有效非空流动性快照。
   *
   * @return tick 零处的不可变流动性快照
   */
  public LiquiditySnapshot liquiditySnapshot() {
    return graph.liquiditySnapshot();
  }

  /**
   * 返回开日黄金图所使用的有效单 tick 流动性日状态。
   *
   * @return 游标一处的不可变流动性日状态
   */
  public LiquidityDayState tickDayState() {
    return graph.tickDayState();
  }

  /**
   * 返回开日黄金图所使用的参与者流动性输入。
   *
   * @return tick 零处的不可变参与者流动性输入
   */
  public ParticipantLiquidityInput participantLiquidityInput() {
    return graph.participantLiquidityInput();
  }
}
