// 验证多市场运行时配置的默认值、哈希稳定性与失败关闭校验。
// 不变量：相同配置哈希相等，动态注册或禁用多标的任一差异都改变哈希；空主标的或通道数越界必须抛异常拒绝构造。
// 失败时检查默认值是否被改动以及构造器参数校验边界是否放宽。

package org.sectorbourse.contracts.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** 保护保留的多市场运行时配置契约。 */
class MarketRuntimeConfigurationV1Test {
  @Test
  void defaultsExposeSynchronizedBoundedNonDynamicConfiguration() {
    MarketRuntimeConfigurationV1 defaults = MarketRuntimeConfigurationV1.defaults("equity:a");

    assertEquals("equity:a", defaults.primaryInstrumentId());
    assertTrue(defaults.multiInstrumentEnabled());
    assertEquals(256, defaults.maximumInstrumentCount());
    assertTrue(defaults.synchronizedClockRequired());
    assertFalse(defaults.dynamicInstrumentRegistrationEnabled());
    assertEquals(defaults, MarketRuntimeConfigurationV1.defaults("equity:a"));
  }

  @Test
  void alternativesProduceStableDistinctHashes() {
    MarketRuntimeConfigurationV1 first =
        new MarketRuntimeConfigurationV1("equity:a", true, 4, true, false);
    MarketRuntimeConfigurationV1 same =
        new MarketRuntimeConfigurationV1("equity:a", true, 4, true, false);
    MarketRuntimeConfigurationV1 dynamic =
        new MarketRuntimeConfigurationV1("equity:a", true, 4, true, true);
    MarketRuntimeConfigurationV1 disabled =
        new MarketRuntimeConfigurationV1("equity:a", false, 4, true, false);

    assertEquals(first, same);
    assertEquals(first.configurationHash(), same.configurationHash());
    assertFalse(first.configurationHash().equals(dynamic.configurationHash()));
    assertFalse(first.configurationHash().equals(disabled.configurationHash()));
  }

  @Test
  void invalidPrimaryAndLaneLimitsFailClosed() {
    assertThrows(
        NullPointerException.class,
        () -> new MarketRuntimeConfigurationV1(null, true, 1, true, false));
    assertThrows(
        IllegalArgumentException.class,
        () -> new MarketRuntimeConfigurationV1("", true, 1, true, false));
    assertThrows(
        IllegalArgumentException.class,
        () -> new MarketRuntimeConfigurationV1("equity:a", true, 0, true, false));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new MarketRuntimeConfigurationV1(
                "equity:a",
                true,
                MarketRuntimeConfigurationV1.MAX_SUPPORTED_INSTRUMENTS + 1,
                true,
                false));
  }
}
