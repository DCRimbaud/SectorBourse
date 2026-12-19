/*
 * 职责：使用游戏设置和 Mod 资源加载终端 UI 文本，并缓存不可变目录。
 * 输入/输出：配置/游戏 locale 输出 TerminalLocalization；稳定 key 输出显示文本或安全英文回退。
 * 失败语义：目录加载失败不阻断终端，逐次返回 fallback，并记录明确告警。
 * 边界：本地化只影响呈现，不进入账本、订单、风险、root 或业务哈希。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.Global;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.apache.log4j.Logger;
import org.json.JSONObject;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge;
import org.sectorbourse.ui.localization.UiLocale;
import org.sectorbourse.ui.localization.UiLocalizationCatalog;
import org.sectorbourse.ui.localization.UiLocalizationLoader;
import org.sectorbourse.ui.localization.UiResolvedText;

/** 加载 Sector Bourse UI 文本并应用游戏区域覆盖。 */
public final class TerminalLocalization {
  public static final String KEY_TITLE = "sxb.ui.terminal.title";
  public static final String KEY_BANNER = "sxb.ui.readonly.banner";
  public static final String KEY_OPEN = "sxb.ui.readonly.open";
  public static final String KEY_REFRESH = "sxb.ui.readonly.refresh";
  public static final String KEY_CLOSE = "sxb.ui.readonly.close";
  public static final String KEY_UNAVAILABLE = "sxb.ui.readonly.unavailable";
  public static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";
  public static final String DISPLAY_SECTION = "display";
  public static final String LANGUAGE_KEY = "language";
  public static final String AUTO_LANGUAGE = "auto";
  public static final String LOCALIZATION_VERSION_PATH = "localization_version.json";

  /** 本地化加载和 key 解析失败的结构化日志入口。 */
  private static final Logger LOG = Global.getLogger(TerminalLocalization.class);

  /** 当前游戏进程内 tooltip 和终端对话框共享的不可变目录缓存。 */
  private static volatile UiLocalizationCatalog cachedCatalog;

  /** 不可变目录；加载失败时为 {@code null}，调用方必须使用英文回退文本。 */
  private final UiLocalizationCatalog catalog;

  /** 打开终端时捕获并规范化的游戏区域覆盖。 */
  private final String requestedLocale;

  private TerminalLocalization(UiLocalizationCatalog catalog, String requestedLocale) {
    this.catalog = catalog;
    this.requestedLocale = requestedLocale;
  }

  /** 使用游戏设置区域覆盖加载本地化；失败时返回英文安全降级门面。 */
  public static TerminalLocalization load() {
    try {
      UiLocalizationCatalog catalog = loadCatalog();
      JSONObject merged = LunaSettingsBridge.load(SETTINGS_PATH);
      JSONObject display = merged.optJSONObject(DISPLAY_SECTION);
      JSONObject source = display == null ? merged : display;
      String configured = source.optString(LANGUAGE_KEY, AUTO_LANGUAGE);
      String gameLocale =
          Global.getSettings().getSettingsJSON().optString("localeOverride", UiLocale.CANONICAL);
      String requested =
          AUTO_LANGUAGE.equalsIgnoreCase(configured)
              ? UiLocale.resolveAutoLocale(gameLocale, localizationPackageLanguage())
              : UiLocale.normalizeOrDefault(configured);
      return new TerminalLocalization(catalog, requested);
    } catch (Exception | LinkageError failure) {
      LOG.warn("Sector Bourse localization could not be loaded; using English fallbacks.", failure);
      return new TerminalLocalization(null, UiLocale.CANONICAL);
    }
  }

  private static UiLocalizationCatalog loadCatalog() throws IOException {
    UiLocalizationCatalog current = cachedCatalog;
    if (current != null) {
      return current;
    }
    synchronized (TerminalLocalization.class) {
      current = cachedCatalog;
      if (current == null) {
        // Starsector 脚本 classloader 禁止直接访问 classpath 资源；使用游戏自有读取器，同时解析已启用 Mod 目录中的文件。
        current =
            UiLocalizationLoader.load(
                new UiLocalizationLoader.ResourceReader() {
                  @Override
                  public String read(String path) throws IOException {
                    return Global.getSettings().loadText(path);
                  }
                });
        cachedCatalog = current;
      }
    }
    return current;
  }

  private static String localizationPackageLanguage() {
    try {
      JSONObject version = Global.getSettings().loadJSON(LOCALIZATION_VERSION_PATH);
      return version == null ? "" : version.optString("language", "");
    } catch (Exception | LinkageError failure) {
      LOG.debug(
          "Sector Bourse could not read the core localization version; using localeOverride.");
      return "";
    }
  }

  /** 解析稳定键；目录缺失或解析失败时返回调用方提供的英文回退文本。 */
  public String text(String key, String fallback) {
    Objects.requireNonNull(key, "key");
    Objects.requireNonNull(fallback, "fallback");
    if (catalog == null) {
      return fallback;
    }
    try {
      UiResolvedText resolved = catalog.resolve(requestedLocale, key);
      return resolved.text();
    } catch (RuntimeException failure) {
      LOG.warn("Sector Bourse localization key failed: " + key, failure);
      return fallback;
    }
  }

  public String requestedLocale() {
    return requestedLocale;
  }

  /** 返回资源目录是否成功加载；失败时终端只使用英文回退。 */
  public boolean catalogLoaded() {
    return catalog != null;
  }

  /** 返回一个稳定 key 实际命中的 locale；目录不可用时返回 canonical 英文。 */
  public String resolvedLocale() {
    if (catalog == null) {
      return UiLocale.CANONICAL;
    }
    try {
      return catalog.resolve(requestedLocale, KEY_TITLE).resolvedLocale();
    } catch (RuntimeException failure) {
      return UiLocale.CANONICAL;
    }
  }

  /** 返回目录声明的 locale，按稳定顺序排序；目录不可用时为空。 */
  public List<String> supportedLocales() {
    return catalog == null ? Collections.<String>emptyList() : catalog.supportedLocales();
  }

  /** 返回目录加载失败的稳定诊断状态。 */
  public String catalogStatus() {
    return catalog == null ? "FALLBACK" : "LOADED";
  }
}
