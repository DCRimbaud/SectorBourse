// 承载窄成分来源对单个公司的完整观测输入：标识、上市与可交易标志、自由流通数量、
// 观测质量、历史成熟度、生命周期阻碍项及公司状态与来源映射两个 SHA-256 证据哈希。
// 不变量：标识符非空且不超过 128 字符，阻碍项集合按序不可变，两个哈希必须为小写 SHA-256。
// 构造失败语义：任何字段缺失、标识非法或哈希格式错误立即抛出 IllegalArgumentException，不产生半构造对象。

package org.sectorbourse.contracts.index;

import java.util.Collections;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1;
import org.sectorbourse.contracts.company.HistoryMaturity;
import org.sectorbourse.contracts.company.ObservationQuality;
import org.sectorbourse.contracts.market.Quantity;

/** 由窄成分来源提供的不可变公司到指数工具输入。 */
public final class IndexConstituentInputV1 {
  private final String companyId;
  private final String instrumentId;
  private final boolean known;
  private final boolean listed;
  private final boolean playerOwned;
  private final boolean instrumentTradable;
  private final Quantity freeFloat;
  private final ObservationQuality quality;
  private final HistoryMaturity maturity;
  private final Set<CompanyLifecycleBlockerV1> blockers;
  private final String companyStateHash;
  private final String sourceHash;

  /**
   * 创建一个规范化的成分输入。
   *
   * @param companyId 稳定的公司标识
   * @param instrumentId 映射的指数工具标识
   * @param known 来源是否知晓该公司
   * @param listed 该公司当前是否已上市
   * @param playerOwned 该公司是否为玩家所有
   * @param instrumentTradable 映射的工具是否可交易
   * @param freeFloat 非负的自由流通数量
   * @param quality 公司观测质量
   * @param maturity 公司历史成熟度
   * @param blockers 公司生命周期阻碍项
   * @param companyStateHash 已提交的公司状态哈希
   * @param sourceHash 来源映射证据哈希
   */
  public IndexConstituentInputV1(
      String companyId,
      String instrumentId,
      boolean known,
      boolean listed,
      boolean playerOwned,
      boolean instrumentTradable,
      Quantity freeFloat,
      ObservationQuality quality,
      HistoryMaturity maturity,
      Set<CompanyLifecycleBlockerV1> blockers,
      String companyStateHash,
      String sourceHash) {
    this.companyId = IndexContractText.requireIdentifier(companyId, "companyId", 128);
    this.instrumentId = IndexContractText.requireIdentifier(instrumentId, "instrumentId", 128);
    this.known = known;
    this.listed = listed;
    this.playerOwned = playerOwned;
    this.instrumentTradable = instrumentTradable;
    this.freeFloat = Objects.requireNonNull(freeFloat, "freeFloat");
    this.quality = Objects.requireNonNull(quality, "quality");
    this.maturity = Objects.requireNonNull(maturity, "maturity");
    Objects.requireNonNull(blockers, "blockers");
    this.blockers = Collections.unmodifiableSet(new TreeSet<CompanyLifecycleBlockerV1>(blockers));
    this.companyStateHash = IndexContractText.requireSha256(companyStateHash, "companyStateHash");
    this.sourceHash = IndexContractText.requireSha256(sourceHash, "sourceHash");
  }

  /**
   * 返回稳定的公司标识。
   *
   * @return 公司标识
   */
  public String companyId() {
    return companyId;
  }

  /**
   * 返回映射的指数工具标识。
   *
   * @return 工具标识
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回来源是否知晓该公司。
   *
   * @return 已知标志
   */
  public boolean known() {
    return known;
  }

  /**
   * 返回该公司是否已上市。
   *
   * @return 上市标志
   */
  public boolean listed() {
    return listed;
  }

  /**
   * 返回该公司是否为玩家所有。
   *
   * @return 玩家所有标志
   */
  public boolean playerOwned() {
    return playerOwned;
  }

  /**
   * 返回映射的工具是否可交易。
   *
   * @return 可交易标志
   */
  public boolean instrumentTradable() {
    return instrumentTradable;
  }

  /**
   * 返回自由流通数量。
   *
   * @return 非负的自由流通数量
   */
  public Quantity freeFloat() {
    return freeFloat;
  }

  /**
   * 返回公司观测质量。
   *
   * @return 观测质量
   */
  public ObservationQuality quality() {
    return quality;
  }

  /**
   * 返回公司历史成熟度。
   *
   * @return 历史成熟度
   */
  public HistoryMaturity maturity() {
    return maturity;
  }

  /**
   * 返回不可变的生命周期阻碍项。
   *
   * @return 有序的阻碍项集合
   */
  public Set<CompanyLifecycleBlockerV1> blockers() {
    return Collections.unmodifiableSet(new TreeSet<CompanyLifecycleBlockerV1>(blockers));
  }

  /**
   * 返回已提交的公司状态哈希。
   *
   * @return 小写 SHA-256 公司状态哈希
   */
  public String companyStateHash() {
    return companyStateHash;
  }

  /**
   * 返回来源映射证据哈希。
   *
   * @return 小写 SHA-256 来源哈希
   */
  public String sourceHash() {
    return sourceHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof IndexConstituentInputV1)) {
      return false;
    }
    IndexConstituentInputV1 that = (IndexConstituentInputV1) other;
    return known == that.known
        && listed == that.listed
        && playerOwned == that.playerOwned
        && instrumentTradable == that.instrumentTradable
        && companyId.equals(that.companyId)
        && instrumentId.equals(that.instrumentId)
        && freeFloat.equals(that.freeFloat)
        && quality == that.quality
        && maturity == that.maturity
        && blockers.equals(that.blockers)
        && companyStateHash.equals(that.companyStateHash)
        && sourceHash.equals(that.sourceHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        companyId,
        instrumentId,
        known,
        listed,
        playerOwned,
        instrumentTradable,
        freeFloat,
        quality,
        maturity,
        blockers,
        companyStateHash,
        sourceHash);
  }
}
