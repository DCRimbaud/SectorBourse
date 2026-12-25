// 不可变的已提交官方收盘价历史只读 DTO；校验、样本排序与 historyHash 由 Rust ABI156 单源计算。

package org.sectorbourse.contracts.settlement;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import sxb.protocol.SxbContractClosureClosingPriceHistoryRequestV1T;
import sxb.protocol.SxbContractClosureClosingPriceHistoryResponseV1T;
import sxb.protocol.SxbContractClosureClosingPriceSampleDataV1T;

/**
 * 从已提交的官方收盘价读取的不可变结构化历史。
 *
 * <p>样本按比赛日和快照标识排序。历史哈希绑定金融工具、 请求的截止点、完整性状态以及每个已提交的来源快照。非完整状态 是结构化延迟的证据，不得用当前报价修复。
 */
public final class CommittedClosingPriceHistoryV1 {
  private final String instrumentId;
  private final long throughGameDay;
  private final CommittedClosingPriceHistoryStatusV1 status;
  private final List<CommittedClosingPriceSnapshotV1> samples;
  private final String historyHash;

  /**
   * 创建一条不可变的已提交收盘价历史。
   *
   * @param instrumentId 绑定的股票金融工具标识
   * @param throughGameDay 非负的包含边界历史截止点
   * @param status 结构化完整性状态
   * @param samples 已提交的官方收盘快照
   * @throws NullPointerException 如果必需参数或样本为 {@code null}
   * @throws IllegalArgumentException 如果截止点为负或样本属于其他对象
   */
  public CommittedClosingPriceHistoryV1(
      String instrumentId,
      long throughGameDay,
      CommittedClosingPriceHistoryStatusV1 status,
      List<CommittedClosingPriceSnapshotV1> samples) {
    Objects.requireNonNull(instrumentId, "instrumentId");
    Objects.requireNonNull(status, "status");
    Objects.requireNonNull(samples, "samples");
    SxbContractClosureClosingPriceHistoryRequestV1T request =
        new SxbContractClosureClosingPriceHistoryRequestV1T();
    request.setInstrumentId(instrumentId);
    request.setThroughGameDay(throughGameDay);
    request.setStatus(status.name());
    SxbContractClosureClosingPriceSampleDataV1T[] encoded =
        new SxbContractClosureClosingPriceSampleDataV1T[samples.size()];
    for (int index = 0; index < samples.size(); index++) {
      encoded[index] =
          SettlementContractProtocolV1.wireClosingPriceSample(
              Objects.requireNonNull(samples.get(index), "sample"));
    }
    request.setSamples(encoded);
    SxbContractClosureClosingPriceHistoryResponseV1T response =
        SettlementContractProtocolV1.closingPriceHistory(request);
    this.instrumentId = instrumentId;
    this.throughGameDay = throughGameDay;
    this.status = status;
    SxbContractClosureClosingPriceSampleDataV1T[] projected =
        Objects.requireNonNull(response.getSamples(), "samples");
    List<CommittedClosingPriceSnapshotV1> copied =
        new ArrayList<CommittedClosingPriceSnapshotV1>(projected.length);
    for (SxbContractClosureClosingPriceSampleDataV1T sample : projected) {
      copied.add(
          SettlementContractProtocolV1.mapClosingPriceSample(
              Objects.requireNonNull(sample, "sample")));
    }
    this.samples = Collections.unmodifiableList(copied);
    this.historyHash = Objects.requireNonNull(response.getHistoryHash(), "historyHash");
  }

  /**
   * 返回绑定的金融工具标识。
   *
   * @return 可见ASCII的金融工具id
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回包含边界的历史截止点。
   *
   * @return 非负的比赛日
   */
  public long throughGameDay() {
    return throughGameDay;
  }

  /**
   * 返回结构化完整性状态。
   *
   * @return 历史状态
   */
  public CommittedClosingPriceHistoryStatusV1 status() {
    return status;
  }

  /**
   * 返回按比赛日和快照标识排序的不可变样本。
   *
   * @return 已排序的已提交收盘样本
   */
  public List<CommittedClosingPriceSnapshotV1> samples() {
    return Collections.unmodifiableList(new ArrayList<CommittedClosingPriceSnapshotV1>(samples));
  }

  /**
   * 返回规范的历史哈希。
   *
   * @return 小写SHA-256哈希
   */
  public String historyHash() {
    return historyHash;
  }
}
