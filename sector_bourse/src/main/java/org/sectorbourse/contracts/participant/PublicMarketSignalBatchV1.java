/*
 * 文件职责：聚合同一标的多市场来源的生产公开信号，并提供稳定排序和批次摘要。
 * 不变量：来源哈希唯一、按哈希严格排序；批次哈希覆盖标的和完整有序来源集合。
 * 失败语义：空集合或重复来源直接拒绝，不自动去重或丢弃。
 */
package org.sectorbourse.contracts.participant;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** 同一标的、同一消费窗口内的不可变公开信号批次。 */
public final class PublicMarketSignalBatchV1 {
  private static final Comparator<PublicMarketSignalV1> SOURCE_HASH_ORDER =
      new Comparator<PublicMarketSignalV1>() {
        @Override
        public int compare(PublicMarketSignalV1 left, PublicMarketSignalV1 right) {
          return left.sourceHash().compareTo(right.sourceHash());
        }
      };

  private final String instrumentId;
  private final List<PublicMarketSignalV1> signals;
  private final String batchHash;

  /**
   * 创建已校验的公开信号批次。
   *
   * @param instrumentId 共同标的身份
   * @param signals 待消费信号
   */
  public PublicMarketSignalBatchV1(String instrumentId, List<PublicMarketSignalV1> signals) {
    this.instrumentId = ParticipantContractText.requireInstrumentId(instrumentId, "instrumentId");
    Objects.requireNonNull(signals, "signals");
    if (signals.isEmpty()) {
      throw new IllegalArgumentException("signals must not be empty");
    }
    List<PublicMarketSignalV1> copied = new ArrayList<PublicMarketSignalV1>(signals.size());
    for (PublicMarketSignalV1 signal : signals) {
      PublicMarketSignalV1 checked = Objects.requireNonNull(signal, "signal");
      copied.add(checked);
    }
    Collections.sort(copied, SOURCE_HASH_ORDER);
    for (int index = 1; index < copied.size(); index++) {
      if (copied.get(index - 1).sourceHash().equals(copied.get(index).sourceHash())) {
        throw new IllegalArgumentException("signals contain a duplicate source");
      }
    }
    this.signals = Collections.unmodifiableList(copied);
    this.batchHash = CanonicalParticipantHash.publicSignalBatch(this);
  }

  public String instrumentId() {
    return instrumentId;
  }

  public List<PublicMarketSignalV1> signals() {
    return signals;
  }

  public String batchHash() {
    return batchHash;
  }
}
