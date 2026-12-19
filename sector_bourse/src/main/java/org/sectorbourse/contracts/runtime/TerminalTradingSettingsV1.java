// 不可变的面向玩家终端交易默认值：钱包存取款整信用点金额、主/次下单数量快捷值、保证金多头/做空开关、杠杆上限、默认有效期及止损触发折扣与保护距离。
// 构造时校验各数值为正且不超过领域上限（订单数量与 Quantity.MAX_UNITS 一致，金额不超过 Money.MAX_WHOLE_CREDITS），止损触发折扣须在 (0,100%)
// 内。
// 按带版本域的 SHA-256 计算稳定 configurationHash，defaults() 提供 GTC、2 倍最大杠杆与 5% 止损的出厂默认配置。
// 最近修改：2026-12-11

package org.sectorbourse.contracts.runtime;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.order.TimeInForce;

/** 不可变的面向玩家的终端交易默认值。 */
public final class TerminalTradingSettingsV1 {
  /** 以整信用点表示的默认固定存款金额。 */
  public static final long DEFAULT_WALLET_DEPOSIT_CREDITS = 1_000L;

  /** 以整信用点表示的默认固定取款金额。 */
  public static final long DEFAULT_WALLET_WITHDRAWAL_CREDITS = 1_000L;

  /** 默认主数量。 */
  public static final long DEFAULT_PRIMARY_ORDER_QUANTITY = 100L;

  /** 默认次数量。 */
  public static final long DEFAULT_SECONDARY_ORDER_QUANTITY = 1_000L;

  /** 默认允许玩家使用保证金多头票据。 */
  public static final boolean DEFAULT_MARGIN_LONG_ENABLED = true;

  /** 默认允许玩家建立新的借券空头。 */
  public static final boolean DEFAULT_SHORT_SELLING_ENABLED = true;

  /** 默认最大保证金杠杆 2.0x。 */
  public static final int DEFAULT_MAXIMUM_MARGIN_LEVERAGE_HALF_UNITS =
      MarginLeverageV1.DEFAULT_HALF_UNITS;

  /** 支持的玩家单笔订单数量上限；与市场数量契约共用同一领域上限，避免大额账户“全部”被截断后重绘回退。 */
  public static final long MAX_ORDER_QUANTITY = Quantity.MAX_UNITS;

  /** 以规范 RateBps 原始单位表示的五个百分点。 */
  public static final RateBps DEFAULT_STOP_PERCENT_BPS = RateBps.ofMinorUnits(5_000_000L);

  private final long walletDepositCredits;
  private final long walletWithdrawalCredits;
  private final long primaryOrderQuantity;
  private final long secondaryOrderQuantity;
  private final boolean marginLongEnabled;
  private final boolean shortSellingEnabled;
  private final int maximumMarginLeverageHalfUnits;
  private final TimeInForce defaultTimeInForce;
  private final RateBps stopTriggerDiscountBps;
  private final RateBps stopProtectionBps;
  private final String configurationHash;

  /**
   * 创建一个经过校验的终端交易配置。
   *
   * @param walletDepositCredits 正的整信用点存款默认值
   * @param walletWithdrawalCredits 正的整信用点取款默认值
   * @param primaryOrderQuantity 正的主数量快捷值
   * @param secondaryOrderQuantity 正的次数量快捷值
   * @param defaultTimeInForce 默认 DAY 或 GTC
   * @param stopTriggerDiscountBps 低于买价的止损触发距离
   * @param stopProtectionBps 触发后的最大保护距离
   * @throws NullPointerException 如果参数为 {@code null}
   * @throws IllegalArgumentException 如果数值超出支持的游戏范围
   */
  public TerminalTradingSettingsV1(
      long walletDepositCredits,
      long walletWithdrawalCredits,
      long primaryOrderQuantity,
      long secondaryOrderQuantity,
      TimeInForce defaultTimeInForce,
      RateBps stopTriggerDiscountBps,
      RateBps stopProtectionBps) {
    this(
        walletDepositCredits,
        walletWithdrawalCredits,
        primaryOrderQuantity,
        secondaryOrderQuantity,
        DEFAULT_MARGIN_LONG_ENABLED,
        DEFAULT_SHORT_SELLING_ENABLED,
        defaultTimeInForce,
        stopTriggerDiscountBps,
        stopProtectionBps);
  }

