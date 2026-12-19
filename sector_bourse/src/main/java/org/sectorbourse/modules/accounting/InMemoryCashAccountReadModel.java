/*
 * 职责：第 3A 阶段现金账户子集的账本支持的读取模型。 每个快照都结合了承诺的账本投影和承诺的头寸手数，同时 守住总屏障。该模型从不接受来自 UI 状态或 未承诺填补候选人。
 * 边界：账本、余额和预占状态必须通过显式端口提交；失败不得留下半更新，集合访问保持不可变。
 */
package org.sectorbourse.modules.accounting;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.account.CashAccountEvidenceStatusV1;
import org.sectorbourse.contracts.account.CashAccountReadModelPort;
import org.sectorbourse.contracts.account.CashAccountSnapshotV1;
import org.sectorbourse.contracts.account.PositionLotStorePort;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPartitionVersion;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;

/**
 * 第 3A 阶段现金账户子集的账本支持的读取模型。
 *
 * <p>每个快照都结合了承诺的账本投影和承诺的头寸手数，同时 守住总屏障。该模型从不接受来自 UI 状态或 未承诺填补候选人。
 */
public final class InMemoryCashAccountReadModel implements CashAccountReadModelPort {
  /** 忠诚的账本所有者。 */
  private final InMemoryLedgerService ledger;

  /** 承诺的仓位来源。 */
  private final PositionLotStorePort positionLots;

  /** 确切的共享聚合屏障。 */
  private final MutationBarrierV1 mutationBarrier;

  /**
   * 在已提交的账本和批次状态上创建一个读取模型。
   *
   * @param ledger 承诺的账本所有者
   * @param positionLots 承诺持仓手数来源
   * @throws NullPointerException 如果参数是 {@code null}
   * @throws IllegalArgumentException 如果批次来源使用另一个屏障
   */
  public InMemoryCashAccountReadModel(
      InMemoryLedgerService ledger, PositionLotStorePort positionLots) {
    this.ledger = Objects.requireNonNull(ledger, "ledger");
    this.positionLots = Objects.requireNonNull(positionLots, "positionLots");
    this.mutationBarrier = ledger.mutationBarrier();
    if (positionLots.mutationBarrier() != mutationBarrier) {
      throw new IllegalArgumentException("positionLots must share the ledger aggregate barrier");
    }
  }

  /** {@inheritDoc} */
  @Override
  public CashAccountSnapshotV1 snapshot(String accountId) {
    Objects.requireNonNull(accountId, "accountId");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      LedgerSnapshot ledgerSnapshot = ledger.snapshot(accountId);
      return snapshotLocked(accountId, ledgerSnapshot, positionLots.lots(accountId));
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public List<PositionLotV1> positions(String accountId) {
    Objects.requireNonNull(accountId, "accountId");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return positionLots.lots(accountId);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public CashAccountEvidenceStatusV1 verifyEvidence(CashAccountSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      LedgerSnapshot ledgerSnapshot = ledger.snapshot(snapshot.accountId());
      List<PositionLotV1> lots = positionLots.lots(snapshot.accountId());
      long lotVersion = positionLots.committedVersion(snapshot.accountId());
      if (ledgerSnapshot.transactionCount() == 0 && lotVersion == 0L && lots.isEmpty()) {
        return CashAccountEvidenceStatusV1.MISSING_ACCOUNT;
      }
      CashAccountSnapshotV1 expected = snapshotLocked(snapshot.accountId(), ledgerSnapshot, lots);
      return expected.equals(snapshot)
          ? CashAccountEvidenceStatusV1.MATCH
          : CashAccountEvidenceStatusV1.MISMATCH;
    } catch (RuntimeException exception) {
      return CashAccountEvidenceStatusV1.MISMATCH;
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public MutationBarrierV1 mutationBarrier() {
    return mutationBarrier;
  }

  /** 通过检查的整体乘法计算批量成本值。 */
  private static Money positionValue(List<PositionLotV1> lots) {
    Money total = Money.zero();
    for (PositionLotV1 lot : new ArrayList<PositionLotV1>(lots)) {
      long value = Math.multiplyExact(lot.costPerUnit().minorUnits(), lot.signedQuantity());
      total = total.plus(Money.ofMinorUnits(value));
    }
    return total;
  }

  /** 从已读取的提交证据构建一个快照。 */
  private static CashAccountSnapshotV1 snapshotLocked(
      String accountId, LedgerSnapshot ledgerSnapshot, List<PositionLotV1> lots) {
    AccountProjection projection = ledgerSnapshot.accountProjection();
    Money cashFree = projection.balanceOf(AccountCode.CASH_FREE).netDebit();
    Money orderReserved = projection.balanceOf(AccountCode.CASH_RESERVED_ORDER).netDebit();
    Money cash = projection.cashSubaccountTotal();
    Money positionValue = positionValue(lots);
    return new CashAccountSnapshotV1(
        accountId,
        LedgerPartitionVersion.of(ledgerSnapshot.transactionCount()),
        ledgerSnapshot.ledgerHash(),
        cash,
        cashFree,
        orderReserved,
        positionValue,
        cashFree);
  }
}
