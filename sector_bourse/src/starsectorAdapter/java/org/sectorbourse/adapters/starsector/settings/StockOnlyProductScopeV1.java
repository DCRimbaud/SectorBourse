/*
 * 职责：读取合并模组设置并转发给无状态 Rust ABI129，返回股票优先产品范围开关。
 * 边界：只负责宿主设置读取和投影调用，不决定默认值或字段回退策略。
 * 失败语义：设置读取或原生投影不可用时 fail-closed 返回 true，保持股票优先。
 * 生命周期：只在启动和 UI 构造时读取，不修改运行时状态或存档。
 */
package org.sectorbourse.adapters.starsector.settings;

/** 当前阶段的股票优先产品范围开关的宿主投影。 */
public final class StockOnlyProductScopeV1 {
  private static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";

  private StockOnlyProductScopeV1() {}

  /** 返回是否处于股票优先模式；设置或投影不可用时默认保持开启。 */
  public static boolean enabled() {
    String merged = "{}";
    try {
      merged = LunaSettingsBridge.load(SETTINGS_PATH).toString();
    } catch (Exception | LinkageError failure) {
      merged = "{}";
    }
    try {
      return StarsectorPlayerSettingsPolicyProjectionV1.INSTANCE.resolveStockOnlyProductScope(
          merged);
    } catch (RuntimeException | LinkageError failure) {
      return true;
    }
  }
}
