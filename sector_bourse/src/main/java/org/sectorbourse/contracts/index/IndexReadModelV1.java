// 指数读模型：聚合成分、权重、除数、点位和最新更新证据。
// 点位与成分权重必须闭包；读取快照绑定版本和哈希，缺失成分不得按零权重处理。
package org.sectorbourse.contracts.index;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.FixedPointMath;
import org.sectorbourse.contracts.market.RatePpm;

/** 不可变的当前指数读模型与最后有效点位证据。 */
public final class IndexReadModelV1 {
  private static final Comparator<IndexConstituentV1> CONSTITUENT_ORDER =
      new Comparator<IndexConstituentV1>() {
        @Override
        public int compare(IndexConstituentV1 left, IndexConstituentV1 right) {
          return left.companyId().compareTo(right.companyId());
        }
      };

  private final String indexId;
  private final IndexLevel baseLevel;
  private final IndexStatus status;
  private final Optional<IndexLevel> level;
  private final Optional<Divisor> divisor;
  private final Optional<Long> totalFreeFloatMarketCapRaw;
  private final List<IndexConstituentV1> constituents;
  private final String constituentSetHash;
  private final long gameDay;
  private final long marketTick;
  private final String clockHash;
  private final String sourceHash;
  private final String policyHash;
  private final int recoveryValidScans;
  private final int eligibleConstituentCount;
  private final int coveredConstituentCount;
  private final RatePpm coveragePpm;
  private final String eligibleUniverseHash;
  private final String readModelHash;

  /**
   * 使用默认的一百万单位指数基期水平创建读模型。
   *
   * <p>此重载为使用原始 MVP 基期水平的调用方保留。新调用方 应使用携带策略基期水平和显式覆盖证据的重载。
   *
   * @param indexId 稳定的指数标识
   * @param status 显式的指数状态
   * @param level 可选的当前或最后有效水平
   * @param divisor 可选的当前除数
   * @param totalFreeFloatMarketCapRaw 可选的当前自由流通市值合计
   * @param constituents 已发布的成分股，按公司标识排序
   * @param constituentSetHash 规范化的成分股集合哈希
   * @param gameDay 来源游戏日
   * @param marketTick 来源市场 tick
   * @param clockHash 已提交的市场时钟证据哈希
   * @param sourceHash 成分股来源证据哈希
   * @param policyHash 指数策略哈希
   * @param recoveryValidScans 连续恢复扫描次数
   * @throws IllegalArgumentException 如果状态、点位、成分股或哈希证据不是 闭合的
   */
  public IndexReadModelV1(
      String indexId,
      IndexStatus status,
      Optional<IndexLevel> level,
      Optional<Divisor> divisor,
      Optional<Long> totalFreeFloatMarketCapRaw,
      List<IndexConstituentV1> constituents,
      String constituentSetHash,
      long gameDay,
      long marketTick,
      String clockHash,
      String sourceHash,
      String policyHash,
      int recoveryValidScans) {
    this(
        indexId,
        IndexLevel.ofRaw(IndexLevel.SCALE),
        status,
        level,
        divisor,
        totalFreeFloatMarketCapRaw,
        constituents,
        constituentSetHash,
        gameDay,
        marketTick,
        clockHash,
        sourceHash,
        policyHash,
        recoveryValidScans,
        constituents == null ? 0 : constituents.size(),
        constituents == null ? 0 : constituents.size(),
        defaultCoverage(constituents),
        defaultEligibleUniverseHash(constituents));
  }

  /**
   * 创建一个完全闭合的指数读模型，从已覆盖成员推导全域证据。
   *
   * @param indexId 稳定的指数标识
   * @param baseLevel 除数公式使用的策略基期水平
   * @param status 显式的指数状态
   * @param level 可选的当前或最后有效水平
   * @param divisor 可选的当前除数
   * @param totalFreeFloatMarketCapRaw 可选的当前自由流通市值合计
   * @param constituents 已发布的成分股，按公司标识排序
   * @param constituentSetHash 规范化的成分股集合哈希
   * @param gameDay 来源游戏日
   * @param marketTick 来源市场 tick
   * @param clockHash 已提交的市场时钟证据哈希
   * @param sourceHash 成分股来源证据哈希
   * @param policyHash 指数策略哈希
   * @param recoveryValidScans 连续恢复扫描次数
   * @param eligibleConstituentCount 其他方面符合资格的公司数量
   * @param coveredConstituentCount 其中具有可用已提交标记的公司数量
   * @param coveragePpm 已覆盖合格标记比率
   * @throws IllegalArgumentException 如果状态、点位、成分股、覆盖或哈希证据 不是闭合的，或部分覆盖省略了显式全域哈希
   */
  public IndexReadModelV1(
      String indexId,
      IndexLevel baseLevel,
      IndexStatus status,
      Optional<IndexLevel> level,
      Optional<Divisor> divisor,
      Optional<Long> totalFreeFloatMarketCapRaw,
      List<IndexConstituentV1> constituents,
      String constituentSetHash,
      long gameDay,
      long marketTick,
      String clockHash,
      String sourceHash,
      String policyHash,
      int recoveryValidScans,
      int eligibleConstituentCount,
      int coveredConstituentCount,
      RatePpm coveragePpm) {
    this(
        indexId,
        baseLevel,
        status,
        level,
        divisor,
        totalFreeFloatMarketCapRaw,
        constituents,
        constituentSetHash,
        gameDay,
        marketTick,
        clockHash,
        sourceHash,
        policyHash,
        recoveryValidScans,
        eligibleConstituentCount,
        coveredConstituentCount,
        coveragePpm,
        defaultEligibleUniverseHash(
            constituents, eligibleConstituentCount, coveredConstituentCount));
  }

