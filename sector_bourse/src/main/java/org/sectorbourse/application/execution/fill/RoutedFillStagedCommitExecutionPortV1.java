/*
 * 职责：按工具把 fill 提交和只读查询确定性路由到对应 execution port。
 * 边界：全部端口必须共享屏障和 impact 策略；主工具缺失或重复 key 时拒绝装配。
 */
package org.sectorbourse.application.execution.fill;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitContextV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitExecutionPortV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitParticipantV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitResultV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3PermitV1;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;

/** 面向多个 fill 执行端口、按工具确定性路由的 router。 */
public final class RoutedFillStagedCommitExecutionPortV1
    implements FillStagedCommitExecutionPortV1 {
  private final String primaryInstrumentId;
  private final Map<String, FillStagedCommitExecutionPortV1> ports;
  private final List<String> instrumentIds;
  private final MutationBarrierV1 mutationBarrier;
  private final FillImpactTransitionPolicyV1 impactTransitionPolicy;

  /**
   * 创建一份已验证 router。
   *
   * @param primaryInstrumentId 旧无参 current-state 入口使用的工具
   * @param instrumentPorts key 唯一的工具到端口 map
   * @throws NullPointerException 必填参数或元素为 {@code null} 时抛出
   * @throws IllegalArgumentException map 为空、key 非法、主工具缺失、屏障不同或 impact 策略不同时抛出
   */
  public RoutedFillStagedCommitExecutionPortV1(
      String primaryInstrumentId,
      Map<String, ? extends FillStagedCommitExecutionPortV1> instrumentPorts) {
    this.primaryInstrumentId = requireKey(primaryInstrumentId, "primaryInstrumentId");
    Objects.requireNonNull(instrumentPorts, "instrumentPorts");
    if (instrumentPorts.isEmpty()) {
      throw new IllegalArgumentException("instrumentPorts must not be empty");
    }
    TreeMap<String, FillStagedCommitExecutionPortV1> copied =
        new TreeMap<String, FillStagedCommitExecutionPortV1>();
    MutationBarrierV1 requiredBarrier = null;
    FillImpactTransitionPolicyV1 requiredPolicy = null;
    for (Map.Entry<String, ? extends FillStagedCommitExecutionPortV1> entry :
        instrumentPorts.entrySet()) {
      String instrumentId = requireKey(entry.getKey(), "instrumentId");
      FillStagedCommitExecutionPortV1 port =
          Objects.requireNonNull(entry.getValue(), "instrumentPort");
      if (copied.put(instrumentId, port) != null) {
        throw new IllegalArgumentException("instrumentPorts contains a duplicate key");
      }
      if (requiredBarrier == null) {
        requiredBarrier = port.mutationBarrier();
      } else if (requiredBarrier != port.mutationBarrier()) {
        throw new IllegalArgumentException("instrument ports must share one mutation barrier");
      }
      FillImpactTransitionPolicyV1 policy =
          port.impactTransitionPolicy()
              .orElseThrow(
                  () -> new IllegalArgumentException("instrument port impact policy is absent"));
      if (requiredPolicy == null) {
        requiredPolicy = policy;
      } else if (!requiredPolicy.equals(policy)) {
        throw new IllegalArgumentException(
            "instrument ports must share one impact transition policy");
      }
    }
    if (!copied.containsKey(this.primaryInstrumentId)) {
      throw new IllegalArgumentException("primaryInstrumentId is not present in instrumentPorts");
    }
    this.ports = Collections.unmodifiableMap(copied);
    this.instrumentIds = Collections.unmodifiableList(new ArrayList<String>(copied.keySet()));
    this.mutationBarrier = requiredBarrier;
    this.impactTransitionPolicy = requiredPolicy;
  }

  /**
   * 按确定性字典序返回工具身份。
   *
   * @return 不可变工具身份列表
   */
  public List<String> instrumentIds() {
    return instrumentIds;
  }

  /**
   * 返回旧无参 current-state 入口使用的工具。
   *
   * @return 主工具可见 ASCII 身份
   */
  public String primaryInstrumentId() {
    return primaryInstrumentId;
  }

  /** 按命令工具路由一次提交。 */
  @Override
  public FillStagedCommitResultV1 commit(
      FillStagedCommitContextV1 context, FillStagedCommitParticipantV1 participant) {
    Objects.requireNonNull(context, "context");
    return lane(context.instrumentId()).commit(context, participant);
  }

  /** 按 permit 的工具路由 Stage 3 提交。 */
  @Override
  public FillStagedCommitResultV1 commitStage3(FillStagedCommitStage3PermitV1 permit) {
    Objects.requireNonNull(permit, "permit");
    return lane(permit.instrumentId()).commitStage3(permit);
  }

  /** 返回主工具当前已提交市场状态。 */
  @Override
  public Optional<FillStagedCommitMarketStateV1> currentMarketState() {
    return currentMarketState(primaryInstrumentId);
  }

  /** 返回指定工具当前已提交市场状态。 */
  @Override
  public Optional<FillStagedCommitMarketStateV1> currentMarketState(String instrumentId) {
    FillStagedCommitExecutionPortV1 port = ports.get(requireKey(instrumentId, "instrumentId"));
    return port == null
        ? Optional.<FillStagedCommitMarketStateV1>empty()
        : port.currentMarketState();
  }

  /** 返回全部端口共享的 impact 转移策略。 */
  @Override
  public Optional<FillImpactTransitionPolicyV1> impactTransitionPolicy() {
    return Optional.of(impactTransitionPolicy);
  }

  /** 按 journal 幂等 key 查找唯一已提交记录。 */
  @Override
  public Optional<FillStagedCommitRecordV1> findRecord(String journalIdempotencyKey) {
    Objects.requireNonNull(journalIdempotencyKey, "journalIdempotencyKey");
    FillStagedCommitRecordV1 found = null;
    for (FillStagedCommitExecutionPortV1 port : ports.values()) {
      Optional<FillStagedCommitRecordV1> candidate = port.findRecord(journalIdempotencyKey);
      if (candidate.isPresent()) {
        if (found != null) {
          throw new IllegalStateException("fill record exists in more than one instrument port");
        }
        found = candidate.get();
      }
    }
    return Optional.ofNullable(found);
  }

  /** 返回全部端口共享的变更屏障。 */
  @Override
  public MutationBarrierV1 mutationBarrier() {
    return mutationBarrier;
  }

  FillStagedCommitExecutionPortV1 lane(String instrumentId) {
    FillStagedCommitExecutionPortV1 port = ports.get(requireKey(instrumentId, "instrumentId"));
    if (port == null) {
      throw new IllegalArgumentException("no fill port is bound for instrument");
    }
    return port;
  }

  private static String requireKey(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be empty");
    }
    return value;
  }
}
