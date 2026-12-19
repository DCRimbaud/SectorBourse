/*
 * 职责：把账本快照规范排序与 SHA-256 摘要端口适配到无状态 Rust ABI112。
 * 边界：只转发严格值型协议，不实现排序、摘要公式或回退路径。
 * 失败语义：协议编码、原生拒绝或响应校验失败均显式抛出，不发布半结果。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.List;
import java.util.Objects;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.RuntimeLedgerSnapshotCodec;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.modules.accounting.LedgerSnapshot;

/** 账本快照规范排序与 SHA-256 摘要的 Starsector Rust 端口。 */
public final class StarsectorLedgerDigestPortV1 implements LedgerSnapshot.PortV1 {
  /** 生产单例。 */
  public static final StarsectorLedgerDigestPortV1 INSTANCE =
      new StarsectorLedgerDigestPortV1(SectorBourseNativeBridge::digestLedgerSnapshot);

  private final UnaryOperator<String> nativeCall;

  StarsectorLedgerDigestPortV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  @Override
  public LedgerSnapshot.DigestResultV1 digest(
      String accountId, List<LedgerTransaction> transactions) {
    Objects.requireNonNull(accountId, "accountId");
    Objects.requireNonNull(transactions, "transactions");
    String request = RuntimeLedgerSnapshotCodec.encodeLedgerDigestRequest(accountId, transactions);
    String response;
    try {
      response = nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("ledger digest native call failed", failure);
    }
    RuntimeLedgerSnapshotCodec.DigestResultV1 decoded =
        RuntimeLedgerSnapshotCodec.decodeLedgerDigestResponse(
            response, accountId, transactions.size());
    return new LedgerSnapshot.DigestResultV1(
        transactions.size(),
        decoded.orderedTransactionIndices(),
        decoded.ledgerHash(),
        decoded.inputStrictlyOrdered());
  }
}
