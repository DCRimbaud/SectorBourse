/*
 * 职责：承载 ABI12 返回的股票借券合同只读视图 DTO。
 * 边界：Java 只保存 Rust 已校验的合同字段，不重复数量、证据或生命周期校验。
 */
package org.sectorbourse.contracts.risk;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/** 一个不可变的股票借券合同视图。 */
public final class StockBorrowContractViewV1 {
  private final String borrowId;
  private final String accountId;
  private final String instrumentId;
  private final String lenderPoolId;
  private final long originalQuantityUnits;
  private final long remainingQuantityUnits;
  private final long dailyFeeRateBps;
  private final long openedTick;
  private final long recallEligibleTick;
  private final StockBorrowContractStatusV1 status;
  private final Long recallTick;
  private final Long buyInDeadlineTick;
  private final Long buyInTick;
  private final String buyInEvidenceHash;
  private final long totalAccruedFeeMinorUnits;
  private final Long lastAccrualDay;
  private final Long lastCloseTick;
  private final long accrualCount;
  private final long closeRecordCount;

  /**
   * 承载 Rust 已投影的合同字段。
   *
   * @param borrowId 稳定合同身份
   * @param accountId 借券账户
   * @param instrumentId 标的身份
   * @param lenderPoolId 出借池身份
   * @param originalQuantityUnits 原始数量
   * @param remainingQuantityUnits 剩余数量
   * @param dailyFeeRateBps 日费率
   * @param openedTick 开仓 tick
   * @param recallEligibleTick 最早召回 tick
   * @param status 生命周期状态
   * @param recallTick 可选召回 tick
   * @param buyInDeadlineTick 可选买券截止 tick
   * @param buyInTick 可选 BUY_IN tick
   * @param buyInEvidenceHash 可选 BUY_IN 证据哈希
   * @param totalAccruedFeeMinorUnits 累计借券费
   * @param lastAccrualDay 可选最近计提日
   * @param lastCloseTick 可选最近归还 tick
   * @param accrualCount 日费计提记录数量
   * @param closeRecordCount 归还记录数量
   */
  public StockBorrowContractViewV1(
      String borrowId,
      String accountId,
      String instrumentId,
      String lenderPoolId,
      long originalQuantityUnits,
      long remainingQuantityUnits,
      long dailyFeeRateBps,
      long openedTick,
      long recallEligibleTick,
      StockBorrowContractStatusV1 status,
      Long recallTick,
      Long buyInDeadlineTick,
      Long buyInTick,
      String buyInEvidenceHash,
      long totalAccruedFeeMinorUnits,
      Long lastAccrualDay,
      Long lastCloseTick,
      long accrualCount,
      long closeRecordCount) {
    this.borrowId = Objects.requireNonNull(borrowId, "borrowId");
    this.accountId = Objects.requireNonNull(accountId, "accountId");
    this.instrumentId = Objects.requireNonNull(instrumentId, "instrumentId");
    this.lenderPoolId = Objects.requireNonNull(lenderPoolId, "lenderPoolId");
    this.originalQuantityUnits = originalQuantityUnits;
    this.remainingQuantityUnits = remainingQuantityUnits;
    this.dailyFeeRateBps = dailyFeeRateBps;
    this.openedTick = openedTick;
    this.recallEligibleTick = recallEligibleTick;
    this.status = Objects.requireNonNull(status, "status");
    this.recallTick = recallTick;
    this.buyInDeadlineTick = buyInDeadlineTick;
    this.buyInTick = buyInTick;
    this.buyInEvidenceHash = buyInEvidenceHash;
    this.totalAccruedFeeMinorUnits = totalAccruedFeeMinorUnits;
    this.lastAccrualDay = lastAccrualDay;
    this.lastCloseTick = lastCloseTick;
    this.accrualCount = accrualCount;
    this.closeRecordCount = closeRecordCount;
  }

  /** 返回合同身份。 */
  public String borrowId() {
    return borrowId;
  }

  /** 返回借券账户。 */
  public String accountId() {
    return accountId;
  }

  /** 返回标的身份。 */
  public String instrumentId() {
    return instrumentId;
  }

