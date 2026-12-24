/*
 * 职责：在 Starsector 宿主设置边界读取合并 settings JSON 的显式标量字段。
 * 边界：只服务宿主配置到 typed ABI 请求的薄映射，不解析 live 协议、存档或业务载荷。
 * 失败语义：重复 key、浮点、非法转义和超深嵌套均 fail-closed。
 */
package org.sectorbourse.adapters.starsector.settings;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Starsector 合并设置 JSON 的最小严格宿主解析器。 */
public final class StarsectorMergedSettingsJsonV1 {
  /** parser 接受的最大对象/数组递归深度。 */
  private static final int MAX_DEPTH = 64;

  /** 创建无状态 parser 辅助实例。 */
  private StarsectorMergedSettingsJsonV1() {}

  /**
   * 解析一个严格 JSON 值。
   *
   * @param source 精确 JSON 文本
   * @return map、list、string、long、boolean 或 {@code null}
   * @throws NullPointerException {@code source} 为 {@code null} 时抛出
   * @throws IllegalArgumentException 文档重复、格式错误或越界时抛出
   */
  public static Object parse(String source) {
    if (source == null) {
      throw new NullPointerException("source");
    }
    Parser parser = new Parser(source);
    Object value = parser.parseValue();
    parser.skipWhitespace();
    if (!parser.atEnd()) {
      throw parser.failure("trailing content");
    }
    return value;
  }

