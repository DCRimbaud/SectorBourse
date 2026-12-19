/*
 * 职责：在外部设置 API 可选存在时，把玩家保存的字段覆盖到 SXB 的共享 JSON 配置副本。
 * 输入/输出：基础 JSONObject 输出已合并外部设置值的进程级只读快照；字段映射集中在本类。
 * 失败语义：外部设置 API 缺失、类加载失败、字段缺失或类型错误时保持 JSON 原值，不阻断游戏。
 * 边界：只处理玩家呈现和已实现策略字段；测试模式、SAVE schema、账本和运行时状态不进入配置桥。
 * 最近修改：2026-12-11。
 */
package org.sectorbourse.adapters.starsector.settings;

import com.fs.starfarer.api.Global;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import lunalib.lunaSettings.LunaSettings;
import org.apache.log4j.Logger;
import org.json.JSONException;
import org.json.JSONObject;

/** 将可选外部玩家设置叠加到共享 JSON 配置。 */
public final class LunaSettingsBridge {
  /** 当前 Mod ID。 */
  public static final String MOD_ID = "sector_bourse";

  private static final Logger LOG = Global.getLogger(LunaSettingsBridge.class);
  private static final Object CACHE_LOCK = new Object();

  /**
   * 合并后的设置只缓存一份。市场时钟、公司和钱包代码都会频繁读取同一份配置；如果每次调用都走 getMergedJSONForMod，游戏会在运行期间反复解析磁盘 JSON，直接拖慢主线程。
   */
  private static volatile String cachedPath;

  /** 与 cachedPath 对应的只读合并结果；调用方不得修改返回对象。 */
  private static volatile JSONObject cachedMerged;

  private static final List<FieldSpec> FIELDS =
      Collections.unmodifiableList(
          Arrays.asList(
              bool("display", "abbreviateLargeCreditAmounts", "sxb_abbreviateLargeAmounts"),
              text("display", "directionColorConvention", "sxb_directionColorConvention"),
              text("display", "language", "sxb_language"),
              text("display", "initialWorkspace", "sxb_initialWorkspace"),
              bool("display", "showEconomyPreview", "sxb_showEconomyPreview"),
              bool("display", "showParticipantAttribution", "sxb_showParticipantAttribution"),
              bool("display", "reduceMotion", "sxb_reduceMotion"),
              bool("display", "developerMode", "sxb_developerMode"),
              integer("display", "visibleMarketLimit", "sxb_visibleMarketLimit"),
              text("companyNames", "playerCivil", "sxb_companyNamePlayerCivil"),
              text("companyNames", "playerResources", "sxb_companyNamePlayerResources"),
              text("companyNames", "playerIndustry", "sxb_companyNamePlayerIndustry"),
              text("companyNames", "playerMedicalResearch", "sxb_companyNamePlayerMedicalResearch"),
              text("companyNames", "playerFrontier", "sxb_companyNamePlayerFrontier"),
              text("company", "displayNameOverridesZh", "sxb_companyDisplayNameOverridesZh"),
              text("company", "displayNameOverridesEn", "sxb_companyDisplayNameOverridesEn"),
              integer("trading", "walletDepositCredits", "sxb_walletDepositCredits"),
              integer("trading", "walletWithdrawalCredits", "sxb_walletWithdrawalCredits"),
              integer("trading", "primaryOrderQuantity", "sxb_primaryOrderQuantity"),
              integer("trading", "secondaryOrderQuantity", "sxb_secondaryOrderQuantity"),
              bool("trading", "marginLongEnabled", "sxb_marginLongEnabled"),
              decimal("trading", "maximumLeverage", "sxb_maximumLeverage"),
              bool("trading", "shortSellingEnabled", "sxb_shortSellingEnabled"),
              text("trading", "defaultTimeInForce", "sxb_defaultTimeInForce"),
              decimal("trading", "stopLossPercent", "sxb_stopLossPercent"),
              decimal("trading", "stopProtectionPercent", "sxb_stopProtectionPercent"),
              integer("market", "maximumCatchUpTicksPerFrame", "sxb_maximumCatchUpTicksPerFrame")));

