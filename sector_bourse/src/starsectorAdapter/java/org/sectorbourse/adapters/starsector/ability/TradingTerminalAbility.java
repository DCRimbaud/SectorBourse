/*
 * 职责：把一次战役能力激活转换为打开交易终端，并立即关闭瞬时能力状态。
 * 边界：经济、战役 UI 或对话框槽位不可用时能力应灰显；不重试、不持有运行时资源。
 */
package org.sectorbourse.adapters.starsector.ability;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.abilities.BaseDurationAbility;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import java.awt.Color;
import org.sectorbourse.adapters.starsector.ui.TerminalLocalization;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalLauncher;

/**
 * 打开 Sector Bourse 交易终端的瞬时战役能力。
 *
 * <p>能力只在战役 UI 空闲且经济已加载时可用；激活只请求打开终端并立即禁用自身。它不持有运行时、 不产生战役效果，也不在失败后重试，避免能力状态与对话框生命周期相互漂移。
 */
public final class TradingTerminalAbility extends BaseDurationAbility {
  @Override
  protected void activateImpl() {
    TradingTerminalLauncher.open();
    // 打开终端是瞬时 UI 动作而不是持续效果；即使启动器拒绝打开也强制关闭，避免能力在没有持有时显示为激活。
    forceDisable();
  }

  @Override
  protected void applyEffect(float amount, float level) {
    // 终端是瞬时 UI 动作，不产生战役效果。
  }

  @Override
  protected void deactivateImpl() {
    // 终端不是持久开关。
  }

  @Override
  protected void cleanupImpl() {
    // 终端不持有战役资源或后台脚本。
  }

  @Override
  public boolean isUsable() {
    SectorAPI sector = Global.getSector();
    // 终端依赖实时经济和战役 UI 槽位；在激活前检查，确保不可用时直接灰显而不是激活后失败。
    if (sector == null || sector.getEconomy() == null) {
      return false;
    }
    CampaignUIAPI ui = sector.getCampaignUI();
    return ui != null && !ui.isShowingDialog();
  }

  @Override
  public boolean hasTooltip() {
    return true;
  }

  @Override
  public void createTooltip(TooltipMakerAPI tooltip, boolean expanded) {
    TerminalLocalization localization = TerminalLocalization.load();
    tooltip.addTitle(localization.text(TerminalLocalization.KEY_TITLE, "Sector Bourse"));
    tooltip.addPara(
        localization.text(
            TerminalLocalization.KEY_OPEN, "Open the Sector Bourse trading terminal."),
        10.0f);
    tooltip.addPara(
        localization.text(TerminalLocalization.KEY_BANNER, "Live trading terminal."),
        Color.LIGHT_GRAY,
        6.0f);
  }
}
