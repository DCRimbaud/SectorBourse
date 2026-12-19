// 钱包 saga 日志快照的包级私有规范哈希，用 SHA-256 对全部意图字段做长度前缀序列化。
// 不变量：字段顺序与缺失占位符固定，保证同一快照内容跨进程产生相同摘要，用于持久化一致性校验。
// 风险：新增意图字段必须同步更新序列化顺序，否则历史哈希失效导致恢复校验误报。

package org.sectorbourse.contracts.wallet;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** 单个钱包 saga 日志快照的包级私有规范哈希。 */
final class WalletSagaJournalCanonicalHash {
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private WalletSagaJournalCanonicalHash() {}

  static String snapshot(WalletSagaJournalSnapshotV1 value) {
    MessageDigest digest = digest();
    update(digest, "SXB_WALLET_SAGA_JOURNAL_V1");
    update(digest, Integer.toString(value.intents().size()));
    for (WalletIntent intent : value.intents()) {
      update(digest, intent.walletIntentId());
      update(digest, intent.accountId());
      update(digest, intent.repaymentIntentId().orElse("<none>"));
      update(digest, Long.toString(intent.requestedWalletDebit().minorUnits()));
      update(digest, Long.toString(intent.expectedWalletDelta().minorUnits()));
      update(digest, Long.toString(intent.expectedDeposit().minorUnits()));
      update(
          digest,
          intent.observedDelta().isPresent()
              ? Long.toString(intent.observedDelta().get().minorUnits())
              : "<none>");
      update(digest, intent.actionId());
      update(digest, intent.depositTransactionId());
      update(digest, intent.repaymentTransactionId());
      update(digest, intent.loanRepaymentTransactionId());
      update(digest, intent.compensationId());
      update(digest, intent.preWalletSnapshot().accountId());
      update(digest, Long.toString(intent.preWalletSnapshot().balance().minorUnits()));
      update(digest, intent.postWalletSnapshot().accountId());
      update(digest, Long.toString(intent.postWalletSnapshot().balance().minorUnits()));
      update(digest, Long.toString(intent.ledgerTick()));
      update(digest, intent.mode().name());
      update(digest, Long.toString(intent.unfundedMandatoryObligation().minorUnits()));
      update(digest, intent.state().name());
      update(
          digest,
          intent.ledgerRejectionCode().isPresent()
              ? intent.ledgerRejectionCode().get().name()
              : "<none>");
      update(digest, intent.recoveryDiagnosticCode().orElse("<none>"));
    }
    return finish(digest);
  }

  private static MessageDigest digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  private static void update(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }

  private static String finish(MessageDigest digest) {
    byte[] encoded = digest.digest();
    char[] output = new char[encoded.length * 2];
    for (int index = 0; index < encoded.length; index++) {
      int value = encoded[index] & 0xff;
      output[index * 2] = HEX[value >>> 4];
      output[index * 2 + 1] = HEX[value & 0x0f];
    }
    return new String(output);
  }
}
