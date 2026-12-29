/*
 * 测试职责：为公司契约测试提供稳定标识文本的固定校验规则。
 * 边界：只服务测试夹具，不进入生产业务、持久化或 UI 数据路径。
 * 失败语义：空值、超长或非可移植字符直接拒绝，避免测试向量悄悄漂移。
 */
package org.sectorbourse.contracts.company;

import java.util.Objects;
import java.util.regex.Pattern;

/** 测试夹具使用的历史公司文本校验。 */
final class CompanyContractText {
  private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9_.:-]+");

  private CompanyContractText() {}

  static String requireIdentifier(String value, String label, int maximumLength) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty() || value.length() > maximumLength || !IDENTIFIER.matcher(value).matches()) {
      throw new IllegalArgumentException(label + " must be a visible stable identifier");
    }
    return value;
  }
}
