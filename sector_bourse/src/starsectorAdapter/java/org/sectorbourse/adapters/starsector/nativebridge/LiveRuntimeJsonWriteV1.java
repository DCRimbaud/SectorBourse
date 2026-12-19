/*
 * 职责：把 null、String、Boolean、Long、Integer、Map 和 List 编码为确定性紧凑 JSON。
 * 输入输出：调用方提供受控值树，输出保持条目迭代顺序的 UTF-16 JSON 文本。
 * 边界：不解析 JSON、不读取业务对象、不排序 Map，也不捕获调用方传入的任意对象字段。
 * 失败语义：非字符串对象键或未支持的值类型立即抛出 IllegalArgumentException。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.List;
import java.util.Map;

/** nativebridge 请求和规范哈希输入共用的确定性 JSON 编码器。 */
public final class LiveRuntimeJsonWriteV1 {
  private LiveRuntimeJsonWriteV1() {}

  public static String write(Object value) {
    StringBuilder output = new StringBuilder();
    append(output, value);
    return output.toString();
  }

  private static void append(StringBuilder output, Object value) {
    if (value == null) {
      output.append("null");
    } else if (value instanceof String) {
      appendString(output, (String) value);
    } else if (value instanceof Boolean || value instanceof Long || value instanceof Integer) {
      output.append(value);
    } else if (value instanceof Map) {
      appendObject(output, (Map<?, ?>) value);
    } else if (value instanceof List) {
      appendArray(output, (List<?>) value);
    } else {
      throw new IllegalArgumentException("unsupported JSON value type: " + value.getClass());
    }
  }

  private static void appendObject(StringBuilder output, Map<?, ?> value) {
    output.append('{');
    boolean first = true;
    for (Map.Entry<?, ?> entry : value.entrySet()) {
      if (!(entry.getKey() instanceof String)) {
        throw new IllegalArgumentException("JSON object keys must be strings");
      }
      if (!first) {
        output.append(',');
      }
      first = false;
      appendString(output, (String) entry.getKey());
      output.append(':');
      append(output, entry.getValue());
    }
    output.append('}');
  }

  private static void appendArray(StringBuilder output, List<?> values) {
    output.append('[');
    for (int index = 0; index < values.size(); index++) {
      if (index > 0) {
        output.append(',');
      }
      append(output, values.get(index));
    }
    output.append(']');
  }

  private static void appendString(StringBuilder output, String value) {
    output.append('"');
    for (int index = 0; index < value.length(); index++) {
      char current = value.charAt(index);
      switch (current) {
        case '"':
          output.append("\\\"");
          break;
        case '\\':
          output.append("\\\\");
          break;
        case '\b':
          output.append("\\b");
          break;
        case '\f':
          output.append("\\f");
          break;
        case '\n':
          output.append("\\n");
          break;
        case '\r':
          output.append("\\r");
          break;
        case '\t':
          output.append("\\t");
          break;
        default:
          if (current < 0x20) {
            appendUnicodeEscape(output, current);
          } else {
            output.append(current);
          }
      }
    }
    output.append('"');
  }

  private static void appendUnicodeEscape(StringBuilder output, char value) {
    output.append("\\u");
    for (int shift = 12; shift >= 0; shift -= 4) {
      output.append("0123456789abcdef".charAt((value >> shift) & 0xf));
    }
  }
}