  /**
   * 创建一个带显式合格全域证据的完全闭合指数读模型。
   *
   * @param indexId 稳定的指数标识
   * @param baseLevel 除数公式使用的策略基期水平
   * @param status 显式的指数状态
   * @param level 可选的当前或最后有效水平
   * @param divisor 可选的当前除数
   * @param totalFreeFloatMarketCapRaw 可选的当前自由流通市值合计
   * @param constituents 已发布的成分股，按公司标识排序
   * @param constituentSetHash 规范化的成分股集合哈希
   * @param gameDay 来源游戏日
   * @param marketTick 来源市场 tick
   * @param clockHash 已提交的市场时钟证据哈希
   * @param sourceHash 成分股来源证据哈希
   * @param policyHash 指数策略哈希
   * @param recoveryValidScans 连续恢复扫描次数
   * @param eligibleConstituentCount 其他方面符合资格的公司数量
   * @param coveredConstituentCount 其中具有可用已提交标记的公司数量
   * @param coveragePpm 已覆盖合格标记比率
   * @param eligibleUniverseHash 所有合格公司的规范化结构标识
   * @throws IllegalArgumentException 如果状态、点位、成分股、覆盖或哈希证据 不是闭合的
   */
  public IndexReadModelV1(
      String indexId,
      IndexLevel baseLevel,
      IndexStatus status,
      Optional<IndexLevel> level,
      Optional<Divisor> divisor,
      Optional<Long> totalFreeFloatMarketCapRaw,
      List<IndexConstituentV1> constituents,
      String constituentSetHash,
      long gameDay,
      long marketTick,
      String clockHash,
      String sourceHash,
      String policyHash,
      int recoveryValidScans,
      int eligibleConstituentCount,
      int coveredConstituentCount,
      RatePpm coveragePpm,
      String eligibleUniverseHash) {
    this.indexId = IndexContractText.requireIdentifier(indexId, "indexId", 32);
    this.baseLevel = Objects.requireNonNull(baseLevel, "baseLevel");
    this.status = Objects.requireNonNull(status, "status");
    this.level = Objects.requireNonNull(level, "level");
    this.divisor = Objects.requireNonNull(divisor, "divisor");
    this.totalFreeFloatMarketCapRaw =
        Objects.requireNonNull(totalFreeFloatMarketCapRaw, "totalFreeFloatMarketCapRaw");
    if (this.level.isPresent() != this.divisor.isPresent()
        || this.level.isPresent() != this.totalFreeFloatMarketCapRaw.isPresent()) {
      throw new IllegalArgumentException("index point fields must be present together");
    }
    if (this.totalFreeFloatMarketCapRaw.isPresent()
        && this.totalFreeFloatMarketCapRaw.get() <= 0L) {
      throw new IllegalArgumentException("index market cap must be positive");
    }
    Objects.requireNonNull(constituents, "constituents");
    List<IndexConstituentV1> copied = new ArrayList<IndexConstituentV1>(constituents.size());
    long totalMarketCap = 0L;
    for (IndexConstituentV1 constituent : constituents) {
      IndexConstituentV1 checked = Objects.requireNonNull(constituent, "constituent");
      copied.add(checked);
      totalMarketCap = FixedPointMath.checkedAdd(totalMarketCap, checked.freeFloatMarketCapRaw());
    }
    Collections.sort(copied, CONSTITUENT_ORDER);
    for (int index = 1; index < copied.size(); index++) {
      if (copied.get(index - 1).companyId().equals(copied.get(index).companyId())) {
        throw new IllegalArgumentException("index constituents require unique company identities");
      }
      if (copied.get(index - 1).instrumentId().equals(copied.get(index).instrumentId())) {
        throw new IllegalArgumentException(
            "index constituents require unique instrument identities");
      }
    }
    this.constituents = Collections.unmodifiableList(copied);
    this.constituentSetHash =
        IndexContractText.requireSha256(constituentSetHash, "constituentSetHash");
    String expectedConstituentSetHash = IndexHashV1.recomputeConstituentSetHash(this.constituents);
    if (!this.constituentSetHash.equals(expectedConstituentSetHash)) {
      throw new IllegalArgumentException("constituent set hash does not match its payload");
    }
    if (gameDay < 0L || marketTick < 0L) {
      throw new IllegalArgumentException("index time fields must be non-negative");
    }
    this.gameDay = gameDay;
    this.marketTick = marketTick;
    this.clockHash = IndexContractText.requireSha256(clockHash, "clockHash");
    this.sourceHash = IndexContractText.requireSha256(sourceHash, "sourceHash");
    this.policyHash = IndexContractText.requireSha256(policyHash, "policyHash");
    if (recoveryValidScans < 0) {
      throw new IllegalArgumentException("recovery scan count must be non-negative");
    }
    this.recoveryValidScans = recoveryValidScans;
    if (eligibleConstituentCount < 0 || coveredConstituentCount < 0) {
      throw new IllegalArgumentException("constituent coverage counts must be non-negative");
    }
    if (coveredConstituentCount > eligibleConstituentCount) {
      throw new IllegalArgumentException(
          "covered constituents cannot exceed eligible constituents");
    }
    this.eligibleConstituentCount = eligibleConstituentCount;
    this.coveredConstituentCount = coveredConstituentCount;
    this.coveragePpm = Objects.requireNonNull(coveragePpm, "coveragePpm");
    if (this.coveragePpm.ppm() < 0L || this.coveragePpm.ppm() > RatePpm.RATIO_DENOMINATOR) {
      throw new IllegalArgumentException("coverage must be a unit-interval ppm value");
    }
    long expectedCoverage =
        eligibleConstituentCount == 0
            ? 0L
            : FixedPointMath.mulDivFloor(
                coveredConstituentCount, RatePpm.RATIO_DENOMINATOR, eligibleConstituentCount);
    if (this.coveragePpm.ppm() != expectedCoverage) {
      throw new IllegalArgumentException("coverage evidence does not match its counts");
    }
    this.eligibleUniverseHash =
        IndexContractText.requireSha256(eligibleUniverseHash, "eligibleUniverseHash");
    if (eligibleConstituentCount == 0
        && !this.eligibleUniverseHash.equals(
            IndexHashV1.recomputeEligibleUniverseHash(
                Collections.<IndexConstituentInputV1>emptyList()))) {
      throw new IllegalArgumentException("empty eligible universe hash does not match");
    }
    if (eligibleConstituentCount == this.constituents.size()
        && coveredConstituentCount == this.constituents.size()
        && !this.eligibleUniverseHash.equals(
            IndexCanonicalHash.eligibleUniverseHashFromConstituents(this.constituents))) {
      throw new IllegalArgumentException("eligible universe hash does not match constituents");
    }
    if (this.level.isPresent()) {
      if (this.constituents.isEmpty()) {
        throw new IllegalArgumentException("published index point requires constituents");
      }
      if (coveredConstituentCount != this.constituents.size()) {
        throw new IllegalArgumentException("published constituents must equal covered count");
      }
      if (totalMarketCap != this.totalFreeFloatMarketCapRaw.get()) {
        throw new IllegalArgumentException("index market cap does not equal constituent sum");
      }
      long expectedLevel =
          FixedPointMath.mulDivFloor(
              this.totalFreeFloatMarketCapRaw.get(),
              this.baseLevel.raw(),
              this.divisor.get().raw());
      if (expectedLevel <= 0L || expectedLevel != this.level.get().raw()) {
        throw new IllegalArgumentException("index level does not match the divisor formula");
      }
      validateWeights(this.constituents, this.totalFreeFloatMarketCapRaw.get());
    } else {
      if (!this.constituents.isEmpty()) {
        throw new IllegalArgumentException("index point fields must be present with constituents");
      }
      if (coveredConstituentCount != 0) {
        throw new IllegalArgumentException("point-free index cannot report covered constituents");
      }
    }
    if (status == IndexStatus.ACTIVE && !this.level.isPresent()) {
      throw new IllegalArgumentException("active index requires a current point");
    }
    if (status == IndexStatus.STALE && !this.level.isPresent()) {
      throw new IllegalArgumentException("stale index must retain its last valid point");
    }
    this.readModelHash = IndexHashV1.recomputeReadModelHash(this);
  }

