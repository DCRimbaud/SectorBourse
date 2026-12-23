/*
 * 文件职责：把参与者市场日初 bootstrap 请求交给无状态 ABI137，并返回重建的不可变结果 DTO。
 * 边界与不变量：只做严格请求序列化、单次原生调用、严格响应解析和不可变结果持有；
 * 信号选择、事件解释、策略读取、日初规划、流投影、冲突适应和上下文哈希全部由 Rust 持有。
 * 失败语义：原生调用或畸形响应 fail closed，不保留本地公式或逐端口回退。
 * 线程与生命周期：服务只持有无状态调用函数，无游戏对象、句柄、缓存或持久化副作用。
 */
package org.sectorbourse.modules.participant;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.ParticipantLiquidityInput;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.participant.ParticipantEventInputV1;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantFlowProjectionV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp137BootstrapParticipantMarketDayRequestV1T;

/** 将公开信号确定性地绑定为市场 tick 零参与者输入。 */
public final class ParticipantMarketBootstrapServiceV1 {
  private final ParticipantMarketBootstrapTransportV1.Call nativeCall;

  /** 使用进程级 ABI137 原生传输创建服务，首次调用时再解析当前绑定。 */
  public ParticipantMarketBootstrapServiceV1() {
    this(ParticipantMarketBootstrapTransportV1::invokeRequired);
  }

  /** 使用显式无状态原生调用函数创建协议测试服务。 */
  public ParticipantMarketBootstrapServiceV1(
      ParticipantMarketBootstrapTransportV1.Call nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  /**
   * 创建一个完整的 tick 零参与者投影。
   *
   * @param generationId 十位代际身份
   * @param instrumentId 标的身份
   * @param dayId 游戏日
   * @param seed 确定性种子
   * @param sharesOutstandingUnits 公司总股本
   * @param syntheticActivityUnits 当日基础活动
   * @param instrumentSpecHash 公司/工具证据哈希
   * @param marketOpenBaseHash 市场开盘基准哈希
   * @param previousDaySummaryHash 可选前日摘要
   * @param previousLiquiditySnapshotHash 上一真实快照或创世哨兵
   * @param signalBatch 已映射到该标的的公开信号
   * @return 完整参与者输入和投影
   */
  public ResultV1 create(
      String generationId,
      String instrumentId,
      long dayId,
      long seed,
      long sharesOutstandingUnits,
      long syntheticActivityUnits,
      String instrumentSpecHash,
      String marketOpenBaseHash,
      Optional<String> previousDaySummaryHash,
      String previousLiquiditySnapshotHash,
      PublicMarketSignalBatchV1 signalBatch,
      Optional<ParticipantMarketContextV1> previousContext) {
    return create(
        generationId,
        instrumentId,
        dayId,
        seed,
        sharesOutstandingUnits,
        syntheticActivityUnits,
        instrumentSpecHash,
        marketOpenBaseHash,
        previousDaySummaryHash,
        previousLiquiditySnapshotHash,
        Optional.of(Objects.requireNonNull(signalBatch, "signalBatch")),
        previousContext);
  }

  /**
   * 创建可没有活动公开信号的 tick 零参与者投影。
   *
   * @param signalBatch 当前有效公开信号；没有证据时为空，不得伪造来源
   * @param previousContext 可选上一已提交参与者上下文，允许跨多个游戏日
   * @return 完整参与者输入和投影
   */
  public ResultV1 create(
      String generationId,
      String instrumentId,
      long dayId,
      long seed,
      long sharesOutstandingUnits,
      long syntheticActivityUnits,
      String instrumentSpecHash,
      String marketOpenBaseHash,
      Optional<String> previousDaySummaryHash,
      String previousLiquiditySnapshotHash,
      Optional<PublicMarketSignalBatchV1> signalBatch,
      Optional<ParticipantMarketContextV1> previousContext) {
    Objects.requireNonNull(signalBatch, "signalBatch");
    Objects.requireNonNull(previousContext, "previousContext");
    ParticipantMarketBootstrapProtocolV1.RequestContext context =
        ParticipantMarketBootstrapProtocolV1.requestContext(
            generationId,
            instrumentId,
            dayId,
            seed,
            instrumentSpecHash,
            marketOpenBaseHash,
            previousDaySummaryHash,
            previousLiquiditySnapshotHash,
            signalBatch,
            previousContext);
    SxbOp137BootstrapParticipantMarketDayRequestV1T request =
        ParticipantMarketBootstrapProtocolV1.request(
            generationId,
            instrumentId,
            dayId,
            seed,
            sharesOutstandingUnits,
            syntheticActivityUnits,
            instrumentSpecHash,
            marketOpenBaseHash,
            previousDaySummaryHash,
            previousLiquiditySnapshotHash,
            signalBatch,
            previousContext);
    ResponseEnvelopeV1T response;
    try {
      response = nativeCall.invoke(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("participant bootstrap native call failed", failure);
    }
    return ParticipantMarketBootstrapProtocolV1.parseResponse(context, response);
  }

  /** 一个完整 tick 零参与者投影及其不可变来源。 */
  public static final class ResultV1 {
    private final ParticipantOpenInput openInput;
    private final ParticipantFlowStateV1 state;
    private final ParticipantFlowPolicyV1 policy;
    private final Optional<ParticipantEventInputV1> eventInput;
    private final ParticipantFlowProjectionV1 projection;
    private final ParticipantMarketContextV1 context;

    ResultV1(
        ParticipantOpenInput openInput,
        ParticipantFlowStateV1 state,
        ParticipantFlowPolicyV1 policy,
        ParticipantEventInputV1 eventInput,
        ParticipantFlowProjectionV1 projection,
        ParticipantMarketContextV1 context) {
      this.openInput = Objects.requireNonNull(openInput, "openInput");
      this.state = Objects.requireNonNull(state, "state");
      this.policy = Objects.requireNonNull(policy, "policy");
      this.eventInput = Optional.ofNullable(eventInput);
      this.projection = Objects.requireNonNull(projection, "projection");
      this.context = Objects.requireNonNull(context, "context");
    }

    public ParticipantOpenInput openInput() {
      return openInput;
    }

    public ParticipantFlowStateV1 state() {
      return state;
    }

    public ParticipantFlowPolicyV1 policy() {
      return policy;
    }

    public Optional<ParticipantEventInputV1> eventInput() {
      return eventInput;
    }

    public ParticipantFlowProjectionV1 projection() {
      return projection;
    }

    public ParticipantLiquidityInput liquidityInput() {
      return projection.liquidityInput();
    }

    public ParticipantMarketContextV1 context() {
      return context;
    }
  }
}
