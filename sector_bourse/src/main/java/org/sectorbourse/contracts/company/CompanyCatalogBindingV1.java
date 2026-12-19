/*
 * 职责：记录旧公司业务键到可移植目录编号的不可变兼容绑定。
 * 边界：不替代账本、订单或工具主键，不创建公司生命周期，也不改变经济状态。
 * 失败语义：任一编号非法时拒绝构造，避免持久化半稳定映射。
 * 最近修改：2026-12-12。
 */
package org.sectorbourse.contracts.company;

import java.util.Objects;

/** 旧公司键到 portable catalog 编号的兼容绑定。 */
public final class CompanyCatalogBindingV1 {
  private final String legacyCompanyId;
  private final String portableCompanyId;

  /** 创建一条经过词法校验的绑定。 */
  public CompanyCatalogBindingV1(String legacyCompanyId, String portableCompanyId) {
    this.legacyCompanyId = requireLegacyId(legacyCompanyId);
    this.portableCompanyId = requirePortableId(portableCompanyId);
  }

  public String legacyCompanyId() {
    return legacyCompanyId;
  }

  public String portableCompanyId() {
    return portableCompanyId;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CompanyCatalogBindingV1)) {
      return false;
    }
    CompanyCatalogBindingV1 that = (CompanyCatalogBindingV1) other;
    return legacyCompanyId.equals(that.legacyCompanyId)
        && portableCompanyId.equals(that.portableCompanyId);
  }

  @Override
  public int hashCode() {
    return Objects.hash(legacyCompanyId, portableCompanyId);
  }

  private static String requireLegacyId(String value) {
    Objects.requireNonNull(value, "legacyCompanyId");
    if (value.isEmpty() || value.length() > 128) {
      throw new IllegalArgumentException("legacyCompanyId must contain 1 to 128 characters");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        throw new IllegalArgumentException("legacyCompanyId must be visible ASCII without spaces");
      }
    }
    return value;
  }

  private static String requirePortableId(String value) {
    Objects.requireNonNull(value, "portableCompanyId");
    if (!value.matches("company\\.v1\\.[0-9a-f]{64}")) {
      throw new IllegalArgumentException("portableCompanyId must be company.v1 plus SHA-256");
    }
    return value;
  }
}