  /**
   * 创建一个带玩家保证金开关的终端交易配置。
   *
   * @param walletDepositCredits 正的整信用点存款默认值
   * @param walletWithdrawalCredits 正的整信用点取款默认值
   * @param primaryOrderQuantity 正的主数量快捷值
   * @param secondaryOrderQuantity 正的次数量快捷值
   * @param marginLongEnabled 是否允许保证金多头票据
   * @param defaultTimeInForce 默认 DAY 或 GTC
   * @param stopTriggerDiscountBps 低于买价的止损触发距离
   * @param stopProtectionBps 触发后的最大保护距离
   */
  public TerminalTradingSettingsV1(
      long walletDepositCredits,
      long walletWithdrawalCredits,
      long primaryOrderQuantity,
      long secondaryOrderQuantity,
      boolean marginLongEnabled,
      TimeInForce defaultTimeInForce,
      RateBps stopTriggerDiscountBps,
      RateBps stopProtectionBps) {
    this(
        walletDepositCredits,
        walletWithdrawalCredits,
        primaryOrderQuantity,
        secondaryOrderQuantity,
        marginLongEnabled,
        DEFAULT_SHORT_SELLING_ENABLED,
        defaultTimeInForce,
        stopTriggerDiscountBps,
        stopProtectionBps);
  }

  /**
   * 创建同时带保证金多头和空头开关的终端交易配置。
   *
   * @param walletDepositCredits 正的整信用点存款默认值
   * @param walletWithdrawalCredits 正的整信用点取款默认值
   * @param primaryOrderQuantity 正的主数量快捷值
   * @param secondaryOrderQuantity 正的次数量快捷值
   * @param marginLongEnabled 是否允许保证金多头
   * @param shortSellingEnabled 是否允许建立新的借券空头
   * @param defaultTimeInForce 默认 DAY 或 GTC
   * @param stopTriggerDiscountBps 低于买价的止损触发距离
   * @param stopProtectionBps 触发后的最大保护距离
   */
  public TerminalTradingSettingsV1(
      long walletDepositCredits,
      long walletWithdrawalCredits,
      long primaryOrderQuantity,
      long secondaryOrderQuantity,
      boolean marginLongEnabled,
      boolean shortSellingEnabled,
      TimeInForce defaultTimeInForce,
      RateBps stopTriggerDiscountBps,
      RateBps stopProtectionBps) {
    this(
        walletDepositCredits,
        walletWithdrawalCredits,
        primaryOrderQuantity,
        secondaryOrderQuantity,
        marginLongEnabled,
        shortSellingEnabled,
        DEFAULT_MAXIMUM_MARGIN_LEVERAGE_HALF_UNITS,
        defaultTimeInForce,
        stopTriggerDiscountBps,
        stopProtectionBps);
  }

