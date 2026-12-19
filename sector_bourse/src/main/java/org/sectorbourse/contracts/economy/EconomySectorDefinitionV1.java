// 表示由匹配规则产出的已分类语义板块，绑定板块标识与中性经济角色。
// 构造时拒绝 UNCLASSIFIED 角色，未分类结果必须留在角色枚举层面而非定义层面。
// definitionHash 在构造时由规范哈希计算，用于检测板块定义的漂移。

package org.sectorbourse.contracts.economy;

import java.util.Objects;

/** 由匹配规则提供的稳定语义板块。 */
public final class EconomySectorDefinitionV1 {
  private final String sectorId;
  private final EconomySectorRoleV1 role;
  private final String definitionHash;

  /**
   * 创建一个已分类的语义板块定义。
   *
   * @param sectorId 由策略定义的稳定板块标识符
   * @param role 中性的经济角色
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果角色为 {@link EconomySectorRoleV1#UNCLASSIFIED}
   */
  public EconomySectorDefinitionV1(String sectorId, EconomySectorRoleV1 role) {
    this.sectorId = EconomyContractText.requireStableSectorId(sectorId, "sectorId");
    this.role = Objects.requireNonNull(role, "role");
    if (role == EconomySectorRoleV1.UNCLASSIFIED) {
      throw new IllegalArgumentException("classified sector definition cannot be UNCLASSIFIED");
    }
    this.definitionHash = EconomyCanonicalHash.sectorDefinition(this);
  }

  /**
   * 返回规范化后的语义板块标识符。
   *
   * @return 规范化后的稳定板块标识符
   */
  public String sectorId() {
    return sectorId;
  }

  /**
   * 返回中性的经济角色。
   *
   * @return 已分类的经济角色
   */
  public EconomySectorRoleV1 role() {
    return role;
  }

  /**
   * 返回此语义定义的规范哈希。
   *
   * @return 小写 SHA-256 定义哈希
   */
  public String definitionHash() {
    return definitionHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof EconomySectorDefinitionV1)) {
      return false;
    }
    EconomySectorDefinitionV1 that = (EconomySectorDefinitionV1) other;
    return sectorId.equals(that.sectorId) && role == that.role;
  }

  @Override
  public int hashCode() {
    return Objects.hash(sectorId, role);
  }
}
