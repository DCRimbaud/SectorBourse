/*
 * 职责：组合 Rust 权威现金会话对 UI 暴露的账户、订单、风险、借券池和 observation 只读端口。
 * 边界：不包含命令提交、Java 账本、市场模拟或公司生命周期。
 * 线程/生命周期：实现必须保持 owner-thread 和关闭后 fail-closed 语义。
 * 最近修改：2026-12-08 03:55:00 +08:00
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.risk.CircuitBreakerEvidenceV1;
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadPortV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingBorrowReadPortV1;
import org.sectorbourse.contracts.runtime.CashTradingObservationV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderReadPortV1;
import org.sectorbourse.contracts.runtime.CashTradingRiskReadPortV1;
import org.sectorbourse.contracts.runtime.CashTradingShortPreviewReadPortV1;
import org.sectorbourse.contracts.runtime.CompanyValuationQueryV1;
import org.sectorbourse.contracts.runtime.CompanyValuationReadViewV1;
import org.sectorbourse.contracts.runtime.RiskAccountProjectionReadViewV1;

/** Rust 权威现金会话的只读组合端口。 */
public interface RustCashTradingReadPortV1
    extends AutoCloseable,
        CashTradingAccountReadPortV1,
        CashTradingBorrowReadPortV1,
        CashTradingOrderReadPortV1,
        CashTradingRiskReadPortV1,
        CashTradingShortPreviewReadPortV1 {
  /** 返回当前权威 observation。 */
  CashTradingObservationV1 observation();

  /** 读取账户视图，并在同一实现对支持的实现中附带 Rust 生命周期终止就绪投影。 */
  default CashTradingAccountReadViewV1 readAccount(
      String accountId,
      List<CashTradingAccountReadViewV1.LifecycleMarketContextV1> lifecycleMarkets) {
    Objects.requireNonNull(lifecycleMarkets, "lifecycleMarkets");
    return readAccount(accountId);
  }

  /**
   * 通过一次 READ_RISK 同时读取账户风险结果和逐标的熔断证据。
   *
   * @param accountId 稳定账户身份
   * @param riskPolicyId 稳定股票风险策略身份
   * @return 同一 observation 的风险结果与熔断证据
   */
  RiskWithCircuitBreakersV1 readRiskWithCircuitBreakers(String accountId, String riskPolicyId);

  /** 通过一次带投影请求的 READ_RISK 返回 Rust 账户风险与借券摘要。 */
  default Optional<RiskAccountProjectionReadViewV1> readRiskAccountProjection(
      String accountId, String riskPolicyId, String borrowInstrumentId) {
    Objects.requireNonNull(accountId, "accountId");
    Objects.requireNonNull(riskPolicyId, "riskPolicyId");
    return Optional.empty();
  }

  /** 在 owner 线程的 generation/sequence 栅栏内读取 Rust 公司财务与估值投影。 */
  CompanyValuationReadViewV1 readCompanyValuation(CompanyValuationQueryV1 query);

  /** 返回会话是否关闭。 */
  boolean isClosed();

  /** 关闭底层 Rust handle。 */
  @Override
  void close();

  /** 同一 READ_RISK 结果中的风险与熔断证据组合。 */
  final class RiskWithCircuitBreakersV1 {
    private final CashTradingObservationV1 observation;
    private final StockRiskResultV1 riskResult;
    private final List<CircuitBreakerEvidenceV1> circuitBreakers;

    /**
     * 创建绑定读取 observation 的不可变组合。
     *
     * @param observation 产生本次风险与熔断证据的权威 observation
     * @param riskResult 已映射的股票风险结果
     * @param circuitBreakers 按标的排序的熔断证据
     */
    public RiskWithCircuitBreakersV1(
        CashTradingObservationV1 observation,
        StockRiskResultV1 riskResult,
        List<CircuitBreakerEvidenceV1> circuitBreakers) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.riskResult = Objects.requireNonNull(riskResult, "riskResult");
      Objects.requireNonNull(circuitBreakers, "circuitBreakers");
      List<CircuitBreakerEvidenceV1> copied =
          new ArrayList<CircuitBreakerEvidenceV1>(circuitBreakers.size());
      for (CircuitBreakerEvidenceV1 evidence : circuitBreakers) {
        copied.add(Objects.requireNonNull(evidence, "circuitBreaker"));
      }
      this.circuitBreakers = Collections.unmodifiableList(copied);
    }

    /** 返回产生本次风险与熔断证据的权威 observation。 */
    public CashTradingObservationV1 observation() {
      return observation;
    }

    /** 返回股票风险结果。 */
    public StockRiskResultV1 riskResult() {
      return riskResult;
    }

    /** 返回不可变熔断证据列表。 */
    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is copied and wrapped with Collections.unmodifiableList.")
    public List<CircuitBreakerEvidenceV1> circuitBreakers() {
      return circuitBreakers;
    }
  }
}
