/*
 * 测试职责：保护 persistent-data domain 的确定性压缩、文本还原和损坏拒绝。
 * 失败不变量：小文本不膨胀、重复文本可压缩、非法流不得返回半解压内容。
 */
package org.sectorbourse.adapters.persistence.projection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PersistentTextCompressionV1Test {
  @Test
  void repetitiveCanonicalTextRoundTripsDeterministicallyAndShrinks() {
    String text = "{\"payload\":\"" + repeat('a', 12_000) + "\"}";

    String first = PersistentTextCompressionV1.encodeIfBeneficial(text);
    String second = PersistentTextCompressionV1.encodeIfBeneficial(text);

    assertTrue(first.startsWith(PersistentTextCompressionV1.PREFIX));
    assertTrue(first.length() < text.length());
    assertEquals(first, second);
    assertEquals(text, PersistentTextCompressionV1.decode(first));
  }

  @Test
  void smallTextAndPlainTextRemainUnchanged() {
    String small = "{\"value\":1}";

    assertEquals(small, PersistentTextCompressionV1.encodeIfBeneficial(small));
    assertEquals(small, PersistentTextCompressionV1.decode(small));
    assertEquals(small.length(), PersistentTextCompressionV1.storedJavaChars(small));
    assertFalse(
        PersistentTextCompressionV1.encodeIfBeneficial(small)
            .startsWith(PersistentTextCompressionV1.LEGACY_PREFIX));
  }

  @Test
  void corruptedCompressedTextFailsClosed() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PersistentTextCompressionV1.decode(PersistentTextCompressionV1.PREFIX + "not-base64!"));
  }

  private static String repeat(char value, int count) {
    StringBuilder result = new StringBuilder(count);
    for (int index = 0; index < count; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
