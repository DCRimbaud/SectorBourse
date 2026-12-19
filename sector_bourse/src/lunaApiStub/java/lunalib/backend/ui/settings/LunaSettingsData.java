/*
 * 职责：为 LunaLib 设置条目提供编译期 API 形状，不进入发布产物。
 * 边界：仅声明 Sector Bourse 隔离器使用到的公开访问器；运行时由真实 LunaLib 类替换。
 */
package lunalib.backend.ui.settings;

/** LunaLib 设置条目的编译期 stub。 */
public final class LunaSettingsData {
  private final String modID;
  private final String fieldID;

  /**
   * 构造与 LunaLib 2.0.5 一致的条目形状。
   *
   * @param modID 模组标识
   * @param fieldID 字段标识
   * @param fieldName 字段显示名
   * @param fieldType 字段类型
   * @param fieldDescription 字段说明
   * @param defaultValue 默认值
   * @param secondaryValue 附加参数
   * @param minValue 最小值
   * @param maxValue 最大值
   * @param tab 页签
   */
  public LunaSettingsData(
      String modID,
      String fieldID,
      String fieldName,
      String fieldType,
      String fieldDescription,
      Object defaultValue,
      Object secondaryValue,
      double minValue,
      double maxValue,
      String tab) {
    this.modID = modID;
    this.fieldID = fieldID;
  }

  public String getModID() {
    return modID;
  }

  public String getFieldID() {
    return fieldID;
  }
}
