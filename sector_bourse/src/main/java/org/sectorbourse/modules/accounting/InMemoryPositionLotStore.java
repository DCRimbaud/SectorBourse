/*
 * 职责：拥有账户持仓批次的内存快照、版本、payload hash 和准备发布能力。
 * 不变量：批次引用、账户身份、版本和 hash 必须同时闭合；失败或回滚不得泄漏半更新状态。
 */

package org.sectorbourse.modules.accounting;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.sectorbourse.contracts.account.PositionLotStorePort;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.runtime.RuntimePositionSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimePositionSnapshotV1.AccountPositionSnapshotV1;

/**
 * 内存中承诺的头寸所有者。
 *
 * <p>每次读取和替换都会获得聚合屏障。替换存储一个不可变的 列表引用并且从不公开候选列表。版本栅栏单调前进，但是 可能会滞后于不相关的预订分类帐交易，因为该商店仅拥有批次更改。
 */
public final class InMemoryPositionLotStore implements PositionLotStorePort {
  /** 共享聚合屏障。 */
  private final MutationBarrierV1 mutationBarrier;

  /** 按账户承诺手数。 */
  private final Map<String, List<PositionLotV1>> lotsByAccount =
      new TreeMap<String, List<PositionLotV1>>();

  /** 用于发布批次更改的最后提交的分类帐版本。 */
  private final Map<String, Long> versionsByAccount = new TreeMap<String, Long>();

  /** 按帐户上次提交的有效负载哈希值。 */
  private final Map<String, String> hashesByAccount = new TreeMap<String, String>();

  /**
   * 创建一个空的仓位批次存储。
   *
   * @param mutationBarrier 与账本和订单共享的聚合屏障
   * @throws NullPointerException 如果 {@code mutationBarrier} 是 {@code null}
   */
  public InMemoryPositionLotStore(MutationBarrierV1 mutationBarrier) {
    this.mutationBarrier = Objects.requireNonNull(mutationBarrier, "mutationBarrier");
  }

