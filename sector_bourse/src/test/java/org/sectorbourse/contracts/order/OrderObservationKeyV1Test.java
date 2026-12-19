// 验证订单观察键的转义编码与解析往返一致性。
// 保护的不变量：含百分号与竖线的可见 ASCII 段编码后可无损还原，且不含空字节。
// 拒绝旧式空字节分隔键、段数不符及未转义的斜杠等畸形键。
// 失败诊断方向：若往返失败，优先检查转义字符集与解析器的段数校验。

package org.sectorbourse.contracts.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class OrderObservationKeyV1Test {
  @Test
  void roundTripsEscapedVisibleAsciiSegments() {
    String encoded = OrderObservationKeyV1.encode("acct%|1", "ord%|2", "attempt%|3");

    assertFalse(encoded.indexOf('\u0000') >= 0);
    assertEquals("obs1|acct%25%7C1|ord%25%7C2|attempt%25%7C3", encoded);

    OrderObservationKeyV1 parsed = OrderObservationKeyV1.parse(encoded);
    assertEquals(encoded, parsed.encoded());
    assertEquals("acct%|1", parsed.accountId());
    assertEquals("ord%|2", parsed.orderId());
    assertEquals("attempt%|3", parsed.attemptId());
  }

  @Test
  void rejectsLegacyAndMalformedKeys() {
    assertThrows(
        IllegalArgumentException.class,
        () -> OrderObservationKeyV1.parse("acct\u0000order\u0000attempt"));
    assertThrows(
        IllegalArgumentException.class, () -> OrderObservationKeyV1.parse("obs1|acct|order"));
    assertThrows(
        IllegalArgumentException.class,
        () -> OrderObservationKeyV1.parse("obs1|acct|order|attempt|extra"));
    assertThrows(
        IllegalArgumentException.class,
        () -> OrderObservationKeyV1.parse("obs1|acct%2F|order|attempt"));
  }
}
