// 经济契约共用的包私有文本校验与规范化工具，集中标识符长度上限、控制字符与空白规则。
// normalizeToken 以 Locale.ROOT 小写化保证跨区域设置稳定；stableSectorId 额外强制首字母加稳定字符集。
// normalizedTokens/stableTokens 输出去重后的不可变有序列表，使哈希与匹配结果与输入顺序无关。
// 所有失败以 NullPointerException 或 IllegalArgumentException 抛出，字段名随异常携带以便定位。

package org.sectorbourse.contracts.economy;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** 经济契约的包私有校验与规范化辅助工具。 */
final class EconomyContractText {
  private static final int MAX_IDENTIFIER_LENGTH = 256;
  private static final int MAX_DISPLAY_NAME_LENGTH = 512;
  private static final Pattern STABLE_SECTOR_ID = Pattern.compile("[a-z][a-z0-9_.:-]{0,127}");

  /** 阻止实例化。 */
  private EconomyContractText() {}

  static String requireIdentifier(String value, String field) {
    return requireText(value, field, MAX_IDENTIFIER_LENGTH);
  }

  static Optional<String> requireOptionalDisplayName(Optional<String> value, String field) {
    Objects.requireNonNull(value, field);
    if (!value.isPresent()) {
      return Optional.empty();
    }
    return Optional.of(requireText(value.get(), field, MAX_DISPLAY_NAME_LENGTH));
  }

  static OptionalLong requireOptionalQuantity(OptionalLong value, String field) {
    return Objects.requireNonNull(value, field);
  }

  static String normalizeToken(String value, String field) {
    return requireIdentifier(value, field).toLowerCase(Locale.ROOT);
  }

  static String requireStableSectorId(String value, String field) {
    String normalized = normalizeToken(value, field);
    if (!STABLE_SECTOR_ID.matcher(normalized).matches()) {
      throw new IllegalArgumentException(
          field + " must start with a letter and contain only stable sector characters");
    }
    return normalized;
  }

  static List<String> normalizedTokens(Collection<String> values, String field) {
    Objects.requireNonNull(values, field);
    TreeSet<String> ordered = new TreeSet<String>();
    for (String value : values) {
      ordered.add(normalizeToken(value, field));
    }
    return Collections.unmodifiableList(new ArrayList<String>(ordered));
  }

  static List<String> stableTokens(Collection<String> values, String field) {
    Objects.requireNonNull(values, field);
    TreeSet<String> ordered = new TreeSet<String>();
    for (String value : values) {
      ordered.add(requireIdentifier(value, field));
    }
    return Collections.unmodifiableList(new ArrayList<String>(ordered));
  }

  private static String requireText(String value, String field, int maxLength) {
    Objects.requireNonNull(value, field);
    String trimmed = value.trim();
    if (trimmed.isEmpty()) {
      throw new IllegalArgumentException(field + " must not be blank");
    }
    if (trimmed.length() > maxLength) {
      throw new IllegalArgumentException(field + " exceeds " + maxLength + " characters");
    }
    for (int index = 0; index < trimmed.length(); index++) {
      if (Character.isISOControl(trimmed.charAt(index))) {
        throw new IllegalArgumentException(field + " must not contain control characters");
      }
    }
    return trimmed;
  }
}
