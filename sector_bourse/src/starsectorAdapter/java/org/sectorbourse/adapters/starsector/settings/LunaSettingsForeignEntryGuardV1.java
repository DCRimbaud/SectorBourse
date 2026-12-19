/*
 * 职责：清理 LunaLib 2.0.5 竞态错误挂到 Sector Bourse 命名空间下的其他模组设置条目。
 * 边界：只移除 SettingsData 中 modID 为 sector_bourse 且 fieldID 不以 sxb_ 开头的条目；
 * 不修改其他模组条目、前置 Mod JAR 或 LunaLib 配置文件。
 * 失败语义：LunaLib 加载器不可用、类链接失败或加载异常时记录警告并跳过，不阻断模组加载；
 * 本模组的 JSON 后备设置仍可独立工作。
 * 最近修改：2026-12-17。
 */
package org.sectorbourse.adapters.starsector.settings;

import com.fs.starfarer.api.Global;
import java.util.Iterator;
import java.util.List;
import lunalib.backend.ui.settings.LunaSettingsData;
import lunalib.backend.ui.settings.LunaSettingsLoader;
import org.apache.log4j.Logger;

/** LunaLib 设置注册表的 Sector Bourse 命名空间隔离器。 */
public final class LunaSettingsForeignEntryGuardV1 {
  private static final String OWN_FIELD_PREFIX = "sxb_";
  private static final Logger LOG = Global.getLogger(LunaSettingsForeignEntryGuardV1.class);

  private LunaSettingsForeignEntryGuardV1() {}

  /**
   * 确保 LunaLib 设置表加载完成，并移除被错误归属到 Sector Bourse 的外来条目。
   *
   * @return 实际移除的条目数；LunaLib 不可用或内部结构不匹配时返回 0
   */
  public static int removeForeignEntries() {
    try {
      if (!LunaSettingsLoader.INSTANCE.getHasLoaded()) {
        try {
          LunaSettingsLoader.INSTANCE.load();
        } catch (RuntimeException | LinkageError failure) {
          LOG.warn("[SXB][SETTINGS] LunaLib settings load failed before isolation.", failure);
        }
      }
      int removed =
          stripForeignEntries(
              LunaSettingsLoader.getSettingsData(), LunaSettingsBridge.MOD_ID, OWN_FIELD_PREFIX);
      if (removed > 0) {
        LOG.info(
            "[SXB][SETTINGS] removed "
                + removed
                + " foreign LunaLib entries from "
                + LunaSettingsBridge.MOD_ID);
      }
      return removed;
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][SETTINGS] LunaLib foreign-entry isolation unavailable.", failure);
      return 0;
    }
  }

  static int stripForeignEntries(List<LunaSettingsData> data, String modId, String ownFieldPrefix) {
    if (data == null) {
      return 0;
    }
    if (modId == null || modId.isEmpty() || ownFieldPrefix == null || ownFieldPrefix.isEmpty()) {
      throw new IllegalArgumentException("modId and ownFieldPrefix must not be empty");
    }
    int removed = 0;
    Iterator<LunaSettingsData> iterator = data.iterator();
    while (iterator.hasNext()) {
      LunaSettingsData entry = iterator.next();
      if (entry == null || !modId.equals(entry.getModID())) {
        continue;
      }
      String fieldId = entry.getFieldID();
      if (fieldId != null && fieldId.startsWith(ownFieldPrefix)) {
        continue;
      }
      iterator.remove();
      removed++;
    }
    return removed;
  }
}
