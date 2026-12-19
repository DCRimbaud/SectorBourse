/*
 * 职责：验证 Java 钱包宿主只按 Rust 稳定幂等 token 去重，attemptId 仅作调用关联且不扩大或缩小去重域。
 * 边界：使用纯内存 WalletPort 夹具，不访问 Starsector、正式存档、账本文件或原生 DLL。
 * 失败语义：同 token 改载荷或非法 attemptId 均在任何钱包变动前失败，未知结果不自动重试。
 */
package org.sectorbourse.modules.accounting.wallet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.sectorbourse.modules.accounting.wallet.WalletSagaTestFixtures.ACCOUNT_ID;
import static org.sectorbourse.modules.accounting.wallet.WalletSagaTestFixtures.credits;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.WalletSagaPortException;

/** 钱包稳定 token 与 attempt 关联身份的薄宿主契约测试。 */
class WalletEffectHostContractTest {
  @Test
  void stableTokenDeduplicatesAcrossDistinctAttempts() throws Exception {
    InMemoryWalletPort wallet = walletWith(100L);
    String stableToken = "wallet-idem-v1-stable-operation-0001";

    wallet.applyStableEffect(
        ACCOUNT_ID, credits(20L).negated(), stableToken, "wallet-attempt-v1-one");
    wallet.applyStableEffect(
        ACCOUNT_ID, credits(20L).negated(), stableToken, "wallet-attempt-v1-two");

    assertEquals(credits(80L), wallet.observe(ACCOUNT_ID).balance());
  }

  @Test
  void sameTokenWithChangedPayloadFailsWithoutMovingWallet() throws Exception {
    InMemoryWalletPort wallet = walletWith(100L);
    String stableToken = "wallet-idem-v1-stable-operation-0002";
    wallet.applyStableEffect(
        ACCOUNT_ID, credits(20L).negated(), stableToken, "wallet-attempt-v1-one");

    assertThrows(
        WalletSagaPortException.class,
        () ->
            wallet.applyStableEffect(
                ACCOUNT_ID, credits(21L).negated(), stableToken, "wallet-attempt-v1-two"));
    assertEquals(credits(80L), wallet.observe(ACCOUNT_ID).balance());
  }

  @Test
  void invalidAttemptIdFailsBeforeWalletMutation() throws Exception {
    InMemoryWalletPort wallet = walletWith(100L);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            wallet.applyStableEffect(
                ACCOUNT_ID,
                credits(20L).negated(),
                "wallet-idem-v1-stable-operation-0003",
                "attempt with space"));
    assertEquals(credits(100L), wallet.observe(ACCOUNT_ID).balance());
  }

  private static InMemoryWalletPort walletWith(long wholeCredits) {
    Map<String, Money> balances = new HashMap<String, Money>();
    balances.put(ACCOUNT_ID, credits(wholeCredits));
    return new InMemoryWalletPort(balances);
  }
}
