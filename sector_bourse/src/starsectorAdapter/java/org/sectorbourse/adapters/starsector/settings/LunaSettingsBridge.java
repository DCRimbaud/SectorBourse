/*
 * 职责：在外部设置 API 可选存在时，把玩家保存的字段覆盖到 SXB 的共享 JSON 配置副本，并提供会话独占缓存。
 * 输入/输出：基础 JSONObject 输出已合并外部设置值的只读快照；字段映射集中在本类。
 * 失败语义：外部设置 API 缺失、类加载失败、字段缺失或类型错误时保持 JSON 原值，不阻断游戏。
 * 边界：缓存由当前 Campaign 会话持有并在替换/F8/关闭时清理；无会话调用不保留进程级副本。
 * 线程/生命周期：缓存读写由实例锁串行化；关闭后的缓存拒绝后续读取且不释放后复用。
 * 最近修改：2027-01-02。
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
import org.sectorbourse.adapters.starsector.SectorBourseModPlugin;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.ui.TerminalLocalization;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;
import org.sectorbourse.ui.TerminalThemeModeV1;
import org.sectorbourse.ui.localization.UiLocalizationCatalog;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp157NormalizeMergedSettingsJsonRequestV1T;
import sxb.protocol.SxbOp157NormalizeMergedSettingsJsonResultV1T;

/** 将可选外部玩家设置叠加到共享 JSON 配置。 */
public final class LunaSettingsBridge {
  /** 当前 Mod ID。 */
  public static final String MOD_ID = "sector_bourse";

  private static final Logger LOG = Global.getLogger(LunaSettingsBridge.class);

  private static final List<FieldSpec> FIELDS =
      Collections.unmodifiableList(
          Arrays.asList(
              bool("display", "abbreviateLargeCreditAmounts", "sxb_abbreviateLargeAmounts"),
              text("display", "directionColorConvention", "sxb_directionColorConvention"),
              text("display", "themeMode", "sxb_themeMode"),
              text("display", "playerFactionColorPreset", "sxb_playerFactionColorPreset"),
              text("display", "initialWorkspace", "sxb_initialWorkspace"),
              bool("display", "showEconomyPreview", "sxb_showEconomyPreview"),
              bool("display", "showParticipantAttribution", "sxb_showParticipantAttribution"),
              bool("display", "showDiagnosticsWorkspace", "sxb_showDiagnosticsWorkspace"),
              bool("display", "reduceMotion", "sxb_reduceMotion"),
              bool("display", "uiLoggingEnabled", "sxb_uiLoggingEnabled"),
              bool("display", "uiLoggingDetailed", "sxb_uiLoggingDetailed"),
              bool("display", "developerMode", "sxb_developerMode"),
              bool("display", "marketDatasetRecordingEnabled", "sxb_marketDatasetRecordingEnabled"),
              integer("trading", "walletDepositCredits", "sxb_walletDepositCredits"),
              integer("trading", "walletWithdrawalCredits", "sxb_walletWithdrawalCredits"),
              integer("trading", "primaryOrderQuantity", "sxb_primaryOrderQuantity"),
              integer("trading", "secondaryOrderQuantity", "sxb_secondaryOrderQuantity"),
              bool("trading", "marginLongEnabled", "sxb_marginLongEnabled"),
              decimal("trading", "maximumLeverage", "sxb_maximumLeverage"),
              bool("trading", "shortSellingEnabled", "sxb_shortSellingEnabled"),
              text("trading", "defaultTimeInForce", "sxb_defaultTimeInForce"),
              decimal("trading", "stopLossPercent", "sxb_stopLossPercent"),
              decimal("trading", "stopProtectionPercent", "sxb_stopProtectionPercent")));

  private LunaSettingsBridge() {}

  /**
   * 读取游戏合并 JSON 并返回当前会话只读快照；无活动会话时直接读取且不缓存。
   *
   * <p>调用方只能使用 opt/get 读取，禁止 put/remove 或把对象暴露给会修改它的代码。缓存失效时替换引用，不修改旧快照。
   */
  @SuppressFBWarnings(
      value = "MS_EXPOSE_REP",
      justification =
          "Returned JSON is a session-owned read-only settings snapshot; callers only use opt/get.")
  public static JSONObject load(String path) throws IOException, JSONException {
    Objects.requireNonNull(path, "path");
    CacheV1 cache = SectorBourseModPlugin.currentCampaignSettingsCache();
    if (cache != null) {
      return cache.load(path);
    }
    return loadUncached(path);
  }

  /** 丢弃当前会话设置缓存；终端重新打开时调用，使外部设置修改可见。 */
  public static void invalidate() {
    CacheV1 cache = SectorBourseModPlugin.currentCampaignSettingsCache();
    if (cache != null) {
      cache.invalidate();
    }
  }

