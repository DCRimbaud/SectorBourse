/*
 * 职责：承载 Rust ABI155 已校验并计算 definitionHash 的语义板块定义 DTO。
 * 边界：板块标识规范化、角色拒绝与哈希由 Rust 单源完成。
 */
package org.sectorbourse.contracts.economy;

import java.util.Objects;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractEconomySectorDefinitionV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** 由匹配规则提供的稳定语义板块。 */
public final class EconomySectorDefinitionV1 {
  private final String sectorId;
  private final EconomySectorRoleV1 role;
  private final String definitionHash;

  /** 通过 ABI155 校验并派生定义哈希。 */
  public EconomySectorDefinitionV1(String sectorId, EconomySectorRoleV1 role) {
    this(project(candidate(sectorId, role)));
  }

  private EconomySectorDefinitionV1(
      SxbCompanyEconomyEquityClosureContractEconomySectorDefinitionV1T source) {
    this.sectorId = Objects.requireNonNull(source.getSectorId(), "sectorId");
    this.role = EconomySectorRoleV1.valueOf(source.getRole());
    this.definitionHash = Objects.requireNonNull(source.getDefinitionHash(), "definitionHash");
  }

  private EconomySectorDefinitionV1(String sectorId, EconomySectorRoleV1 role, String hash) {
    this.sectorId = Objects.requireNonNull(sectorId, "sectorId");
    this.role = Objects.requireNonNull(role, "role");
    this.definitionHash = Objects.requireNonNull(hash, "definitionHash");
  }

  /** 原样映射 Rust 已校验字段与哈希。 */
  public static EconomySectorDefinitionV1 fromAuthoritativeFields(
      String sectorId, EconomySectorRoleV1 role, String definitionHash) {
    return new EconomySectorDefinitionV1(sectorId, role, definitionHash);
  }

  static SxbCompanyEconomyEquityClosureContractEconomySectorDefinitionV1T encodeWire(
      EconomySectorDefinitionV1 value) {
    return candidate(value.sectorId, value.role);
  }

  public String sectorId() {
    return sectorId;
  }

  public EconomySectorRoleV1 role() {
    return role;
  }

  public String definitionHash() {
    return definitionHash;
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || other instanceof EconomySectorDefinitionV1
            && sectorId.equals(((EconomySectorDefinitionV1) other).sectorId)
            && role == ((EconomySectorDefinitionV1) other).role;
  }

  @Override
  public int hashCode() {
    return Objects.hash(sectorId, role);
  }

  private static SxbCompanyEconomyEquityClosureContractEconomySectorDefinitionV1T candidate(
      String sectorId, EconomySectorRoleV1 role) {
    SxbCompanyEconomyEquityClosureContractEconomySectorDefinitionV1T target =
        new SxbCompanyEconomyEquityClosureContractEconomySectorDefinitionV1T();
    target.setSectorId(Objects.requireNonNull(sectorId, "sectorId"));
    target.setRole(Objects.requireNonNull(role, "role").name());
    return target;
  }

  private static SxbCompanyEconomyEquityClosureContractEconomySectorDefinitionV1T project(
      SxbCompanyEconomyEquityClosureContractEconomySectorDefinitionV1T candidate) {
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1.request(
            "ECONOMY_SECTOR_DEFINITION");
    request.setEconomySectorDefinition(candidate);
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T result =
        org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1.project(request);
    if (result.getSectorDefinition() == null) {
      throw new IllegalStateException("economy sector definition projection is missing");
    }
    return result.getSectorDefinition();
  }
}
