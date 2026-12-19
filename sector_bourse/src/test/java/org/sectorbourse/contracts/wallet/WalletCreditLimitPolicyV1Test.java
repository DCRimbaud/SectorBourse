// 保护原始与扩展钱包上限两种策略的兼容性边界。
// 锁定扩展策略允许超过有符号三十二位上限的金额并拒绝极端长整数值。
// 验证兼容策略恢复原始上限且不接受最小单位金额，布尔工厂按入参选择策略。

package org.sectorbourse.contracts.wallet;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.Money;

/** 保护原始与扩展钱包上限的兼容性。 */
class WalletCreditLimitPolicyV1Test {
  @Test
  void defaultExtendedPolicyAllowsAmountsAboveOriginalSigned32BitLimit() {
    WalletCreditLimitPolicyV1 policy = WalletCreditLimitPolicyV1.extended();

    assertTrue(policy.isExtended());
    assertTrue(policy.allows(Money.ofCredits(2_147_483_648L)));
    assertTrue(policy.allows(Money.ofCredits(922_337_203_685_477L)));
    assertFalse(policy.allows(Money.ofMinorUnits(Long.MAX_VALUE)));
    assertFalse(policy.allows(Money.ofMinorUnits(Long.MIN_VALUE)));
  }

  @Test
  void compatibilityPolicyRestoresOriginalCeiling() {
    WalletCreditLimitPolicyV1 policy = WalletCreditLimitPolicyV1.original();

    assertFalse(policy.isExtended());
    assertTrue(policy.allows(Money.ofCredits(2_147_483_647L)));
    assertFalse(policy.allows(Money.ofCredits(2_147_483_648L)));
    assertFalse(policy.allows(Money.ofMinorUnits(1L)));
  }

  @Test
  void booleanFactoryUsesExtensionByDefaultWhenCallerPassesTrue() {
    assertTrue(WalletCreditLimitPolicyV1.fromExtendedBoolean(true).isExtended());
    assertFalse(WalletCreditLimitPolicyV1.fromExtendedBoolean(false).isExtended());
  }
}
