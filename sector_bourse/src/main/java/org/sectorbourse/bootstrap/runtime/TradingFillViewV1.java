/*
 * 职责：提供终端展示所需的最小已提交成交视图，不暴露账本、市场、journal 或影响内部图。
 * 输入/输出：Java 完整成交记录或 Rust ABI 成交摘要输出成交身份、方向、数量、价格、费用和已实现盈亏。
 * 不变量：数量与价格为正，tick 非负，代际与账户身份固定；缺失费用/盈亏必须显式为空。
 * 边界：本对象只用于只读 UI，不可反推订单、持仓或存档权威状态。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.FillPositionEffectV1;

/** 终端成交列表的不可变最小展示视图。 */
public final class TradingFillViewV1 {
  private final String fillId;
  private final String accountId;
  private final GenerationId generationId;
  private final String orderId;
  private final String instrumentId;
  private final OrderSide side;
  private final long gameDay;
  private final long transactionTick;
  private final Quantity quantity;
  private final Price fillPrice;
  private final Long feeMinorUnits;
  private final Long realizedPnlMinorUnits;
  private final FillPositionEffectV1 positionEffect;
  private final String source;

  /**
   * 创建一个已提交成交展示视图。
   *
   * @param fillId 稳定成交身份
   * @param accountId 账户身份
   * @param generationId 保存代际
   * @param orderId 可选订单身份
   * @param instrumentId 标的身份
   * @param side 方向
   * @param gameDay 成交游戏日
   * @param transactionTick 成交 tick
   * @param quantity 成交数量
   * @param fillPrice 成交价格
   * @param feeMinorUnits 可选费用
   * @param realizedPnlMinorUnits 可选已实现盈亏
   * @param source 投影来源
   */
  public TradingFillViewV1(
      String fillId,
      String accountId,
      GenerationId generationId,
      String orderId,
      String instrumentId,
      OrderSide side,
      long gameDay,
      long transactionTick,
      Quantity quantity,
      Price fillPrice,
      Long feeMinorUnits,
      Long realizedPnlMinorUnits,
      String source) {
    this(
        fillId,
        accountId,
        generationId,
        orderId,
        instrumentId,
        side,
        gameDay,
        transactionTick,
        quantity,
        fillPrice,
        feeMinorUnits,
        realizedPnlMinorUnits,
        FillPositionEffectV1.UNKNOWN,
        source);
  }

  /** 创建带显式持仓效果的成交展示视图。 */
  public TradingFillViewV1(
      String fillId,
      String accountId,
      GenerationId generationId,
      String orderId,
      String instrumentId,
      OrderSide side,
      long gameDay,
      long transactionTick,
      Quantity quantity,
      Price fillPrice,
      Long feeMinorUnits,
      Long realizedPnlMinorUnits,
      FillPositionEffectV1 positionEffect,
      String source) {
    this.fillId = requireText(fillId, "fillId");
    this.accountId = requireText(accountId, "accountId");
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.orderId = orderId == null ? null : requireText(orderId, "orderId");
    this.instrumentId = requireText(instrumentId, "instrumentId");
    this.side = Objects.requireNonNull(side, "side");
    if (gameDay < 0L) {
      throw new IllegalArgumentException("gameDay must be non-negative");
    }
    this.gameDay = gameDay;
    if (transactionTick < 0L) {
      throw new IllegalArgumentException("transactionTick must be non-negative");
    }
    this.transactionTick = transactionTick;
    this.quantity = Objects.requireNonNull(quantity, "quantity");
    if (quantity.units() <= 0L) {
      throw new IllegalArgumentException("quantity must be positive");
    }
    this.fillPrice = Objects.requireNonNull(fillPrice, "fillPrice");
    if (fillPrice.raw() <= 0L) {
      throw new IllegalArgumentException("fillPrice must be positive");
    }
    this.feeMinorUnits = feeMinorUnits;
    this.realizedPnlMinorUnits = realizedPnlMinorUnits;
    this.positionEffect = Objects.requireNonNull(positionEffect, "positionEffect");
    this.source = requireText(source, "source");
  }

