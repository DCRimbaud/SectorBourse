/*
 * 测试职责：验证 LunaLib 设置条目竞态隔离只移除错误归属到本模组的外部字段。
 * 失败不变量：不得移除 sxb_* 自身字段或其他模组条目；重复隔离幂等。
 * 最近修改：2026-12-17。
 */
package org.sectorbourse.adapters.starsector.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import lunalib.backend.ui.settings.LunaSettingsData;
import org.junit.jupiter.api.Test;

class LunaSettingsForeignEntryGuardV1Test {
  @Test
  void removesOnlyForeignEntriesAssignedToOurModId() {
    List<LunaSettingsData> data = new ArrayList<LunaSettingsData>();
    data.add(entry("sector_bourse", "aitweaks_enable_devmode"));
    data.add(entry("sector_bourse", "aitweaks_ai_core_personality"));
    data.add(entry("sector_bourse", "dcr_MaxCombatResultCount"));
    data.add(entry("sector_bourse", "sxb_directionColorConvention"));
    data.add(entry("aitweaks", "aitweaks_enable_devmode"));
    data.add(entry("DetailedCombatResults", "dcr_MaxCombatResultCount"));

    int removed =
        LunaSettingsForeignEntryGuardV1.stripForeignEntries(data, "sector_bourse", "sxb_");

    assertEquals(3, removed);
    assertEquals(3, data.size());
    assertTrue(contains(data, "sector_bourse", "sxb_directionColorConvention"));
    assertTrue(contains(data, "aitweaks", "aitweaks_enable_devmode"));
    assertTrue(contains(data, "DetailedCombatResults", "dcr_MaxCombatResultCount"));
    assertFalse(contains(data, "sector_bourse", "aitweaks_enable_devmode"));
  }

  @Test
  void repeatedIsolationIsIdempotent() {
    List<LunaSettingsData> data = new ArrayList<LunaSettingsData>();
    data.add(entry("sector_bourse", "aitweaks_enable_devmode"));
    data.add(entry("sector_bourse", "sxb_directionColorConvention"));

    assertEquals(
        1, LunaSettingsForeignEntryGuardV1.stripForeignEntries(data, "sector_bourse", "sxb_"));
    assertEquals(
        0, LunaSettingsForeignEntryGuardV1.stripForeignEntries(data, "sector_bourse", "sxb_"));
    assertEquals(1, data.size());
  }

  @Test
  void rejectsAnEmptyOwnFieldPrefix() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            LunaSettingsForeignEntryGuardV1.stripForeignEntries(
                new ArrayList<LunaSettingsData>(), "sector_bourse", ""));
  }

  private static LunaSettingsData entry(String modId, String fieldId) {
    return new LunaSettingsData(
        modId, fieldId, fieldId, "Boolean", "", Boolean.FALSE, "", 0.0, 0.0, "");
  }

  private static boolean contains(List<LunaSettingsData> data, String modId, String fieldId) {
    for (LunaSettingsData entry : data) {
      if (modId.equals(entry.getModID()) && fieldId.equals(entry.getFieldID())) {
        return true;
      }
    }
    return false;
  }
}
