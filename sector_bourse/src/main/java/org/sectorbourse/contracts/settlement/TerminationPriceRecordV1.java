// 不可变的只追加 NPC 终止参考价记录，同一业务系列内版本单调递增并指向前一条记录。
// 已认证记录携带量化中位数、参考窗口分类与认证 tick；延迟记录不携带价格且 certifiedTick 为 -1。
// 选定样本按游戏日与快照 ID 排序去重，数量不超过目标窗口且不得重复游戏日。
// 构造时校验版本、日期、状态载荷闭合，并重算覆盖完整载荷的规范哈希 recordHash。
// MVP 仅支持 STOCK_DELIST 与 OFFICIAL_CLOSE 组合，违反即抛出异常。

package org.sectorbourse.contracts.settlement;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import org.sectorbourse.contracts.market.Price;

/**
 * 不可变的只追加 NPC 终止参考价记录。
 *
 * <p>记录系列在延迟评估与后续认证的 样本窗口之间保持同一业务身份。版本单调递增，除首个版本外每个版本都指明 前一条记录。已认证记录携带量化后的中位数；延迟记录不携带价格。
 * 规范哈希覆盖完整的记录载荷，包括状态和原因代码。
 */
public final class TerminationPriceRecordV1 {
  /** 当前规范记录编码版本。 */
  public static final int CANONICAL_ENCODING_VERSION = 1;

  private static final Comparator<TerminationPriceSampleV1> SAMPLE_ORDER =
      new Comparator<TerminationPriceSampleV1>() {
        @Override
        public int compare(TerminationPriceSampleV1 left, TerminationPriceSampleV1 right) {
          int dayComparison = Long.compare(left.gameDay(), right.gameDay());
          return dayComparison != 0
              ? dayComparison
              : left.snapshotId().compareTo(right.snapshotId());
        }
      };

  private final int recordSchemaVersion;
  private final int canonicalEncodingVersion;
  private final String recordSeriesId;
  private final int recordVersion;
  private final String recordId;
  private final String idempotencyKey;
  private final String instrumentId;
  private final String terminationEventId;
  private final TerminationKindV1 terminationKind;
  private final TerminationValueKindV1 valueKind;
  private final long gameDay;
  private final long collectionEndGameDay;
  private final int targetWindowDays;
  private final int minimumCertifiedDays;
  private final int maxLatestSnapshotAgeDays;
  private final int maxDeferredCollectionDays;
  private final Price priceQuantum;
  private final String policyId;
  private final int policyVersion;
  private final String policyHash;
  private final String algorithmVersion;
  private final TerminationMedianRuleV1 medianRule;
  private final List<TerminationPriceSampleV1> selectedSamples;
  private final String sampleWindowHash;
  private final Price certifiedMedian;
  private final TerminationReferenceBasisV1 referenceBasis;
  private final long stateGeneration;
  private final TerminationPriceStatusV1 status;
  private final TerminationPriceReasonCodeV1 reasonCode;
  private final String supersedesRecordId;
  private final long createdTick;
  private final long certifiedTick;
  private final String recordHash;

