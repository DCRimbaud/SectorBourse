// 公司到股票的发行链接不可变 DTO。
// 身份闭包、上市日范围与 linkHash 由 Rust ABI102 单源校验和计算。
package org.sectorbourse.contracts.equity;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Objects;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.market.InstrumentSpec;

/** 一个 NPC 公司身份与其可交易权益工具之间的不可变链接。 */
public final class EquityInstrumentLinkV1 {
  private final CompanyIdentityV1 company;
  private final InstrumentSpec instrumentSpec;
  private final long listingGameDay;
  private final String linkHash;

  /**
   * 映射一个由 Rust 校验的公司到工具链接。
   *
   * @param company 稳定的公司身份
   * @param instrumentSpec 不可变的权益规范
   * @param listingGameDay 非负的上市游戏日
   * @throws NullPointerException 如果必需的参数为 {@code null}
   */
  public EquityInstrumentLinkV1(
      CompanyIdentityV1 company,
      InstrumentSpec instrumentSpec,
      long listingGameDay,
      String linkHash) {
    this.company = Objects.requireNonNull(company, "company");
    this.instrumentSpec = Objects.requireNonNull(instrumentSpec, "instrumentSpec");
    this.listingGameDay = listingGameDay;
    this.linkHash = Objects.requireNonNull(linkHash, "linkHash");
  }

  /**
   * 返回稳定的公司身份。
   *
   * @return 公司身份
   */
  public CompanyIdentityV1 company() {
    return company;
  }

  /**
   * 返回不可变的权益工具规范。
   *
   * @return 工具规范
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "InstrumentSpec and all nested market contract values are immutable.")
  public InstrumentSpec instrumentSpec() {
    return instrumentSpec;
  }

  /**
   * 返回上市游戏日。
   *
   * @return 非负的上市游戏日
   */
  public long listingGameDay() {
    return listingGameDay;
  }

  /**
   * 返回规范的公司到工具链接哈希。
   *
   * @return 小写 SHA-256 链接哈希
   */
  public String linkHash() {
    return linkHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof EquityInstrumentLinkV1)) {
      return false;
    }
    EquityInstrumentLinkV1 that = (EquityInstrumentLinkV1) other;
    return listingGameDay == that.listingGameDay
        && company.equals(that.company)
        && instrumentSpec.equals(that.instrumentSpec);
  }

  @Override
  public int hashCode() {
    return Objects.hash(company, instrumentSpec, listingGameDay);
  }
}
