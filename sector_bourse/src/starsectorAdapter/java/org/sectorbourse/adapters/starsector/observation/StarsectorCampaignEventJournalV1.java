/*
 * 职责：保存当前战役会话内有限的离散 Campaign listener 观察，并按来源哈希去重。
 * 输入/输出：listener 写入不可变 GamePublicEventObservation；生产信号端口按游戏日读取短窗口，
 * 诊断读取最近条目。
 * 边界：不持有 SectorAPI、MarketAPI、listener 或可变领域对象；不写入存档，不推导价格方向。
 * 失败语义：容量满时逐出最旧条目；重复来源只保留一条，后续信号资格可单向升级。
 * 线程/生命周期：所有方法同步；新战役或 F8 reload 创建新实例，旧实例不跨 sector 复用。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 当前战役会话内 bounded、按来源去重的 Campaign listener 事件日志。 */
public final class StarsectorCampaignEventJournalV1 {
  public static final int DEFAULT_CAPACITY = 64;

  private final int capacity;
  private final Deque<EntryV1> entries = new ArrayDeque<EntryV1>();
  private final Map<String, EntryV1> entriesBySourceHash = new HashMap<String, EntryV1>();

  /** 创建默认容量的日志。 */
  public StarsectorCampaignEventJournalV1() {
    this(DEFAULT_CAPACITY);
  }

  /**
   * 创建固定容量的日志。
   *
   * @param capacity 正容量
   */
  public StarsectorCampaignEventJournalV1(int capacity) {
    if (capacity < 1 || capacity > 4_096) {
      throw new IllegalArgumentException("capacity must be between 1 and 4096");
    }
    this.capacity = capacity;
  }

  /**
   * 记录一条事件观察。
   *
   * @param gameDay 非负游戏日
   * @param signalEligible 是否允许生产信号端口消费
   * @param observation 不可变事件观察
   * @return true 表示新增或提升了已有来源的信号资格
   */
  public synchronized boolean record(
      long gameDay, boolean signalEligible, GamePublicEventObservation observation) {
    if (gameDay < 0L) {
      throw new IllegalArgumentException("gameDay must be non-negative");
    }
    Objects.requireNonNull(observation, "observation");
    EntryV1 existing = entriesBySourceHash.get(observation.sourceHash());
    if (existing != null) {
      if (signalEligible && !existing.signalEligible) {
        existing.signalEligible = true;
        return true;
      }
      return false;
    }
    if (entries.size() >= capacity) {
      EntryV1 removed = entries.removeFirst();
      entriesBySourceHash.remove(removed.observation.sourceHash());
    }
    EntryV1 entry = new EntryV1(gameDay, signalEligible, observation);
    entries.addLast(entry);
    entriesBySourceHash.put(observation.sourceHash(), entry);
    return true;
  }

  /**
   * 返回当前日和前一日的 signal-eligible 观察，保持写入顺序。
   *
   * @param currentDay 当前非负游戏日
   * @return 不可修改列表
   */
  public synchronized List<GamePublicEventObservation> observationsForSignal(long currentDay) {
    if (currentDay < 0L) {
      throw new IllegalArgumentException("currentDay must be non-negative");
    }
    long earliestDay = Math.max(0L, currentDay - 1L);
    List<GamePublicEventObservation> result = new ArrayList<GamePublicEventObservation>();
    for (EntryV1 entry : entries) {
      if (entry.signalEligible && entry.gameDay >= earliestDay && entry.gameDay <= currentDay) {
        result.add(entry.observation);
      }
    }
    return Collections.unmodifiableList(result);
  }

  /**
   * 返回最近的观察，最新条目在前。
   *
   * @param limit 最大条目数
   * @return 不可修改列表
   */
  public synchronized List<GamePublicEventObservation> recent(int limit) {
    if (limit < 0) {
      throw new IllegalArgumentException("limit must be non-negative");
    }
    List<GamePublicEventObservation> result =
        new ArrayList<GamePublicEventObservation>(Math.min(limit, entries.size()));
    int remaining = limit;
    for (Iterator<EntryV1> iterator = entries.descendingIterator();
        iterator.hasNext() && remaining > 0;
        remaining--) {
      result.add(iterator.next().observation);
    }
    return Collections.unmodifiableList(result);
  }

  /** 返回当前条目数。 */
  public synchronized int size() {
    return entries.size();
  }

  /** 清空所有条目。 */
  public synchronized void clear() {
    entries.clear();
    entriesBySourceHash.clear();
  }

  private static final class EntryV1 {
    private final long gameDay;
    private boolean signalEligible;
    private final GamePublicEventObservation observation;

    private EntryV1(long gameDay, boolean signalEligible, GamePublicEventObservation observation) {
      this.gameDay = gameDay;
      this.signalEligible = signalEligible;
      this.observation = observation;
    }
  }
}
