/*
 * 职责：在稳定公司身份与共享股票工具身份之间执行确定性映射，供公司工具、运行时和指数定义共同使用。
 * 边界：只处理标识前缀和长度约束，不创建 InstrumentSpec、不读取市场、不包含价格或生命周期状态。
 * 最近修改：2026-12-10。
 */
package org.sectorbourse.contracts.equity;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.company.CompanyIdentityV1;

/** 公司身份到股票工具身份的单一共享映射。 */
public final class EquityInstrumentIdentityV1 {
  private static final String PREFIX = "eq.";
  private static final int MAX_COMPANY_ID_CHARACTERS = 61;

  private EquityInstrumentIdentityV1() {}

  /**
   * 返回稳定公司身份对应的股票工具身份。
   *
   * @param company 稳定公司身份
   * @return 以 {@code eq.} 开头且不超过 64 个 ASCII 字符的工具身份
   */
  public static String forCompany(CompanyIdentityV1 company) {
    Objects.requireNonNull(company, "company");
    return forCompanyId(company.companyId());
  }

  /**
   * 从已经验证的公司身份返回稳定股票工具身份。
   *
   * @param companyId 稳定公司标识
   * @return 以 {@code eq.} 开头的股票工具身份
   */
  public static String forCompanyId(String companyId) {
    Objects.requireNonNull(companyId, "companyId");
    if (companyId.isEmpty()) {
      throw new IllegalArgumentException("companyId must not be empty");
    }
    for (int index = 0; index < companyId.length(); index++) {
      char character = companyId.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        throw new IllegalArgumentException("companyId must be visible ASCII without spaces");
      }
    }
    return PREFIX + companyId.substring(0, Math.min(MAX_COMPANY_ID_CHARACTERS, companyId.length()));
  }

  /**
   * 从可逆工具身份提取公司标识候选。
   *
   * <p>公司标识超过股票工具身份允许的 61 个字符时无法反推唯一公司，返回空值并让调用方回退到全量匹配。
   *
   * @param instrumentId 股票工具身份
   * @return 可直达公司注册表的公司标识候选
   */
  public static Optional<String> companyIdCandidate(String instrumentId) {
    String required = Objects.requireNonNull(instrumentId, "instrumentId");
    if (!required.startsWith(PREFIX)) {
      return Optional.empty();
    }
    String candidate = required.substring(PREFIX.length());
    if (candidate.isEmpty() || candidate.length() > MAX_COMPANY_ID_CHARACTERS) {
      return Optional.empty();
    }
    return Optional.of(candidate);
  }
}
