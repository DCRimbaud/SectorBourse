/*
 * 职责：读取 products.stockOnlyMode，控制非股票产品链路是否启用。
 * 边界：默认 true；设置缺失或读取失败时仍保持股票优先，不回退到商品、基金或指数服务。
 * 生命周期：只在启动和 UI 构造时读取，不修改运行时状态或存档。
 */
package org.sectorbourse.adapters.starsector.settings;

import java.io.IOException;
import org.json.JSONException;
import org.json.JSONObject;

/** 当前阶段的股票优先产品范围开关。 */
public final class StockOnlyProductScopeV1 {
  /** 共享设置路径。 */
  public static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";

  /** 产品范围段。 */
  public static final String SECTION = "products";

  /** 是否只启用股票产品链路。 */
  public static final String KEY = "stockOnlyMode";

  private StockOnlyProductScopeV1() {}

  /** 返回是否处于股票优先模式；读取失败时默认保持开启。 */
  public static boolean enabled() {
    try {
      JSONObject merged = LunaSettingsBridge.load(SETTINGS_PATH);
      JSONObject products = merged.optJSONObject(SECTION);
      return products == null || products.optBoolean(KEY, true);
    } catch (IOException | JSONException | RuntimeException | LinkageError failure) {
      return true;
    }
  }
}
