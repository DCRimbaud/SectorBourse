/*
 * 文件职责：解析 ABI135/136 图表协议响应对象树的受限严格 JSON。
 * 边界：只接受对象、数组、字符串、布尔、null 和 64 位整数；拒绝重复键、浮点数、非法转义和过深嵌套。
 * 失败语义：任何语法或类型偏差抛出 IllegalArgumentException，由协议适配器转换为失败关闭异常。
 * 线程与生命周期：每次解析创建局部状态，不缓存输入或结果。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 图表协议响应专用的严格 JSON 解析器。 */
final class PriceChartProjectionStrictJsonParserV1 {
  private static final int MAX_DEPTH = 64;
  private final String source;
  private int index;
  private int depth;

  private PriceChartProjectionStrictJsonParserV1(String source) {
    this.source = source;
  }

  static Map<String, Object> parseObject(String source) {
    if (source == null) {
      throw new NullPointerException("source");
    }
    PriceChartProjectionStrictJsonParserV1 parser =
        new PriceChartProjectionStrictJsonParserV1(source);
    Object value = parser.parseValue();
    parser.skipWhitespace();
    if (!parser.atEnd()) {
      throw parser.failure("trailing content");
    }
    if (!(value instanceof Map)) {
      throw parser.failure("document must be a JSON object");
    }
    @SuppressWarnings("unchecked")
    Map<String, Object> object = (Map<String, Object>) value;
    return object;
  }

  private Object parseValue() {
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
        throw failure("unpaired high surrogate in unicode escape");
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
      throw failure("chart protocol requires integer numbers");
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

  private void skipWhitespace() {
    while (!atEnd()) {
      char current = source.charAt(index);
      if (current != ' ' && current != '\n' && current != '\r' && current != '\t') {
        return;
      }
      index++;
    }
  }

  private boolean atEnd() {
    return index >= source.length();
  }

  private IllegalArgumentException failure(String message) {
    return new IllegalArgumentException(message + " at JSON index " + index);
  }
}
