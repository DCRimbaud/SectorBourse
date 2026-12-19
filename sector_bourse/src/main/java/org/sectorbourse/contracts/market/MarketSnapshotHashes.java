// 规范市场哈希的共享校验与创世哨兵常量。
// requireHashRef 强制恰好 64 个小写十六进制字符；
// requireNonGenesisHashRef 额外拒绝全零创世哨兵，requireComputedHash 在计算结果命中哨兵时抛出 IllegalStateException。

package org.sectorbourse.contracts.market;

import java.util.Objects;

/** 规范市场哈希的共享校验与哨兵常量。 */
public final class MarketSnapshotHashes {
  /** 仅由首个已提交的市场基础数据或最终快照使用的哨兵值。 */
  public static final String GENESIS_SNAPSHOT_HASH =
      "0000000000000000000000000000000000000000000000000000000000000000";

  /** 禁止实例化。 */
  private MarketSnapshotHashes() {}

  static String requireHashRef(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.length() != 64) {
      throw new IllegalArgumentException(label + " must be a lower-case SHA-256 value");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      boolean decimalDigit = character >= '0' && character <= '9';
      boolean lowerHexLetter = character >= 'a' && character <= 'f';
      if (!decimalDigit && !lowerHexLetter) {
        throw new IllegalArgumentException(label + " must be a lower-case SHA-256 value");
      }
    }
    return value;
  }

  static String requireNonGenesisHashRef(String value, String label) {
    String checked = requireHashRef(value, label);
    if (GENESIS_SNAPSHOT_HASH.equals(checked)) {
      throw new IllegalArgumentException(label + " must not be the genesis sentinel");
    }
    return checked;
  }

  static String requireComputedHash(String value, String label) {
    String checked = requireHashRef(value, label);
    if (GENESIS_SNAPSHOT_HASH.equals(checked)) {
      throw new IllegalStateException(label + " resolved to the genesis sentinel");
    }
    return checked;
  }
}
