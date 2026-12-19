// tick 分配合约共享的确定性文本与列表校验工具。
// 校验标的名、稳定标识、十位生成标识、64 位小写 SHA-256 哈希引用的格式。
// immutableQuantities 深度判空并返回不可修改的 Quantity 列表副本。

package org.sectorbourse.contracts.market.allocation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.sectorbourse.contracts.market.Quantity;

/** tick 分配合约共享的确定性文本与列表校验。 */
final class TickAllocationContractText {
  private static final Pattern INSTRUMENT_ID = Pattern.compile("[a-z][a-z0-9_.:-]{0,63}");
  private static final Pattern STABLE_ID = Pattern.compile("[a-z][a-z0-9_.:-]{0,95}");
  private static final Pattern GENERATION_ID = Pattern.compile("[0-9]{10}");

  /** 禁止实例化。 */
  private TickAllocationContractText() {}

  static String requireInstrumentId(String value, String label) {
    return requirePattern(value, label, INSTRUMENT_ID, "instrument ID");
  }

  static String requireStableId(String value, String label) {
    return requirePattern(value, label, STABLE_ID, "stable ID");
  }

  static String requireGenerationId(String value, String label) {
    return requirePattern(value, label, GENERATION_ID, "ten-digit generation ID");
  }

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

  static List<Quantity> immutableQuantities(List<Quantity> values, String label) {
    Objects.requireNonNull(values, label);
    List<Quantity> copied = new ArrayList<Quantity>(values.size());
    for (Quantity value : values) {
      copied.add(Objects.requireNonNull(value, label + " element"));
    }
    return Collections.unmodifiableList(copied);
  }

  private static String requirePattern(
      String value, String label, Pattern pattern, String description) {
    Objects.requireNonNull(value, label);
    if (!pattern.matcher(value).matches()) {
      throw new IllegalArgumentException(label + " must be a canonical " + description);
    }
    return value;
  }
}
