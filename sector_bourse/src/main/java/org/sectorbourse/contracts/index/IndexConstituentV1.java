// 表示已发布指数点位中单个成分的已解析贡献：自由流通、干净标记、市值、权重及报价与公司状态哈希。
// 不变量：自由流通与市值为正，市值必须精确等于自由流通与标记的定点乘积，权重限定在 0 到 1000000 ppm 区间。
// 失败语义：标识、数量、市值一致性、权重区间或哈希校验不通过时构造即抛出 IllegalArgumentException。

package org.sectorbourse.contracts.index;

import java.util.Objects;
import org.sectorbourse.contracts.market.FixedPointMath;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RatePpm;

/** 单个已发布指数点位中不可变的已解析成分贡献。 */
public final class IndexConstituentV1 {
  private final String companyId;
  private final String instrumentId;
  private final Quantity freeFloat;
  private final Price cleanMark;
  private final long freeFloatMarketCapRaw;
  private final RatePpm weightPpm;
  private final String markQuoteHash;
  private final String companyStateHash;

  /**
   * 创建一个已解析的已发布成分。
   *
   * @param companyId 稳定的公司标识
   * @param instrumentId 映射的指数工具标识
   * @param freeFloat 正的自由流通数量
   * @param cleanMark 已提交的干净标记
   * @param freeFloatMarketCapRaw 正的已校验自由流通市值
   * @param weightPpm 单位区间内的指数权重
   * @param markQuoteHash 精确的已提交标记报价哈希
   * @param companyStateHash 精确的已提交公司状态哈希
   * @throws IllegalArgumentException 如果标识、数量、市值、权重或哈希无效
   */
  public IndexConstituentV1(
      String companyId,
      String instrumentId,
      Quantity freeFloat,
      Price cleanMark,
      long freeFloatMarketCapRaw,
      RatePpm weightPpm,
      String markQuoteHash,
      String companyStateHash) {
    this.companyId = IndexContractText.requireIdentifier(companyId, "companyId", 128);
    this.instrumentId = IndexContractText.requireIdentifier(instrumentId, "instrumentId", 128);
    this.freeFloat = Objects.requireNonNull(freeFloat, "freeFloat");
    if (freeFloat.units() <= 0L) {
      throw new IllegalArgumentException("published constituent free float must be positive");
    }
    this.cleanMark = Objects.requireNonNull(cleanMark, "cleanMark");
    if (freeFloatMarketCapRaw <= 0L) {
      throw new IllegalArgumentException("free-float market cap must be positive");
    }
    long expectedMarketCap = FixedPointMath.exactProductToLong(freeFloat.units(), cleanMark.raw());
    if (freeFloatMarketCapRaw != expectedMarketCap) {
      throw new IllegalArgumentException("free-float market cap does not match its inputs");
    }
    this.freeFloatMarketCapRaw = freeFloatMarketCapRaw;
    this.weightPpm = Objects.requireNonNull(weightPpm, "weightPpm");
    if (weightPpm.ppm() < 0L || weightPpm.ppm() > 1000000L) {
      throw new IllegalArgumentException("constituent weight must be a unit-interval ppm value");
    }
    this.markQuoteHash = IndexContractText.requireSha256(markQuoteHash, "markQuoteHash");
    this.companyStateHash = IndexContractText.requireSha256(companyStateHash, "companyStateHash");
  }

  /**
   * 返回公司标识。
   *
   * @return 公司标识
   */
  public String companyId() {
    return companyId;
  }

  /**
   * 返回映射的工具标识。
   *
   * @return 工具标识
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回自由流通数量。
   *
   * @return 正的自由流通数量
   */
  public Quantity freeFloat() {
    return freeFloat;
  }

  /**
   * 返回已提交的干净标记。
   *
   * @return 已提交的干净标记
   */
  public Price cleanMark() {
    return cleanMark;
  }

  /**
   * 返回已校验的自由流通市值。
   *
   * @return 正的原始市值
   */
  public long freeFloatMarketCapRaw() {
    return freeFloatMarketCapRaw;
  }

  /**
   * 返回单位区间内的指数权重。
   *
   * @return 以 ppm 表示的指数权重
   */
  public RatePpm weightPpm() {
    return weightPpm;
  }

  /**
   * 返回精确的已提交标记报价哈希。
   *
   * @return 小写 SHA-256 报价哈希
   */
  public String markQuoteHash() {
    return markQuoteHash;
  }

  /**
   * 返回精确的已提交公司状态哈希。
   *
   * @return 小写 SHA-256 公司哈希
   */
  public String companyStateHash() {
    return companyStateHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof IndexConstituentV1)) {
      return false;
    }
    IndexConstituentV1 that = (IndexConstituentV1) other;
    return freeFloatMarketCapRaw == that.freeFloatMarketCapRaw
        && companyId.equals(that.companyId)
        && instrumentId.equals(that.instrumentId)
        && freeFloat.equals(that.freeFloat)
        && cleanMark.equals(that.cleanMark)
        && weightPpm.equals(that.weightPpm)
        && markQuoteHash.equals(that.markQuoteHash)
        && companyStateHash.equals(that.companyStateHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        companyId,
        instrumentId,
        freeFloat,
        cleanMark,
        freeFloatMarketCapRaw,
        weightPpm,
        markQuoteHash,
        companyStateHash);
  }
}