  /**
   * 返回稳定的指数标识。
   *
   * @return 指数标识
   */
  public String indexId() {
    return indexId;
  }

  /**
   * 返回规范化水平公式使用的策略基期水平。
   *
   * @return 正的策略基期水平
   */
  public IndexLevel baseLevel() {
    return baseLevel;
  }

  /**
   * 返回显式的指数状态。
   *
   * @return 指数状态
   */
  public IndexStatus status() {
    return status;
  }

  /**
   * 返回当前或最后有效水平。
   *
   * @return 可选的指数水平
   */
  public Optional<IndexLevel> level() {
    return level;
  }

  /**
   * 返回当前除数。
   *
   * @return 可选的除数
   */
  public Optional<Divisor> divisor() {
    return divisor;
  }

  /**
   * 返回自由流通市值合计。
   *
   * @return 可选的原始市值
   */
  public Optional<Long> totalFreeFloatMarketCapRaw() {
    return totalFreeFloatMarketCapRaw;
  }

  /**
   * 返回已发布的成分股。
   *
   * @return 不可变的按公司排序的成分股
   */
  public List<IndexConstituentV1> constituents() {
    return Collections.unmodifiableList(new ArrayList<IndexConstituentV1>(constituents));
  }

  /**
   * 返回规范化的成分股集合哈希。
   *
   * @return 小写 SHA-256 成分股集合哈希
   */
  public String constituentSetHash() {
    return constituentSetHash;
  }

