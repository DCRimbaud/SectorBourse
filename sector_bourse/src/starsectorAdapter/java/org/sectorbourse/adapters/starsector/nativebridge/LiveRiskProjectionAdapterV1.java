/*
 * 职责：把 native live risk 响应映射为现有 Java 风险读模型。
 * 边界：严格校验 status、金额和仓位身份；未知字段、越界或状态歧义时 fail closed。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import org.sectorbourse.bootstrap.runtime.SessionRuntimeRiskProjectionV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.risk.StockRiskMarkV1;
import org.sectorbourse.contracts.risk.StockRiskPolicyV1;
import org.sectorbourse.contracts.risk.StockRiskPositionValuationV1;
import org.sectorbourse.contracts.risk.StockRiskReasonCodeV1;
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;
import org.sectorbourse.contracts.risk.StockRiskStatusV1;

/**
 * 将单个原生股票风险结果严格映射到既有 Java 风险契约的适配器。
 *
 * <p>原生结果只作为证据，不作为第二 schema 权威。适配器保留调用方/原生请求上下文，验证结果没有 改变当前 observation，拒绝不支持的政策身份，并通过公开校验构造器重建所有
 * Java 风险值。 原生 {@code UNAVAILABLE} 只映射为显式不可用原因，绝不变为空快照或伪快照。
 *
 * <p>已知边界：{@code RiskReadResultV1} 没有账户字段。账户归属由原生读取调用保证，缺失或未知账户 会在适配器收到结果前失败。请求账户只用于构造 Java
 * 契约，不能从风险载荷猜测或伪造。
 */
