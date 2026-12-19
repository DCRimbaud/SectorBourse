/*
 * 测试职责：验证股票工具身份只在可逆长度范围内提供公司标识候选，超长兼容身份必须回退扫描。
 * 边界：纯标识单元测试，不读取公司注册表、市场或存档。
 * 最近修改：2026-12-10。
 */

package org.sectorbourse.contracts.equity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class EquityInstrumentIdentityV1Test {
  @Test
  void extractsCompanyCandidateFromReversibleInstrumentIdentity() {
    assertEquals(
        Optional.of("company-alpha"),
        EquityInstrumentIdentityV1.companyIdCandidate("eq.company-alpha"));
  }

  @Test
  void rejectsNonEquityAndTruncatedLegacyIdentity() {
    assertEquals(Optional.empty(), EquityInstrumentIdentityV1.companyIdCandidate("commodity:fuel"));
    assertEquals(
        Optional.empty(), EquityInstrumentIdentityV1.companyIdCandidate("eq." + repeat('a', 62)));
  }

  @Test
  void companyIdFactoryTruncatesForTheSharedInstrumentLimit() {
    assertEquals("eq." + repeat('a', 61), EquityInstrumentIdentityV1.forCompanyId(repeat('a', 80)));
    assertThrows(
        IllegalArgumentException.class, () -> EquityInstrumentIdentityV1.forCompanyId(" "));
    assertThrows(IllegalArgumentException.class, () -> EquityInstrumentIdentityV1.forCompanyId(""));
  }

  private static String repeat(char value, int count) {
    return new String(new char[count]).replace('\0', value);
  }
}