  /**
   * 返回来源游戏日。
   *
   * @return 非负游戏日
   */
  public long gameDay() {
    return gameDay;
  }

  /**
   * 返回来源市场 tick。
   *
   * @return 非负市场 tick
   */
  public long marketTick() {
    return marketTick;
  }

  /**
   * 返回精确的已提交市场时钟证据哈希。
   *
   * @return 小写 SHA-256 时钟哈希
   */
  public String clockHash() {
    return clockHash;
  }

  /**
   * 返回来源证据哈希。
   *
   * @return 小写 SHA-256 来源哈希
   */
  public String sourceHash() {
    return sourceHash;
  }

  /**
   * 返回精确的指数策略哈希。
   *
   * @return 小写 SHA-256 策略哈希
   */
  public String policyHash() {
    return policyHash;
  }

  /**
   * 返回连续恢复扫描次数。
   *
   * @return 非负恢复次数
   */
  public int recoveryValidScans() {
    return recoveryValidScans;
  }

  /**
   * 返回指数所考虑的其他方面合格成分股数量。
   *
   * @return 非负合格数量
   */
  public int eligibleConstituentCount() {
    return eligibleConstituentCount;
  }

  /**
   * 返回具有可用已提交标记的合格成分股数量。
   *
   * @return 非负已覆盖数量
   */
  public int coveredConstituentCount() {
    return coveredConstituentCount;
  }

  /**
   * 返回合格标记覆盖率。
   *
   * @return 单位区间覆盖率
   */
  public RatePpm coveragePpm() {
    return coveragePpm;
  }

  /**
   * 返回完整合格全域的规范化结构标识。
   *
   * @return 小写 SHA-256 合格全域哈希
   */
  public String eligibleUniverseHash() {
    return eligibleUniverseHash;
  }

  /**
   * 返回规范化的读模型哈希。
   *
   * @return 小写 SHA-256 读模型哈希
   */
  public String readModelHash() {
    return readModelHash;
  }

  private static RatePpm defaultCoverage(List<IndexConstituentV1> constituents) {
    if (constituents == null || constituents.isEmpty()) {
      return RatePpm.ofUnitInterval(0L);
    }
    return RatePpm.ofUnitInterval(RatePpm.RATIO_DENOMINATOR);
  }

  private static String defaultEligibleUniverseHash(List<IndexConstituentV1> constituents) {
    return IndexCanonicalHash.eligibleUniverseHashFromConstituents(
        constituents == null ? Collections.<IndexConstituentV1>emptyList() : constituents);
  }

  private static String defaultEligibleUniverseHash(
      List<IndexConstituentV1> constituents, int eligibleCount, int coveredCount) {
    int publishedCount = constituents == null ? 0 : constituents.size();
    if (eligibleCount != publishedCount || coveredCount != publishedCount) {
      throw new IllegalArgumentException(
          "partial coverage requires an explicit eligible universe hash");
    }
    return defaultEligibleUniverseHash(constituents);
  }

  private static void validateWeights(List<IndexConstituentV1> constituents, long totalMarketCap) {
    for (IndexConstituentV1 constituent : constituents) {
      long expectedWeight =
          FixedPointMath.mulDivFloor(
              constituent.freeFloatMarketCapRaw(), RatePpm.RATIO_DENOMINATOR, totalMarketCap);
      if (constituent.weightPpm().ppm() != expectedWeight) {
        throw new IllegalArgumentException("constituent weight does not match its market cap");
      }
    }
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof IndexReadModelV1)) {
      return false;
    }
    return readModelHash.equals(((IndexReadModelV1) other).readModelHash);
  }

  @Override
  public int hashCode() {
    return readModelHash.hashCode();
  }
}
