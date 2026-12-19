// 不可变的权威现金交易会话快照结果。
// 持有权威观察值与非空的规范快照 JSON 字符串，构造时拒绝空 JSON。

package org.sectorbourse.contracts.runtime;

import java.util.Objects;

/** 不可变的权威现金交易会话快照。 */
public final class CashTradingSessionSnapshotV1 {
  private final CashTradingObservationV1 observation;
  private final String snapshotJson;

  /**
   * 创建一个快照结果。
   *
   * @param observation 权威观察值
   * @param snapshotJson 非空的规范快照 JSON
   * @throws NullPointerException 如果任一参数为 {@code null}
   * @throws IllegalArgumentException 如果快照 JSON 为空
   */
  public CashTradingSessionSnapshotV1(CashTradingObservationV1 observation, String snapshotJson) {
    this.observation = Objects.requireNonNull(observation, "observation");
    Objects.requireNonNull(snapshotJson, "snapshotJson");
    if (snapshotJson.isEmpty()) {
      throw new IllegalArgumentException("snapshotJson must not be empty");
    }
    this.snapshotJson = snapshotJson;
  }

  /**
   * 返回权威观察值。
   *
   * @return 权威观察值
   */
  public CashTradingObservationV1 observation() {
    return observation;
  }

  /**
   * 返回规范快照 JSON。
   *
   * @return 非空的规范快照 JSON
   */
  public String snapshotJson() {
    return snapshotJson;
  }
}
