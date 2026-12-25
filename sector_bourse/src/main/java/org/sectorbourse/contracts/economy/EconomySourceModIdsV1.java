// 一次经济读取中观察到的源模组标识符不可变 DTO。
// 空白与 unknown 过滤、去重、字典序排序由 Rust ABI155 单源完成；Java 只映射结果。

package org.sectorbourse.contracts.economy;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractEconomySourceModIdsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** 在一次经济读取中观察到的稳定源模组标识符。 */
public final class EconomySourceModIdsV1 {
  private static final String UNKNOWN = "unknown";

  private final List<String> values;

  private EconomySourceModIdsV1(List<String> values) {
    this.values = values;
  }

  /**
   * 规范化源模组标识符。
   *
   * @param sourceModIds 来自行业和商品规范的原始标识符
   * @return 不可变的已排序去重标识符，不含 null、空白或未知值
   * @throws NullPointerException 如果集合为 {@code null}
   */
  public static EconomySourceModIdsV1 of(Collection<String> sourceModIds) {
    Objects.requireNonNull(sourceModIds, "sourceModIds");
    List<String> values = new ArrayList<String>();
    for (String value : sourceModIds) {
      if (value != null) {
        values.add(value);
      }
    }
    SxbCompanyEconomyEquityClosureContractEconomySourceModIdsRequestV1T payload =
        new SxbCompanyEconomyEquityClosureContractEconomySourceModIdsRequestV1T();
    payload.setSourceModIds(values.toArray(new String[0]));
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1.request(
            "ECONOMY_SOURCE_MOD_IDS");
    request.setEconomySourceModIds(payload);
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T result =
        org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1.project(request);
    String[] projected = result.getSourceModIds();
    if (projected == null) {
      throw new IllegalStateException("economy source mod ids projection is missing");
    }
    List<String> canonical = new ArrayList<String>(projected.length);
    for (String value : projected) {
      canonical.add(Objects.requireNonNull(value, "sourceModId"));
    }
    return new EconomySourceModIdsV1(Collections.unmodifiableList(canonical));
  }

  /**
   * 返回规范化后的源模组标识符。
   *
   * @return 不可变的已排序标识符
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The list is normalized, copied, and unmodifiable.")
  public List<String> values() {
    return values;
  }

  /**
   * 返回规范化标识符的数量。
   *
   * @return 不同源模组的数量
   */
  public int count() {
    return values.size();
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || (other instanceof EconomySourceModIdsV1
            && values.equals(((EconomySourceModIdsV1) other).values));
  }

  @Override
  public int hashCode() {
    return values.hashCode();
  }
}