  private LunaSettingsBridge() {}

  /**
   * 读取游戏合并 JSON 并返回进程级只读快照。
   *
   * <p>调用方只能使用 opt/get 读取，禁止 put/remove 或把对象暴露给会修改它的代码。缓存失效时替换引用，不修改旧快照。
   */
  @SuppressFBWarnings(
      value = "MS_EXPOSE_REP",
      justification =
          "Returned JSON is a process-wide read-only settings snapshot; callers only use opt/get.")
  public static JSONObject load(String path) throws IOException, JSONException {
    Objects.requireNonNull(path, "path");
    JSONObject cached = cachedMerged;
    if (cached != null && path.equals(cachedPath)) {
      return cached;
    }
    synchronized (CACHE_LOCK) {
      cached = cachedMerged;
      if (cached != null && path.equals(cachedPath)) {
        return cached;
      }
      JSONObject base = Global.getSettings().getMergedJSONForMod(path, MOD_ID);
      JSONObject merged = overlay(base, directSource());
      cachedPath = path;
      cachedMerged = new JSONObject(merged.toString());
      return cachedMerged;
    }
  }

  /** 丢弃进程内设置缓存。终端重新打开和 Mod 重新装配时调用，使外部设置修改可见；运行中的市场状态不会因为这里刷新而自动热重载，仍需遵守各模块原有生命周期。 */
  public static void invalidate() {
    synchronized (CACHE_LOCK) {
      cachedPath = null;
      cachedMerged = null;
    }
  }

  /** 测试和边界适配使用的纯覆盖函数，不访问游戏或外部设置 API。 */
  static JSONObject overlay(JSONObject base, ValueSource source) throws JSONException {
    Objects.requireNonNull(base, "base");
    Objects.requireNonNull(source, "source");
    JSONObject result = new JSONObject(base.toString());
    for (FieldSpec field : FIELDS) {
      Optional<Object> value = source.read(field.lunaKey, field.type);
      if (!value.isPresent()) {
        continue;
      }
      JSONObject section = section(result, field.section);
      section.put(field.jsonKey, value.get());
    }
    return result;
  }

  private static JSONObject section(JSONObject result, String sectionName) throws JSONException {
    JSONObject section = result.optJSONObject(sectionName);
    if (section == null) {
      section = new JSONObject();
      result.put(sectionName, section);
    }
    return section;
  }

  private static ValueSource directSource() {
    if (!isLunaEnabled()) {
      return EmptySource.INSTANCE;
    }
    return DirectValueSource.INSTANCE;
  }

  private static boolean isLunaEnabled() {
    try {
      return Global.getSettings() != null
          && Global.getSettings().getModManager() != null
          && Global.getSettings().getModManager().isModEnabled("lunalib");
    } catch (RuntimeException | LinkageError failure) {
      return false;
    }
  }

  private static FieldSpec bool(String section, String jsonKey, String lunaKey) {
    return new FieldSpec(section, jsonKey, lunaKey, ValueType.BOOLEAN);
  }

  private static FieldSpec integer(String section, String jsonKey, String lunaKey) {
    return new FieldSpec(section, jsonKey, lunaKey, ValueType.INTEGER);
  }

  private static FieldSpec decimal(String section, String jsonKey, String lunaKey) {
    return new FieldSpec(section, jsonKey, lunaKey, ValueType.DECIMAL);
  }

  private static FieldSpec text(String section, String jsonKey, String lunaKey) {
    return new FieldSpec(section, jsonKey, lunaKey, ValueType.TEXT);
  }

  /** 单一字段值的可选来源。 */
  interface ValueSource {
    /** 返回指定类型字段；缺失或类型错误必须返回空。 */
    Optional<Object> read(String lunaKey, ValueType type);
  }

  /** 支持的 Luna 字段类型。 */
  enum ValueType {
    BOOLEAN,
    INTEGER,
    DECIMAL,
    TEXT
  }

