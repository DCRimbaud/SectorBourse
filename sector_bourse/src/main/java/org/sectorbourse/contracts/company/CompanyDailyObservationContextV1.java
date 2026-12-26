/*
 * 职责：携带公司日观察装配所需的最小只读输入：当前公司状态与停产账本。
 * 边界：只保存已提交值型 DTO，不读取市场、订单、账户或 UI 状态。
 * 失败语义：状态集合或停产账本容器为空时立即拒绝，不静默补默认值。
 */
package org.sectorbourse.contracts.company;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;

/** 公司日观察装配上下文。 */
public final class CompanyDailyObservationContextV1 {
  private final List<CompanyLifecycleStateV1> states;
  private final Optional<IndustryDisruptionLedgerSnapshotV1> industryDisruptionLedger;

  public CompanyDailyObservationContextV1(
      List<CompanyLifecycleStateV1> states,
      Optional<IndustryDisruptionLedgerSnapshotV1> industryDisruptionLedger) {
    List<CompanyLifecycleStateV1> checkedStates = Objects.requireNonNull(states, "states");
    this.states =
        Collections.unmodifiableList(new ArrayList<CompanyLifecycleStateV1>(checkedStates));
    this.industryDisruptionLedger =
        Objects.requireNonNull(industryDisruptionLedger, "industryDisruptionLedger");
  }

  public List<CompanyLifecycleStateV1> states() {
    return states;
  }

  public Optional<IndustryDisruptionLedgerSnapshotV1> industryDisruptionLedger() {
    return industryDisruptionLedger;
  }
}
