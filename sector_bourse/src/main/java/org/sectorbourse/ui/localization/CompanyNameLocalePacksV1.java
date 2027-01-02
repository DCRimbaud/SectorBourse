/*
 * 职责：把已适配公司目录的稳定 CompanyId 映射到现有 i18n 语言包中的显示名。
 * 边界：只读取内存中的只读 UiLocalizationCatalog，不访问文件或游戏对象，不改变公司身份、
 * Ticker、排序、账务或存档；目录未安装或缺少该语言条目时由调用方回退中英文基础名。
 */
package org.sectorbourse.ui.localization;

import org.sectorbourse.ui.UiResourceKey;

/** 已适配公司名的语言包解析桥；未来新增 locale 只需增加 i18n 语言目录与公司名分片。 */
public final class CompanyNameLocalePacksV1 {
  private static final String KEY_PREFIX = "sxb.company.name.";
  private static volatile UiLocalizationCatalog installedCatalog;

  private CompanyNameLocalePacksV1() {}

  /** 由终端本地化入口安装已加载的只读目录；同一进程重复加载时覆盖为最新语言清单。 */
  public static void install(UiLocalizationCatalog catalog) {
    installedCatalog = catalog;
  }

  /**
   * 解析公司显示名。
   *
   * <p>只有 canonical 语言包确实包含该 CompanyId 时才走语言包，运行期动态生成且尚未进入任何
   * 语言包的公司继续使用调用方提供的中英文基础名，避免拼出不存在或空白的 key。语言父级回退
   * 由 UiLocalizationCatalog 负责，因此新增 partial locale 时未翻译条目自动回退英文 canonical。
   */
  public static String resolve(
      String companyId, String locale, String chineseFallback, String englishFallback) {
    String key = KEY_PREFIX + companyId;
    UiLocalizationCatalog catalog = installedCatalog;
    if (catalog != null
        && UiResourceKey.isValid(key)
        && catalog.contains(UiLocale.CANONICAL, key)) {
      return catalog.resolve(locale, key).text();
    }
    return locale != null && locale.toLowerCase(java.util.Locale.ROOT).startsWith("zh")
        ? chineseFallback
        : englishFallback;
  }
}
