// 经济公司投影策略的不可变 DTO。
// 默认策略、集合规范化、资格规则与 policyHash 均由 Rust ABI155/102 单源计算。
package org.sectorbourse.contracts.equity;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractEconomyCompanyProjectionPolicyRequestV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractEconomyCompanyProjectionPolicyV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** 带版本的资格策略，用于将分类的经济活动投影到 NPC 股票中。 */
public final class EconomyCompanyProjectionPolicyV1 {
  private final String policyVersion;
  private final Set<EconomySectorRoleV1> eligibleRoles;
  private final Set<EconomyIndustryKindV1> eligibleKinds;
  private final boolean allowPlayerOwned;
  private final boolean allowNonFunctional;
  private final boolean allowBuilding;
  private final boolean allowUpgrading;
  private final String policyHash;

  /**
   * 为运营中的公司创建保守的默认策略。
   *
   * <p>国防、治理、社会、资本项目和未分类来源被排除在 默认可交易股票之外。玩家拥有的运营公司默认被包含，因为 玩家市场和 NPC 市场使用相同的公共经济证据；非功能性、建造中和
   * 升级中的行业保持排除，直到玩家明确启用它们。
   *
   * @return 不可变的默认策略
   */
  public static EconomyCompanyProjectionPolicyV1 defaultPolicy() {
    SxbCompanyEconomyEquityClosureContractEconomyCompanyProjectionPolicyRequestV1T payload =
        new SxbCompanyEconomyEquityClosureContractEconomyCompanyProjectionPolicyRequestV1T();
    payload.setUseDefault(true);
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1.request(
            "ECONOMY_COMPANY_PROJECTION_POLICY");
    request.setEconomyCompanyProjectionPolicy(payload);
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T result =
        org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1.project(request);
    if (result.getProjectionPolicy() == null) {
      throw new IllegalStateException("economy projection policy projection is missing");
    }
    return fromWire(result.getProjectionPolicy());
  }

  /**
   * 创建一个显式的运营公司资格策略。
   *
   * @param policyVersion 稳定的策略版本标识符
   * @param eligibleRoles 非空的合格语义角色
   * @param eligibleKinds 非空的合格来源种类
   * @throws NullPointerException 如果某个参数为 {@code null}
   */
  public EconomyCompanyProjectionPolicyV1(
      String policyVersion,
      Set<EconomySectorRoleV1> eligibleRoles,
      Set<EconomyIndustryKindV1> eligibleKinds,
      String policyHash) {
    this(policyVersion, eligibleRoles, eligibleKinds, false, false, false, false, policyHash);
  }

  /**
   * 创建一个带生命周期覆盖的显式运营公司资格策略。
   *
   * @param policyVersion 稳定的策略版本标识符
   * @param eligibleRoles 非空的合格语义角色
   * @param eligibleKinds 非空的合格来源种类
   * @param allowPlayerOwned 是否可以投影玩家拥有的市场
   * @param allowNonFunctional 是否可以投影非功能性行业
   * @param allowBuilding 是否可以投影建造中的行业
   * @param allowUpgrading 是否可以投影升级中的行业
   */
  public EconomyCompanyProjectionPolicyV1(
      String policyVersion,
      Set<EconomySectorRoleV1> eligibleRoles,
      Set<EconomyIndustryKindV1> eligibleKinds,
      boolean allowPlayerOwned,
      boolean allowNonFunctional,
      boolean allowBuilding,
      boolean allowUpgrading,
      String policyHash) {
    this.policyVersion = Objects.requireNonNull(policyVersion, "policyVersion");
    this.eligibleRoles = immutableEnumSet(EconomySectorRoleV1.class, eligibleRoles);
    this.eligibleKinds = immutableEnumSet(EconomyIndustryKindV1.class, eligibleKinds);
    this.allowPlayerOwned = allowPlayerOwned;
    this.allowNonFunctional = allowNonFunctional;
    this.allowBuilding = allowBuilding;
    this.allowUpgrading = allowUpgrading;
    this.policyHash = Objects.requireNonNull(policyHash, "policyHash");
  }

