/*
 * 职责：把观察层捕获的 FactionAPI ARGB 与玩家预设解析为可绘制的公司名文本色。
 * 边界：只看当前势力身份和本次显示设置；不维护势力颜色映射，不修改存档或业务状态。
 * 失败语义：未知势力、空值或全透明色回退到主题正文色；半透明色保留 RGB 并归一为不透明，
 * 避免文本颜色随 alpha 消失。
 */
package org.sectorbourse.ui;

import java.util.Map;
import java.util.Objects;

/** 公司名文本色的纯函数解析器。 */
public final class CompanyNameColorV1 {
  /** 游戏 FactionAPI.isPlayerFaction() 对应的稳定势力标识。 */
  public static final String PLAYER_FACTION_ID = "player";

  /** 内容模型未显式携带公司名颜色时使用的哨兵值。 */
  public static final int UNSET_ARGB = 0;

  private CompanyNameColorV1() {}

  /**
   * 解析一个公司名的文本色。
   *
   * @param factionId 公司所属势力的稳定 ID
   * @param runtimeColorsById 本次观察从 FactionAPI 捕获的 ARGB 颜色
   * @param playerPreset 玩家势力预设色
   * @param fallbackTextArgb 未知或透明色的主题正文色
   */
  public static int resolve(
      String factionId,
      Map<String, Integer> runtimeColorsById,
      PlayerFactionColorPresetV1 playerPreset,
      int fallbackTextArgb) {
    Objects.requireNonNull(playerPreset, "playerPreset");
    int fallback = opaque(fallbackTextArgb);
    if (factionId == null) {
      return fallback;
    }
    String checked = factionId.trim();
    if (checked.isEmpty()) {
      return fallback;
    }
    if (PLAYER_FACTION_ID.equals(checked)) {
      return opaque(playerPreset.argb());
    }
    Integer runtime = runtimeColorsById == null ? null : runtimeColorsById.get(checked);
    return normalizeRuntimeColor(runtime, fallback);
  }

  /** 归一运行时颜色；全透明或缺失回退，其余保留 RGB 并强制不透明。 */
  public static int normalizeRuntimeColor(Integer runtimeArgb, int fallbackTextArgb) {
    int fallback = opaque(fallbackTextArgb);
    if (runtimeArgb == null) {
      return fallback;
    }
    int raw = runtimeArgb.intValue();
    int alpha = (raw >>> 24) & 0xff;
    if (alpha == 0) {
      return fallback;
    }
    return opaque(raw);
  }

  private static int opaque(int argb) {
    return 0xff000000 | (argb & 0x00ffffff);
  }
}