  /**
   * 创建带逐单杠杆上限的终端交易配置。
   *
   * @param walletDepositCredits 正的整信用点存款默认值
   * @param walletWithdrawalCredits 正的整信用点取款默认值
   * @param primaryOrderQuantity 正的主数量快捷值
   * @param secondaryOrderQuantity 正的次数量快捷值
   * @param marginLongEnabled 是否允许保证金多头
   * @param shortSellingEnabled 是否允许建立新的借券空头
   * @param maximumMarginLeverageHalfUnits 最大杠杆半倍值
   * @param defaultTimeInForce 默认 DAY 或 GTC
   * @param stopTriggerDiscountBps 低于买价的止损触发距离
   * @param stopProtectionBps 触发后的最大保护距离
   */
  public TerminalTradingSettingsV1(
      long walletDepositCredits,
      long walletWithdrawalCredits,
      long primaryOrderQuantity,
      long secondaryOrderQuantity,
      boolean marginLongEnabled,
      boolean shortSellingEnabled,
      int maximumMarginLeverageHalfUnits,
      TimeInForce defaultTimeInForce,
      RateBps stopTriggerDiscountBps,
      RateBps stopProtectionBps) {
    requirePositiveBounded(walletDepositCredits, "walletDepositCredits", Money.MAX_WHOLE_CREDITS);
    requirePositiveBounded(
        walletWithdrawalCredits, "walletWithdrawalCredits", Money.MAX_WHOLE_CREDITS);
    requirePositiveBounded(primaryOrderQuantity, "primaryOrderQuantity", MAX_ORDER_QUANTITY);
    requirePositiveBounded(secondaryOrderQuantity, "secondaryOrderQuantity", MAX_ORDER_QUANTITY);
    MarginLeverageV1.ofHalfUnits(maximumMarginLeverageHalfUnits);
    this.walletDepositCredits = walletDepositCredits;
    this.walletWithdrawalCredits = walletWithdrawalCredits;
    this.primaryOrderQuantity = primaryOrderQuantity;
    this.secondaryOrderQuantity = secondaryOrderQuantity;
    this.marginLongEnabled = marginLongEnabled;
    this.shortSellingEnabled = shortSellingEnabled;
    this.maximumMarginLeverageHalfUnits = maximumMarginLeverageHalfUnits;
    this.defaultTimeInForce = Objects.requireNonNull(defaultTimeInForce, "defaultTimeInForce");
    this.stopTriggerDiscountBps =
        Objects.requireNonNull(stopTriggerDiscountBps, "stopTriggerDiscountBps");
    this.stopProtectionBps = Objects.requireNonNull(stopProtectionBps, "stopProtectionBps");
    if (stopTriggerDiscountBps.minorUnits() <= 0L
        || stopTriggerDiscountBps.minorUnits() >= RateBps.RATIO_DENOMINATOR) {
      throw new IllegalArgumentException(
          "stopTriggerDiscountBps must be greater than zero and less than 100 percent");
    }
    if (stopProtectionBps.minorUnits() < 0L
        || stopProtectionBps.minorUnits() > RateBps.RATIO_DENOMINATOR) {
      throw new IllegalArgumentException("stopProtectionBps must be between zero and 100 percent");
    }
    this.configurationHash =
        RuntimeSnapshotDigest.sha256(
            "SECTOR_BOURSE_TERMINAL_TRADING_SETTINGS_V1",
            Long.toString(walletDepositCredits),
            Long.toString(walletWithdrawalCredits),
            Long.toString(primaryOrderQuantity),
            Long.toString(secondaryOrderQuantity),
            Boolean.toString(marginLongEnabled),
            Boolean.toString(shortSellingEnabled),
            Integer.toString(maximumMarginLeverageHalfUnits),
            defaultTimeInForce.name(),
            Long.toString(stopTriggerDiscountBps.minorUnits()),
            Long.toString(stopProtectionBps.minorUnits()));
  }

  /**
   * 创建当前玩家默认值。
   *
   * @return 默认的不可变交易配置
   */
  public static TerminalTradingSettingsV1 defaults() {
    return new TerminalTradingSettingsV1(
        DEFAULT_WALLET_DEPOSIT_CREDITS,
        DEFAULT_WALLET_WITHDRAWAL_CREDITS,
        DEFAULT_PRIMARY_ORDER_QUANTITY,
        DEFAULT_SECONDARY_ORDER_QUANTITY,
        DEFAULT_MARGIN_LONG_ENABLED,
        DEFAULT_SHORT_SELLING_ENABLED,
        DEFAULT_MAXIMUM_MARGIN_LEVERAGE_HALF_UNITS,
        TimeInForce.GTC,
        DEFAULT_STOP_PERCENT_BPS,
        DEFAULT_STOP_PERCENT_BPS);
  }

