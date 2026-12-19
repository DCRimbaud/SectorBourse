/*
 * 职责：把现有经济语义板块映射到公司目录的五个宽口径商品类别。
 * 输入/输出：稳定 sectorId 输出稳定 categoryId；未知板块归入 frontier。
 * 边界：只服务目录查询和默认显示名，不改变经济分类、公司身份或上市政策。
 * 失败语义：空板块直接拒绝；已知和未知板块都必须得到确定结果。
 * 最近修改：2026-12-07。
 */
package org.sectorbourse.contracts.company;

import java.util.Locale;
import java.util.Objects;

/** 语义板块到公司目录类别的保守映射。 */
public final class CompanyCategoryResolverV1 {
  public static final String CIVIL = "civil";
  public static final String RESOURCES = "resources";
  public static final String INDUSTRY = "industry";
  public static final String MEDICAL_RESEARCH = "medical_research";
  public static final String FRONTIER = "frontier";

  private CompanyCategoryResolverV1() {}

  /** 返回规范类别；未知板块进入 frontier。 */
  public static String resolve(String sectorId) {
    String value = Objects.requireNonNull(sectorId, "sectorId").trim().toLowerCase(Locale.ROOT);
    if (value.isEmpty()) {
      throw new IllegalArgumentException("sectorId must not be empty");
    }
    if (CIVIL.equals(value)
        || RESOURCES.equals(value)
        || INDUSTRY.equals(value)
        || MEDICAL_RESEARCH.equals(value)
        || FRONTIER.equals(value)) {
      return value;
    }
    if ("agriculture".equals(value)
        || "aquaculture".equals(value)
        || "consumer_goods".equals(value)
        || "commercial_services".equals(value)
        || "logistics".equals(value)
        || "population".equals(value)) {
      return CIVIL;
    }
    if ("mining".equals(value) || "refining".equals(value) || "energy_processing".equals(value)) {
      return RESOURCES;
    }
    if ("heavy_industry".equals(value)
        || "defense".equals(value)
        || "planetary_infrastructure".equals(value)) {
      return INDUSTRY;
    }
    if ("life_sciences".equals(value) || "research_services".equals(value)) {
      return MEDICAL_RESEARCH;
    }
    return FRONTIER;
  }
}
