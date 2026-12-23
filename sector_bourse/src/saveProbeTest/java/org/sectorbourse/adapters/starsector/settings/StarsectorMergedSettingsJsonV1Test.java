/*
 * 测试职责：验证严格 JSON parser 的 Unicode、重复 key、数字和边界失败。
 * 边界：只测试解析器，不解释 canonical 业务 schema。
 */
package org.sectorbourse.adapters.starsector.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** canonical 持久化 JSON parser 的严格 Unicode escape 边界测试。 */
class StarsectorMergedSettingsJsonV1Test {
  @Test
  void acceptsAsciiHexDigitsAndEscapedSurrogatePairs() {
    assertEquals("中", parseValue("\\u4E2D"));
    assertEquals("\uABCD", parseValue("\\uABCD"));
    assertEquals("\uD83D\uDE80", parseValue("\\uD83D\\uDE80"));
  }

  @Test
  void rejectsNonAsciiHexDigits() {
    assertInvalid("\\u１２３４");
    assertInvalid("\\u٠١٢٣");
    assertInvalid("\\uＡBCD");
  }

  @Test
  void rejectsTruncatedAndUnpairedSurrogates() {
    assertInvalid("\\u12");
    assertInvalid("\\uD83D");
    assertInvalid("\\uDE80");
    assertInvalid("\\uD83D\\u0041");
    assertInvalid("\\uD83Dplain");
  }

  @Test
  void acceptsRawUtf16SurrogatePair() {
    String pair = new String(new char[] {'\uD83D', '\uDE80'});
    assertEquals(pair, parseValue(pair));
  }

  @Test
  void rejectsRawHighSurrogate() {
    assertInvalid(new String(new char[] {'\uD83D'}));
  }

  @Test
  void rejectsRawLowSurrogate() {
    assertInvalid(new String(new char[] {'\uDE80'}));
  }

  @Test
  void publicParseHandlesTopLevelArraysAndRejectsDuplicateOrOverflow() {
    Object parsed = StarsectorMergedSettingsJsonV1.parse("[1,\"value\",null]");
    assertTrue(parsed instanceof List);
    assertEquals(3, ((List<?>) parsed).size());

    assertThrows(
        IllegalArgumentException.class,
        () -> StarsectorMergedSettingsJsonV1.parse("{\"field\":1,\"field\":2}"));
    assertThrows(
        IllegalArgumentException.class,
        () -> StarsectorMergedSettingsJsonV1.parse("{\"field\":9223372036854775808}"));
  }

  private static String parseValue(String escaped) {
    Map<String, Object> value =
        StarsectorMergedSettingsJsonV1.parseObject("{\"value\":\"" + escaped + "\"}");
    return (String) value.get("value");
  }

  private static void assertInvalid(String escaped) {
    assertThrows(
        IllegalArgumentException.class,
        () -> StarsectorMergedSettingsJsonV1.parseObject("{\"value\":\"" + escaped + "\"}"));
  }
}