  /** 返回出借池身份。 */
  public String lenderPoolId() {
    return lenderPoolId;
  }

  /** 返回原始借券数量。 */
  public long originalQuantityUnits() {
    return originalQuantityUnits;
  }

  /** 返回剩余未归还数量。 */
  public long remainingQuantityUnits() {
    return remainingQuantityUnits;
  }

  /** 返回日费率。 */
  public long dailyFeeRateBps() {
    return dailyFeeRateBps;
  }

  /** 返回开仓 tick。 */
  public long openedTick() {
    return openedTick;
  }

  /** 返回最早可召回 tick。 */
  public long recallEligibleTick() {
    return recallEligibleTick;
  }

  /** 返回生命周期状态。 */
  public StockBorrowContractStatusV1 status() {
    return status;
  }

  /** 返回可选召回 tick。 */
  public OptionalLong recallTick() {
    return optionalLong(recallTick);
  }

  /** 返回可选买券截止 tick。 */
  public OptionalLong buyInDeadlineTick() {
    return optionalLong(buyInDeadlineTick);
  }

  /** 返回可选 BUY_IN tick。 */
  public OptionalLong buyInTick() {
    return optionalLong(buyInTick);
  }

  /** 返回可选 BUY_IN 证据哈希。 */
  public Optional<String> buyInEvidenceHash() {
    return Optional.ofNullable(buyInEvidenceHash);
  }

  /** 返回累计借券费。 */
  public long totalAccruedFeeMinorUnits() {
    return totalAccruedFeeMinorUnits;
  }

  /** 返回可选最近计提日。 */
  public OptionalLong lastAccrualDay() {
    return optionalLong(lastAccrualDay);
  }

  /** 返回可选最近归还 tick。 */
  public OptionalLong lastCloseTick() {
    return optionalLong(lastCloseTick);
  }

  /** 返回日费计提记录数量。 */
  public long accrualCount() {
    return accrualCount;
  }

  /** 返回归还记录数量。 */
  public long closeRecordCount() {
    return closeRecordCount;
  }

  private static OptionalLong optionalLong(Long value) {
    return value == null ? OptionalLong.empty() : OptionalLong.of(value.longValue());
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof StockBorrowContractViewV1)) {
      return false;
    }
    StockBorrowContractViewV1 that = (StockBorrowContractViewV1) other;
    return originalQuantityUnits == that.originalQuantityUnits
        && remainingQuantityUnits == that.remainingQuantityUnits
        && dailyFeeRateBps == that.dailyFeeRateBps
        && openedTick == that.openedTick
        && recallEligibleTick == that.recallEligibleTick
        && totalAccruedFeeMinorUnits == that.totalAccruedFeeMinorUnits
        && accrualCount == that.accrualCount
        && closeRecordCount == that.closeRecordCount
        && borrowId.equals(that.borrowId)
        && accountId.equals(that.accountId)
        && instrumentId.equals(that.instrumentId)
        && lenderPoolId.equals(that.lenderPoolId)
        && status == that.status
        && Objects.equals(recallTick, that.recallTick)
        && Objects.equals(buyInDeadlineTick, that.buyInDeadlineTick)
        && Objects.equals(buyInTick, that.buyInTick)
        && Objects.equals(buyInEvidenceHash, that.buyInEvidenceHash)
        && Objects.equals(lastAccrualDay, that.lastAccrualDay)
        && Objects.equals(lastCloseTick, that.lastCloseTick);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        borrowId,
        accountId,
        instrumentId,
        lenderPoolId,
        Long.valueOf(originalQuantityUnits),
        Long.valueOf(remainingQuantityUnits),
        Long.valueOf(dailyFeeRateBps),
        Long.valueOf(openedTick),
        Long.valueOf(recallEligibleTick),
        status,
        recallTick,
        buyInDeadlineTick,
        buyInTick,
        buyInEvidenceHash,
        Long.valueOf(totalAccruedFeeMinorUnits),
        lastAccrualDay,
        lastCloseTick,
        Long.valueOf(accrualCount),
        Long.valueOf(closeRecordCount));
  }
}
