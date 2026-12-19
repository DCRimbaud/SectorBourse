// 市场模式值的共享文本校验工具：合约 ID、代码、代次 ID、事件标签等。
// 事件标签最多 64 个且必须严格按 ASCII 升序排列，immutableEventTags 返回不可修改副本。
// 全部方法为包私有静态，校验失败抛出 IllegalArgumentException。

package org.sectorbourse.contracts.market;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/** 用于不可变市场模式值的共享确定性文本校验。 */
final class MarketContractText {
  private static final int MAX_EVENT_TAGS = 64;
  private static final Pattern DISPLAY_NAME_KEY =
      Pattern.compile("sxb\\.[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*){2,}");

  /** 创建一个无状态的校验辅助器。 */
  private MarketContractText() {}

  static String requireInstrumentId(String value, String label) {
    return requireLowerIdentifier(value, label, 64, "instrument ID");
  }

  static String requireCode(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty() || value.length() > 16 || !isUpperAlpha(value.charAt(0))) {
      throw new IllegalArgumentException(label + " must be a canonical upper-case instrument code");
    }
    for (int index = 1; index < value.length(); index++) {
      char character = value.charAt(index);
      if (!isUpperAlpha(character) && !isDecimalDigit(character) && !isCodePunctuation(character)) {
        throw new IllegalArgumentException(
            label + " must be a canonical upper-case instrument code");
      }
    }
    return value;
  }

  static String requireDisplayNameKey(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.length() > 128 || !DISPLAY_NAME_KEY.matcher(value).matches()) {
      throw new IllegalArgumentException(label + " must be a canonical display-name key");
    }
    return value;
  }

  static String requireStableId(String value, String label) {
    return requireLowerIdentifier(value, label, 96, "generic stable ID");
  }

  static String requireGenerationId(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.length() != 10) {
      throw new IllegalArgumentException(label + " must be a canonical ten-digit generation ID");
    }
    for (int index = 0; index < value.length(); index++) {
      if (!isDecimalDigit(value.charAt(index))) {
        throw new IllegalArgumentException(label + " must be a canonical ten-digit generation ID");
      }
    }
    return value;
  }

  static String requireEventTag(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty() || value.length() > 48 || !isUpperAlpha(value.charAt(0))) {
      throw new IllegalArgumentException(label + " must be a canonical event tag");
    }
    for (int index = 1; index < value.length(); index++) {
      char character = value.charAt(index);
      if (!isUpperAlpha(character) && !isDecimalDigit(character) && character != '_') {
        throw new IllegalArgumentException(label + " must be a canonical event tag");
      }
    }
    return value;
  }

  static List<String> immutableEventTags(List<String> values) {
    Objects.requireNonNull(values, "eventTags");
    if (values.size() > MAX_EVENT_TAGS) {
      throw new IllegalArgumentException("eventTags must contain at most 64 entries");
    }
    List<String> copied = new ArrayList<String>(values.size());
    String previous = null;
    int index = 0;
    for (String value : values) {
      String checked = requireEventTag(value, "eventTags[" + index + "]");
      if (previous != null && previous.compareTo(checked) >= 0) {
        throw new IllegalArgumentException("eventTags must be strictly ASCII ascending");
      }
      copied.add(checked);
      previous = checked;
      index++;
    }
    return Collections.unmodifiableList(copied);
  }

  private static String requireLowerIdentifier(
      String value, String label, int maximumLength, String description) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty() || value.length() > maximumLength || !isLowerAlpha(value.charAt(0))) {
      throw new IllegalArgumentException(label + " must be a canonical " + description);
    }
    for (int index = 1; index < value.length(); index++) {
      char character = value.charAt(index);
      if (!isLowerAlpha(character)
          && !isDecimalDigit(character)
          && !isIdentifierPunctuation(character)) {
        throw new IllegalArgumentException(label + " must be a canonical " + description);
      }
    }
    return value;
  }

  private static boolean isLowerAlpha(char value) {
    return value >= 'a' && value <= 'z';
  }

  private static boolean isUpperAlpha(char value) {
    return value >= 'A' && value <= 'Z';
  }

  private static boolean isDecimalDigit(char value) {
    return value >= '0' && value <= '9';
  }

  private static boolean isIdentifierPunctuation(char value) {
    return value == '_' || value == '.' || value == ':' || value == '-';
  }

  private static boolean isCodePunctuation(char value) {
    return value == '.' || value == '_' || value == '-';
  }
}
