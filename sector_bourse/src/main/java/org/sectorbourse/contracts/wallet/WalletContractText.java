// 钱包合约共享的标识符校验辅助类，私有构造器保证无状态、不可实例化。
// requireIdentifier 强制输入非空、长度在 1 到上限之间、且仅含不含空格的可见 ASCII（0x21–0x7e），违规抛出
// IllegalArgumentException；optionalIdentifier 允许 null 直通以表达可选字段。

package org.sectorbourse.contracts.wallet;

import java.util.Objects;

/** 钱包合约共享的确定性标识符与金额校验。 */
final class WalletContractText {
  /** 创建一个无状态的校验辅助类。 */
  private WalletContractText() {}

  static String requireIdentifier(String value, String label, int maximumLength) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty() || value.length() > maximumLength) {
      throw new IllegalArgumentException(label + " must contain 1 to " + maximumLength + " chars");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        throw new IllegalArgumentException(label + " must contain visible ASCII without spaces");
      }
    }
    return value;
  }

  static String optionalIdentifier(String value, String label, int maximumLength) {
    return value == null ? null : requireIdentifier(value, label, maximumLength);
  }
}
