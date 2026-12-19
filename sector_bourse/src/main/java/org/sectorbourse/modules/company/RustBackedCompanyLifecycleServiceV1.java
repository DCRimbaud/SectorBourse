/*
 * 职责：持有公司生命周期规范快照只读缓存，并把全部写命令转发给注入的权威端口。
 * 边界：不推导身份、不计算上市/退市、不保存追加业务状态；所有写入只在权威提交后刷新缓存。
 * 失败语义：权威未绑定时写命令明确拒绝，读取返回最近已验证快照。
 */
package org.sectorbourse.modules.company;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyLifecycleAuthorityPortV1;
import org.sectorbourse.contracts.company.CompanyLifecycleEventV1;
import org.sectorbourse.contracts.company.CompanyLifecycleMutationResultV1;
import org.sectorbourse.contracts.company.CompanyLifecycleMutationStatusV1;
import org.sectorbourse.contracts.company.CompanyLifecyclePolicyV1;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
import org.sectorbourse.contracts.company.CompanyLifecycleRuntimePortV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSettlementPort;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.CompanyObservationBatchV1;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;

/** 由单一权威驱动、仅缓存规范快照的公司生命周期运行时端口。 */
public final class RustBackedCompanyLifecycleServiceV1 implements CompanyLifecycleRuntimePortV1 {
  private final MutationBarrierV1 mutationBarrier;
  private final CompanyCatalogV1 companyCatalog;
  private CompanyLifecycleSnapshotV1 snapshot;
  private CompanyLifecycleAuthorityPortV1 authority;

  /** 创建尚未绑定权威的服务，保留给定已提交快照用于只读恢复阶段。 */
  public RustBackedCompanyLifecycleServiceV1(
      MutationBarrierV1 mutationBarrier,
      CompanyCatalogV1 companyCatalog,
      CompanyLifecycleSnapshotV1 initialSnapshot) {
    this.mutationBarrier = Objects.requireNonNull(mutationBarrier, "mutationBarrier");
    this.companyCatalog = Objects.requireNonNull(companyCatalog, "companyCatalog");
    this.snapshot = Objects.requireNonNull(initialSnapshot, "initialSnapshot");
  }

  /** {@inheritDoc} */
  @Override
  public void bindAuthority(CompanyLifecycleAuthorityPortV1 authority) {
    Objects.requireNonNull(authority, "authority");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      this.authority = authority;
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public CompanyLifecycleSnapshotV1 captureSnapshot() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      refreshFromAuthority();
      return snapshot;
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public CompanyLifecycleMutationResultV1 observe(
      CompanyObservationBatchV1 batch, CompanyLifecyclePolicyV1 policy) {
    Objects.requireNonNull(batch, "batch");
    Objects.requireNonNull(policy, "policy");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      CompanyLifecycleAuthorityPortV1 bound = authority;
      if (bound == null) {
        return CompanyLifecycleMutationResultV1.rejected(
            CompanyLifecycleReasonCodeV1.INVALID_OBSERVATION);
      }
      CompanyLifecycleMutationResultV1 result = bound.observe(companyCatalog, batch, policy);
      if (result.status() == CompanyLifecycleMutationStatusV1.APPLIED
          || result.status() == CompanyLifecycleMutationStatusV1.REPLAYED) {
        refreshFromAuthority();
      }
      return result;
    } finally {
      lease.close();
    }
  }