  /**
   * 返回稳定的策略版本。
   *
   * @return 策略版本
   */
  public String policyVersion() {
    return policyVersion;
  }

  /**
   * 按确定性的枚举顺序返回合格角色。
   *
   * @return 不可变的合格角色
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "Constructor stores an unmodifiable EnumSet and never mutates it.")
  public Set<EconomySectorRoleV1> eligibleRoles() {
    return eligibleRoles;
  }

  /**
   * 按确定性的枚举顺序返回合格来源种类。
   *
   * @return 不可变的合格来源种类
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "Constructor stores an unmodifiable EnumSet and never mutates it.")
  public Set<EconomyIndustryKindV1> eligibleKinds() {
    return eligibleKinds;
  }

  /**
   * 返回是否可以投影玩家拥有的市场。
   *
   * @return 当允许玩家拥有的市场时为 {@code true}
   */
  public boolean allowPlayerOwned() {
    return allowPlayerOwned;
  }

  /**
   * 返回是否可以投影非功能性行业。
   *
   * @return 当允许非功能性行业时为 {@code true}
   */
  public boolean allowNonFunctional() {
    return allowNonFunctional;
  }

  /**
   * 返回是否可以投影建造中的行业。
   *
   * @return 当允许建造中的行业时为 {@code true}
   */
  public boolean allowBuilding() {
    return allowBuilding;
  }

  /**
   * 返回是否可以投影升级中的行业。
   *
   * @return 当允许升级中的行业时为 {@code true}
   */
  public boolean allowUpgrading() {
    return allowUpgrading;
  }

  /**
   * 返回规范的策略哈希。
   *
   * @return 小写 SHA-256 策略哈希
   */
  public String policyHash() {
    return policyHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof EconomyCompanyProjectionPolicyV1)) {
      return false;
    }
    EconomyCompanyProjectionPolicyV1 that = (EconomyCompanyProjectionPolicyV1) other;
    return policyVersion.equals(that.policyVersion)
        && eligibleRoles.equals(that.eligibleRoles)
        && eligibleKinds.equals(that.eligibleKinds)
        && allowPlayerOwned == that.allowPlayerOwned
        && allowNonFunctional == that.allowNonFunctional
        && allowBuilding == that.allowBuilding
        && allowUpgrading == that.allowUpgrading;
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        policyVersion,
        eligibleRoles,
        eligibleKinds,
        allowPlayerOwned,
        allowNonFunctional,
        allowBuilding,
        allowUpgrading);
  }

  private static EconomyCompanyProjectionPolicyV1 fromWire(
      SxbCompanyEconomyEquityClosureContractEconomyCompanyProjectionPolicyV1T source) {
    EnumSet<EconomySectorRoleV1> roles = EnumSet.noneOf(EconomySectorRoleV1.class);
    for (String value : Objects.requireNonNull(source.getEligibleRoles(), "eligibleRoles")) {
      roles.add(EconomySectorRoleV1.valueOf(value));
    }
    EnumSet<EconomyIndustryKindV1> kinds = EnumSet.noneOf(EconomyIndustryKindV1.class);
    for (String value : Objects.requireNonNull(source.getEligibleKinds(), "eligibleKinds")) {
      kinds.add(EconomyIndustryKindV1.valueOf(value));
    }
    return new EconomyCompanyProjectionPolicyV1(
        source.getPolicyVersion(),
        roles,
        kinds,
        source.getAllowPlayerOwned(),
        source.getAllowNonFunctional(),
        source.getAllowBuilding(),
        source.getAllowUpgrading(),
        source.getPolicyHash());
  }

  private static <E extends Enum<E>> Set<E> immutableEnumSet(Class<E> type, Set<E> values) {
    EnumSet<E> copied = EnumSet.noneOf(type);
    for (E value : Objects.requireNonNull(values, "values")) {
      copied.add(Objects.requireNonNull(value, "enum value"));
    }
    return Collections.unmodifiableSet(copied);
  }
}