  /**
   * 创建一条经过完整校验的只追加终止价记录。
   *
   * @param recordSeriesId 稳定的系列身份
   * @param recordVersion 系列内为正的版本号
   * @param recordId 由系列和版本派生的稳定记录身份
   * @param idempotencyKey 稳定的系列-版本幂等键
   * @param instrumentId 绑定的股票标的身份
   * @param terminationEventId 绑定的终止事件身份
   * @param terminationKind 受支持的终止类型
   * @param valueKind 受支持的取值类型
   * @param gameDay 非负的定价截止日
   * @param collectionEndGameDay 非负的最终采集日
   * @param targetWindowDays 为正的目标样本数
   * @param minimumCertifiedDays 为正的最小样本数
   * @param maxLatestSnapshotAgeDays 非负的新鲜度上限
   * @param maxDeferredCollectionDays 非负的延迟采集上限
   * @param priceQuantum 为正的量化单位
   * @param policyId 稳定的定价策略身份
   * @param policyVersion 为正的定价策略版本
   * @param policyHash 规范定价策略哈希
   * @param algorithmVersion 稳定的算法版本
   * @param medianRule 确定性中位数规则
   * @param selectedSamples 选定的已认证样本
   * @param sampleWindowHash 规范样本窗口哈希
   * @param certifiedMedian 可选的已认证中位数
   * @param referenceBasis 可选的已认证参考窗口分类
   * @param stateGeneration 非负的历史来源代数
   * @param status 记录状态
   * @param reasonCode 稳定的评估原因
   * @param supersedesRecordId 可选的前一条记录身份
   * @param createdTick 非负的创建 tick
   * @param certifiedTick 认证 tick，延迟记录为 {@code -1}
   * @throws NullPointerException 如果必需参数或样本为 {@code null}
   * @throws IllegalArgumentException 如果版本、日期、哈希、样本窗口或状态载荷 无法闭合
   */
  public TerminationPriceRecordV1(
      String recordSeriesId,
      int recordVersion,
      String recordId,
      String idempotencyKey,
      String instrumentId,
      String terminationEventId,
      TerminationKindV1 terminationKind,
      TerminationValueKindV1 valueKind,
      long gameDay,
      long collectionEndGameDay,
      int targetWindowDays,
      int minimumCertifiedDays,
      int maxLatestSnapshotAgeDays,
      int maxDeferredCollectionDays,
      Price priceQuantum,
      String policyId,
      int policyVersion,
      String policyHash,
      String algorithmVersion,
      TerminationMedianRuleV1 medianRule,
      List<TerminationPriceSampleV1> selectedSamples,
      String sampleWindowHash,
      Price certifiedMedian,
      TerminationReferenceBasisV1 referenceBasis,
      long stateGeneration,
      TerminationPriceStatusV1 status,
      TerminationPriceReasonCodeV1 reasonCode,
      String supersedesRecordId,
      long createdTick,
      long certifiedTick) {
    this.recordSchemaVersion = 1;
    this.canonicalEncodingVersion = CANONICAL_ENCODING_VERSION;
    this.recordSeriesId = SettlementText.requireIdentifier(recordSeriesId, "recordSeriesId", 160);
    if (recordVersion <= 0) {
      throw new IllegalArgumentException("recordVersion must be positive");
    }
    this.recordVersion = recordVersion;
    this.recordId = SettlementText.requireIdentifier(recordId, "recordId", 160);
    this.idempotencyKey = SettlementText.requireIdentifier(idempotencyKey, "idempotencyKey", 256);
    this.instrumentId = SettlementText.requireIdentifier(instrumentId, "instrumentId", 128);
    this.terminationEventId =
        SettlementText.requireIdentifier(terminationEventId, "terminationEventId", 160);
    this.terminationKind = Objects.requireNonNull(terminationKind, "terminationKind");
    this.valueKind = Objects.requireNonNull(valueKind, "valueKind");
    if (terminationKind != TerminationKindV1.STOCK_DELIST
        || valueKind != TerminationValueKindV1.OFFICIAL_CLOSE) {
      throw new IllegalArgumentException("MVP price records support stock official closes");
    }
    if (gameDay < 0L
        || collectionEndGameDay < gameDay
        || targetWindowDays <= 0
        || minimumCertifiedDays <= 0
        || minimumCertifiedDays > targetWindowDays
        || maxLatestSnapshotAgeDays < 0
        || maxDeferredCollectionDays < 0
        || stateGeneration < 0L
        || createdTick < 0L
        || certifiedTick < -1L) {
      throw new IllegalArgumentException(
          "price-record count, date, tick, or generation is invalid");
    }
    this.gameDay = gameDay;
    this.collectionEndGameDay = collectionEndGameDay;
    this.targetWindowDays = targetWindowDays;
    this.minimumCertifiedDays = minimumCertifiedDays;
    this.maxLatestSnapshotAgeDays = maxLatestSnapshotAgeDays;
    this.maxDeferredCollectionDays = maxDeferredCollectionDays;
    this.priceQuantum = Objects.requireNonNull(priceQuantum, "priceQuantum");
    this.policyId = SettlementText.requireIdentifier(policyId, "policyId", 128);
    if (policyVersion <= 0) {
      throw new IllegalArgumentException("policyVersion must be positive");
    }
    this.policyVersion = policyVersion;
    this.policyHash = SettlementText.requireSha256(policyHash, "policyHash");
    this.algorithmVersion =
        SettlementText.requireIdentifier(algorithmVersion, "algorithmVersion", 64);
    this.medianRule = Objects.requireNonNull(medianRule, "medianRule");
    Objects.requireNonNull(selectedSamples, "selectedSamples");
    List<TerminationPriceSampleV1> copied =
        new ArrayList<TerminationPriceSampleV1>(selectedSamples.size());
    for (TerminationPriceSampleV1 sample : selectedSamples) {
      copied.add(Objects.requireNonNull(sample, "sample"));
    }
    Collections.sort(copied, SAMPLE_ORDER);
    if (copied.size() > targetWindowDays) {
      throw new IllegalArgumentException("selected sample count exceeds the target window");
    }
    for (int index = 1; index < copied.size(); index++) {
      if (copied.get(index - 1).gameDay() == copied.get(index).gameDay()) {
        throw new IllegalArgumentException("selected samples contain duplicate game days");
      }
    }
    this.selectedSamples = Collections.unmodifiableList(copied);
    this.sampleWindowHash = SettlementText.requireSha256(sampleWindowHash, "sampleWindowHash");
    this.stateGeneration = stateGeneration;
    this.status = Objects.requireNonNull(status, "status");
    this.reasonCode = Objects.requireNonNull(reasonCode, "reasonCode");
    this.supersedesRecordId =
        SettlementText.optionalIdentifier(supersedesRecordId, "supersedesRecordId", 160);
    this.createdTick = createdTick;
    if ((recordVersion == 1) != (this.supersedesRecordId == null)) {
      throw new IllegalArgumentException("only later record versions may supersede a record");
    }
    if (status == TerminationPriceStatusV1.CERTIFIED) {
      if (certifiedMedian == null
          || referenceBasis == null
          || certifiedTick < 0L
          || copied.size() < minimumCertifiedDays) {
        throw new IllegalArgumentException("certified record payload is incomplete");
      }
    } else if (certifiedMedian != null || referenceBasis != null || certifiedTick != -1L) {
      throw new IllegalArgumentException("deferred record must not carry a certified value");
    }
    this.certifiedMedian = certifiedMedian;
    this.referenceBasis = referenceBasis;
    this.certifiedTick = certifiedTick;
    this.recordHash = SettlementHashV1.recomputePriceRecordHash(this);
  }

