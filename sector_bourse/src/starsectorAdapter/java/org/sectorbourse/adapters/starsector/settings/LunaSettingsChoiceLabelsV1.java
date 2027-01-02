/*
 * 职责：集中维护 LunaLib 单选项的稳定值、本地化键与英文回退，并把任意已加载语言保存的显示标签还原为稳定值。
 * 数据流：注册设置时由 TerminalLocalization 提供当前语言标签；读取玩家配置时扫描同一只读目录的全部语言标签，不依赖当前界面语言。
 * 关键不变量：LunaLib 单选框只保存显示字符串，不能保存独立内部值；同一选项的所有语言标签必须唯一且不含逗号，未知旧值原样保留。
 * 边界：只处理五个玩家可读单选项，不读写账本、市场、存档或业务哈希；稳定值仍由原设置解析器继续校验。
 */
package org.sectorbourse.adapters.starsector.settings;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.sectorbourse.adapters.starsector.ui.TerminalLocalization;
import org.sectorbourse.ui.localization.UiLocalizationCatalog;
import org.sectorbourse.ui.localization.UiResolvedText;

/** LunaLib 玩家单选项的稳定值与多语言显示标签映射。 */
final class LunaSettingsChoiceLabelsV1 {
  /** 单个单选项的稳定值、本地化键与英文回退。 */
  private static final class ChoiceV1 {
    private final String value;
    private final String key;
    private final String englishFallback;

    private ChoiceV1(String value, String key, String englishFallback) {
      this.value = value;
      this.key = key;
      this.englishFallback = englishFallback;
    }
  }

  private static final Map<String, List<ChoiceV1>> FIELDS;

  static {
    Map<String, List<ChoiceV1>> fields = new LinkedHashMap<String, List<ChoiceV1>>();
    fields.put(
        "sxb_directionColorConvention",
        Collections.unmodifiableList(
            Arrays.asList(
                new ChoiceV1("chinese", "sxb.settings.option.direction.chinese", "Chinese"),
                new ChoiceV1(
                    "international",
                    "sxb.settings.option.direction.international",
                    "International"),
                new ChoiceV1("auto", "sxb.settings.option.direction.auto", "Auto"))));
    fields.put(
        "sxb_themeMode",
        Collections.unmodifiableList(
            Arrays.asList(
                new ChoiceV1("dark", "sxb.settings.option.theme.dark", "Dark"),
                new ChoiceV1("light", "sxb.settings.option.theme.light", "Light"))));
    fields.put(
        "sxb_initialWorkspace",
        Collections.unmodifiableList(
            Arrays.asList(
                new ChoiceV1("overview", "sxb.settings.option.workspace.overview", "Overview"),
                new ChoiceV1("markets", "sxb.settings.option.workspace.markets", "Markets"),
                new ChoiceV1(
                    "instrument", "sxb.settings.option.workspace.instrument", "Instrument"),
                new ChoiceV1("orders", "sxb.settings.option.workspace.orders", "Orders"),
                new ChoiceV1("account", "sxb.settings.option.workspace.account", "Account"),
                new ChoiceV1(
                    "company_research",
                    "sxb.settings.option.workspace.company_research",
                    "Company research"),
                new ChoiceV1("porthole", "sxb.settings.option.workspace.porthole", "Porthole"),
                new ChoiceV1(
                    "diagnostics", "sxb.settings.option.workspace.diagnostics", "Diagnostics"))));
    fields.put(
        "sxb_playerFactionColorPreset",
        Collections.unmodifiableList(
            Arrays.asList(
                new ChoiceV1("purple", "sxb.settings.option.color.purple", "Purple"),
                new ChoiceV1("blue", "sxb.settings.option.color.blue", "Blue"),
                new ChoiceV1("cyan", "sxb.settings.option.color.cyan", "Cyan"),
                new ChoiceV1("green", "sxb.settings.option.color.green", "Green"),
                new ChoiceV1("amber", "sxb.settings.option.color.amber", "Amber"),
                new ChoiceV1("red", "sxb.settings.option.color.red", "Red"))));
    fields.put(
        "sxb_defaultTimeInForce",
        Collections.unmodifiableList(
            Arrays.asList(
                new ChoiceV1("GTC", "sxb.settings.option.time_in_force.gtc", "Good-till-cancelled"),
                new ChoiceV1("DAY", "sxb.settings.option.time_in_force.day", "Day"))));
    FIELDS = Collections.unmodifiableMap(fields);
  }