  private static final class FieldSpec {
    private final String section;
    private final String jsonKey;
    private final String lunaKey;
    private final ValueType type;

    private FieldSpec(String section, String jsonKey, String lunaKey, ValueType type) {
      this.section = section;
      this.jsonKey = jsonKey;
      this.lunaKey = lunaKey;
      this.type = type;
    }
  }

  private enum DirectValueSource implements ValueSource {
    INSTANCE;

    @Override
    public Optional<Object> read(String lunaKey, ValueType type) {
      try {
        Object value;
        switch (type) {
          case BOOLEAN:
            value = LunaSettings.getBoolean(MOD_ID, lunaKey);
            break;
          case INTEGER:
            value = LunaSettings.getInt(MOD_ID, lunaKey);
            break;
          case DECIMAL:
            value = LunaSettings.getDouble(MOD_ID, lunaKey);
            break;
          case TEXT:
            value = canonicalTextValue(lunaKey, LunaSettings.getString(MOD_ID, lunaKey));
            break;
          default:
            return Optional.empty();
        }
        return Optional.ofNullable(value);
      } catch (RuntimeException | LinkageError failure) {
        LOG.debug("[SXB][SETTINGS] Luna field unavailable: " + lunaKey);
        return Optional.empty();
      }
    }
  }

  /**
   * 把 LunaLib 的玩家可读 radio 标签映射回稳定内部值。
   *
   * <p>LunaLib radio 只保存显示字符串，不支持独立的标签/值对。这里同时接受旧内部值和当前中英文标签， 未知值原样返回，由各领域设置校验器继续执行 fail-closed
   * 或默认回退。
   */
  static String canonicalTextValue(String fieldId, String value) {
    if (value == null) {
      return null;
    }
    if ("sxb_language".equals(fieldId)) {
      if ("English".equals(value)) {
        return "en-US";
      }
      if ("简体中文".equals(value)) {
        return "zh-Hans";
      }
      if ("Auto".equals(value) || "自动".equals(value)) {
        return "auto";
      }
    } else if ("sxb_directionColorConvention".equals(fieldId)) {
      if ("International".equals(value) || "international".equals(value) || "国际模式".equals(value)) {
        return "international";
      }
      if ("Chinese".equals(value) || "chinese".equals(value) || "中国模式".equals(value)) {
        return "chinese";
      }
      if ("Auto".equals(value) || "auto".equals(value) || "自动".equals(value)) {
        return "auto";
      }
    } else if ("sxb_initialWorkspace".equals(fieldId)) {
      return canonicalWorkspace(value);
    } else if ("sxb_defaultTimeInForce".equals(fieldId)) {
      if ("Day".equals(value) || "DAY".equals(value) || "当日有效".equals(value)) {
        return "DAY";
      }
      if ("Good-till-cancelled".equals(value) || "GTC".equals(value) || "撤单前有效".equals(value)) {
        return "GTC";
      }
    }
    return value;
  }

  private static String canonicalWorkspace(String value) {
    if ("Overview".equals(value) || "overview".equals(value) || "总览".equals(value)) {
      return "overview";
    }
    if ("Markets".equals(value) || "markets".equals(value) || "市场".equals(value)) {
      return "markets";
    }
    if ("Instrument".equals(value) || "instrument".equals(value) || "行情".equals(value)) {
      return "instrument";
    }
    if ("Orders".equals(value) || "orders".equals(value) || "订单".equals(value)) {
      return "orders";
    }
    if ("Account".equals(value) || "account".equals(value) || "账户".equals(value)) {
      return "account";
    }
    if ("Company research".equals(value)
        || "company_research".equals(value)
        || "公司研究".equals(value)) {
      return "company_research";
    }
    if ("Diagnostics".equals(value) || "diagnostics".equals(value) || "诊断".equals(value)) {
      return "diagnostics";
    }
    return value;
  }

  private enum EmptySource implements ValueSource {
    INSTANCE;

    @Override
    public Optional<Object> read(String lunaKey, ValueType type) {
      return Optional.empty();
    }
  }
}
