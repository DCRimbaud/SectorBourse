// 运行时快照契约共享的文本校验工具，包私有且禁止实例化。
// requireIdentifier 校验非空、不超过给定长度上限且全部为可见 ASCII（0x21-0x7e，无空格）；
// requireSha256 校验恰好 64 个小写十六进制字符；不满足时抛出 IllegalArgumentException。

package org.sectorbourse.contracts.runtime;

import java.util.Objects;

/** 针对运行时快照契约的共享可见 ASCII 校验。 */
final class RuntimeSnapshotText {
  private RuntimeSnapshotText() {}

  static String requireIdentifier(String value, String label, int maximumLength) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty() || value.length() > maximumLength) {
      throw new IllegalArgumentException(label + " length is invalid");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        throw new IllegalArgumentException(label + " must be visible ASCII without spaces");
      }
    }
    return value;
  }

  static String requireSha256(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.length() != 64) {
      throw new IllegalArgumentException(label + " must contain 64 lower-case hex digits");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
        throw new IllegalArgumentException(label + " must contain 64 lower-case hex digits");
      }
    }
    return value;
  }
}
