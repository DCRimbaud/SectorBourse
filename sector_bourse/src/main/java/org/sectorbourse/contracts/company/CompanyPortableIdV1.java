/*
 * 职责：把目录公司编号派生请求转发到 Rust ABI155，并返回不可变字符串。
 * 边界：Java 不执行哈希、长度前缀或字符域校验。
 */
package org.sectorbourse.contracts.company;

import java.util.Objects;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyPortableIdRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** 版本化、语言无关的公司编号派生器。 */
public final class CompanyPortableIdV1 {
  /** 可移植目录公司身份的稳定前缀。 */
  public static final String PREFIX = "company.v1.";

  private CompanyPortableIdV1() {}

  /** 派生稳定公司编号；字段顺序、字符域与 SHA-256 均由 Rust 单源完成。 */
  public static String derive(
      String sourceModId, String factionId, String categoryId, String profileId) {
    SxbCompanyEconomyEquityClosureContractCompanyPortableIdRequestV1T payload =
        new SxbCompanyEconomyEquityClosureContractCompanyPortableIdRequestV1T();
    payload.setSourceModId(Objects.requireNonNull(sourceModId, "sourceModId"));
    payload.setFactionId(Objects.requireNonNull(factionId, "factionId"));
    payload.setCategoryId(Objects.requireNonNull(categoryId, "categoryId"));
    payload.setProfileId(Objects.requireNonNull(profileId, "profileId"));
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        CompanyEconomyEquityContractProtocolV1.request("COMPANY_PORTABLE_ID");
    request.setCompanyPortableId(payload);
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T result =
        CompanyEconomyEquityContractProtocolV1.project(request);
    String value = result.getPortableCompanyId();
    if (value == null) {
      throw new IllegalStateException("portable company id projection is missing");
    }
    return value;
  }
}