  /**
   * 返回以整信用点表示的固定存款金额。
   *
   * @return 固定存款金额
   */
  public long walletDepositCredits() {
    return walletDepositCredits;
  }

  /**
   * 返回以整信用点表示的固定取款金额。
   *
   * @return 固定取款金额
   */
  public long walletWithdrawalCredits() {
    return walletWithdrawalCredits;
  }

  /**
   * 返回主数量快捷值。
   *
   * @return 主数量
   */
  public long primaryOrderQuantity() {
    return primaryOrderQuantity;
  }

  /**
   * 返回次数量快捷值。
   *
   * @return 次数量
   */
  public long secondaryOrderQuantity() {
    return secondaryOrderQuantity;
  }

  /**
   * 返回玩家是否允许使用保证金多头票据。
   *
   * @return 保证金多头票据是否启用
   */
  public boolean marginLongEnabled() {
    return marginLongEnabled;
  }

  /**
   * 返回玩家是否允许建立新的借券空头。
   *
   * <p>关闭该开关不得阻止已有空头回补、风险减仓或强制结算。
   *
   * @return 是否允许新开空
   */
  public boolean shortSellingEnabled() {
    return shortSellingEnabled;
  }

  /** 返回配置允许的最大保证金杠杆半倍值。 */
  public int maximumMarginLeverageHalfUnits() {
    return maximumMarginLeverageHalfUnits;
  }

  /**
   * 返回默认订单有效期。
   *
   * @return 默认有效期
   */
  public TimeInForce defaultTimeInForce() {
    return defaultTimeInForce;
  }

  /**
   * 返回低于买价的止损触发距离。
   *
   * @return 止损触发折扣
   */
  public RateBps stopTriggerDiscountBps() {
    return stopTriggerDiscountBps;
  }

  /**
   * 返回触发后的止损保护距离。
   *
   * @return 止损保护距离
   */
  public RateBps stopProtectionBps() {
    return stopProtectionBps;
  }

  /**
   * 返回稳定的带版本配置摘要。
   *
   * @return 小写 SHA-256 摘要
   */
  public String configurationHash() {
    return configurationHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof TerminalTradingSettingsV1)) {
      return false;
    }
    TerminalTradingSettingsV1 that = (TerminalTradingSettingsV1) other;
    return walletDepositCredits == that.walletDepositCredits
        && walletWithdrawalCredits == that.walletWithdrawalCredits
        && primaryOrderQuantity == that.primaryOrderQuantity
        && secondaryOrderQuantity == that.secondaryOrderQuantity
        && marginLongEnabled == that.marginLongEnabled
        && shortSellingEnabled == that.shortSellingEnabled
        && maximumMarginLeverageHalfUnits == that.maximumMarginLeverageHalfUnits
        && defaultTimeInForce == that.defaultTimeInForce
        && stopTriggerDiscountBps.equals(that.stopTriggerDiscountBps)
        && stopProtectionBps.equals(that.stopProtectionBps)
        && configurationHash.equals(that.configurationHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        walletDepositCredits,
        walletWithdrawalCredits,
        primaryOrderQuantity,
        secondaryOrderQuantity,
        marginLongEnabled,
        shortSellingEnabled,
        maximumMarginLeverageHalfUnits,
        defaultTimeInForce,
        stopTriggerDiscountBps,
        stopProtectionBps,
        configurationHash);
  }

  private static void requirePositiveBounded(long value, String label, long maximum) {
    if (value <= 0L || value > maximum) {
      throw new IllegalArgumentException(label + " must be in [1, " + maximum + "]");
    }
  }
}
