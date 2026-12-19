/*
 * 职责：保存 ABI12 返回的股票借券池容量、计数、状态哈希和可见合同。
 * 边界：只读投影，不创建订单、预占、合同、费用或账本 posting。
 * 失败语义：供应恒等式、标识符、哈希、计数或合同归属不一致均拒绝。
 * 最近修改：2026-12-08 03:30:00 +08:00
 */
package org.sectorbourse.contracts.risk;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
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
   * 创建一个经过供应和合同归属校验的借券池视图。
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
    this.poolId = StockRiskContractText.requireIdentifier(poolId, "poolId", 128);
    this.instrumentId = StockRiskContractText.requireIdentifier(instrumentId, "instrumentId", 128);
    this.dailyFeeRateBps = requireNonNegative(dailyFeeRateBps, "dailyFeeRateBps");
    this.totalSupplyUnits = requirePositive(totalSupplyUnits, "totalSupplyUnits");
    this.unencumberedQuantityUnits =
        requireNonNegative(unencumberedQuantityUnits, "unencumberedQuantityUnits");
    this.reservedQuantityUnits = requireNonNegative(reservedQuantityUnits, "reservedQuantityUnits");
    this.borrowedQuantityUnits = requireNonNegative(borrowedQuantityUnits, "borrowedQuantityUnits");
    this.reservationCount = requireNonNegative(reservationCount, "reservationCount");
    this.releasedRequestCount = requireNonNegative(releasedRequestCount, "releasedRequestCount");
    this.committedRequestCount = requireNonNegative(committedRequestCount, "committedRequestCount");
    this.visibleContractCount = requireNonNegative(visibleContractCount, "visibleContractCount");
    this.releaseRecordCount = requireNonNegative(releaseRecordCount, "releaseRecordCount");
    this.poolStateHash = StockRiskContractText.requireSha256(poolStateHash, "poolStateHash");
    this.contracts = validatedContracts(contracts);
    validateSupply();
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

  private List<StockBorrowContractViewV1> validatedContracts(
      List<StockBorrowContractViewV1> values) {
    Objects.requireNonNull(values, "contracts");
    List<StockBorrowContractViewV1> sorted = new ArrayList<StockBorrowContractViewV1>(values);
    sorted.sort(Comparator.comparing(StockBorrowContractViewV1::borrowId));
    String previous = null;
    for (StockBorrowContractViewV1 contract : sorted) {
      if (!poolId.equals(contract.lenderPoolId())
          || !instrumentId.equals(contract.instrumentId())
          || (previous != null && previous.compareTo(contract.borrowId()) >= 0)) {
        throw new IllegalArgumentException("stock borrow contract is outside its pool");
      }
      previous = contract.borrowId();
    }
    if (visibleContractCount != sorted.size()) {
      throw new IllegalArgumentException("visibleContractCount differs from contract list");
    }
    return sorted;
  }

  private void validateSupply() {
    long allocated;
    try {
      allocated =
          Math.addExact(
              Math.addExact(unencumberedQuantityUnits, reservedQuantityUnits),
              borrowedQuantityUnits);
    } catch (ArithmeticException exception) {
      throw new IllegalArgumentException("stock borrow pool supply overflow", exception);
    }
    if (allocated != totalSupplyUnits
        || ((reservationCount == 0L) != (reservedQuantityUnits == 0L))) {
      throw new IllegalArgumentException("stock borrow pool supply invariant failed");
    }
  }

  private static long requirePositive(long value, String label) {
    if (value <= 0L) {
      throw new IllegalArgumentException(label + " must be positive");
    }
    return value;
  }

  private static long requireNonNegative(long value, String label) {
    if (value < 0L) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
    return value;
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
