/*
 * 测试职责：验证 live ledger 快照 canonical codec 的往返与哈希篡改拒绝。
 * 边界：只使用确定性内存账本夹具，不读取正式存档或启动游戏。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.runtime.RuntimeLedgerSnapshotV1;
import org.sectorbourse.modules.accounting.InMemoryLedgerService;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;

/** runtime ledger 子快照 canonical codec 往返与篡改测试。 */
class RuntimeSnapshotCodecTest {
  @Test
  void ledgerSnapshotCodecRoundTripsAndRejectsHashTamper() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(
            new org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1(),
            TestLedgerSnapshotDigestPortV1.INSTANCE);
    ledger.commit(
        new LedgerTransaction(
            "tx-1",
            "account-a",
            "idem-1",
            1L,
            LedgerTransactionKind.OPENING_BALANCE,
            LedgerStatus.COMMITTED,
            null,
            "test/opening",
            Arrays.asList(
                LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofCredits(10L)),
                LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, Money.ofCredits(10L)))));
    RuntimeLedgerSnapshotV1 snapshot = ledger.captureSnapshot();
    String encoded = RuntimeLedgerSnapshotCodec.encode(snapshot);

    assertEquals(snapshot, RuntimeLedgerSnapshotCodec.decode(encoded));
    String tampered = encoded.replace(snapshot.stateHash(), repeat('0'));
    assertThrows(IllegalArgumentException.class, () -> RuntimeLedgerSnapshotCodec.decode(tampered));
  }

  private static String repeat(char value) {
    char[] characters = new char[64];
    Arrays.fill(characters, value);
    return new String(characters);
  }
}
