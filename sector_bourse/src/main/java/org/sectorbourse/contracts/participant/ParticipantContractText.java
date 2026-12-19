// 聚合参与者契约共享的确定性字段校验：品种与稳定标识、十位生成号、小写 SHA-256 引用、单位区间比率。
// 不变量：标识符仅允许小写字母、数字与下划线、点、冒号、连字符，且首字符必须为小写字母。
// 类别列表校验要求非空、无重复且按枚举顺序排列，返回不可修改副本。
// 失败语义：所有违规均抛出 IllegalArgumentException，不做静默修正或截断。

package org.sectorbourse.contracts.participant;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.market.RatePpm;

/** 针对聚合参与者契约的共享确定性校验。 */
final class ParticipantContractText {
  /** 阻止实例化。 */
  private ParticipantContractText() {}

  static String requireInstrumentId(String value, String label) {
    return requireLowerIdentifier(value, label, 64, "instrument ID");
  }

  static String requireStableId(String value, String label) {
    return requireLowerIdentifier(value, label, 96, "stable ID");
  }

  static String requireGenerationId(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.length() != 10) {
      throw new IllegalArgumentException(label + " must be a canonical ten-digit generation ID");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < '0' || character > '9') {
        throw new IllegalArgumentException(label + " must be a canonical ten-digit generation ID");
      }
    }
    return value;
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

  static RatePpm requireUnitInterval(RatePpm value, String label) {
    Objects.requireNonNull(value, label);
    if (value.ppm() < 0L || value.ppm() > RatePpm.UNIT_INTERVAL_MAX_PPM) {
      throw new IllegalArgumentException(label + " must be in [0, 1000000]");
    }
    return value;
  }

  static List<ParticipantClassV1> immutableClasses(List<ParticipantClassV1> values, String label) {
    Objects.requireNonNull(values, label);
    if (values.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be empty");
    }
    List<ParticipantClassV1> copied = new ArrayList<ParticipantClassV1>(values.size());
    ParticipantClassV1 previous = null;
    for (ParticipantClassV1 value : values) {
      ParticipantClassV1 checked = Objects.requireNonNull(value, label + " element");
      if (previous != null && checked.ordinal() <= previous.ordinal()) {
        throw new IllegalArgumentException(label + " must be unique and class ordered");
      }
      copied.add(checked);
      previous = checked;
    }
    return Collections.unmodifiableList(copied);
  }

  static void requireNonNegative(long value, String label) {
    if (value < 0L) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
  }

  private static String requireLowerIdentifier(
      String value, String label, int maximumLength, String description) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty()
        || value.length() > maximumLength
        || value.charAt(0) < 'a'
        || value.charAt(0) > 'z') {
      throw new IllegalArgumentException(label + " must be a canonical " + description);
    }
    for (int index = 1; index < value.length(); index++) {
      char character = value.charAt(index);
      boolean lowerAlpha = character >= 'a' && character <= 'z';
      boolean decimalDigit = character >= '0' && character <= '9';
      boolean punctuation =
          character == '_' || character == '.' || character == ':' || character == '-';
      if (!lowerAlpha && !decimalDigit && !punctuation) {
        throw new IllegalArgumentException(label + " must be a canonical " + description);
      }
    }
    return value;
  }
}
