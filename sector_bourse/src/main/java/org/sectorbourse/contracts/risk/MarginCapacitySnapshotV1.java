/*
 * SXB-FILE-HEADER:BEGIN
 * 文件：MarginCapacitySnapshotV1.java
 * 模块：org.sectorbourse.contracts.risk
 * 主要类型：MarginCapacitySnapshotV1
 *
 * 职责：
 *   汇总同一账户、保存代和风险策略下的全部保证金容量条目，规范化条目排序、校验身份唯一性、
 *   重算 held 总量和跨语言规范状态哈希。
 *
 * 边界与不变量：
 *   快照只表示影子风险容量，不修改现金、账本或订单。held 总量必须等于活动条目金额之和；
 *   reservationId、orderId 和命令身份均唯一；调用方不能发布自报 totalHeld 或 stateHash。
 *
 * 已知风险：
 *   该类当前只由 native 输出和持久化 fixture 解码，不允许调用方直接组装或修改生产 authority。
 *
 * 最近修改：2026-12-19 15:26:51 +08:00
 * SXB-FILE-HEADER:END
 */
package org.sectorbourse.contracts.risk;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.persistence.GenerationId;

/** 一个账户、保存代和风险策略下不可变的保证金容量 journal 快照。 */
public final class MarginCapacitySnapshotV1 {
  /** 当前 schema 版本。 */
  public static final int SCHEMA_VERSION = 1;

  /** 当前 canonical JSON 和状态哈希编码版本。 */
  public static final int CANONICAL_ENCODING_VERSION = 1;

  private static final Comparator<MarginCapacityEntryV1> ENTRY_ORDER =
      new Comparator<MarginCapacityEntryV1>() {
        @Override
        public int compare(MarginCapacityEntryV1 left, MarginCapacityEntryV1 right) {
          return left.reservationId().compareTo(right.reservationId());
        }
      };

  private final String accountId;
  private final GenerationId generationId;
  private final String riskPolicyId;
  private final String riskPolicyHash;
  private final List<MarginCapacityEntryV1> entries;
  private final Money totalHeld;
  private final String stateHash;

  /**
   * 创建一个经过身份、held 总量和状态哈希闭合校验的快照。
   *
   * @param accountId 账户身份
   * @param generationId 保存代
   * @param riskPolicyId 风险策略身份
   * @param riskPolicyHash 风险策略哈希
   * @param sourceEntries 待复制的条目
   * @param reportedTotalHeld 来自 wire 的 held 总量
   * @throws IllegalArgumentException 身份重复、条目无效或 held 总量不闭合时抛出
   */
  public MarginCapacitySnapshotV1(
      String accountId,
      GenerationId generationId,
      String riskPolicyId,
      String riskPolicyHash,
      List<MarginCapacityEntryV1> sourceEntries,
      Money reportedTotalHeld) {
    this.accountId = StockRiskContractText.requireIdentifier(accountId, "accountId", 64);
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.riskPolicyId = StockRiskContractText.requireIdentifier(riskPolicyId, "riskPolicyId", 96);
    this.riskPolicyHash = StockRiskContractText.requireSha256(riskPolicyHash, "riskPolicyHash");
    Objects.requireNonNull(sourceEntries, "sourceEntries");
    this.entries = normalizeEntries(sourceEntries);
    this.totalHeld = computeTotalHeld(this.entries);
    if (!this.totalHeld.equals(Objects.requireNonNull(reportedTotalHeld, "reportedTotalHeld"))) {
      throw new IllegalArgumentException("total held does not match held entries");
    }
    this.stateHash =
        MarginCapacityCanonicalHashV1.compute(
            this.accountId,
            this.generationId,
            this.riskPolicyId,
            this.riskPolicyHash,
            this.entries,
            this.totalHeld.minorUnits());
  }

  /**
   * 返回账户身份。
   *
   * @return 稳定账户 id
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回保存代。
   *
   * @return 定宽 generation
   */
  public GenerationId generationId() {
    return generationId;
  }

  /**
   * 返回风险策略身份。
   *
   * @return 版本化策略 id
   */
  public String riskPolicyId() {
    return riskPolicyId;
  }

  /**
   * 返回风险策略哈希。
   *
   * @return 小写 SHA-256
   */
  public String riskPolicyHash() {
    return riskPolicyHash;
  }

  /**
   * 返回按 reservationId 排序的不可变条目。
   *
   * @return 防御性复制的有序列表
   */
  public List<MarginCapacityEntryV1> entries() {
    return Collections.unmodifiableList(new ArrayList<MarginCapacityEntryV1>(entries));
  }

  /**
   * 返回活动条目占用的容量。
   *
   * @return 由活动条目重算的非负金额
   */
  public Money totalHeld() {
    return totalHeld;
  }

  /**
   * 返回规范状态哈希。
   *
   * @return 小写 SHA-256
   */
  public String stateHash() {
    return stateHash;
  }

  private static List<MarginCapacityEntryV1> normalizeEntries(
      List<MarginCapacityEntryV1> sourceEntries) {
    List<MarginCapacityEntryV1> copied = new ArrayList<MarginCapacityEntryV1>(sourceEntries.size());
    Set<String> reservationIds = new HashSet<String>();
    Set<String> orderIds = new HashSet<String>();
    Set<String> commandIds = new HashSet<String>();
    for (MarginCapacityEntryV1 entry : sourceEntries) {
      MarginCapacityEntryV1 checked = Objects.requireNonNull(entry, "entry");
      if (!reservationIds.add(checked.reservationId())) {
        throw new IllegalArgumentException("duplicate reservationId");
      }
      if (!orderIds.add(checked.orderId())) {
        throw new IllegalArgumentException("duplicate orderId");
      }
      if (!commandIds.add(checked.reserveCommandId())) {
        throw new IllegalArgumentException("duplicate reserveCommandId");
      }
      if (checked.settleCommandId().isPresent()
          && !commandIds.add(checked.settleCommandId().get())) {
        throw new IllegalArgumentException("duplicate settleCommandId");
      }
      copied.add(checked);
    }
    Collections.sort(copied, ENTRY_ORDER);
    return Collections.unmodifiableList(copied);
  }

  private static Money computeTotalHeld(List<MarginCapacityEntryV1> entries) {
    Money total = Money.zero();
    for (MarginCapacityEntryV1 entry : entries) {
      if (entry.isHeld()) {
        try {
          total = total.plus(entry.amount().minus(entry.releasedAmount()));
        } catch (ArithmeticException exception) {
          throw new IllegalArgumentException("held capacity overflows Java long", exception);
        }
      }
    }
    return total;
  }
}