  /** 标记工具已经结算。 */
  public CompanyLifecycleMutationResultV1 markSettled(
      String companyId,
      long gameDay,
      String sourceObservationHash,
      String idempotencyKey,
      CompanyLifecyclePolicyV1 policy) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      CompanyLifecycleAuthorityPortV1 bound = authority;
      if (bound == null) {
        return CompanyLifecycleMutationResultV1.rejected(
            CompanyLifecycleReasonCodeV1.INVALID_OBSERVATION);
      }
      CompanyLifecycleMutationResultV1 result =
          bound.markSettled(companyId, gameDay, sourceObservationHash, idempotencyKey, policy);
      if (result.status() == CompanyLifecycleMutationStatusV1.APPLIED) {
        refreshFromAuthority();
      }
      return result;
    } finally {
      lease.close();
    }
  }

  /** 在稳定窗口后显式解决所有权审查。 */
  public CompanyLifecycleMutationResultV1 resolveOwnership(
      String companyId,
      long gameDay,
      String sourceObservationHash,
      String idempotencyKey,
      CompanyLifecyclePolicyV1 policy) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      CompanyLifecycleAuthorityPortV1 bound = authority;
      if (bound == null) {
        return CompanyLifecycleMutationResultV1.rejected(
            CompanyLifecycleReasonCodeV1.INVALID_OBSERVATION);
      }
      CompanyLifecycleMutationResultV1 result =
          bound.resolveOwnership(companyId, gameDay, sourceObservationHash, idempotencyKey, policy);
      if (result.status() == CompanyLifecycleMutationStatusV1.APPLIED) {
        refreshFromAuthority();
      }
      return result;
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public CompanyLifecycleSettlementPort.CompanySettlementCandidate prepareSettled(
      String companyId,
      String expectedStateHash,
      String settlementId,
      String settlementEvidenceHash,
      long gameDay) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return requireAuthority()
          .prepareSettled(
              companyId, expectedStateHash, settlementId, settlementEvidenceHash, gameDay);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public void publishPrepared(CompanyLifecycleSettlementPort.CompanySettlementCandidate candidate) {
    Objects.requireNonNull(candidate, "candidate");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireAuthority().publishPrepared(candidate);
      refreshFromAuthority();
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public void rollbackPrepared(
      CompanyLifecycleSettlementPort.CompanySettlementCandidate candidate) {
    Objects.requireNonNull(candidate, "candidate");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireAuthority().rollbackPrepared(candidate);
      refreshFromAuthority();
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public Optional<CompanyLifecycleStateV1> find(String companyId) {
    Objects.requireNonNull(companyId, "companyId");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      for (CompanyLifecycleStateV1 state : snapshot.states()) {
        if (state.identity().companyId().equals(companyId)) {
          return Optional.of(state);
        }
      }
      return Optional.empty();
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public List<CompanyLifecycleStateV1> all() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return Collections.unmodifiableList(
          new ArrayList<CompanyLifecycleStateV1>(snapshot.states()));
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public List<CompanyLifecycleStateV1> byFaction(String factionId) {
    Objects.requireNonNull(factionId, "factionId");
    List<CompanyLifecycleStateV1> result = new ArrayList<CompanyLifecycleStateV1>();
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      for (CompanyLifecycleStateV1 state : snapshot.states()) {
        if (state.identity().factionId().equals(factionId)) {
          result.add(state);
        }
      }
      return Collections.unmodifiableList(result);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public List<CompanyLifecycleStateV1> bySector(String normalizedSector) {
    Objects.requireNonNull(normalizedSector, "normalizedSector");
    List<CompanyLifecycleStateV1> result = new ArrayList<CompanyLifecycleStateV1>();
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      for (CompanyLifecycleStateV1 state : snapshot.states()) {
        if (state.identity().normalizedSector().equals(normalizedSector)) {
          result.add(state);
        }
      }
      return Collections.unmodifiableList(result);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public List<CompanyLifecycleStateV1> byMarket(String marketId) {
    Objects.requireNonNull(marketId, "marketId");
    List<CompanyLifecycleStateV1> result = new ArrayList<CompanyLifecycleStateV1>();
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      for (CompanyLifecycleStateV1 state : snapshot.states()) {
        if (state.coveredMarketIds().contains(marketId)) {
          result.add(state);
        }
      }
      return Collections.unmodifiableList(result);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public List<CompanyLifecycleEventV1> events(String companyId) {
    Objects.requireNonNull(companyId, "companyId");
    List<CompanyLifecycleEventV1> result = new ArrayList<CompanyLifecycleEventV1>();
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      for (CompanyLifecycleEventV1 event : snapshot.events()) {
        if (event.companyId().equals(companyId)) {
          result.add(event);
        }
      }
      return Collections.unmodifiableList(result);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public MutationBarrierV1 mutationBarrier() {
    return mutationBarrier;
  }

  private void refreshFromAuthority() {
    if (authority == null) {
      return;
    }
    Optional<CompanyLifecycleSnapshotV1> current = authority.readSnapshot();
    if (current.isPresent()) {
      snapshot = current.get();
    }
  }

  private CompanyLifecycleAuthorityPortV1 requireAuthority() {
    CompanyLifecycleAuthorityPortV1 bound = authority;
    if (bound == null) {
      throw new IllegalStateException("company lifecycle authority is not bound");
    }
    return bound;
  }
}
