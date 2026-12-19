/*
 * 职责：为 LunaLib 设置加载器提供编译期 API 形状，不进入发布产物。
 * 边界：仅声明启动加载与设置表访问器；运行时由真实 LunaLib 类替换。
 */
package lunalib.backend.ui.settings;

import java.util.List;

/** LunaLib 设置加载器的编译期 stub。 */
public final class LunaSettingsLoader {
  public static final LunaSettingsLoader INSTANCE = new LunaSettingsLoader();

  private LunaSettingsLoader() {}

  public boolean getHasLoaded() {
    return false;
  }

  public void load() {}

  public static List<LunaSettingsData> getSettingsData() {
    return null;
  }
}
