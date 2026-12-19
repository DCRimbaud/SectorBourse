/*
 * 测试职责：构造只含确定账本历史的 ACCOUNTS 保存夹具，并测量 v2/v3 canonical 字符和编码耗时。
 * 边界：不进入游戏、不读取正式存档，也不把合成仓位或行情写入生产 runtime。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.RuntimeAccountsPersistenceSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeCashOrderSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeLedgerSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimePositionSnapshotV1;
import org.sectorbourse.modules.order.CashOrderTestFixture;

/** ACCOUNTS v3 保存容量基准的公开测试夹具。 */
public final class SaveCapacityAccountsFixture {
  private static final String ACCOUNT_ID = "account-capacity-accounts";
  private static final int WARMUP_ITERATIONS = 2;
  private static final int MEASURED_ITERATIONS = 5;

  private SaveCapacityAccountsFixture() {}

  /** 返回指定账本笔数下的 v2/v3 容量以及编解码耗时。 */
  public static Result measure(int transactionCount) {
    if (transactionCount <= 0) {
      throw new IllegalArgumentException("transactionCount must be positive");
    }
    RuntimeAccountsPersistenceSnapshotV1 snapshot = snapshot(transactionCount);
    RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex =
        RuntimeLedgerSnapshotCodec.indexTransactions(snapshot.ledger());
    String expanded = RuntimeAccountsPartCodec.encode(snapshot, transactionIndex);
    String compact = RuntimeAccountsPartCodec.encodeCompact(snapshot, transactionIndex);
    RuntimeAccountsPartCodec.DecodedAccountsPart decoded = RuntimeAccountsPartCodec.decode(compact);
    if (!snapshot.runtimeId().equals(decoded.runtimeId())
        || !snapshot.ledger().equals(decoded.ledger())
        || !snapshot.orders().equals(decoded.orders())
        || !snapshot.positions().equals(decoded.positions())) {
      throw new IllegalStateException("compact ACCOUNTS fixture did not round trip");
    }
    return new Result(
        transactionCount,
        expanded.length(),
        compact.length(),
        measureEncodeNanos(snapshot, transactionIndex),
        measureDecodeNanos(compact));
  }

  private static RuntimeAccountsPersistenceSnapshotV1 snapshot(int transactionCount) {
    RuntimeLedgerSnapshotV1 ledger = ledgerSnapshot(transactionCount);
    RuntimeCashOrderSnapshotV1 orders =
        new RuntimeCashOrderSnapshotV1(
            Collections.emptyList(),
            Collections.emptyList(),
            Collections.emptyList(),
            Collections.emptyList(),
            Collections.emptyList(),
            Collections.emptySet(),
            Collections.emptyMap(),
            Collections.emptyMap(),
            0L);
    return new RuntimeAccountsPersistenceSnapshotV1(
        "save-capacity-accounts",
        GenerationId.of(1L),
        Collections.singletonList("ledger"),
        repeat('a'),
        CashOrderTestFixture.defaultPolicy(),
        new RuntimePositionSnapshotV1(Collections.emptyMap()),
        orders,
        ledger);
  }

  private static RuntimeLedgerSnapshotV1 ledgerSnapshot(int count) {
    List<LedgerTransaction> transactions = new ArrayList<LedgerTransaction>(count);
    for (int index = 0; index < count; index++) {
      Money amount = Money.ofMinorUnits(1L);
      transactions.add(
          new LedgerTransaction(
              String.format(java.util.Locale.ROOT, "tx-capacity-%06d", index),
              ACCOUNT_ID,
              String.format(java.util.Locale.ROOT, "idem-capacity-%06d", index),
              index / 1_000L,
              LedgerTransactionKind.DEPOSIT,
              LedgerStatus.COMMITTED,
              null,
              String.format(java.util.Locale.ROOT, "deposit/%06d", index),
              java.util.Arrays.asList(
                  LedgerPosting.debit(AccountCode.CASH_FREE, amount),
                  LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, amount))));
    }
    return new RuntimeLedgerSnapshotV1(
        Collections.singletonMap(ACCOUNT_ID, Collections.unmodifiableList(transactions)));
  }

  private static long measureEncodeNanos(
      RuntimeAccountsPersistenceSnapshotV1 snapshot,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    for (int index = 0; index < WARMUP_ITERATIONS; index++) {
      RuntimeAccountsPartCodec.encodeCompact(snapshot, transactionIndex);
    }
    long started = System.nanoTime();
    for (int index = 0; index < MEASURED_ITERATIONS; index++) {
      RuntimeAccountsPartCodec.encodeCompact(snapshot, transactionIndex);
    }
    return (System.nanoTime() - started) / MEASURED_ITERATIONS;
  }

  private static long measureDecodeNanos(String compact) {
    for (int index = 0; index < WARMUP_ITERATIONS; index++) {
      RuntimeAccountsPartCodec.decode(compact);
    }
    long started = System.nanoTime();
    for (int index = 0; index < MEASURED_ITERATIONS; index++) {
      RuntimeAccountsPartCodec.decode(compact);
    }
    return (System.nanoTime() - started) / MEASURED_ITERATIONS;
  }

  private static String repeat(char value) {
    char[] characters = new char[64];
    java.util.Arrays.fill(characters, value);
    return new String(characters);
  }

  /** 单项 ACCOUNTS 容量结果。 */
  public static final class Result {
    private final int transactionCount;
    private final int expandedJavaChars;
    private final int compactJavaChars;
    private final long encodeNanos;
    private final long decodeNanos;

    private Result(
        int transactionCount,
        int expandedJavaChars,
        int compactJavaChars,
        long encodeNanos,
        long decodeNanos) {
      this.transactionCount = transactionCount;
      this.expandedJavaChars = expandedJavaChars;
      this.compactJavaChars = compactJavaChars;
      this.encodeNanos = encodeNanos;
      this.decodeNanos = decodeNanos;
    }

    public int transactionCount() {
      return transactionCount;
    }

    public int expandedJavaChars() {
      return expandedJavaChars;
    }

    public int compactJavaChars() {
      return compactJavaChars;
    }

    public long encodeNanos() {
      return encodeNanos;
    }

    public long decodeNanos() {
      return decodeNanos;
    }
  }
}
