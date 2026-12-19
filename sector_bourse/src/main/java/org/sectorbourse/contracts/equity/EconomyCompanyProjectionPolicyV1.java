// 经济公司投影策略：定义来源窗口、资格门槛和排除规则。
// policyHash 由 Rust owner 计算；本 DTO 只校验格式和字段闭合。
package org.sectorbourse.contracts.equity;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;

/** 带版本的资格策略，用于将分类的经济活动投影到 NPC 股票中。 */
public final class EconomyCompanyProjectionPolicyV1 {
  private static final String DEFAULT_VERSION = "npc-equity-operating-company-v2";

  /** Rust ABI102 冻结的默认政策规范哈希。 */
  private static final String DEFAULT_POLICY_HASH =
      "6635988fc7173ba7bbf3c56370965a1025a5bf94baa7e8dd595ba85c506d44e6";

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
    return new EconomyCompanyProjectionPolicyV1(
        DEFAULT_VERSION,
        EnumSet.of(
            EconomySectorRoleV1.PRODUCTIVE,
            EconomySectorRoleV1.PROCESSING,
            EconomySectorRoleV1.MANUFACTURING,
            EconomySectorRoleV1.LOGISTICS,
            EconomySectorRoleV1.SERVICES,
            EconomySectorRoleV1.RESEARCH,
            EconomySectorRoleV1.FINANCE),
        EnumSet.of(EconomyIndustryKindV1.INDUSTRY),
        true,
        false,
        false,
        false,
        DEFAULT_POLICY_HASH);
  }

  /**
   * 创建一个显式的运营公司资格策略。
   *
   * @param policyVersion 稳定的策略版本标识符
   * @param eligibleRoles 非空的合格语义角色
   * @param eligibleKinds 非空的合格来源种类
   * @throws NullPointerException 如果某个参数为 {@code null}
   * @throws IllegalArgumentException 如果策略版本或角色集合无效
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
    this.policyVersion = requireStableIdentifier(policyVersion, "policyVersion");
    this.eligibleRoles = immutableRoles(eligibleRoles);
    this.eligibleKinds = immutableKinds(eligibleKinds);
    this.allowPlayerOwned = allowPlayerOwned;
    this.allowNonFunctional = allowNonFunctional;
    this.allowBuilding = allowBuilding;
    this.allowUpgrading = allowUpgrading;
    this.policyHash = requireSha256(policyHash, "policyHash");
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

  private static Set<EconomySectorRoleV1> immutableRoles(Set<EconomySectorRoleV1> eligibleRoles) {
    Objects.requireNonNull(eligibleRoles, "eligibleRoles");
    if (eligibleRoles.isEmpty()) {
      throw new IllegalArgumentException("eligibleRoles must not be empty");
    }
    EnumSet<EconomySectorRoleV1> copied = EnumSet.noneOf(EconomySectorRoleV1.class);
    for (EconomySectorRoleV1 role : eligibleRoles) {
      copied.add(Objects.requireNonNull(role, "eligibleRole"));
    }
    return Collections.unmodifiableSet(copied);
  }

  private static Set<EconomyIndustryKindV1> immutableKinds(
      Set<EconomyIndustryKindV1> eligibleKinds) {
    Objects.requireNonNull(eligibleKinds, "eligibleKinds");
    if (eligibleKinds.isEmpty()) {
      throw new IllegalArgumentException("eligibleKinds must not be empty");
    }
    EnumSet<EconomyIndustryKindV1> copied = EnumSet.noneOf(EconomyIndustryKindV1.class);
    for (EconomyIndustryKindV1 kind : eligibleKinds) {
      copied.add(Objects.requireNonNull(kind, "eligibleKind"));
    }
    return Collections.unmodifiableSet(copied);
  }

  private static String requireStableIdentifier(String value, String field) {
    Objects.requireNonNull(value, field);
    String trimmed = value.trim();
    if (trimmed.isEmpty() || trimmed.length() > 96) {
      throw new IllegalArgumentException(field + " must be a non-empty stable identifier");
    }
    for (int index = 0; index < trimmed.length(); index++) {
      char character = trimmed.charAt(index);
      boolean valid =
          character >= 'a' && character <= 'z'
              || character >= '0' && character <= '9'
              || character == '-'
              || character == '_'
              || character == '.'
              || character == ':';
      if (!valid) {
        throw new IllegalArgumentException(field + " contains an invalid character");
      }
    }
    return trimmed;
  }

  private static String requireSha256(String value, String field) {
    Objects.requireNonNull(value, field);
    if (!value.matches("[0-9a-f]{64}")) {
      throw new IllegalArgumentException(field + " must be a lower-case SHA-256 hash");
    }
    return value;
  }
}
