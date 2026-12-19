// 不可变的已认证终止价格样本，含快照 ID、源游戏日、原始与调整后收盘价。
// 构造时校验快照标识、非负游戏日、SHA-256 源哈希，且认证状态必须为 CERTIFIED。
// effectiveWeight 为单位区间内的样本权重，全字段参与 equals/hashCode。

package org.sectorbourse.contracts.settlement;

import java.util.Objects;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RatePpm;

/** 被选入终止价格记录的不可变已认证样本。 */
public final class TerminationPriceSampleV1 {
  private final String snapshotId;
  private final long gameDay;
  private final Price rawValue;
  private final Price adjustedValue;
  private final RatePpm effectiveWeight;
  private final String sourceHash;
  private final TerminationPriceSampleStatusV1 certificationStatus;

  /**
   * 创建一个已认证的终止价格样本。
   *
   * @param snapshotId 稳定的源快照标识
   * @param gameDay 非负的源游戏日
   * @param rawValue 已提交的原始官方收盘价
   * @param adjustedValue 经公司行动调整的官方收盘价
   * @param effectiveWeight 单位区间内的已认证样本权重
   * @param sourceHash 已提交的源证据哈希
   * @param certificationStatus 样本认证状态
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果游戏日为负或样本未认证
   */
  public TerminationPriceSampleV1(
      String snapshotId,
      long gameDay,
      Price rawValue,
      Price adjustedValue,
      RatePpm effectiveWeight,
      String sourceHash,
      TerminationPriceSampleStatusV1 certificationStatus) {
    this.snapshotId = SettlementText.requireIdentifier(snapshotId, "snapshotId", 160);
    if (gameDay < 0L) {
      throw new IllegalArgumentException("sample gameDay must be non-negative");
    }
    this.gameDay = gameDay;
    this.rawValue = Objects.requireNonNull(rawValue, "rawValue");
    this.adjustedValue = Objects.requireNonNull(adjustedValue, "adjustedValue");
    this.effectiveWeight = Objects.requireNonNull(effectiveWeight, "effectiveWeight");
    this.sourceHash = SettlementText.requireSha256(sourceHash, "sourceHash");
    this.certificationStatus = Objects.requireNonNull(certificationStatus, "certificationStatus");
    if (certificationStatus != TerminationPriceSampleStatusV1.CERTIFIED) {
      throw new IllegalArgumentException("termination-price samples must be certified");
    }
  }

  /**
   * 返回源快照标识。
   *
   * @return 可见 ASCII 快照 ID
   */
  public String snapshotId() {
    return snapshotId;
  }

  /**
   * 返回源游戏日。
   *
   * @return 非负游戏日
   */
  public long gameDay() {
    return gameDay;
  }

  /**
   * 返回原始官方收盘价。
   *
   * @return 原始收盘价
   */
  public Price rawValue() {
    return rawValue;
  }

  /**
   * 返回调整后的官方收盘价。
   *
   * @return 调整后收盘价
   */
  public Price adjustedValue() {
    return adjustedValue;
  }

  /**
   * 返回已认证的有效权重。
   *
   * @return 单位区间内的权重
   */
  public RatePpm effectiveWeight() {
    return effectiveWeight;
  }

  /**
   * 返回源证据哈希。
   *
   * @return 小写 SHA-256 源哈希
   */
  public String sourceHash() {
    return sourceHash;
  }

  /**
   * 返回样本认证状态。
   *
   * @return 已认证状态
   */
  public TerminationPriceSampleStatusV1 certificationStatus() {
    return certificationStatus;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof TerminationPriceSampleV1)) {
      return false;
    }
    TerminationPriceSampleV1 that = (TerminationPriceSampleV1) other;
    return gameDay == that.gameDay
        && snapshotId.equals(that.snapshotId)
        && rawValue.equals(that.rawValue)
        && adjustedValue.equals(that.adjustedValue)
        && effectiveWeight.equals(that.effectiveWeight)
        && sourceHash.equals(that.sourceHash)
        && certificationStatus == that.certificationStatus;
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        snapshotId,
        gameDay,
        rawValue,
        adjustedValue,
        effectiveWeight,
        sourceHash,
        certificationStatus);
  }
}