  /** {@inheritDoc} */
  @Override
  public List<PositionLotV1> lots(String accountId) {
    Objects.requireNonNull(accountId, "accountId");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      List<PositionLotV1> lots = lotsByAccount.get(accountId);
      return lots == null
          ? Collections.<PositionLotV1>emptyList()
          : Collections.unmodifiableList(new ArrayList<PositionLotV1>(lots));
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public void commitLots(
      String accountId, long expectedCommittedVersion, List<PositionLotV1> committedLots) {
    publishPrepared(prepareLots(accountId, expectedCommittedVersion, committedLots));
  }

  /** {@inheritDoc} */
  @Override
  public PositionLotCandidate prepareLots(
      String accountId, long expectedCommittedVersion, List<PositionLotV1> committedLots) {
    Objects.requireNonNull(accountId, "accountId");
    Objects.requireNonNull(committedLots, "committedLots");
    if (expectedCommittedVersion < 0L) {
      throw new IllegalArgumentException("expectedCommittedVersion must be non-negative");
    }
    List<PositionLotV1> copied = new ArrayList<PositionLotV1>(committedLots.size());
    for (PositionLotV1 lot : committedLots) {
      copied.add(Objects.requireNonNull(lot, "lot"));
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      Long currentVersion = versionsByAccount.get(accountId);
      long current = currentVersion == null ? 0L : currentVersion.longValue();
      String candidateHash =
          PositionLotPayloadHash.compute(accountId, expectedCommittedVersion, copied);
      if (expectedCommittedVersion == current) {
        String currentHash = hashesByAccount.get(accountId);
        if (candidateHash.equals(currentHash)) {
          return new Candidate(
              accountId,
              expectedCommittedVersion,
              current,
              lots(accountId),
              hashesByAccount.get(accountId),
              copied,
              candidateHash,
              true);
        }
        throw new IllegalArgumentException(
            "position lot payload differs at the same committed version");
      }
      if (expectedCommittedVersion < current) {
        throw new IllegalArgumentException("position lot store version moved backwards");
      }
      if (expectedCommittedVersion != current + 1L) {
        throw new IllegalArgumentException("position lot store version must advance exactly once");
      }
      return new Candidate(
          accountId,
          expectedCommittedVersion,
          current,
          lots(accountId),
          hashesByAccount.get(accountId),
          copied,
          candidateHash,
          false);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public void publishPrepared(PositionLotCandidate candidate) {
    Candidate prepared = requireCandidate(candidate);
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      if (prepared.idempotent) {
        return;
      }
      Long currentVersion = versionsByAccount.get(prepared.accountId);
      long observed = currentVersion == null ? 0L : currentVersion.longValue();
      if (observed != prepared.previousVersion) {
        throw new IllegalArgumentException("position lot candidate became stale");
      }
      prepared.published = true;
      lotsByAccount.put(prepared.accountId, prepared.nextLots);
      versionsByAccount.put(prepared.accountId, Long.valueOf(prepared.nextVersion));
      hashesByAccount.put(prepared.accountId, prepared.nextHash);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public void rollbackPrepared(PositionLotCandidate candidate) {
    Candidate prepared = requireCandidate(candidate);
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      if (!prepared.published) {
        return;
      }
      lotsByAccount.put(prepared.accountId, prepared.previousLots);
      versionsByAccount.put(prepared.accountId, Long.valueOf(prepared.previousVersion));
      if (prepared.previousHash == null) {
        hashesByAccount.remove(prepared.accountId);
      } else {
        hashesByAccount.put(prepared.accountId, prepared.previousHash);
      }
      prepared.published = false;
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public long committedVersion(String accountId) {
    Objects.requireNonNull(accountId, "accountId");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      Long version = versionsByAccount.get(accountId);
      return version == null ? 0L : version.longValue();
    } finally {
      lease.close();
    }
  }

  /**
   * 捕获每个提交的帐户批次列表、版本和有效负载哈希。
   *
   * @return 不可变的全仓快照
   */
  public RuntimePositionSnapshotV1 captureSnapshot() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      Set<String> accountIds = new TreeSet<String>();
      accountIds.addAll(lotsByAccount.keySet());
      accountIds.addAll(versionsByAccount.keySet());
      accountIds.addAll(hashesByAccount.keySet());
      Map<String, AccountPositionSnapshotV1> accounts =
          new TreeMap<String, AccountPositionSnapshotV1>();
      for (String accountId : accountIds) {
        List<PositionLotV1> lots = lotsByAccount.get(accountId);
        accounts.put(
            accountId,
            new AccountPositionSnapshotV1(
                accountId,
                versionOf(accountId),
                committedPayloadHash(accountId),
                lots == null ? Collections.<PositionLotV1>emptyList() : lots));
      }
      return new RuntimePositionSnapshotV1(accounts);
    } finally {
      lease.close();
    }
  }

  /**
   * 将一个经过验证的位置快照安装到新存储中。
   *
   * <p>在发布之前，所提供的有效负载哈希值会根据确切的有序批次列表进行验证。
   *
   * @param mutationBarrier 恢复存储的共享聚合屏障
   * @param snapshot 不可变的全仓快照
   * @return 恢复头寸所有者
   * @throws NullPointerException 如果参数是 {@code null}
   * @throws IllegalArgumentException 如果帐户状态或有效负载哈希无效
   */
  public static InMemoryPositionLotStore restoreSnapshot(
      MutationBarrierV1 mutationBarrier, RuntimePositionSnapshotV1 snapshot) {
    Objects.requireNonNull(mutationBarrier, "mutationBarrier");
    Objects.requireNonNull(snapshot, "snapshot");
    InMemoryPositionLotStore restored = new InMemoryPositionLotStore(mutationBarrier);
    Set<String> lotIds = new TreeSet<String>();
    for (AccountPositionSnapshotV1 account : snapshot.accounts().values()) {
      List<PositionLotV1> copied = new ArrayList<PositionLotV1>(account.lots().size());
      for (PositionLotV1 lot : account.lots()) {
        if (!lotIds.add(lot.lotId())) {
          throw new IllegalArgumentException("position snapshot has duplicate lot identity");
        }
        copied.add(lot);
      }
      if (account.version() == 0L && !copied.isEmpty()) {
        throw new IllegalArgumentException("non-empty position snapshot has zero version");
      }
      String computedHash =
          PositionLotPayloadHash.compute(account.accountId(), account.version(), copied);
      if (!account.payloadHash().equals(computedHash)) {
        throw new IllegalArgumentException("position snapshot payload hash mismatch");
      }
      restored.lotsByAccount.put(account.accountId(), Collections.unmodifiableList(copied));
      restored.versionsByAccount.put(account.accountId(), Long.valueOf(account.version()));
      restored.hashesByAccount.put(account.accountId(), computedHash);
    }
    RuntimePositionSnapshotV1 reconstructed = restored.captureSnapshot();
    if (!snapshot.equals(reconstructed)) {
      throw new IllegalArgumentException("restored position snapshot does not match");
    }
    return restored;
  }

  /** {@inheritDoc} */
  @Override
  public String committedPayloadHash(String accountId) {
    Objects.requireNonNull(accountId, "accountId");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      String hash = hashesByAccount.get(accountId);
      if (hash != null) {
        return hash;
      }
      return PositionLotPayloadHash.compute(
          accountId, committedVersion(accountId), Collections.<PositionLotV1>emptyList());
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public void rollbackLots(
      String accountId, long restoredVersion, List<PositionLotV1> restoredLots) {
    Objects.requireNonNull(accountId, "accountId");
    Objects.requireNonNull(restoredLots, "restoredLots");
    if (restoredVersion < 0L) {
      throw new IllegalArgumentException("restoredVersion must be non-negative");
    }
    List<PositionLotV1> copied = new ArrayList<PositionLotV1>(restoredLots.size());
    for (PositionLotV1 lot : restoredLots) {
      copied.add(Objects.requireNonNull(lot, "lot"));
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      lotsByAccount.put(accountId, Collections.unmodifiableList(copied));
      versionsByAccount.put(accountId, Long.valueOf(restoredVersion));
      hashesByAccount.put(
          accountId, PositionLotPayloadHash.compute(accountId, restoredVersion, copied));
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public MutationBarrierV1 mutationBarrier() {
    return mutationBarrier;
  }

  /** 需要一种精确的实施能力。 */
  private static Candidate requireCandidate(PositionLotCandidate candidate) {
    if (!(candidate instanceof Candidate)) {
      throw new IllegalArgumentException("unknown position-lot candidate capability");
    }
    return (Candidate) candidate;
  }

  private long versionOf(String accountId) {
    Long version = versionsByAccount.get(accountId);
    return version == null ? 0L : version.longValue();
  }

  /** 私人预先构建的出版能力。 */
  private static final class Candidate implements PositionLotCandidate {
    /** 帐户身份。 */
    private final String accountId;

    /** 请求下一个版本。 */
    private final long nextVersion;

    /** 发布前的版本。 */
    private final long previousVersion;

    /** 确切的先前不可变批次。 */
    private final List<PositionLotV1> previousLots;

    /** 先前的有效负载哈希。 */
    private final String previousHash;

    /** 确切的下一个不可变批次。 */
    private final List<PositionLotV1> nextLots;

    /** 下一个有效负载哈希。 */
    private final String nextHash;

    /** 候选者是否是幂等重播。 */
    private final boolean idempotent;

    /** 该候选人是否已发布。 */
    private boolean published;

    /** 创建一名私人候选人。 */
    private Candidate(
        String accountId,
        long nextVersion,
        long previousVersion,
        List<PositionLotV1> previousLots,
        String previousHash,
        List<PositionLotV1> nextLots,
        String nextHash,
        boolean idempotent) {
      this.accountId = accountId;
      this.nextVersion = nextVersion;
      this.previousVersion = previousVersion;
      this.previousLots = previousLots;
      this.previousHash = previousHash;
      this.nextLots = Collections.unmodifiableList(new ArrayList<PositionLotV1>(nextLots));
      this.nextHash = nextHash;
      this.idempotent = idempotent;
    }
  }
}