  /**
   * 返回记录模式版本。
   *
   * @return 记录模式版本
   */
  public int recordSchemaVersion() {
    return recordSchemaVersion;
  }

  /**
   * 返回规范编码版本。
   *
   * @return 规范编码版本
   */
  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  /**
   * 返回稳定的记录系列身份。
   *
   * @return 稳定的记录系列身份
   */
  public String recordSeriesId() {
    return recordSeriesId;
  }

  /**
   * 返回系列内记录版本。
   *
   * @return 系列内记录版本
   */
  public int recordVersion() {
    return recordVersion;
  }

  /**
   * 返回稳定的记录身份。
   *
   * @return 稳定的记录身份
   */
  public String recordId() {
    return recordId;
  }

  /**
   * 返回稳定的系列-版本幂等键。
   *
   * @return 稳定的系列-版本幂等键
   */
  public String idempotencyKey() {
    return idempotencyKey;
  }

  /**
   * 返回绑定的股票标的身份。
   *
   * @return 绑定的股票标的身份
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回绑定的终止事件身份。
   *
   * @return 绑定的终止事件身份
   */
  public String terminationEventId() {
    return terminationEventId;
  }

  /**
   * 返回绑定的终止类型。
   *
   * @return 绑定的终止类型
   */
  public TerminationKindV1 terminationKind() {
    return terminationKind;
  }

  /**
   * 返回绑定的取值类型。
   *
   * @return 绑定的取值类型
   */
  public TerminationValueKindV1 valueKind() {
    return valueKind;
  }

  /**
   * 返回定价截止日。
   *
   * @return 定价截止的游戏日
   */
  public long gameDay() {
    return gameDay;
  }

  /**
   * 返回最终样本采集日。
   *
   * @return 最终样本采集的游戏日
   */
  public long collectionEndGameDay() {
    return collectionEndGameDay;
  }

  /**
   * 返回目标样本数。
   *
   * @return 以已认证天数计的目标窗口大小
   */
  public int targetWindowDays() {
    return targetWindowDays;
  }

