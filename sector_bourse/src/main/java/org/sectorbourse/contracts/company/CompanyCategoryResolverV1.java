/*
 * 职责：把现有经济语义板块映射到公司目录的五个宽口径商品类别。
 * 输入/输出：稳定 sectorId 输出稳定 categoryId；未知板块归入 frontier。
 * 边界：只服务目录查询和默认显示名，不改变经济分类、公司身份或上市政策。
 * 失败语义：空板块由 Rust ABI155 直接拒绝；已知和未知板块均返回确定类别。
 */
package org.sectorbourse.contracts.company;

import java.util.Objects;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyCategoryRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** 语义板块到公司目录类别的保守映射。 */
public final class CompanyCategoryResolverV1 {
  public static final String CIVIL = "civil";
  public static final String RESOURCES = "resources";
  public static final String INDUSTRY = "industry";
  public static final String MEDICAL_RESEARCH = "medical_research";
  public static final String FRONTIER = "frontier";

  private CompanyCategoryResolverV1() {}

  /** 返回规范类别；映射与空值拒绝由 Rust ABI155 完成。 */
  public static String resolve(String sectorId) {
    SxbCompanyEconomyEquityClosureContractCompanyCategoryRequestV1T payload =
        new SxbCompanyEconomyEquityClosureContractCompanyCategoryRequestV1T();
    payload.setSectorId(Objects.requireNonNull(sectorId, "sectorId"));
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        CompanyEconomyEquityContractProtocolV1.request("COMPANY_CATEGORY");
    request.setCompanyCategory(payload);
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T result =
        CompanyEconomyEquityContractProtocolV1.project(request);
    String value = result.getCompanyCategoryId();
    if (value == null) {
      throw new IllegalStateException("company category projection is missing");
    }
    return value;
  }
}