public final class LiveRiskProjectionAdapterV1
    implements SessionRuntimeRiskProjectionV1.RuntimeRiskReadPortV1 {
  private final LiveRuntimeClientV1 client;

  /**
   * 为已打开的 owner 线程客户端创建只读适配器。
   *
   * @param client 强类型 live-runtime 客户端
   */
  public LiveRiskProjectionAdapterV1(LiveRuntimeClientV1 client) {
    this.client = Objects.requireNonNull(client, "client");
  }

  /**
   * 在不修改运行时状态的前提下读取并映射当前股票风险结果。
   *
   * <p>读取前先快照客户端 observation，以其中的 generation 和 sequence 作为显式 fence； 返回风险 observation 与读取后客户端
   * observation 都必须等于原值。sequence、day、tick、 generation 或 state hash 任一变化都会在暴露映射结果前 fail closed。
   *
   * @param accountId 稳定账户身份
   * @param riskPolicyId 稳定风险政策身份
   * @return 完整可用风险快照或显式不可用原因
   */
  @Override
  public StockRiskResultV1 readRisk(String accountId, String riskPolicyId) {
    requireText(accountId, "accountId");
    requireText(riskPolicyId, "riskPolicyId");
    LiveRuntimeClientV1.ObservationV1 before = client.observation();
    LiveRuntimeClientV1.RiskReadResultV1 result =
        client.readRisk(before.generation(), before.sequence(), accountId, riskPolicyId);
    LiveRuntimeClientV1.ObservationV1 after = client.observation();
    if (!before.equals(after) || !before.equals(result.observation())) {
      throw mappingFailure("risk read observation changed or differs from its fence", null);
    }
    return mapResult(accountId, riskPolicyId, result, before);
  }

  private static StockRiskResultV1 mapResult(
      String accountId,
      String requestedPolicyId,
      LiveRuntimeClientV1.RiskReadResultV1 result,
      LiveRuntimeClientV1.ObservationV1 observation) {
    Objects.requireNonNull(result, "result");
    Objects.requireNonNull(observation, "observation");
    StockRiskPolicyV1 policy = StockRiskPolicyV1.currentRetailDefault();
    if (!policy.policyId().equals(requestedPolicyId)
        || !policy.policyId().equals(result.riskPolicyId())
        || !policy.policyHash().equals(result.riskPolicyHash())) {
      throw mappingFailure("risk result policy is not the supported retail policy", null);
    }
    if (result.evaluationStatus() == LiveRuntimeClientV1.RiskEvaluationStatusV1.AVAILABLE) {
      if (result.riskStatus() == null || result.reasonCode() != null || result.snapshot() == null) {
        throw mappingFailure("available risk result payload is not closed", null);
      }
      try {
        StockRiskSnapshotV1 snapshot =
            mapSnapshot(accountId, policy, result.riskStatus(), result.snapshot(), observation);
        if (snapshot.status() != mapStatus(result.riskStatus())) {
          throw new IllegalArgumentException("risk status differs after Java validation");
        }
        if (snapshot.canOpenRisk() != result.snapshot().canOpenRisk()
            || snapshot.requiresLiquidation() != result.snapshot().requiresLiquidation()) {
          throw new IllegalArgumentException("risk action flags do not close");
        }
        return StockRiskResultV1.available(snapshot);
      } catch (ArithmeticException exception) {
        throw mappingFailure("risk mapping overflowed exact Java arithmetic", exception);
      } catch (IllegalArgumentException exception) {
        throw mappingFailure("risk mapping violates the Java risk contract", exception);
      }
    }
    if (result.evaluationStatus() != LiveRuntimeClientV1.RiskEvaluationStatusV1.UNAVAILABLE
        || result.riskStatus() != null
        || result.reasonCode() == null
        || result.snapshot() != null) {
      throw mappingFailure("unavailable risk result payload is not closed", null);
    }
    return StockRiskResultV1.unavailable(mapReason(result.reasonCode()));
  }

  private static StockRiskSnapshotV1 mapSnapshot(
      String accountId,
      StockRiskPolicyV1 policy,
      LiveRuntimeClientV1.RiskStatusV1 nativeStatus,
      LiveRuntimeClientV1.RiskSnapshotV1 source,
      LiveRuntimeClientV1.ObservationV1 observation) {
    List<StockRiskPositionValuationV1> positions =
        new ArrayList<StockRiskPositionValuationV1>(source.positions().size());
    for (LiveRuntimeClientV1.RiskPositionViewV1 position : source.positions()) {
      positions.add(mapPosition(position, policy, observation));
    }
    OptionalLong marginRatioPpm;
    if (source.marginRatioPpm() == null) {
      marginRatioPpm = OptionalLong.empty();
    } else {
      marginRatioPpm = OptionalLong.of(source.marginRatioPpm().longValue());
    }
    return new StockRiskSnapshotV1(
        accountId,
        policy,
        observation.tick(),
        Money.ofMinorUnits(source.cashMinorUnits()),
        Money.ofMinorUnits(source.cashFreeMinorUnits()),
        Money.ofMinorUnits(source.cashReservedOrderMinorUnits()),
        Money.ofMinorUnits(source.cashRestrictedShortMinorUnits()),
        Money.ofMinorUnits(source.cashSettlementHoldbackMinorUnits()),
        Money.ofMinorUnits(source.cashPayableReserveMinorUnits()),
        Money.ofMinorUnits(source.loanMinorUnits()),
        Money.ofMinorUnits(source.debtMinorUnits()),
        Money.ofMinorUnits(source.payableMinorUnits()),
        Money.ofMinorUnits(source.longRiskValueMinorUnits()),
        Money.ofMinorUnits(source.shortRiskValueMinorUnits()),
        Money.ofMinorUnits(source.grossExposureMinorUnits()),
        Money.ofMinorUnits(source.netExposureMinorUnits()),
        Money.ofMinorUnits(source.marginEquityMinorUnits()),
        Money.ofMinorUnits(source.initialMarginMinorUnits()),
        Money.ofMinorUnits(source.maintenanceMarginMinorUnits()),
        Money.ofMinorUnits(source.warningMarginMinorUnits()),
        Money.ofMinorUnits(source.liquidationMarginMinorUnits()),
        source.explicitMarginAmounts(),
        Money.ofMinorUnits(source.reservedMarginCapacityMinorUnits()),
        Money.ofMinorUnits(source.availableMarginMinorUnits()),
        Money.ofMinorUnits(source.riskBufferMinorUnits()),
        marginRatioPpm,
        mapStatus(nativeStatus),
        positions);
  }

  private static StockRiskPositionValuationV1 mapPosition(
      LiveRuntimeClientV1.RiskPositionViewV1 source,
      StockRiskPolicyV1 policy,
      LiveRuntimeClientV1.ObservationV1 observation) {
    Objects.requireNonNull(source, "position");
    if (source.signedUnits() == 0L
        || source.isLong() != (source.signedUnits() > 0L)
        || source.markPrice() == null
        || source.markTick() == null
        || source.markEvidenceHash() == null) {
      throw new IllegalArgumentException("risk position direction or mark evidence is incomplete");
    }
    long markTick = source.markTick().longValue();
    if (markTick > observation.tick()
        || observation.tick() - markTick > policy.maximumMarkAgeTicks()) {
      throw new IllegalArgumentException("risk position mark is future or stale");
    }
    Price markPrice = source.markPrice();
    return new StockRiskPositionValuationV1(
        source.instrumentId(),
        source.signedUnits(),
        StockRiskMarkV1.available(markPrice, markTick, source.markEvidenceHash()),
        Money.ofMinorUnits(source.riskNotionalMinorUnits()),
        Money.ofMinorUnits(source.initialMarginMinorUnits()),
        Money.ofMinorUnits(source.maintenanceMarginMinorUnits()),
        Money.ofMinorUnits(source.warningMarginMinorUnits()),
        Money.ofMinorUnits(source.liquidationMarginMinorUnits()));
  }

  private static StockRiskStatusV1 mapStatus(LiveRuntimeClientV1.RiskStatusV1 status) {
    Objects.requireNonNull(status, "status");
    switch (status) {
      case NO_EXPOSURE:
        return StockRiskStatusV1.NO_EXPOSURE;
      case HEALTHY:
        return StockRiskStatusV1.HEALTHY;
      case WARNING:
        return StockRiskStatusV1.WARNING;
      case MARGIN_CALL:
        return StockRiskStatusV1.MARGIN_CALL;
      case LIQUIDATION_REQUIRED:
        return StockRiskStatusV1.LIQUIDATION_REQUIRED;
      default:
        throw new AssertionError("unreachable risk status: " + status);
    }
  }

  private static StockRiskReasonCodeV1 mapReason(LiveRuntimeClientV1.RiskReasonCodeV1 reason) {
    Objects.requireNonNull(reason, "reason");
    switch (reason) {
      case MISSING_MARK:
        return StockRiskReasonCodeV1.MISSING_MARK;
      case STALE_MARK:
        return StockRiskReasonCodeV1.STALE_MARK;
      case INCONSISTENT_MARK:
        return StockRiskReasonCodeV1.INCONSISTENT_MARK;
      case OVERFLOW:
        return StockRiskReasonCodeV1.OVERFLOW;
      default:
        throw new AssertionError("unreachable risk reason: " + reason);
    }
  }

  private static void requireText(String value, String label) {
    if (value == null || value.isEmpty()) {
      throw mappingFailure(label + " must be a non-empty string", null);
    }
  }

  private static LiveRuntimeClientException mappingFailure(String diagnostic, Throwable cause) {
    return new LiveRuntimeClientException(
        LiveRuntimeClientV1.DOMAIN_MAPPING_DIAGNOSTIC,
        "",
        diagnostic,
        null,
        cause,
        LiveRuntimeErrorContractV1.hostDomainMappingFailure());
  }
}
