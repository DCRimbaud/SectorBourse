/*
 * 职责：在开发者开关开启时修复装配页中模块槽数量与舰船变体不一致的状态数组。
 * 边界：只调用游戏公开的只读槽位数与重建方法，不写存档、不替换变体，也不修改其它模组文件。
 * 线程/生命周期：只由当前战役主线程运行，随 Campaign 会话创建和摘除；开关关闭时立即返回。
 * 失败语义：单个舰船读取或修复失败时仅记录日志并继续处理其它舰船，不向游戏主循环抛出异常。
 */
package org.sectorbourse.adapters.starsector;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CoreUITabId;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberStatusAPI;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import org.apache.log4j.Logger;

/** 装配页模块状态槽的开发者兼容修复脚本。 */
public final class StarsectorRefitStatusCompatibilityScript implements EveryFrameScript {
  public static final long POLL_INTERVAL_NANOS = 100_000_000L;
  private static final Logger LOG =
      Logger.getLogger(StarsectorRefitStatusCompatibilityScript.class);

  private final BooleanSupplier enabled;
  private final BooleanSupplier active;
  private long lastPollNanos = Long.MIN_VALUE;

  public StarsectorRefitStatusCompatibilityScript(BooleanSupplier enabled, BooleanSupplier active) {
    this.enabled = Objects.requireNonNull(enabled, "enabled");
    this.active = Objects.requireNonNull(active, "active");
  }

  @Override
  public boolean isDone() {
    return false;
  }

  @Override
  public boolean runWhilePaused() {
    return true;
  }

  @Override
  public void advance(float amount) {
    if (!enabled.getAsBoolean() || !active.getAsBoolean()) {
      return;
    }
    long now = System.nanoTime();
    if (lastPollNanos != Long.MIN_VALUE && now - lastPollNanos < POLL_INTERVAL_NANOS) {
      return;
    }
    lastPollNanos = now;
    SectorAPI sector = Global.getSector();
    if (sector == null
        || sector.getCampaignUI() == null
        || sector.getCampaignUI().getCurrentCoreTab() != CoreUITabId.REFIT) {
      return;
    }
    repairFleet(sector.getPlayerFleet());
  }

  private void repairFleet(CampaignFleetAPI fleet) {
    if (fleet == null) {
      return;
    }
    repairMembers(fleet.getFleetData());
    CargoAPI cargo = fleet.getCargo();
    if (cargo != null) {
      repairMembers(cargo.getMothballedShips());
    }
  }

  private void repairMembers(FleetDataAPI data) {
    if (data == null) {
      return;
    }
    List<FleetMemberAPI> members;
    try {
      members = data.getMembersListCopy();
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][REFIT-COMPAT] Could not read fleet members.", failure);
      return;
    }
    if (members == null) {
      return;
    }
    for (FleetMemberAPI member : members) {
      repairMember(member);
    }
  }

  private void repairMember(FleetMemberAPI member) {
    try {
      if (member == null || member.isFighterWing()) {
        return;
      }
      ShipVariantAPI variant = member.getVariant();
      if (variant == null) {
        return;
      }
      List<String> moduleSlots = variant.getModuleSlots();
      int expected = 1 + (moduleSlots == null ? 0 : moduleSlots.size());
      FleetMemberStatusAPI status = member.getStatus();
      if (status == null) {
        return;
      }
      int actual = status.getNumStatuses();
      if (actual == expected) {
        return;
      }
      status.updateNumStatusesFromMember();
      int repaired = status.getNumStatuses();
      LOG.warn(
          "[SXB][REFIT-COMPAT] Repaired fleet-member status slots: member="
              + member.getId()
              + " before="
              + actual
              + " expected="
              + expected
              + " after="
              + repaired);
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][REFIT-COMPAT] Fleet-member status repair skipped.", failure);
    }
  }

  /** 只比较并重建模块状态槽；供脚本与离线定向测试共用。 */
  static boolean repairIfNeeded(FleetMemberAPI member) {
    if (member == null || member.isFighterWing()) {
      return false;
    }
    ShipVariantAPI variant = member.getVariant();
    if (variant == null) {
      return false;
    }
    List<String> moduleSlots = variant.getModuleSlots();
    int expected = 1 + (moduleSlots == null ? 0 : moduleSlots.size());
    FleetMemberStatusAPI status = member.getStatus();
    if (status == null || status.getNumStatuses() == expected) {
      return false;
    }
    status.updateNumStatusesFromMember();
    return status.getNumStatuses() == expected;
  }
}
