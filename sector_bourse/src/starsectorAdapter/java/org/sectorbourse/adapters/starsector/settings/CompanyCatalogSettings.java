/*
 * 职责：从 Mod 的 company_catalog.csv 读取稳定公司目录并构建只读索引。
 * 输入/输出：游戏 SettingsAPI CSV 输出 CompanyCatalogV1；读取失败输出空目录。
 * 失败语义：缺失文件、字段错误或重复键只记录告警并降级，不阻断游戏启动。
 * 生命周期：进程内缓存成功目录；开发重载或设置失效时允许显式清理。
 * 最近修改：2026-12-07。
 */
package org.sectorbourse.adapters.starsector.settings;

import com.fs.starfarer.api.Global;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;

/** 读取运行时公司目录资源。 */
public final class CompanyCatalogSettings {
  private static final String MOD_ID = "sector_bourse";
  private static final String CATALOG_PATH = "data/config/sector_bourse/company_catalog.csv";
  private static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";
  private static final Logger LOG = Global.getLogger(CompanyCatalogSettings.class);
  private static final Map<String, String> PLAYER_COMPANY_SETTING_KEYS = playerCompanySettingKeys();
  private static volatile CompanyCatalogV1 cached;

  private CompanyCatalogSettings() {}

  /** 返回当前目录；成功读取后缓存，失败时返回空目录。 */
  public static CompanyCatalogV1 load() {
    CompanyCatalogV1 current = cached;
    if (current != null) {
      return current;
    }
    synchronized (CompanyCatalogSettings.class) {
      current = cached;
      if (current == null) {
        current = read();
        cached = current;
      }
      return current;
    }
  }

  /** 清除缓存，供开发重载后重新读取 CSV。 */
  public static void invalidate() {
    cached = null;
  }

  private static CompanyCatalogV1 read() {
    try {
      JSONArray rows = Global.getSettings().loadCSV(CATALOG_PATH, MOD_ID);
      List<CompanyCatalogEntryV1> entries = new ArrayList<CompanyCatalogEntryV1>();
      for (int index = 0; index < rows.length(); index++) {
        JSONObject row = rows.getJSONObject(index);
        entries.add(
            new CompanyCatalogEntryV1(
                row.getString("CompanyId"),
                row.getString("ProfileId"),
                row.getString("SourceModId"),
                row.getString("FactionId"),
                row.getString("CategoryId"),
                row.getString("ChineseName"),
                row.getString("EnglishName"),
                row.getString("Ticker"),
                row.getString("CatalogSource"),
                row.getString("RuntimeState")));
      }
      return CompanyCatalogV1.of(applyDisplayNameOverrides(entries));
    } catch (Exception | LinkageError failure) {
      LOG.warn("[SXB][CATALOG] Company catalog could not be loaded.", failure);
      return CompanyCatalogV1.empty();
    }
  }

  private static List<CompanyCatalogEntryV1> applyDisplayNameOverrides(
      List<CompanyCatalogEntryV1> entries) {
    try {
      JSONObject merged = LunaSettingsBridge.load(SETTINGS_PATH);
      JSONObject names = merged.optJSONObject("companyNames");
      if (names == null || names.length() == 0) {
        return entries;
      }
      List<CompanyCatalogEntryV1> result = new ArrayList<CompanyCatalogEntryV1>(entries.size());
      for (CompanyCatalogEntryV1 entry : entries) {
        String key = PLAYER_COMPANY_SETTING_KEYS.get(entry.companyId());
        String override = key == null ? "" : names.optString(key, "").trim();
        result.add(override.isEmpty() ? entry : entry.withDisplayNameOverride(override));
      }
      return result;
    } catch (Exception | LinkageError failure) {
      LOG.warn("[SXB][CATALOG] Company display overrides could not be loaded.", failure);
      return entries;
    }
  }

  private static Map<String, String> playerCompanySettingKeys() {
    Map<String, String> keys = new LinkedHashMap<String, String>();
    keys.put(
        "company.v1.65605b7ce61c147f9bf38e7fac232211c46e6336a773d715fe0301b5df14c026",
        "playerCivil");
    keys.put(
        "company.v1.0fad0d401fbd19aff14d4b2e073d9092163fae65ee2994db57fa929a4eb0e7b9",
        "playerResources");
    keys.put(
        "company.v1.6e53a844a2552c899835e99e0f650e9cddf09fad529470e909db1df7c8c6196d",
        "playerIndustry");
    keys.put(
        "company.v1.049060bf62bac504fa3e740f301c83939ff39bb6cf0fcea33952142fa6003e68",
        "playerMedicalResearch");
    keys.put(
        "company.v1.4695c4c60194c4ca7970d403e2a0fd59098d1cb9ab364a7b6fe5b397bfcd39c9",
        "playerFrontier");
    return Collections.unmodifiableMap(keys);
  }
}
