/*
 * 职责：读取玩家可见的产品指数功能开关、最少成分数和行业/势力指数软预算。
 * 边界：非法字段逐项回退安全默认值；策略只影响下一次指数定义生成，不改历史产品、账本或存档。
 */
package org.sectorbourse.adapters.starsector;

import com.fs.starfarer.api.Global;
import org.apache.log4j.Logger;
import org.json.JSONObject;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge;
import org.sectorbourse.modules.index.ProductIndexDefinitionPolicyV1;

/** 从共享模组设置读取产品指数生成策略。 */
public final class StarsectorProductIndexSettings {
  /** 各模组数据根下合并读取的设置路径。 */
  public static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";

  /** 玩家可见指数设置段。 */
  public static final String INDEX_SECTION = "index";

  /** 是否生成综合指数。 */
  public static final String COMPOSITE_ENABLED_KEY = "compositeEnabled";

  /** 是否生成行业指数。 */
  public static final String INDUSTRY_ENABLED_KEY = "industryEnabled";

  /** 是否生成势力只读指数。 */
  public static final String FACTION_READ_ONLY_ENABLED_KEY = "factionReadOnlyEnabled";

  /** 行业和势力指数最少成分数。 */
  public static final String MINIMUM_GROUP_COMPONENTS_KEY = "minimumGroupComponents";

  /** 行业指数数量软预算。 */
  public static final String MAXIMUM_INDUSTRY_INDICES_KEY = "maximumIndustryIndices";

  /** 势力只读指数数量软预算。 */
  public static final String MAXIMUM_FACTION_INDICES_KEY = "maximumFactionIndices";

  private static final int MINIMUM_COMPONENTS = 1;
  private static final int MAXIMUM_COMPONENTS = 32;
  private static final int MINIMUM_INDICES = 1;
  private static final int MAXIMUM_INDICES = 32;
  private static final Logger LOG = Global.getLogger(StarsectorProductIndexSettings.class);

  private StarsectorProductIndexSettings() {}

  /**
   * 读取产品指数生成策略；非法字段逐项回退默认值。
   *
   * @return 不可变指数生成策略
   */
  public static ProductIndexDefinitionPolicyV1 loadPolicy() {
    ProductIndexDefinitionPolicyV1 defaults = ProductIndexDefinitionPolicyV1.DEFAULT;
    try {
      JSONObject merged = LunaSettingsBridge.load(SETTINGS_PATH);
      JSONObject index = merged.optJSONObject(INDEX_SECTION);
      JSONObject source = index == null ? merged : index;
      boolean compositeEnabled =
          source.optBoolean(COMPOSITE_ENABLED_KEY, defaults.compositeEnabled());
      boolean industryEnabled = source.optBoolean(INDUSTRY_ENABLED_KEY, defaults.industryEnabled());
      boolean factionReadOnlyEnabled =
          source.optBoolean(FACTION_READ_ONLY_ENABLED_KEY, defaults.factionReadOnlyEnabled());
      int minimumGroupComponents =
          boundedInt(
              source,
              MINIMUM_GROUP_COMPONENTS_KEY,
              defaults.minimumGroupComponents(),
              MINIMUM_COMPONENTS,
              MAXIMUM_COMPONENTS);
      int maximumIndustryIndices =
          boundedInt(
              source,
              MAXIMUM_INDUSTRY_INDICES_KEY,
              defaults.maximumIndustryIndices(),
              MINIMUM_INDICES,
              MAXIMUM_INDICES);
      int maximumFactionIndices =
          boundedInt(
              source,
              MAXIMUM_FACTION_INDICES_KEY,
              defaults.maximumFactionIndices(),
              MINIMUM_INDICES,
              MAXIMUM_INDICES);
      return new ProductIndexDefinitionPolicyV1(
          compositeEnabled,
          industryEnabled,
          factionReadOnlyEnabled,
          minimumGroupComponents,
          maximumIndustryIndices,
          maximumFactionIndices);
    } catch (Exception | LinkageError failure) {
      LOG.warn("[SXB][INDEX] Product index settings could not be read.", failure);
      return defaults;
    }
  }

  private static int boundedInt(
      JSONObject source, String key, int defaultValue, int minimum, int maximum) {
    int value = source.optInt(key, defaultValue);
    if (value >= minimum && value <= maximum) {
      return value;
    }
    LOG.warn(
        "[SXB][INDEX] "
            + key
            + " is outside ["
            + minimum
            + ", "
            + maximum
            + "]; using "
            + defaultValue
            + ".");
    return defaultValue;
  }
}