  private static JSONObject loadUncached(String path) throws IOException, JSONException {
    JSONObject base = Global.getSettings().getMergedJSONForMod(path, MOD_ID);
    JSONObject merged = overlay(base, directSource());
    return new JSONObject(merged.toString());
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
    UiLocalizationCatalog catalog = null;
    try {
      // 单选项显示文本会被 LunaLib 当作持久化值；扫描同一只读语言目录即可识别任意已加载语言保存的标签，不依赖当前界面语言。
      catalog = TerminalLocalization.loadCatalogResources();
    } catch (IOException | RuntimeException | LinkageError failure) {
      LOG.debug("[SXB][SETTINGS] localized choice catalog unavailable; using legacy labels.");
    }
    return new DirectValueSource(catalog);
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

  private static final class DirectValueSource implements ValueSource {
    private final UiLocalizationCatalog catalog;

    private DirectValueSource(UiLocalizationCatalog catalog) {
      this.catalog = catalog;
    }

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
            value =
                LunaSettingsChoiceLabelsV1.canonicalize(
                    catalog, lunaKey, LunaSettings.getString(MOD_ID, lunaKey));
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
    if ("sxb_directionColorConvention".equals(fieldId)) {
      if ("International".equals(value) || "international".equals(value) || "国际模式".equals(value)) {
        return "international";
      }
      if ("Chinese".equals(value) || "chinese".equals(value) || "中国模式".equals(value)) {
        return "chinese";
      }
      if ("Auto".equals(value) || "auto".equals(value) || "自动".equals(value)) {
        return "auto";
      }
    } else if ("sxb_themeMode".equals(fieldId)) {
      return TerminalThemeModeV1.fromValue(value).map(TerminalThemeModeV1::id).orElse(value);
    } else if ("sxb_initialWorkspace".equals(fieldId)) {
      return canonicalWorkspace(value);
    } else if ("sxb_playerFactionColorPreset".equals(fieldId)) {
      return PlayerFactionColorPresetV1.fromValue(value)
          .map(PlayerFactionColorPresetV1::id)
          .orElse(value);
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
    if ("Porthole".equals(value) || "porthole".equals(value) || "舷窗".equals(value)) {
      return "porthole";
    }
    if ("Diagnostics".equals(value) || "diagnostics".equals(value) || "诊断".equals(value)) {
      return "diagnostics";
    }
    return value;
  }

  /** 宿主合并设置 JSON 的 Rust ABI157 规范化端口。 */
  @FunctionalInterface
  public interface MergedSettingsNormalizerV1 {
    /** 解析并归一合并设置 JSON。 */
    SxbOp157NormalizeMergedSettingsJsonResultV1T normalize(String mergedSettingsJson);
  }

  /** 通过无状态 ABI157 严格解析合并设置 JSON 并返回 typed 设置树。 */
  public static SxbOp157NormalizeMergedSettingsJsonResultV1T normalizeMergedSettingsJson(
      String mergedSettingsJson) {
    Objects.requireNonNull(mergedSettingsJson, "mergedSettingsJson");
    SxbOp157NormalizeMergedSettingsJsonRequestV1T request =
        new SxbOp157NormalizeMergedSettingsJsonRequestV1T();
    request.setMergedSettingsJson(mergedSettingsJson);
    final ResponseEnvelopeV1T response;
    try {
      response =
          Objects.requireNonNull(
              LiveRuntimeTypedInvocationV1.invoke(
                  LiveOperation.NORMALIZE_MERGED_SETTINGS_JSON,
                  request,
                  LiveRuntimeOperationContextV1.Origin.LOAD,
                  "merged-settings-json"),
              "merged settings response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("merged settings native call failed", failure);
    }
    if (response.getStatus() == LiveStatus.INVALID_INPUT) {
      String diagnostic = response.getDiagnosticCode();
      if (diagnostic == null || diagnostic.trim().isEmpty()) {
        throw new IllegalStateException("merged settings failure payload is inconsistent");
      }
      throw new IllegalArgumentException(diagnostic);
    }
    if (response.getStatus() != LiveStatus.NORMALIZED || response.getDiagnosticCode() != null) {
      throw new IllegalStateException("merged settings success payload is inconsistent");
    }
    SxbOp157NormalizeMergedSettingsJsonResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp157(response);
    if (result.getSchemaVersion() != 1L
        || !"NORMALIZED".equals(result.getStatus())
        || result.getDiagnosticCode() != null
        || result.getSettings() == null) {
      throw new IllegalStateException("merged settings result payload is inconsistent");
    }
    return result;
  }

  private enum EmptySource implements ValueSource {
    INSTANCE;

    @Override
    public Optional<Object> read(String lunaKey, ValueType type) {
      return Optional.empty();
    }
  }

  /** 单个 Campaign 会话独占的合并设置缓存；关闭后清空内容并拒绝继续读取。 */
  public static final class CacheV1 implements AutoCloseable {
    private final Object lock = new Object();
    private String path;
    private JSONObject merged;
    private volatile boolean closed;

    @SuppressFBWarnings(
        value = "MS_EXPOSE_REP",
        justification =
            "Returned JSON is a session-owned read-only settings snapshot; callers only use opt/get.")
    public JSONObject load(String requestedPath) throws IOException, JSONException {
      Objects.requireNonNull(requestedPath, "path");
      synchronized (lock) {
        if (closed) {
          throw new IllegalStateException("campaign settings cache is closed");
        }
        if (merged != null && requestedPath.equals(path)) {
          return merged;
        }
        JSONObject loaded = loadUncached(requestedPath);
        path = requestedPath;
        merged = loaded;
        return merged;
      }
    }

    /** 清空当前会话读取过的设置副本，下一次读取重新合并宿主设置。 */
    public void invalidate() {
      synchronized (lock) {
        if (!closed) {
          path = null;
          merged = null;
        }
      }
    }

    public boolean isClosed() {
      return closed;
    }

    @Override
    public void close() {
      synchronized (lock) {
        closed = true;
        path = null;
        merged = null;
      }
    }
  }
}