  /**
   * 返回最小已认证样本数。
   *
   * @return 所需的最小已认证天数
   */
  public int minimumCertifiedDays() {
    return minimumCertifiedDays;
  }

  /**
   * 返回最新样本新鲜度上限。
   *
   * @return 最新快照的最大年龄（天）
   */
  public int maxLatestSnapshotAgeDays() {
    return maxLatestSnapshotAgeDays;
  }

  /**
   * 返回延迟采集上限。
   *
   * @return 延迟采集的最长周期（天）
   */
  public int maxDeferredCollectionDays() {
    return maxDeferredCollectionDays;
  }

  /**
   * 返回为正的价格量子。
   *
   * @return 价格量子
   */
  public Price priceQuantum() {
    return priceQuantum;
  }

  /**
   * 返回定价策略身份。
   *
   * @return 定价策略身份
   */
  public String policyId() {
    return policyId;
  }

  /**
   * 返回定价策略版本。
   *
   * @return 定价策略版本
   */
  public int policyVersion() {
    return policyVersion;
  }

  /**
   * 返回规范定价策略哈希。
   *
   * @return 规范定价策略哈希
   */
  public String policyHash() {
    return policyHash;
  }

  /**
   * 返回定价算法版本。
   *
   * @return 定价算法版本
   */
  public String algorithmVersion() {
    return algorithmVersion;
  }

  /**
   * 返回确定性中位数规则。
   *
   * @return 确定性中位数规则
   */
  public TerminationMedianRuleV1 medianRule() {
    return medianRule;
  }

  /**
   * 返回不可变的已选定认证样本。
   *
   * @return 已选定认证样本的不可变有序列表
   */
  public List<TerminationPriceSampleV1> selectedSamples() {
    return Collections.unmodifiableList(new ArrayList<TerminationPriceSampleV1>(selectedSamples));
  }

  /**
   * 返回规范样本窗口哈希。
   *
   * @return 规范样本窗口哈希
   */
  public String sampleWindowHash() {
    return sampleWindowHash;
  }

  /**
   * 返回可消费时的已认证中位数。
   *
   * @return 已认证中位数，记录不可消费时为空值
   */
  public Optional<Price> certifiedMedian() {
    return Optional.ofNullable(certifiedMedian);
  }

  /**
   * 返回已认证的参考窗口依据。
   *
   * @return 参考窗口依据，未认证时为空值
   */
  public Optional<TerminationReferenceBasisV1> referenceBasis() {
    return Optional.ofNullable(referenceBasis);
  }

  /**
   * 返回历史来源代数。
   *
   * @return 历史来源状态代数
   */
  public long stateGeneration() {
    return stateGeneration;
  }

  /**
   * 返回记录发布状态。
   *
   * @return 记录发布状态
   */
  public TerminationPriceStatusV1 status() {
    return status;
  }

  /**
   * 返回稳定的评估原因。
   *
   * @return 稳定的评估原因
   */
  public TerminationPriceReasonCodeV1 reasonCode() {
    return reasonCode;
  }

  /**
   * 返回可选的前一条记录身份。
   *
   * @return 被取代的记录身份，初始记录为空值
   */
  public Optional<String> supersedesRecordId() {
    return Optional.ofNullable(supersedesRecordId);
  }

  /**
   * 返回创建 tick。
   *
   * @return 记录创建 tick
   */
  public long createdTick() {
    return createdTick;
  }

  /**
   * 返回认证 tick，延迟记录为空。
   *
   * @return 认证 tick，认证被延迟时为空值
   */
  public OptionalLong certifiedTick() {
    return certifiedTick < 0L ? OptionalLong.empty() : OptionalLong.of(certifiedTick);
  }

  /**
   * 返回存在时的为正记录版本。
   *
   * @return 存在时的记录版本
   */
  public OptionalInt optionalRecordVersion() {
    return OptionalInt.of(recordVersion);
  }

  /**
   * 返回规范记录哈希。
   *
   * @return 规范记录哈希
   */
  public String recordHash() {
    return recordHash;
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || (other instanceof TerminationPriceRecordV1
            && recordHash.equals(((TerminationPriceRecordV1) other).recordHash));
  }

  @Override
  public int hashCode() {
    return recordHash.hashCode();
  }
}
