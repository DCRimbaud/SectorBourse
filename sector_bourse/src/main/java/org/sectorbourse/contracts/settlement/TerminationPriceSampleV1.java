// 不可变的已认证终止价格样本 DTO；字段校验由 Rust ABI156 单源执行。

package org.sectorbourse.contracts.settlement;

import java.util.Objects;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RatePpm;
import sxb.protocol.SxbContractClosurePriceSampleDataV1T;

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
    this(
        validate(
            snapshotId,
            gameDay,
            rawValue,
            adjustedValue,
            effectiveWeight,
            sourceHash,
            certificationStatus));
  }

  private TerminationPriceSampleV1(SxbContractClosurePriceSampleDataV1T projected) {
    this.snapshotId = Objects.requireNonNull(projected.getSnapshotId(), "snapshotId");
    this.gameDay = projected.getGameDay();
    this.rawValue = Price.ofRaw(projected.getRawValueRaw());
    this.adjustedValue = Price.ofRaw(projected.getAdjustedValueRaw());
    this.effectiveWeight = RatePpm.ofPpm(projected.getEffectiveWeightPpm());
    this.sourceHash = Objects.requireNonNull(projected.getSourceHash(), "sourceHash");
    this.certificationStatus =
        TerminationPriceSampleStatusV1.valueOf(
            Objects.requireNonNull(projected.getCertificationStatus(), "certificationStatus"));
  }

  static TerminationPriceSampleV1 fromRustProjected(
      SxbContractClosurePriceSampleDataV1T projected) {
    return new TerminationPriceSampleV1(Objects.requireNonNull(projected, "projected"));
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

  private static SxbContractClosurePriceSampleDataV1T validate(
      String snapshotId,
      long gameDay,
      Price rawValue,
      Price adjustedValue,
      RatePpm effectiveWeight,
      String sourceHash,
      TerminationPriceSampleStatusV1 certificationStatus) {
    SxbContractClosurePriceSampleDataV1T request = new SxbContractClosurePriceSampleDataV1T();
    request.setSnapshotId(Objects.requireNonNull(snapshotId, "snapshotId"));
    request.setGameDay(gameDay);
    request.setRawValueRaw(Objects.requireNonNull(rawValue, "rawValue").raw());
    request.setAdjustedValueRaw(Objects.requireNonNull(adjustedValue, "adjustedValue").raw());
    request.setEffectiveWeightPpm(Objects.requireNonNull(effectiveWeight, "effectiveWeight").ppm());
    request.setSourceHash(Objects.requireNonNull(sourceHash, "sourceHash"));
    request.setCertificationStatus(
        Objects.requireNonNull(certificationStatus, "certificationStatus").name());
    return SettlementContractProtocolV1.priceSample(request);
  }
}
