/*
 * 职责：为可选外部设置集成提供编译期 API 面，不进入任何发布产物。
 * 边界：方法签名必须与目标外部设置 API 的公开注册接口保持一致。
 */
package lunalib.lunaSettings;

/** 外部设置 API 编译桩；运行时使用实际可选实现。 */
public final class LunaSettings {
  private LunaSettings() {}

  public static Boolean getBoolean(String modId, String fieldId) {
    return null;
  }

  public static Integer getInt(String modId, String fieldId) {
    return null;
  }

  public static Double getDouble(String modId, String fieldId) {
    return null;
  }

  public static String getString(String modId, String fieldId) {
    return null;
  }

  /** 与外部设置注册接口对应的静态注册入口。 */
  public static final class SettingsCreator {
    private SettingsCreator() {}

    public static void refresh(String modId) {}

    public static void addHeader(String modId, String fieldId, String title, String tab) {}

    public static void addText(String modId, String fieldId, String text, String tab) {}

    public static void addString(
        String modId,
        String fieldId,
        String fieldName,
        String tooltip,
        String defaultValue,
        String tab) {}

    public static void addInt(
        String modId,
        String fieldId,
        String fieldName,
        String tooltip,
        int defaultValue,
        int minimum,
        int maximum,
        String tab) {}

    public static void addDouble(
        String modId,
        String fieldId,
        String fieldName,
        String tooltip,
        double defaultValue,
        double minimum,
        double maximum,
        String tab) {}

    public static void addBoolean(
        String modId,
        String fieldId,
        String fieldName,
        String tooltip,
        boolean defaultValue,
        String tab) {}

    public static void addRadio(
        String modId,
        String fieldId,
        String fieldName,
        String tooltip,
        String defaultValue,
        String options,
        String tab) {}
  }
}
