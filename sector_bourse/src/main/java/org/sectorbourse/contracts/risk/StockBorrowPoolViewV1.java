/*
 * 职责：承载 ABI12 返回的股票借券池容量、计数、状态哈希和可见合同 DTO。
 * 边界：Java 只做列表防御性复制，不排序、不校验供应恒等式或合同归属。
 */
package org.sectorbourse.contracts.risk;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 一个不可变的股票借券池视图。 */
public final class StockBorrowPoolViewV1 {
  private final String poolId;
  private final String instrumentId;
  private final long dailyFeeRateBps;
  private final long totalSupplyUnits;
  private final long unencumberedQuantityUnits;
  private final long reservedQuantityUnits;
  private final long borrowedQuantityUnits;
  private final long reservationCount;
  private final long releasedRequestCount;
  private final long committedRequestCount;
  private final long visibleContractCount;
  private final long releaseRecordCount;
  private final String poolStateHash;
  private final List<StockBorrowContractViewV1> contracts;

  /**
   * 承载 Rust 已投影的借券池字段并复制合同列表。
   *
   * @param poolId 池身份
   * @param instrumentId 标的身份
   * @param dailyFeeRateBps 日费率
   * @param totalSupplyUnits 总供应
   * @param unencumberedQuantityUnits 未占用数量
   * @param reservedQuantityUnits 活动预留数量
   * @param borrowedQuantityUnits 已借出数量
   * @param reservationCount 活动预留数量
   * @param releasedRequestCount 已释放请求数量
   * @param committedRequestCount 已承诺请求数量
   * @param visibleContractCount 当前视图合同数量
   * @param releaseRecordCount 释放记录数量
   * @param poolStateHash 池 canonical 状态哈希
   * @param contracts 当前可见合同
   */
  public StockBorrowPoolViewV1(
      String poolId,
      String instrumentId,
      long dailyFeeRateBps,
      long totalSupplyUnits,
      long unencumberedQuantityUnits,
      long reservedQuantityUnits,
      long borrowedQuantityUnits,
      long reservationCount,
      long releasedRequestCount,
      long committedRequestCount,
      long visibleContractCount,
      long releaseRecordCount,
      String poolStateHash,
      List<StockBorrowContractViewV1> contracts) {
    this.poolId = Objects.requireNonNull(poolId, "poolId");
    this.instrumentId = Objects.requireNonNull(instrumentId, "instrumentId");
    this.dailyFeeRateBps = dailyFeeRateBps;
    this.totalSupplyUnits = totalSupplyUnits;
    this.unencumberedQuantityUnits = unencumberedQuantityUnits;
    this.reservedQuantityUnits = reservedQuantityUnits;
    this.borrowedQuantityUnits = borrowedQuantityUnits;
    this.reservationCount = reservationCount;
    this.releasedRequestCount = releasedRequestCount;
    this.committedRequestCount = committedRequestCount;
    this.visibleContractCount = visibleContractCount;
    this.releaseRecordCount = releaseRecordCount;
    this.poolStateHash = Objects.requireNonNull(poolStateHash, "poolStateHash");
    Objects.requireNonNull(contracts, "contracts");
    List<StockBorrowContractViewV1> copied =
        new ArrayList<StockBorrowContractViewV1>(contracts.size());
    for (StockBorrowContractViewV1 contract : contracts) {
      copied.add(Objects.requireNonNull(contract, "contract"));
    }
    this.contracts = Collections.unmodifiableList(copied);
  }

  /** 返回池身份。 */
  public String poolId() {
    return poolId;
  }

  /** 返回标的身份。 */
  public String instrumentId() {
    return instrumentId;
  }

  /** 返回日费率。 */
  public long dailyFeeRateBps() {
    return dailyFeeRateBps;
  }

  /** 返回总供应。 */
  public long totalSupplyUnits() {
    return totalSupplyUnits;
  }

  /** 返回未占用数量。 */
  public long unencumberedQuantityUnits() {
    return unencumberedQuantityUnits;
  }

  /** 返回活动预留数量。 */
  public long reservedQuantityUnits() {
    return reservedQuantityUnits;
  }

  /** 返回已借出数量。 */
  public long borrowedQuantityUnits() {
    return borrowedQuantityUnits;
  }

  /** 返回活动预留记录数量。 */
  public long reservationCount() {
    return reservationCount;
  }

  /** 返回已释放请求数量。 */
  public long releasedRequestCount() {
    return releasedRequestCount;
  }

  /** 返回已承诺请求数量。 */
  public long committedRequestCount() {
    return committedRequestCount;
  }

  /** 返回当前视图合同数量。 */
  public long visibleContractCount() {
    return visibleContractCount;
  }

  /** 返回释放记录数量。 */
  public long releaseRecordCount() {
    return releaseRecordCount;
  }

  /** 返回池状态哈希。 */
  public String poolStateHash() {
    return poolStateHash;
  }

  /** 按合同身份返回不可变合同列表。 */
  public List<StockBorrowContractViewV1> contracts() {
    return Collections.unmodifiableList(new ArrayList<StockBorrowContractViewV1>(contracts));
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof StockBorrowPoolViewV1)) {
      return false;
    }
    StockBorrowPoolViewV1 that = (StockBorrowPoolViewV1) other;
    return dailyFeeRateBps == that.dailyFeeRateBps
        && totalSupplyUnits == that.totalSupplyUnits
        && unencumberedQuantityUnits == that.unencumberedQuantityUnits
        && reservedQuantityUnits == that.reservedQuantityUnits
        && borrowedQuantityUnits == that.borrowedQuantityUnits
        && reservationCount == that.reservationCount
        && releasedRequestCount == that.releasedRequestCount
        && committedRequestCount == that.committedRequestCount
        && visibleContractCount == that.visibleContractCount
        && releaseRecordCount == that.releaseRecordCount
        && poolId.equals(that.poolId)
        && instrumentId.equals(that.instrumentId)
        && poolStateHash.equals(that.poolStateHash)
        && contracts.equals(that.contracts);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        poolId,
        instrumentId,
        Long.valueOf(dailyFeeRateBps),
        Long.valueOf(totalSupplyUnits),
        Long.valueOf(unencumberedQuantityUnits),
        Long.valueOf(reservedQuantityUnits),
        Long.valueOf(borrowedQuantityUnits),
        Long.valueOf(reservationCount),
        Long.valueOf(releasedRequestCount),
        Long.valueOf(committedRequestCount),
        Long.valueOf(visibleContractCount),
        Long.valueOf(releaseRecordCount),
        poolStateHash,
        contracts);
  }
}
