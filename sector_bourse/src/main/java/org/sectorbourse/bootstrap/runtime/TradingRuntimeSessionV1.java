/*
 * 职责：定义 UI 所需的运行时会话只读边界，使视图不依赖 Java 或 Rust 具体实现。
 * 输入/输出：账户身份输出同一提交窗口的读快照；标的输出公司状态和借券池只读投影。
 * 不变量：实现只能暴露已提交状态，不得通过本接口执行订单、账本或存档修改。
 * 线程/生命周期：由组合根保证主线程调用；关闭后的实现必须稳定报告 closed。
 * 最近修改：2026-12-08 03:55:00 +08:00
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.runtime.CashTradingBorrowReadPortV1;
import org.sectorbourse.contracts.runtime.CashTradingShortPreviewReadPortV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.CompanyValuationQueryV1;
import org.sectorbourse.contracts.runtime.CompanyValuationReadViewV1;
import org.sectorbourse.contracts.runtime.RiskAccountProjectionReadViewV1;

/** Java 与后续 Rust 权威运行时共享的终端只读会话端口。 */
public interface TradingRuntimeSessionV1
    extends CashTradingBorrowReadPortV1, CashTradingShortPreviewReadPortV1 {
  /**
   * 返回同一提交读窗口中的账户、持仓、订单、市场、成交和风险投影。
   *
   * @param accountId 稳定账户身份
   * @return 已提交只读快照
   */
  CoreSessionRuntimeReadSnapshotV1 readSnapshot(String accountId);

  /**
   * 读取指定标的最近一段已提交价格样本。
   *
   * @param instrumentId 稳定标的身份
   * @param maximumSamples 最多返回的样本数
   * @return 按时间升序的不可变样本列表
   */
  List<CommittedPriceSampleV1> readPriceHistory(String instrumentId, int maximumSamples);

  /** 返回运行时会话内全局单调的账本 tick；非 live authority 默认不可用。 */
  default OptionalLong ledgerTick() {
    return OptionalLong.empty();
  }

  /**
   * 返回标的对应的公司生命周期只读状态。
   *
   * @param instrumentId 稳定标的身份
   * @return 可选公司状态
   */
  Optional<CompanyLifecycleStateV1> companyForInstrument(String instrumentId);

  /** 返回由已提交市场父历史和公司生命周期事件派生的完整历史新闻档案。 */
  default Optional<CompanyNewsArchiveSnapshotV1> companyNewsArchive() {
    return Optional.empty();
  }

  /** 通过 Rust 只读计算返回公司财务投影、估值缺口和 5% 单日收敛。 */
  default Optional<CompanyValuationReadViewV1> companyValuation(CompanyValuationQueryV1 query) {
    Objects.requireNonNull(query, "query");
    return Optional.empty();
  }

  /** 通过 Rust READ_RISK 返回排序后的风险持仓、风险订单计数和所选标的借券摘要。 */
  default Optional<RiskAccountProjectionReadViewV1> riskAccountProjection(
      String accountId, String borrowInstrumentId) {
    Objects.requireNonNull(accountId, "accountId");
    return Optional.empty();
  }

  /** 返回已提交的最近一次完整产业停产基线；尚未记录时为空。 */
  default Optional<IndustryDisruptionLedgerSnapshotV1> industryDisruptionLedger() {
    return Optional.empty();
  }

  /** 返回会话是否已关闭。 */
  boolean isClosed();
}
