/*
 * 文件职责：声明冲突适应状态机的窄端口，供 bootstrap 服务调用单一权威实现。
 * 边界：只传递已校验策略、上一日状态和公开信号事实；实现方负责全部战争适应与损伤去重计算。
 */
package org.sectorbourse.contracts.participant;

import java.util.List;

/** 冲突适应状态机窄端口。 */
public interface ConflictAdaptationEnginePortV1 {
  /** 返回始终拒绝的未绑定端口，生产构造缺失依赖时必须失败关闭。 */
  static ConflictAdaptationEnginePortV1 unbound() {
    return new ConflictAdaptationEnginePortV1() {
      @Override
      public ConflictAdaptationStateV1 initialize(
          ConflictAdaptationPolicyV1 policy,
          String instrumentId,
          long dayId,
          List<PublicMarketSignalV1> signals) {
        throw new IllegalStateException("conflict adaptation engine port is unbound");
      }

      @Override
      public ConflictAdaptationStateV1 advance(
          ConflictAdaptationStateV1 previous,
          ConflictAdaptationPolicyV1 policy,
          long dayId,
          List<PublicMarketSignalV1> signals) {
        throw new IllegalStateException("conflict adaptation engine port is unbound");
      }
    };
  }

  /** 从指定日期的公开信号建立首个冲突适应状态。 */
  ConflictAdaptationStateV1 initialize(
      ConflictAdaptationPolicyV1 policy,
      String instrumentId,
      long dayId,
      List<PublicMarketSignalV1> signals);

  /** 将已有状态推进到目标日期。 */
  ConflictAdaptationStateV1 advance(
      ConflictAdaptationStateV1 previous,
      ConflictAdaptationPolicyV1 policy,
      long dayId,
      List<PublicMarketSignalV1> signals);
}
