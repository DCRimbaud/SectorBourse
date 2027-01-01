// 锁定面向玩家的终端交易默认值：出入金上限、主次下单数量、保证金/做空开关、默认有效期与止损触发/保护比例。
// 验证失败关闭语义：零值、超上限金额、超限数量与非法止损基点必须拒绝构造。
// 默认值变更即玩家体验变更，需显式评审后同步更新本测试。

package org.sectorbourse.contracts.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.TimeInForce;

/** 保护面向玩家的终端交易默认值契约。 */
class TerminalTradingSettingsV1Test {
  @Test
  void defaultsMatchTheCurrentPlayerExperience() {
    TerminalTradingSettingsV1 defaults = TerminalTradingSettingsV1.defaults();

    assertEquals(1_000L, defaults.walletDepositCredits());
    assertEquals(1_000L, defaults.walletWithdrawalCredits());
    assertEquals(100L, defaults.primaryOrderQuantity());
    assertEquals(1_000L, defaults.secondaryOrderQuantity());
    assertTrue(defaults.marginLongEnabled());
    assertTrue(defaults.shortSellingEnabled());
    assertEquals(10, defaults.maximumMarginLeverageHalfUnits());
    assertEquals(TimeInForce.GTC, defaults.defaultTimeInForce());
    assertEquals(5_000_000L, defaults.stopTriggerDiscountBps().minorUnits());
    assertEquals(5_000_000L, defaults.stopProtectionBps().minorUnits());
    assertEquals(Quantity.MAX_UNITS, TerminalTradingSettingsV1.MAX_ORDER_QUANTITY);
    assertEquals(defaults, TerminalTradingSettingsV1.defaults());
  }

  @Test
  void marginLongSwitchChangesConfigurationHashAndEquality() {
    TerminalTradingSettingsV1 defaults = TerminalTradingSettingsV1.defaults();
    TerminalTradingSettingsV1 disabled =
        new TerminalTradingSettingsV1(
            defaults.walletDepositCredits(),
            defaults.walletWithdrawalCredits(),
            defaults.primaryOrderQuantity(),
            defaults.secondaryOrderQuantity(),
            false,
            defaults.defaultTimeInForce(),
            defaults.stopTriggerDiscountBps(),
            defaults.stopProtectionBps());

    assertFalse(disabled.marginLongEnabled());
    assertNotEquals(defaults, disabled);
    assertNotEquals(defaults.configurationHash(), disabled.configurationHash());
  }

  @Test
  void shortSellingSwitchChangesConfigurationHashWithoutAffectingMarginLong() {
    TerminalTradingSettingsV1 defaults = TerminalTradingSettingsV1.defaults();
    TerminalTradingSettingsV1 disabled =
        new TerminalTradingSettingsV1(
            defaults.walletDepositCredits(),
            defaults.walletWithdrawalCredits(),
            defaults.primaryOrderQuantity(),
            defaults.secondaryOrderQuantity(),
            true,
            false,
            defaults.defaultTimeInForce(),
            defaults.stopTriggerDiscountBps(),
            defaults.stopProtectionBps());

    assertTrue(disabled.marginLongEnabled());
    assertFalse(disabled.shortSellingEnabled());
    assertNotEquals(defaults, disabled);
    assertNotEquals(defaults.configurationHash(), disabled.configurationHash());
  }

  @Test
  void maximumLeverageDefaultsToFiveTimesAndAllowsTenTimes() {
    TerminalTradingSettingsV1 defaults = TerminalTradingSettingsV1.defaults();
    TerminalTradingSettingsV1 tenTimes =
        new TerminalTradingSettingsV1(
            defaults.walletDepositCredits(),
            defaults.walletWithdrawalCredits(),
            defaults.primaryOrderQuantity(),
            defaults.secondaryOrderQuantity(),
            true,
            true,
            20,
            defaults.defaultTimeInForce(),
            defaults.stopTriggerDiscountBps(),
            defaults.stopProtectionBps());
    assertEquals(10, defaults.maximumMarginLeverageHalfUnits());
    assertEquals(20, tenTimes.maximumMarginLeverageHalfUnits());
    assertNotEquals(defaults, tenTimes);
    assertNotEquals(defaults.configurationHash(), tenTimes.configurationHash());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TerminalTradingSettingsV1(
                defaults.walletDepositCredits(),
                defaults.walletWithdrawalCredits(),
                defaults.primaryOrderQuantity(),
                defaults.secondaryOrderQuantity(),
                true,
                true,
                21,
                defaults.defaultTimeInForce(),
                defaults.stopTriggerDiscountBps(),
                defaults.stopProtectionBps()));
  }

  @Test
  void zeroAndOversizedValuesFailClosed() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TerminalTradingSettingsV1(
                0L,
                1_000L,
                1L,
                10L,
                TimeInForce.GTC,
                TerminalTradingSettingsV1.DEFAULT_STOP_PERCENT_BPS,
                TerminalTradingSettingsV1.DEFAULT_STOP_PERCENT_BPS));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TerminalTradingSettingsV1(
                1_000L,
                1_000L,
                TerminalTradingSettingsV1.MAX_ORDER_QUANTITY + 1L,
                10L,
                TimeInForce.GTC,
                TerminalTradingSettingsV1.DEFAULT_STOP_PERCENT_BPS,
                TerminalTradingSettingsV1.DEFAULT_STOP_PERCENT_BPS));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TerminalTradingSettingsV1(
                Money.MAX_WHOLE_CREDITS + 1L,
                1_000L,
                1L,
                10L,
                TimeInForce.GTC,
                TerminalTradingSettingsV1.DEFAULT_STOP_PERCENT_BPS,
                TerminalTradingSettingsV1.DEFAULT_STOP_PERCENT_BPS));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TerminalTradingSettingsV1(
                1_000L,
                Money.MAX_WHOLE_CREDITS + 1L,
                1L,
                10L,
                TimeInForce.GTC,
                TerminalTradingSettingsV1.DEFAULT_STOP_PERCENT_BPS,
                TerminalTradingSettingsV1.DEFAULT_STOP_PERCENT_BPS));
  }

  @Test
  void stopPercentRangesRejectInvalidBps() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TerminalTradingSettingsV1(
                1_000L,
                1_000L,
                1L,
                10L,
                TimeInForce.GTC,
                RateBps.ofMinorUnits(0L),
                TerminalTradingSettingsV1.DEFAULT_STOP_PERCENT_BPS));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TerminalTradingSettingsV1(
                1_000L,
                1_000L,
                1L,
                10L,
                TimeInForce.GTC,
                RateBps.ofMinorUnits(RateBps.RATIO_DENOMINATOR),
                TerminalTradingSettingsV1.DEFAULT_STOP_PERCENT_BPS));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TerminalTradingSettingsV1(
                1_000L,
                1_000L,
                1L,
                10L,
                TimeInForce.GTC,
                TerminalTradingSettingsV1.DEFAULT_STOP_PERCENT_BPS,
                RateBps.ofMinorUnits(RateBps.RATIO_DENOMINATOR + 1L)));
  }
}
