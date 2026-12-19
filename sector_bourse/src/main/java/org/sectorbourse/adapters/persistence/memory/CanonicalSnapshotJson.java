/*
 * 职责：提供 canonical runtime 快照 codec 共用的严格 JSON 文本原语。
 * 边界：只处理规范字符串、数字和字段顺序；不解释业务身份，也不修复非 canonical 输入。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** canonical runtime 快照 codec 共用的严格 JSON 文本原语。 */
final class CanonicalSnapshotJson {
  private CanonicalSnapshotJson() {}

  static void appendString(StringBuilder result, String key, String value, boolean first) {
    appendKey(result, key, first);
    appendStringValue(result, value);
  }

  static void appendLong(StringBuilder result, String key, long value, boolean first) {
    appendKey(result, key, first);
    result.append(value);
  }

  static void appendInt(StringBuilder result, String key, int value, boolean first) {
    appendKey(result, key, first);
    result.append(value);
  }

  static void appendBoolean(StringBuilder result, String key, boolean value, boolean first) {
    appendKey(result, key, first);
    result.append(value ? "true" : "false");
  }

  static void appendNullableString(StringBuilder result, String key, String value, boolean first) {
    appendKey(result, key, first);
    if (value == null) {
      result.append("null");
    } else {
      appendStringValue(result, value);
    }
  }

  static void appendNullableLong(StringBuilder result, String key, Long value, boolean first) {
    appendKey(result, key, first);
    result.append(value == null ? "null" : value.toString());
  }

  static void appendNullableInt(StringBuilder result, String key, Integer value, boolean first) {
    appendKey(result, key, first);
    result.append(value == null ? "null" : value.toString());
  }

  static void appendKey(StringBuilder result, String key, boolean first) {
    if (!first) {
      result.append(',');
    }
    appendStringValue(result, key);
    result.append(':');
  }

  static void appendStringValue(StringBuilder result, String value) {
    Objects.requireNonNull(value, "value");
    result.append('"');
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x20 || character > 0x7e) {
        throw new IllegalArgumentException("snapshot strings must be visible ASCII");
      }
      if (character == '"' || character == '\\') {
        result.append('\\').append(character);
      } else {
        result.append(character);
      }
    }
    result.append('"');
  }

  static void requireExactKeys(Map<String, Object> object, Set<String> expected, String label) {
    Objects.requireNonNull(object, "object");
    Objects.requireNonNull(expected, "expected");
    if (object.size() != expected.size() || !object.keySet().equals(expected)) {
      Set<String> missing = new HashSet<String>(expected);
      missing.removeAll(object.keySet());
      Set<String> unknown = new HashSet<String>(object.keySet());
      unknown.removeAll(expected);
      throw new IllegalArgumentException(
          label + " schema mismatch, missing=" + missing + ", unknown=" + unknown);
    }
  }

  static Set<String> keys(String... values) {
    Set<String> result = new HashSet<String>();
    for (String value : values) {
      if (!result.add(value)) {
        throw new IllegalArgumentException("duplicate schema key");
      }
    }
    return result;
  }

  static String requireString(Object value, String label) {
    if (!(value instanceof String)) {
      throw new IllegalArgumentException(label + " must be a string");
    }
    return (String) value;
  }

  static String optionalString(Object value, String label) {
    return value == null ? null : requireString(value, label);
  }

  static long requireLong(Object value, String label) {
    if (!(value instanceof Long)) {
      throw new IllegalArgumentException(label + " must be an integer");
    }
    return ((Long) value).longValue();
  }

  static Long optionalLong(Object value, String label) {
    return value == null ? null : Long.valueOf(requireLong(value, label));
  }

  static int requireInt(Object value, String label) {
    long number = requireLong(value, label);
    if (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) {
      throw new IllegalArgumentException(label + " is outside integer range");
    }
    return (int) number;
  }

  static Integer optionalInt(Object value, String label) {
    return value == null ? null : Integer.valueOf(requireInt(value, label));
  }

  static boolean requireBoolean(Object value, String label) {
    if (!(value instanceof Boolean)) {
      throw new IllegalArgumentException(label + " must be a boolean");
    }
    return ((Boolean) value).booleanValue();
  }

  static List<Object> requireArray(Object value, String label) {
    if (!(value instanceof List)) {
      throw new IllegalArgumentException(label + " must be an array");
    }
    return StrictJson.asArray(value);
  }

  static Map<String, Object> requireObject(Object value, String label) {
    if (!(value instanceof Map)) {
      throw new IllegalArgumentException(label + " must be an object");
    }
    return StrictJson.asObject(value);
  }
}
