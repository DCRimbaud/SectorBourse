/*
 * 职责：读取合并模组设置并转发给无状态 Rust ABI129，映射市场运行时配置 DTO。
 * 边界：只读取宿主设置文本并构造 DTO，不决定多标的开关、通道上限、tick 节奏或固定同步策略。
 * 失败语义：设置读取失败时向 Rust 提交空对象并使用 Rust 默认策略；Rust 拒绝或协议畸形 fail-closed。
 */
package org.sectorbourse.adapters.starsector;

import com.fs.starfarer.api.Global;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge;
import org.sectorbourse.adapters.starsector.settings.StarsectorPlayerSettingsPolicyProjectionV1;
import org.sectorbourse.adapters.starsector.settings.StarsectorPlayerSettingsPolicyProjectionV1.MarketRuntimePolicyV1;
import org.sectorbourse.contracts.runtime.MarketRuntimeConfigurationV1;

/** 玩家可见市场运行时设置的 Starsector 宿主投影。 */
public final class StarsectorMarketRuntimeSettings {
  private static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";
  private static final Logger LOG = Global.getLogger(StarsectorMarketRuntimeSettings.class);

  private StarsectorMarketRuntimeSettings() {}

  /** 为指定主标的读取运行时配置。 */
  public static MarketRuntimeConfigurationV1 load(String primaryInstrumentId) {
    MarketRuntimePolicyV1 policy = resolvePolicy();
    return new MarketRuntimeConfigurationV1(
        primaryInstrumentId,
        policy.multiInstrumentEnabled(),
        policy.maximumInstrumentCount(),
        policy.synchronizedClockRequired(),
        policy.dynamicInstrumentRegistrationEnabled());
  }

  /** 读取与主标的无关的开局市场范围。 */
  static InstrumentScopeV1 loadInstrumentScope() {
    MarketRuntimePolicyV1 policy = resolvePolicy();
    return new InstrumentScopeV1(policy.multiInstrumentEnabled(), policy.maximumInstrumentCount());
  }

  /** 读取所有同步 lane 共用的每游戏日 tick 数。 */
  public static int loadTicksPerDay() {
    return resolvePolicy().ticksPerDay();
  }

  /** 读取战役时钟单帧最多追赶的 tick 数。 */
  public static int loadMaximumCatchUpTicksPerFrame() {
    return resolvePolicy().maximumCatchUpTicksPerFrame();
  }

  /** 读取股票每手股数。 */
  public static long loadBoardLotSize() {
    return resolvePolicy().boardLotSize();
  }

  private static MarketRuntimePolicyV1 resolvePolicy() {
    String merged = "{}";
    try {
      merged = LunaSettingsBridge.load(SETTINGS_PATH).toString();
    } catch (Exception | LinkageError failure) {
      LOG.warn(
          "[SXB][MARKET] Market runtime settings could not be read; using Rust defaults.", failure);
    }
    MarketRuntimePolicyV1 policy =
        StarsectorPlayerSettingsPolicyProjectionV1.INSTANCE.resolveMarketRuntime(merged);
    for (String warning : policy.warnings()) {
      LOG.warn("[SXB][MARKET] " + warning);
    }
    return policy;
  }

  /** 不含主标的身份的市场范围配置。 */
  static final class InstrumentScopeV1 {
    private final boolean multiInstrumentEnabled;
    private final long maximumInstrumentCount;

    private InstrumentScopeV1(boolean multiInstrumentEnabled, long maximumInstrumentCount) {
      this.multiInstrumentEnabled = multiInstrumentEnabled;
      this.maximumInstrumentCount = maximumInstrumentCount;
    }

    boolean multiInstrumentEnabled() {
      return multiInstrumentEnabled;
    }

    long maximumInstrumentCount() {
      return maximumInstrumentCount;
    }
  }
}
