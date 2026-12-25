// 不可变的只追加 NPC 终止参考价记录 DTO；校验、样本排序与 recordHash 由 Rust ABI156 单源计算。

package org.sectorbourse.contracts.settlement;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import org.sectorbourse.contracts.market.Price;
import sxb.protocol.SxbContractClosurePriceRecordRequestV1T;
import sxb.protocol.SxbContractClosurePriceRecordResponseV1T;
import sxb.protocol.SxbContractClosurePriceSampleDataV1T;

/**
 * 不可变的只追加 NPC 终止参考价记录。
 *
 * <p>记录系列在延迟评估与后续认证的 样本窗口之间保持同一业务身份。版本单调递增，除首个版本外每个版本都指明 前一条记录。已认证记录携带量化后的中位数；延迟记录不携带价格。
 * 规范哈希覆盖完整的记录载荷，包括状态和原因代码。
 */
public final class TerminationPriceRecordV1 {
  /** 当前规范记录编码版本。 */
  public static final int CANONICAL_ENCODING_VERSION = 1;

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
    Objects.requireNonNull(selectedSamples, "selectedSamples");
    SxbContractClosurePriceRecordRequestV1T request = new SxbContractClosurePriceRecordRequestV1T();
    request.setRecordSeriesId(Objects.requireNonNull(recordSeriesId, "recordSeriesId"));
    request.setRecordVersion(recordVersion);
    request.setRecordId(Objects.requireNonNull(recordId, "recordId"));
    request.setIdempotencyKey(Objects.requireNonNull(idempotencyKey, "idempotencyKey"));
    request.setInstrumentId(Objects.requireNonNull(instrumentId, "instrumentId"));
    request.setTerminationEventId(Objects.requireNonNull(terminationEventId, "terminationEventId"));
    request.setTerminationKind(Objects.requireNonNull(terminationKind, "terminationKind").name());
    request.setValueKind(Objects.requireNonNull(valueKind, "valueKind").name());
    request.setGameDay(gameDay);
    request.setCollectionEndGameDay(collectionEndGameDay);
    request.setTargetWindowDays(targetWindowDays);
    request.setMinimumCertifiedDays(minimumCertifiedDays);
    request.setMaxLatestSnapshotAgeDays(maxLatestSnapshotAgeDays);
    request.setMaxDeferredCollectionDays(maxDeferredCollectionDays);
    request.setPriceQuantumRaw(Objects.requireNonNull(priceQuantum, "priceQuantum").raw());
    request.setPolicyId(Objects.requireNonNull(policyId, "policyId"));
    request.setPolicyVersion(policyVersion);
    request.setPolicyHash(Objects.requireNonNull(policyHash, "policyHash"));
    request.setAlgorithmVersion(Objects.requireNonNull(algorithmVersion, "algorithmVersion"));
    request.setMedianRule(Objects.requireNonNull(medianRule, "medianRule").name());
    SxbContractClosurePriceSampleDataV1T[] encodedSamples =
        new SxbContractClosurePriceSampleDataV1T[selectedSamples.size()];
    for (int index = 0; index < selectedSamples.size(); index++) {
      encodedSamples[index] =
          SettlementContractProtocolV1.wirePriceSample(
              Objects.requireNonNull(selectedSamples.get(index), "sample"));
    }
    request.setSelectedSamples(encodedSamples);
    request.setSampleWindowHash(Objects.requireNonNull(sampleWindowHash, "sampleWindowHash"));
    request.setHasCertifiedMedianRaw(certifiedMedian != null);
    request.setCertifiedMedianRaw(certifiedMedian == null ? 0L : certifiedMedian.raw());
    request.setReferenceBasis(referenceBasis == null ? null : referenceBasis.name());
    request.setStateGeneration(stateGeneration);
    request.setStatus(Objects.requireNonNull(status, "status").name());
    request.setReasonCode(Objects.requireNonNull(reasonCode, "reasonCode").name());
    request.setSupersedesRecordId(supersedesRecordId);
    request.setCreatedTick(createdTick);
    request.setHasCertifiedTick(certifiedTick != -1L);
    request.setCertifiedTick(certifiedTick == -1L ? 0L : certifiedTick);
    SxbContractClosurePriceRecordResponseV1T response =
        SettlementContractProtocolV1.priceRecord(request);

    this.recordSeriesId = recordSeriesId;
    this.recordVersion = recordVersion;
    this.recordId = recordId;
    this.idempotencyKey = idempotencyKey;
    this.instrumentId = instrumentId;
    this.terminationEventId = terminationEventId;
    this.terminationKind = terminationKind;
    this.valueKind = valueKind;
    this.gameDay = gameDay;
    this.collectionEndGameDay = collectionEndGameDay;
    this.targetWindowDays = targetWindowDays;
    this.minimumCertifiedDays = minimumCertifiedDays;
    this.maxLatestSnapshotAgeDays = maxLatestSnapshotAgeDays;
    this.maxDeferredCollectionDays = maxDeferredCollectionDays;
    this.priceQuantum = priceQuantum;
    this.policyId = policyId;
    this.policyVersion = policyVersion;
    this.policyHash = policyHash;
    this.algorithmVersion = algorithmVersion;
    this.medianRule = medianRule;
    SxbContractClosurePriceSampleDataV1T[] projectedSamples =
        Objects.requireNonNull(response.getSelectedSamples(), "selectedSamples");
    List<TerminationPriceSampleV1> copied =
        new ArrayList<TerminationPriceSampleV1>(projectedSamples.length);
    for (SxbContractClosurePriceSampleDataV1T sample : projectedSamples) {
      copied.add(
          SettlementContractProtocolV1.mapPriceSample(Objects.requireNonNull(sample, "sample")));
    }
    this.selectedSamples = Collections.unmodifiableList(copied);
    this.sampleWindowHash = sampleWindowHash;
    this.stateGeneration = stateGeneration;
    this.status = status;
    this.reasonCode = reasonCode;
    this.supersedesRecordId = supersedesRecordId;
    this.createdTick = createdTick;
    this.certifiedMedian = certifiedMedian;
    this.referenceBasis = referenceBasis;
    this.certifiedTick = certifiedTick;
    this.recordHash = Objects.requireNonNull(response.getRecordHash(), "recordHash");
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
