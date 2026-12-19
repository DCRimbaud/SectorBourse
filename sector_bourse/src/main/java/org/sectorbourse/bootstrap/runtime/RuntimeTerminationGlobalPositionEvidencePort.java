/*
 * 职责：从已提交持仓快照向 NPC 终止流程提供剩余多头证据。
 * 边界：只读且不推进状态；账户、工具或快照身份不一致时不得合成持仓结果。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.runtime.RuntimePositionSnapshotV1;
import org.sectorbourse.contracts.settlement.TerminationGlobalPositionEvidencePort;

/** NPC 终止期间剩余多头持仓的 runtime 后端证据。 */
public final class RuntimeTerminationGlobalPositionEvidencePort
    implements TerminationGlobalPositionEvidencePort {
  private final MutationBarrierV1 mutationBarrier;
  private final Supplier<RuntimePositionSnapshotV1> snapshotSupplier;

  /**
   * 创建只读全局持仓证据端口。
   *
   * @param mutationBarrier 精确 runtime 变更屏障
   * @param snapshotSupplier 已提交持仓快照来源
   */
  public RuntimeTerminationGlobalPositionEvidencePort(
      MutationBarrierV1 mutationBarrier, Supplier<RuntimePositionSnapshotV1> snapshotSupplier) {
    this.mutationBarrier = Objects.requireNonNull(mutationBarrier, "mutationBarrier");
    this.snapshotSupplier = Objects.requireNonNull(snapshotSupplier, "snapshotSupplier");
  }

  /** 返回指定账户与工具的当前已提交持仓证据。 */
  @Override
  public boolean hasOutstandingLongPosition(
      String companyId,
      String instrumentId,
      String expectedCompanyStateHash,
      String excludedAccountId) {
    requireIdentifier(companyId, "companyId", 128);
    String checkedInstrument = requireIdentifier(instrumentId, "instrumentId", 128);
    requireSha256(expectedCompanyStateHash, "expectedCompanyStateHash");
    String excluded = requireIdentifier(excludedAccountId, "excludedAccountId", 64);
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      for (Map.Entry<String, RuntimePositionSnapshotV1.AccountPositionSnapshotV1> entry :
          snapshotSupplier.get().accounts().entrySet()) {
        if (excluded.equals(entry.getKey())) {
          continue;
        }
        for (PositionLotV1 lot : entry.getValue().lots()) {
          if (checkedInstrument.equals(lot.instrumentId()) && lot.signedQuantity() > 0L) {
            return true;
          }
        }
      }
      return false;
    } finally {
      lease.close();
    }
  }

  /** 返回 runtime 共享变更屏障。 */
  @Override
  public MutationBarrierV1 mutationBarrier() {
    return mutationBarrier;
  }

  private static String requireIdentifier(String value, String field, int maximumLength) {
    Objects.requireNonNull(value, field);
    String normalized = value.trim();
    if (normalized.isEmpty() || normalized.length() > maximumLength) {
      throw new IllegalArgumentException(field + " must be a visible non-empty identifier");
    }
    return normalized;
  }

  private static void requireSha256(String value, String field) {
    Objects.requireNonNull(value, field);
    if (value.length() != 64) {
      throw new IllegalArgumentException(field + " must be a SHA-256 value");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
        throw new IllegalArgumentException(field + " must be a lower-case SHA-256 value");
      }
    }
  }
}
