// 记录被观测行业的所有权与生命周期布尔证据：玩家所有、正常运作、被破坏、建造中、升级中。
// operatingNpcIndustry 采用保守判定：非玩家所有且正常运作且非建造非升级，破坏状态不参与该判定。
// npcOperating 提供旧版固定数据证据，供缺少运营信息的来源回退使用。

package org.sectorbourse.contracts.economy;

import java.util.Objects;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractEconomyOperationalEvidenceV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** 针对一个被观测行业的不可变公共API所有权与运营证据。 */
public final class EconomyIndustryOperationalEvidenceV1 {
  private final boolean playerOwned;
  private final boolean functional;
  private final boolean disrupted;
  private final boolean building;
  private final boolean upgrading;

  /**
   * 创建一条运营证据记录。
   *
   * @param playerOwned 所属市场是否属于玩家
   * @param functional 来源是否报告该行业为正常运作
   * @param disrupted 来源是否报告存在活跃的破坏
   * @param building 来源是否处于建设中
   * @param upgrading 来源是否正在升级
   */
  public EconomyIndustryOperationalEvidenceV1(
      boolean playerOwned,
      boolean functional,
      boolean disrupted,
      boolean building,
      boolean upgrading) {
    this.playerOwned = playerOwned;
    this.functional = functional;
    this.disrupted = disrupted;
    this.building = building;
    this.upgrading = upgrading;
  }

  /**
   * 返回一个正常运作的NPC行业的旧版固定数据证据。
   *
   * @return 不可变的NPC运营证据
   */
  public static EconomyIndustryOperationalEvidenceV1 npcOperating() {
    return new EconomyIndustryOperationalEvidenceV1(false, true, false, false, false);
  }

  /**
   * 返回所属市场是否属于玩家。
   *
   * @return 当市场为玩家所有时为 {@code true}
   */
  public boolean playerOwned() {
    return playerOwned;
  }

  /**
   * 返回该行业是否正常运作。
   *
   * @return 正常运作时为 {@code true}
   */
  public boolean functional() {
    return functional;
  }

  /**
   * 返回是否报告了活跃的破坏。
   *
   * @return 被破坏时为 {@code true}
   */
  public boolean disrupted() {
    return disrupted;
  }

  /**
   * 返回该行业是否处于建设中。
   *
   * @return 建造中时为 {@code true}
   */
  public boolean building() {
    return building;
  }

  /**
   * 返回该行业是否正在升级。
   *
   * @return 升级中时为 {@code true}
   */
  public boolean upgrading() {
    return upgrading;
  }

  /**
   * 返回在保守默认值下，来源是否为一个正在运营的NPC行业。
   *
   * @return 当非玩家所有、正常运作、且既非建造也非升级时为 {@code true}
   */
  public boolean operatingNpcIndustry() {
    SxbCompanyEconomyEquityClosureContractEconomyOperationalEvidenceV1T payload =
        new SxbCompanyEconomyEquityClosureContractEconomyOperationalEvidenceV1T();
    payload.setPlayerOwned(playerOwned);
    payload.setFunctional(functional);
    payload.setDisrupted(disrupted);
    payload.setBuilding(building);
    payload.setUpgrading(upgrading);
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1.request(
            "ECONOMY_OPERATIONAL_EVIDENCE");
    request.setEconomyOperationalEvidence(payload);
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T result =
        org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1.project(request);
    if (result.getOperationalEvidence() == null) {
      throw new IllegalStateException("operational evidence projection is missing");
    }
    return result.getOperationalEvidence().getOperatingNpcIndustry();
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof EconomyIndustryOperationalEvidenceV1)) {
      return false;
    }
    EconomyIndustryOperationalEvidenceV1 that = (EconomyIndustryOperationalEvidenceV1) other;
    return playerOwned == that.playerOwned
        && functional == that.functional
        && disrupted == that.disrupted
        && building == that.building
        && upgrading == that.upgrading;
  }

  @Override
  public int hashCode() {
    return Objects.hash(playerOwned, functional, disrupted, building, upgrading);
  }
}
