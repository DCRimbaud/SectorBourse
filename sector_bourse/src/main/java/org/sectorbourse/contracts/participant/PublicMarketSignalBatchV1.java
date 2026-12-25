/*
 * 职责：承载 Rust 投影出的公开信号批次不可变 DTO。
 * 边界：保持 Rust 返回的排序与批次哈希，不在 Java 排序、去重或重算哈希。
 */
package org.sectorbourse.contracts.participant;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 同一标的、同一消费窗口内的不可变公开信号批次。 */
public final class PublicMarketSignalBatchV1 {
  private final String instrumentId;
  private final List<PublicMarketSignalV1> signals;
  private final String batchHash;

  private PublicMarketSignalBatchV1(
      String instrumentId, List<PublicMarketSignalV1> signals, String batchHash) {
    this.instrumentId = Objects.requireNonNull(instrumentId, "instrumentId");
    Objects.requireNonNull(signals, "signals");
    List<PublicMarketSignalV1> copied = new ArrayList<PublicMarketSignalV1>(signals.size());
    for (PublicMarketSignalV1 signal : signals) {
      copied.add(Objects.requireNonNull(signal, "signal"));
    }
    this.signals = Collections.unmodifiableList(copied);
    this.batchHash = Objects.requireNonNull(batchHash, "batchHash");
  }

  /** 从 Rust 已校验批次投影重建不可变值。 */
  public static PublicMarketSignalBatchV1 fromRustProjection(
      String instrumentId, List<PublicMarketSignalV1> signals, String batchHash) {
    return new PublicMarketSignalBatchV1(instrumentId, signals, batchHash);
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