  /**
   * 解析一个严格 JSON object。
   *
   * @param source 精确 JSON object 文本
   * @return 可变且保留插入顺序的对象树
   * @throws NullPointerException {@code source} 为 {@code null} 时抛出
   * @throws IllegalArgumentException 文档不是单个严格 object 时抛出
   */
  public static Map<String, Object> parseObject(String source) {
    Object value = parse(source);
    if (!(value instanceof Map)) {
      throw new IllegalArgumentException("canonical persistence document must be an object");
    }
    return asObject(value);
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> asObject(Object value) {
    if (!(value instanceof Map)) {
      throw new IllegalArgumentException("expected JSON object");
    }
    return (Map<String, Object>) value;
  }

  @SuppressWarnings("unchecked")
  static List<Object> asArray(Object value) {
    if (!(value instanceof List)) {
      throw new IllegalArgumentException("expected JSON array");
    }
    return (List<Object>) value;
  }

  /** 使用严格 JSON 文法的递归下降 parser。 */
  private static final class Parser {
    /** 精确源文本。 */
    private final String source;

    /** 当前 UTF-16 索引。 */
    private int index;

    /** 当前对象/数组递归深度。 */
    private int depth;

    Parser(String source) {
      this.source = source;
    }

    Object parseValue() {
      skipWhitespace();
      if (atEnd()) {
        throw failure("expected value");
      }
      char current = source.charAt(index);
      if (current == '{') {
        return parseObjectValue();
      }
      if (current == '[') {
        return parseArrayValue();
      }
      if (current == '"') {
        return parseStringValue();
      }
      if (current == 't') {
        parseLiteral("true");
        return Boolean.TRUE;
      }
      if (current == 'f') {
        parseLiteral("false");
        return Boolean.FALSE;
      }
      if (current == 'n') {
        parseLiteral("null");
        return null;
      }
      if (current == '-' || (current >= '0' && current <= '9')) {
        return Long.valueOf(parseInteger());
      }
      throw failure("unsupported value");
    }

    private Map<String, Object> parseObjectValue() {
      enterDepth();
      expect('{');
      LinkedHashMap<String, Object> result = new LinkedHashMap<String, Object>();
      skipWhitespace();
      if (consume('}')) {
        depth--;
        return result;
      }
      while (true) {
        skipWhitespace();
        if (atEnd() || source.charAt(index) != '"') {
          throw failure("expected object key");
        }
        String key = parseStringValue();
        if (result.containsKey(key)) {
          throw failure("duplicate object key: " + key);
        }
        skipWhitespace();
        expect(':');
        result.put(key, parseValue());
        skipWhitespace();
        if (consume('}')) {
          depth--;
          return result;
        }
        expect(',');
      }
    }

    private List<Object> parseArrayValue() {
      enterDepth();
      expect('[');
      List<Object> result = new ArrayList<Object>();
      skipWhitespace();
      if (consume(']')) {
        depth--;
        return result;
      }
      while (true) {
        result.add(parseValue());
        skipWhitespace();
        if (consume(']')) {
          depth--;
          return result;
        }
        expect(',');
      }
    }

    /** 进入一层嵌套对象或数组，并拒绝病态深度输入。 */
    private void enterDepth() {
      depth++;
      if (depth > MAX_DEPTH) {
        throw failure("maximum JSON nesting depth exceeded");
      }
    }

    private String parseStringValue() {
      expect('"');
      StringBuilder result = new StringBuilder();
      while (!atEnd()) {
        char current = source.charAt(index++);
        if (current == '"') {
          return result.toString();
        }
        if (current == '\\') {
          result.append(parseEscapeValue());
        } else {
          if (current < 0x20) {
            throw failure("unescaped control character in string");
          }
          if (Character.isHighSurrogate(current)) {
            if (atEnd() || !Character.isLowSurrogate(source.charAt(index))) {
              throw failure("unpaired high surrogate in string");
            }
            result.append(current);
            result.append(source.charAt(index++));
            continue;
          }
          if (Character.isLowSurrogate(current)) {
            throw failure("unpaired low surrogate in string");
          }
          result.append(current);
        }
      }
      throw failure("unterminated string");
    }

    private String parseEscapeValue() {
      if (atEnd()) {
        throw failure("unterminated escape");
      }
      char escaped = source.charAt(index++);
      switch (escaped) {
        case '"':
          return "\"";
        case '\\':
          return "\\";
        case '/':
          return "/";
        case 'b':
          return "\b";
        case 'f':
          return "\f";
        case 'n':
          return "\n";
        case 'r':
          return "\r";
        case 't':
          return "\t";
        case 'u':
          return parseUnicodeEscape();
        default:
          throw failure("invalid string escape");
      }
    }

    private String parseUnicodeEscape() {
      char first = parseUnicodeCodeUnit();
      if (Character.isHighSurrogate(first)) {
        if (index + 1 >= source.length()
            || source.charAt(index) != '\\'
            || source.charAt(index + 1) != 'u') {
          throw failure("high surrogate must be followed by a unicode low surrogate");
        }
        index += 2;
        char second = parseUnicodeCodeUnit();
        if (!Character.isLowSurrogate(second)) {
          throw failure("high surrogate must be followed by a unicode low surrogate");
        }
        return new String(new char[] {first, second});
      }
      if (Character.isLowSurrogate(first)) {
        throw failure("unpaired low surrogate in unicode escape");
      }
      return String.valueOf(first);
    }

    private char parseUnicodeCodeUnit() {
      if (index + 4 > source.length()) {
        throw failure("truncated unicode escape");
      }
      int value = 0;
      for (int digit = 0; digit < 4; digit++) {
        int hex = asciiHexValue(source.charAt(index++));
        if (hex < 0) {
          throw failure("invalid unicode escape");
        }
        value = (value << 4) | hex;
      }
      return (char) value;
    }

    private static int asciiHexValue(char value) {
      if (value >= '0' && value <= '9') {
        return value - '0';
      }
      if (value >= 'a' && value <= 'f') {
        return value - 'a' + 10;
      }
      if (value >= 'A' && value <= 'F') {
        return value - 'A' + 10;
      }
      return -1;
    }

    private long parseInteger() {
      int start = index;
      if (source.charAt(index) == '-') {
        index++;
        if (atEnd()) {
          throw failure("truncated integer");
        }
      }
      if (source.charAt(index) == '0') {
        index++;
        if (!atEnd() && Character.isDigit(source.charAt(index))) {
          throw failure("leading zero in integer");
        }
      } else {
        if (source.charAt(index) < '1' || source.charAt(index) > '9') {
          throw failure("invalid integer");
        }
        while (!atEnd() && Character.isDigit(source.charAt(index))) {
          index++;
        }
      }
      if (!atEnd()
          && (source.charAt(index) == '.'
              || source.charAt(index) == 'e'
              || source.charAt(index) == 'E')) {
        throw failure("canonical documents require integer numbers");
      }
      try {
        return Long.parseLong(source.substring(start, index));
      } catch (NumberFormatException exception) {
        throw failure("integer is outside long range");
      }
    }

    private void parseLiteral(String literal) {
      if (!source.startsWith(literal, index)) {
        throw failure("expected " + literal);
      }
      index += literal.length();
    }

    private void expect(char expected) {
      skipWhitespace();
      if (atEnd() || source.charAt(index) != expected) {
        throw failure("expected '" + expected + "'");
      }
      index++;
    }

    private boolean consume(char expected) {
      if (!atEnd() && source.charAt(index) == expected) {
        index++;
        return true;
      }
      return false;
    }

    void skipWhitespace() {
      while (!atEnd()) {
        char current = source.charAt(index);
        if (current != ' ' && current != '\n' && current != '\r' && current != '\t') {
          break;
        }
        index++;
      }
    }

    boolean atEnd() {
      return index >= source.length();
    }

    IllegalArgumentException failure(String message) {
      return new IllegalArgumentException(message + " at JSON index " + index);
    }
  }
}