  private LunaSettingsChoiceLabelsV1() {}

  /**
   * 读取当前界面语言下的单个选项标签。
   *
   * <p>目录缺失时保持原有英文安全回退；第三种语言缺少该键时由目录按 canonical 英文回退，而不是误用中文。
   */
  static String label(TerminalLocalization localization, String fieldId, String canonicalValue) {
    ChoiceV1 choice = findChoice(fieldId, canonicalValue);
    return localization.text(choice.key, choice.englishFallback);
  }

  /** 按原界面顺序拼接 LunaLib 所需的逗号分隔选项串。 */
  static String options(TerminalLocalization localization, String fieldId) {
    StringBuilder result = new StringBuilder();
    for (ChoiceV1 choice : choices(fieldId)) {
      if (result.length() > 0) {
        result.append(',');
      }
      result.append(localization.text(choice.key, choice.englishFallback));
    }
    return result.toString();
  }

  /** 返回字段使用的全部本地化键，供静态语言完整性门禁枚举。 */
  static List<String> optionKeys(String fieldId) {
    List<String> keys = new ArrayList<String>();
    for (ChoiceV1 choice : choices(fieldId)) {
      keys.add(choice.key);
    }
    return Collections.unmodifiableList(keys);
  }

  /** 返回全部单选项字段，按稳定顺序供门禁遍历。 */
  static List<String> fieldIds() {
    return Collections.unmodifiableList(new ArrayList<String>(FIELDS.keySet()));
  }

  /**
   * 把任意已加载语言的显示标签还原为稳定值。
   *
   * <p>先复用旧版仅英文/中文的映射，确保旧档和旧 LunaLib 配置不回归；再遍历目录声明的全部语言，覆盖切换语言前保存的第三语言标签。
   * 未识别的未来值原样交给具体设置解析器处理，绝不在适配层猜测。
   */
  static String canonicalize(UiLocalizationCatalog catalog, String fieldId, String value) {
    if (value == null) {
      return null;
    }
    String legacy = LunaSettingsBridge.canonicalTextValue(fieldId, value);
    List<ChoiceV1> options = FIELDS.get(fieldId);
    if (options == null || catalog == null) {
      return legacy;
    }
    String trimmed = value.trim();
    for (ChoiceV1 choice : options) {
      if (choice.value.equalsIgnoreCase(trimmed)
          || choice.value.equalsIgnoreCase(legacy == null ? "" : legacy.trim())) {
        return choice.value;
      }
    }
    for (String locale : catalog.supportedLocales()) {
      for (ChoiceV1 choice : options) {
        if (!catalog.contains(locale, choice.key)) {
          continue;
        }
        String label;
        try {
          UiResolvedText resolved = catalog.resolve(locale, choice.key);
          label = resolved.text();
        } catch (RuntimeException exception) {
          continue;
        }
        if (label != null && label.trim().equals(trimmed)) {
          return choice.value;
        }
      }
    }
    return legacy;
  }

  private static ChoiceV1 findChoice(String fieldId, String canonicalValue) {
    for (ChoiceV1 choice : choices(fieldId)) {
      if (choice.value.equals(canonicalValue)) {
        return choice;
      }
    }
    throw new IllegalArgumentException(
        "unknown Luna settings choice " + fieldId + "=" + canonicalValue);
  }

  private static List<ChoiceV1> choices(String fieldId) {
    List<ChoiceV1> choices = FIELDS.get(fieldId);
    if (choices == null) {
      throw new IllegalArgumentException("unknown Luna settings choice field: " + fieldId);
    }
    return choices;
  }
}
