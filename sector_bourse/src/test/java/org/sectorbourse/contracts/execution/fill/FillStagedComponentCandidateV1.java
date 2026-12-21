// 私有暂存组件候选的不可变标识，由种类与不透明候选标识组成。
// candidateId 经 FillContractText 校验为可见 ASCII 且不超过 128 字符，构造时拒绝空值与非法格式。

package org.sectorbourse.contracts.execution.fill;

import java.util.Objects;

/** 单个私有暂存组件候选的不透明标识。 */
public final class FillStagedComponentCandidateV1 {
  /** 候选种类。 */
  private final FillStagedComponentKindV1 kind;

  /** 不透明的内存中候选标识。 */
  private final String candidateId;

  /**
   * 创建一个不透明的组件候选标识。
   *
   * @param kind 组件种类
   * @param candidateId 可见 ASCII 候选标识
   * @throws NullPointerException 如果某个参数为 {@code null}
   * @throws IllegalArgumentException 如果该标识格式错误
   */
  public FillStagedComponentCandidateV1(FillStagedComponentKindV1 kind, String candidateId) {
    this.kind = Objects.requireNonNull(kind, "kind");
    this.candidateId = FillContractText.requireIdentifier(candidateId, "candidateId", 128);
  }

  /**
   * 返回组件种类。
   *
   * @return 组件种类
   */
  public FillStagedComponentKindV1 kind() {
    return kind;
  }

  /**
   * 返回不透明的候选标识。
   *
   * @return 可见 ASCII 候选标识
   */
  public String candidateId() {
    return candidateId;
  }
}