  /** 从 Java 完整已提交成交记录派生展示视图。 */
  public static TradingFillViewV1 fromRecord(FillStagedCommitRecordV1 record) {
    Objects.requireNonNull(record, "record");
    long realizedPnl = 0L;
    for (LedgerPosting posting : record.ledgerTransaction().postings()) {
      if (posting.accountCode() == AccountCode.REALIZED_PNL) {
        realizedPnl =
            Math.addExact(
                realizedPnl,
                Math.subtractExact(posting.credit().minorUnits(), posting.debit().minorUnits()));
      }
    }
    return new TradingFillViewV1(
        record.fillId(),
        record.accountId(),
        record.generationId(),
        null,
        record.intent().instrumentId(),
        record.intent().side(),
        record.beforeMarketState().snapshot().dayId(),
        record.proposal().tick(),
        record.proposal().executableQuantity(),
        record.proposal().fillPrice(),
        Long.valueOf(record.fee().minorUnits()),
        Long.valueOf(realizedPnl),
        positionEffect(record),
        "JAVA_COMMITTED_FILL_RECORD");
  }

  private static FillPositionEffectV1 positionEffect(FillStagedCommitRecordV1 record) {
    for (LedgerPosting posting : record.ledgerTransaction().postings()) {
      if (posting.accountCode() != AccountCode.LONG_POSITION || !posting.quantity().isPresent()) {
        continue;
      }
      if (record.intent().side() == OrderSide.BUY && posting.debit().isPositive()) {
        return FillPositionEffectV1.OPEN_LONG;
      }
      if (record.intent().side() == OrderSide.SELL && posting.credit().isPositive()) {
        return FillPositionEffectV1.CLOSE_LONG;
      }
    }
    return FillPositionEffectV1.UNKNOWN;
  }

  /** 返回成交身份。 */
  public String fillId() {
    return fillId;
  }

  /** 返回账户身份。 */
  public String accountId() {
    return accountId;
  }

  /** 返回保存代际。 */
  public GenerationId generationId() {
    return generationId;
  }

  /** 返回可选订单身份。 */
  public Optional<String> orderId() {
    return Optional.ofNullable(orderId);
  }

  /** 返回标的身份。 */
  public String instrumentId() {
    return instrumentId;
  }

  /** 返回方向。 */
  public OrderSide side() {
    return side;
  }

  /** 返回成交游戏日。 */
  public long gameDay() {
    return gameDay;
  }

  /** 返回成交 tick。 */
  public long transactionTick() {
    return transactionTick;
  }

  /** 返回成交数量。 */
  public Quantity quantity() {
    return quantity;
  }

  /** 返回成交价格。 */
  public Price fillPrice() {
    return fillPrice;
  }

  /** 返回可选费用。 */
  public OptionalLong feeMinorUnits() {
    return feeMinorUnits == null
        ? OptionalLong.empty()
        : OptionalLong.of(feeMinorUnits.longValue());
  }

  /** 返回可选已实现盈亏。 */
  public OptionalLong realizedPnlMinorUnits() {
    return realizedPnlMinorUnits == null
        ? OptionalLong.empty()
        : OptionalLong.of(realizedPnlMinorUnits.longValue());
  }

  /** 返回成交的显式开平仓效果。 */
  public FillPositionEffectV1 positionEffect() {
    return positionEffect;
  }

  /** 返回投影来源。 */
  public String source() {
    return source;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof TradingFillViewV1)) {
      return false;
    }
    TradingFillViewV1 that = (TradingFillViewV1) other;
    return fillId.equals(that.fillId)
        && accountId.equals(that.accountId)
        && generationId.equals(that.generationId)
        && Objects.equals(orderId, that.orderId)
        && instrumentId.equals(that.instrumentId)
        && side == that.side
        && gameDay == that.gameDay
        && transactionTick == that.transactionTick
        && quantity.equals(that.quantity)
        && fillPrice.equals(that.fillPrice)
        && Objects.equals(feeMinorUnits, that.feeMinorUnits)
        && Objects.equals(realizedPnlMinorUnits, that.realizedPnlMinorUnits)
        && positionEffect == that.positionEffect
        && source.equals(that.source);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        fillId,
        accountId,
        generationId,
        orderId,
        instrumentId,
        side,
        Long.valueOf(gameDay),
        transactionTick,
        quantity,
        fillPrice,
        feeMinorUnits,
        realizedPnlMinorUnits,
        positionEffect,
        source);
  }

  private static String requireText(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be empty");
    }
    return value;
  }
}
