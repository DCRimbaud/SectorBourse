/*
 * 职责：承载 Rust 对一次原版月报股息刷新的权威归属结果与只读收益投影。
 * 边界：只保存 Rust 已校验的周期、入账域写入决定和逐标的金额，不计算收益率、日期或收益金额。
 * 失败语义：调用方仅在 writeReport=true 时写入或幂等重写原版 MonthlyReport；DEFERRED 只读。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.contracts.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;

/** Rust 月报股息域领取结果及不可变投影。 */
public final class MonthlyReportDividendClaimV1 {
  /** Rust 对本次刷新的唯一处置。 */
  public enum OutcomeV1 {
    /** 当前回调不是月末关闭点，不写入月报。 */
    DEFERRED,
    /** 首次登记该周期的月报域 claim，应按投影覆盖月报节点。 */
    APPLIED,
    /** 同周期同载荷完全重放，可按同一幂等载荷重写月报。 */
    REPLAYED
  }

  private final long reportingDay;
  private final long period;
  private final OutcomeV1 outcome;
  private final boolean writeReport;
  private final String policyVersion;
  private final long monthlyYieldPpm;
  private final List<IncomeLineV1> lines;
  private final Money totalIncome;
  private final Money totalUpkeep;
  private final Money net;

  /**
   * 创建一个严格闭合的月报股息领取结果。
   *
   * @param reportingDay 非负且由宿主观察到的游戏日
   * @param period 零起算月度周期
   * @param outcome Rust 判定结果
   * @param writeReport 是否应写入或幂等重写原版月报
   * @param policyVersion 收益策略版本
   * @param monthlyYieldPpm 策略比例 ppm（旧模型为月度收益率，新模型为派息比例）
   * @param lines 逐标的非零金额投影
   * @param totalIncome 多头应收总额
   * @param totalUpkeep 空头应付总额
   * @param net 净额
   */
  public MonthlyReportDividendClaimV1(
      long reportingDay,
      long period,
      OutcomeV1 outcome,
      boolean writeReport,
      String policyVersion,
      long monthlyYieldPpm,
      List<IncomeLineV1> lines,
      Money totalIncome,
      Money totalUpkeep,
      Money net) {
    this.reportingDay = reportingDay;
    this.period = period;
    this.outcome = Objects.requireNonNull(outcome, "outcome");
    this.writeReport = writeReport;
    this.policyVersion = requireText(policyVersion, "policyVersion");
    this.monthlyYieldPpm = monthlyYieldPpm;
    this.lines =
        Collections.unmodifiableList(
            new ArrayList<IncomeLineV1>(Objects.requireNonNull(lines, "lines")));
    this.totalIncome = Objects.requireNonNull(totalIncome, "totalIncome");
    this.totalUpkeep = Objects.requireNonNull(totalUpkeep, "totalUpkeep");
    this.net = Objects.requireNonNull(net, "net");
  }

  /** 返回 Rust 归属的宿主观察日。 */
  public long reportingDay() {
    return reportingDay;
  }

  /** 返回零起算月度周期。 */
  public long period() {
    return period;
  }

  /** 返回 Rust 判定结果。 */
  public OutcomeV1 outcome() {
    return outcome;
  }

  /** 返回本次是否应写入原版月报。 */
  public boolean writeReport() {
    return writeReport;
  }

  /** 返回收益策略版本。 */
  public String policyVersion() {
    return policyVersion;
  }

  /** 返回策略比例 ppm（旧模型为月度收益率，新模型为派息比例）。 */
  public long monthlyYieldPpm() {
    return monthlyYieldPpm;
  }

  /** 返回逐标的非零金额投影。 */
  public List<IncomeLineV1> lines() {
    return lines;
  }

  /** 返回多头应收总额。 */
  public Money totalIncome() {
    return totalIncome;
  }

  /** 返回空头应付总额。 */
  public Money totalUpkeep() {
    return totalUpkeep;
  }

  /** 返回净额。 */
  public Money net() {
    return net;
  }

  /** 单标的月报股息行。 */
  public static final class IncomeLineV1 {
    private final String instrumentId;
    private final long signedUnits;
    private final Price cleanMark;
    private final Money amount;
    private final boolean payable;

    /**
     * 创建一行 Rust 已验证投影。
     *
     * @param instrumentId 稳定标的身份
     * @param signedUnits 非零净持仓
     * @param cleanMark 正洁净价
     * @param amount 正金额
     * @param payable 空头应付方向
     */
    public IncomeLineV1(
        String instrumentId, long signedUnits, Price cleanMark, Money amount, boolean payable) {
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.signedUnits = signedUnits;
      this.cleanMark = Objects.requireNonNull(cleanMark, "cleanMark");
      this.amount = Objects.requireNonNull(amount, "amount");
      this.payable = payable;
    }

    /** 返回标的身份。 */
    public String instrumentId() {
      return instrumentId;
    }

    /** 返回带符号净持仓。 */
    public long signedUnits() {
      return signedUnits;
    }

    /** 返回洁净价。 */
    public Price cleanMark() {
      return cleanMark;
    }

    /** 返回正金额。 */
    public Money amount() {
      return amount;
    }

    /** 返回是否为空头应付。 */
    public boolean payable() {
      return payable;
    }
  }

  private static String requireText(String value, String label) {
    return Objects.requireNonNull(value, label);
  }
}
