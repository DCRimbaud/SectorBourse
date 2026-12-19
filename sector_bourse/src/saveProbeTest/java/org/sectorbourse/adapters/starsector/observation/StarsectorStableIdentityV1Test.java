/*
 * 测试职责：验证 Mod 与商品身份在空格、非 ASCII、保留前缀和超长输入下仍生成稳定、
 * 无碰撞风险的可见 ASCII 键。
 * 边界：纯字符串测试，不加载游戏、DLL 或正式存档。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class StarsectorStableIdentityV1Test {
  @Test
  void preservesExistingCanonicalIdentity() {
    assertEquals("IndEvo", StarsectorStableIdentityV1.sourceModId("IndEvo"));
    assertEquals("IndEvo_parts", StarsectorStableIdentityV1.commodityId("IndEvo_parts"));
  }

  @Test
  void encodesRealModAndCommodityIdentitiesWithoutWhitespace() {
    String source = StarsectorStableIdentityV1.sourceModId("Mayasuran Navy");
    String song = StarsectorStableIdentityV1.sourceModId("The Song of Saya");
    String commodity = StarsectorStableIdentityV1.commodityId("Omega 核心");

    assertTrue(isVisibleAsciiWithoutWhitespace(source));
    assertTrue(isVisibleAsciiWithoutWhitespace(song));
    assertTrue(isVisibleAsciiWithoutWhitespace(commodity));
    assertNotEquals(source, song);
    assertNotEquals("MayasuranNavy", source);
    assertEquals(source, StarsectorStableIdentityV1.sourceModId("Mayasuran Navy"));
  }

  @Test
  void escapesReservedPrefixesAndLongInputsDeterministically() {
    String reserved = "~sxb-hex~already";
    String encodedReserved = StarsectorStableIdentityV1.sourceModId(reserved);
    assertFalse(encodedReserved.equals(reserved));
    assertTrue(isVisibleAsciiWithoutWhitespace(encodedReserved));

    String longCommodity = repeat("x", 200);
    String encodedLong = StarsectorStableIdentityV1.commodityId(longCommodity);
    assertTrue(encodedLong.startsWith("~sxb-sha256~"));
    assertTrue(encodedLong.length() <= 160);
    assertEquals(encodedLong, StarsectorStableIdentityV1.commodityId(longCommodity));
  }

  @Test
  void rejectsBlankIdentityAndInvalidLimit() {
    assertNull(StarsectorStableIdentityV1.sourceModId(""));
    assertNull(StarsectorStableIdentityV1.commodityId(null));
    assertNull(StarsectorStableIdentityV1.canonicalOrNull("valid", 0));
  }

  private static boolean isVisibleAsciiWithoutWhitespace(String value) {
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        return false;
      }
    }
    return true;
  }

  private static String repeat(String value, int count) {
    StringBuilder builder = new StringBuilder(value.length() * count);
    for (int index = 0; index < count; index++) {
      builder.append(value);
    }
    return builder.toString();
  }
}
