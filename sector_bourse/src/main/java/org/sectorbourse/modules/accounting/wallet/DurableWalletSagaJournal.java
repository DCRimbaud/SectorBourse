/*
 * 职责：耐用的钱包日记适配器，绝不允许继续进行未经确认的更换。 内存中委托提供确定性排序和不可变快照。每一个都变了 然后意图替换必须通过耐久性端口。如果检查点抛出异常，这 适配器永久锁定当前进程：读取和写入失败关闭，直到新的进程 日志是根据经过验证的一代重建的。这避免了从意图中推进传奇 其 PREPARED 证据可能尚未保存。
 * 边界：钱包 saga 拥有 intent、journal 和补偿权威；外部钱包写入必须幂等，未知结果不得自动重试。
 * 持久化：每次状态推进先通过 checkpoint 写入门；未确认写入不得更新内存快照。
 */
package org.sectorbourse.modules.accounting.wallet;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.wallet.SagaState;
import org.sectorbourse.contracts.wallet.WalletIntent;
import org.sectorbourse.contracts.wallet.WalletPersistenceScopeV1;
import org.sectorbourse.contracts.wallet.WalletSagaJournal;
import org.sectorbourse.contracts.wallet.WalletSagaJournalDurabilityPort;
import org.sectorbourse.contracts.wallet.WalletSagaJournalSnapshotPort;
import org.sectorbourse.contracts.wallet.WalletSagaJournalSnapshotV1;
import org.sectorbourse.contracts.wallet.WalletSagaPortException;

/**
 * 耐用的钱包日记适配器，绝不允许继续进行未经确认的更换。
 *
 * <p>内存中委托提供确定性排序和不可变快照。每一个都变了 然后意图替换必须通过耐久性端口。如果检查点抛出异常，这 适配器永久锁定当前进程：读取和写入失败关闭，直到新的进程
 * 日志是根据经过验证的一代重建的。这避免了从意图中推进传奇 其 PREPARED 证据可能尚未保存。
 */
public final class DurableWalletSagaJournal
    implements WalletSagaJournal, WalletSagaJournalSnapshotPort {
  /** 用作实时工作集的确定性内存日志。 */
  private final InMemoryWalletSagaJournal delegate;

  /** 生成检查点边界。 */
  private final WalletSagaJournalDurabilityPort durabilityPort;

  /** 阻止此过程中以后每次读取或写入的非空证据。 */
  private String lockEvidence;

  /** 成功终态尚未随正常存档落盘时，下一次 checkpoint 必须一并固化 ACCOUNTS。 */
  private boolean accountsDirty;

  /**
   * 从经过验证的持久快照创建一份持久日志。
   *
   * @param initialSnapshot 从活跃生成中加载的钱包日志快照
   * @param durabilityPort 生成检查点边界
   * @throws NullPointerException 如果参数是 {@code null}
   */
  public DurableWalletSagaJournal(
      WalletSagaJournalSnapshotV1 initialSnapshot, WalletSagaJournalDurabilityPort durabilityPort) {
    this.delegate =
        new InMemoryWalletSagaJournal(Objects.requireNonNull(initialSnapshot, "initialSnapshot"));
    this.durabilityPort = Objects.requireNonNull(durabilityPort, "durabilityPort");
  }

  /**
   * 在日志未恢复锁定时找到一个意图。
   *
   * @param walletIntentId 稳定的钱包意图身份
   * @return 可选的持久意图
   * @throws WalletSagaPortException 如果日志被锁定或无法读取
   */
  @Override
  public synchronized Optional<WalletIntent> find(String walletIntentId)
      throws WalletSagaPortException {
    requireUnlocked();
    return delegate.find(walletIntentId);
  }

  /**
   * 替换一个意图并需要确认的生成检查点。
   *
   * <p>相同的替换是无操作的，因为先前提交的值已经匹配。一个 不同的值首先安装在工作集中，然后设置检查点。检查点失败 锁定日志而不声明替换失败；重新加载将决定 哪一代是活跃的。
   *
   * @param intent 替换意图
   * @throws WalletSagaPortException 如果日志被锁定或检查点未确认
   */
  @Override
  public synchronized void save(WalletIntent intent) throws WalletSagaPortException {
    save(intent, WalletPersistenceScopeV1.ACCOUNTS_AND_JOURNAL);
  }

  /**
   * 按明确域范围替换意图并执行 checkpoint。
   *
   * @param intent 替换意图
   * @param scope 本次持久化需要更新的业务域
   * @throws WalletSagaPortException 如果日志被锁定或 checkpoint 未确认
   */
  public synchronized void save(WalletIntent intent, WalletPersistenceScopeV1 scope)
      throws WalletSagaPortException {
    requireUnlocked();
    WalletIntent required = Objects.requireNonNull(intent, "intent");
    WalletPersistenceScopeV1 requiredScope = Objects.requireNonNull(scope, "scope");
    Optional<WalletIntent> existing = delegate.find(required.walletIntentId());
    if (existing.isPresent() && existing.get().equals(required)) {
      return;
    }

    delegate.save(required);
    try {
      WalletPersistenceScopeV1 effectiveScope =
          accountsDirty ? WalletPersistenceScopeV1.ACCOUNTS_AND_JOURNAL : requiredScope;
      durabilityPort.checkpoint(delegate.snapshot(), effectiveScope);
      accountsDirty = false;
    } catch (WalletSagaPortException exception) {
      lockEvidence = "wallet-journal-checkpoint-unconfirmed";
      throw exception;
    } catch (RuntimeException exception) {
      lockEvidence = "wallet-journal-checkpoint-runtime-failure";
      throw new WalletSagaPortException("Wallet journal checkpoint failed unexpectedly", exception);
    }
  }

  @Override
  public synchronized void saveTerminalRecoverable(WalletIntent intent)
      throws WalletSagaPortException {
    requireUnlocked();
    WalletIntent required = Objects.requireNonNull(intent, "intent");
    if (required.state() != SagaState.COMPLETED
        && required.state() != SagaState.PARTIALLY_APPLIED) {
      throw new IllegalArgumentException("terminal recovery cache requires a success final state");
    }
    delegate.save(required);
    accountsDirty = true;
  }

  /**
   * 当日志未恢复锁定时返回所有意图。
   *
   * @return 按身份排序的不可变意图
   * @throws WalletSagaPortException 如果日志被锁定或无法读取
   */
  @Override
  public synchronized List<WalletIntent> findAll() throws WalletSagaPortException {
    requireUnlocked();
    return delegate.findAll();
  }

  /**
   * 捕获普通游戏保存的当前快照。
   *
   * @return 不可变的钱包日志快照
   * @throws IllegalStateException 如果日志是恢复锁定的
   */
  @Override
  public synchronized WalletSagaJournalSnapshotV1 snapshot() {
    if (lockEvidence != null) {
      throw new IllegalStateException("wallet journal requires recovery: " + lockEvidence);
    }
    return delegate.snapshot();
  }

  /** 测试此进程是否已锁定日志。 未确认的检查点之后的 @return {@code true} */
  public synchronized boolean isWriteLocked() {
    return lockEvidence != null;
  }

  private void requireUnlocked() throws WalletSagaPortException {
    if (lockEvidence != null) {
      throw new WalletSagaPortException("Wallet journal requires recovery: " + lockEvidence);
    }
  }
}
