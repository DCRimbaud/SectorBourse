/*
 * 职责：读取公司目录 CSV 与合并设置，并把 Rust ABI129 返回的玩家名称覆盖应用到只读目录条目。
 * 边界：只做宿主 CSV 读取、会话独占缓存和 DTO 映射，不保存公司编号到设置键的映射，也不解析名称。
 * 失败语义：CSV 读取失败返回空目录；名称覆盖读取或投影失败时保留目录原名。
 * 生命周期：缓存由当前 Campaign 会话持有，在安装、替换、F8 和关闭时随会话释放；无会话调用不缓存。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.adapters.starsector.settings;

import com.fs.starfarer.api.Global;
import java.util.ArrayList;
import java.util.List;
import org.apache.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.sectorbourse.adapters.starsector.SectorBourseModPlugin;
import org.sectorbourse.adapters.starsector.settings.StarsectorPlayerSettingsPolicyProjectionV1.CompanyCatalogOverridesPolicyV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;

/** 读取运行时公司目录资源的宿主适配器。 */
public final class CompanyCatalogSettings {
  private static final String MOD_ID = "sector_bourse";
  private static final String CATALOG_PATH = "data/config/sector_bourse/company_catalog.csv";
  private static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";
  private static final Logger LOG = Global.getLogger(CompanyCatalogSettings.class);

  private CompanyCatalogSettings() {}

  /** 返回当前会话目录；成功读取后缓存，无会话时直接读取，失败时返回空目录。 */
  public static CompanyCatalogV1 load() {
    CacheV1 cache = SectorBourseModPlugin.currentCampaignCompanyCatalogCache();
    if (cache != null) {
      return cache.load();
    }
    return read();
  }

  /** 清除当前会话缓存，供终端重开或调试刷新重新读取 CSV。 */
  public static void invalidate() {
    CacheV1 cache = SectorBourseModPlugin.currentCampaignCompanyCatalogCache();
    if (cache != null) {
      cache.invalidate();
    }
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
    String merged = "{}";
    try {
      merged = LunaSettingsBridge.load(SETTINGS_PATH).toString();
    } catch (Exception | LinkageError failure) {
      LOG.warn("[SXB][CATALOG] Company display overrides could not be read.", failure);
      return entries;
    }
    CompanyCatalogOverridesPolicyV1 policy;
    try {
      policy =
          StarsectorPlayerSettingsPolicyProjectionV1.INSTANCE.resolveCompanyCatalogOverrides(
              merged);
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][CATALOG] Company display overrides could not be resolved.", failure);
      return entries;
    }
    for (String warning : policy.warnings()) {
      LOG.warn("[SXB][CATALOG] " + warning);
    }
    if (policy.overrides().isEmpty()) {
      return entries;
    }
    try {
      List<CompanyCatalogEntryV1> result = new ArrayList<CompanyCatalogEntryV1>(entries.size());
      for (CompanyCatalogEntryV1 entry : entries) {
        String override = policy.overrides().get(entry.companyId());
        result.add(override == null ? entry : entry.withDisplayNameOverride(override));
      }
      return result;
    } catch (RuntimeException failure) {
      LOG.warn("[SXB][CATALOG] Company display override validation failed.", failure);
      return entries;
    }
  }

  /** 单个 Campaign 会话独占的公司目录缓存；关闭后释放目录并拒绝复活。 */
  public static final class CacheV1 implements AutoCloseable {
    private final Object lock = new Object();
    private CompanyCatalogV1 value;
    private volatile boolean closed;

    public CompanyCatalogV1 load() {
      synchronized (lock) {
        if (closed) {
          throw new IllegalStateException("campaign company catalog cache is closed");
        }
        if (value == null) {
          value = read();
        }
        return value;
      }
    }

    public void invalidate() {
      synchronized (lock) {
        if (!closed) {
          value = null;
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
        value = null;
      }
    }
  }
}
