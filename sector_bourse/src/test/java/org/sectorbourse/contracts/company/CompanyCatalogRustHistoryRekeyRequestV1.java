/*
 * 职责：组合公司目录 Rust HISTORY 重键所需的原始子载荷与完整映射。
 * 边界：只承载不可变输入，不调用原生层、不解释响应、不发布存档。
 * 失败语义：缺 live 快照、映射为空指针或载荷为空字符串时拒绝构造。
 */
package org.sectorbourse.contracts.company;

import java.util.Objects;

/** 一次 Rust HISTORY 公司目录重键请求的不可变值。 */
public final class CompanyCatalogRustHistoryRekeyRequestV1 {
  private final String liveRuntimeJson;
  private final String productCatalogJson;
  private final String productQuoteJson;
  private final String fundBookJson;
  private final String fundRuntimeJson;
  private final String dividendRuntimeJson;
  private final CompanyCatalogRustRekeyMappingV1 mapping;

  /**
   * 创建完整重键请求；未存在的可选子载荷必须为 {@code null}。
   *
   * @param liveRuntimeJson 已提交的 Rust live 快照 JSON
   * @param productCatalogJson 可选 canonical 产品目录
   * @param productQuoteJson 可选 canonical 商品报价快照
   * @param fundBookJson 可选 legacy 基金状态书
   * @param fundRuntimeJson 可选 canonical 基金 runtime
   * @param dividendRuntimeJson 可选 canonical 分红 runtime
   * @param mapping 完整公司目录重键映射
   */
  public CompanyCatalogRustHistoryRekeyRequestV1(
      String liveRuntimeJson,
      String productCatalogJson,
      String productQuoteJson,
      String fundBookJson,
      String fundRuntimeJson,
      String dividendRuntimeJson,
      CompanyCatalogRustRekeyMappingV1 mapping) {
    this.liveRuntimeJson = requirePayload(liveRuntimeJson, "liveRuntimeJson");
    this.productCatalogJson = optionalPayload(productCatalogJson, "productCatalogJson");
    this.productQuoteJson = optionalPayload(productQuoteJson, "productQuoteJson");
    this.fundBookJson = optionalPayload(fundBookJson, "fundBookJson");
    this.fundRuntimeJson = optionalPayload(fundRuntimeJson, "fundRuntimeJson");
    this.dividendRuntimeJson = optionalPayload(dividendRuntimeJson, "dividendRuntimeJson");
    this.mapping = Objects.requireNonNull(mapping, "mapping");
  }

  public String liveRuntimeJson() {
    return liveRuntimeJson;
  }

  public String productCatalogJson() {
    return productCatalogJson;
  }

  public String productQuoteJson() {
    return productQuoteJson;
  }

  public String fundBookJson() {
    return fundBookJson;
  }

  public String fundRuntimeJson() {
    return fundRuntimeJson;
  }

  public String dividendRuntimeJson() {
    return dividendRuntimeJson;
  }

  public CompanyCatalogRustRekeyMappingV1 mapping() {
    return mapping;
  }

  private static String requirePayload(String value, String field) {
    Objects.requireNonNull(value, field);
    if (value.isEmpty()) {
      throw new IllegalArgumentException(field + " must not be empty");
    }
    return value;
  }

  private static String optionalPayload(String value, String field) {
    return value == null ? null : requirePayload(value, field);
  }
}
