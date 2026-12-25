/* 测试夹具专用：旧公司契约测试的标识文本校验，不属于生产路径。 */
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
