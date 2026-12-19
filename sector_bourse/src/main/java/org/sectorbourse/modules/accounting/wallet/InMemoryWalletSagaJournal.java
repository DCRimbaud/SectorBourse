/*
 * 职责：用于离线钱包传奇测试和本地原型的确定性内存日志。 适配器通过一个监视器实现日志合约的原子替换语义 和一张排序的地图。它不写入正式保存或 Starsector 持久数据。
 * 边界：钱包 saga 拥有 intent、journal 和补偿权威；外部钱包写入必须幂等，未知结果不得自动重试。
 */
package org.sectorbourse.modules.accounting.wallet;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.sectorbourse.contracts.wallet.WalletIntent;
import org.sectorbourse.contracts.wallet.WalletSagaJournal;
import org.sectorbourse.contracts.wallet.WalletSagaJournalSnapshotPort;
import org.sectorbourse.contracts.wallet.WalletSagaJournalSnapshotV1;

/**
 * 用于离线钱包传奇测试和本地原型的确定性内存日志。
 *
 * <p>适配器通过一个监视器实现日志合约的原子替换语义 和一张排序的地图。它不写入正式保存或 Starsector 持久数据。
 */
public final class InMemoryWalletSagaJournal
    implements WalletSagaJournal, WalletSagaJournalSnapshotPort {
  /** 持久意图按稳定的钱包意图身份排序。 */
  private final Map<String, WalletIntent> intents = new TreeMap<String, WalletIntent>();

  /** 创建一个空的本地日志。 */
  public InMemoryWalletSagaJournal() {}

  /**
   * 从一个持久快照创建本地日志。
   *
   * @param snapshot 不可变的钱包日志快照
   * @throws NullPointerException 如果 {@code snapshot} 是 {@code null}
   */
  public InMemoryWalletSagaJournal(WalletSagaJournalSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    for (WalletIntent intent : snapshot.intents()) {
      intents.put(intent.walletIntentId(), intent);
    }
  }

  /**
   * 找到一个持久的本地意图。
   *
   * @param walletIntentId 稳定钱包传奇身份
   * @return 可选的持久意图
   */
  @Override
  public synchronized Optional<WalletIntent> find(String walletIntentId) {
    Objects.requireNonNull(walletIntentId, "walletIntentId");
    return Optional.ofNullable(intents.get(walletIntentId));
  }

  /**
   * 以原子方式存储或替换一个不可变的本地意图。
   *
   * @param intent 意图坚持
   */
  @Override
  public synchronized void save(WalletIntent intent) {
    Objects.requireNonNull(intent, "intent");
    intents.put(intent.walletIntentId(), intent);
  }

  /**
   * 返回每个本地意图的稳定不可变快照。
   *
   * @return 按身份排序的不可变意图
   */
  @Override
  public synchronized List<WalletIntent> findAll() {
    return Collections.unmodifiableList(new ArrayList<WalletIntent>(intents.values()));
  }

  /**
   * 将当前日志捕获为一个不可变的规范快照。
   *
   * @return 不可变的钱包日志快照
   */
  public synchronized WalletSagaJournalSnapshotV1 snapshot() {
    return new WalletSagaJournalSnapshotV1(new ArrayList<WalletIntent>(intents.values()));
  }
}
