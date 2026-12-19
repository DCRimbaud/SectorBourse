/*
 * 职责：以固定公司目录迁移预览为输入，生成整份 Core runtime 的不可变迁移候选。
 * 边界：只读旧快照，生命周期身份、嵌入状态与组合摘要经显式 Rust 端口计算；不直接写 StateStore、不修改当前 runtime。
 * 失败语义：端口缺失、目录缺失、主键冲突或任一 owner 闭包失败时抛出异常，不返回半成品候选。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.application.company;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.sectorbourse.contracts.company.CompanyCatalogInstrumentMigrationMapV1;
import org.sectorbourse.contracts.company.CompanyCatalogMigrationPlanV1;
import org.sectorbourse.contracts.company.CompanyCatalogRustRekeyMappingV1;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionBatchV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteV1;

/** 公司目录身份与股票主键联合迁移的纯域入口。 */
public final class CompanyCatalogIdentityMigrationServiceV1 {
  private CompanyCatalogIdentityMigrationServiceV1() {}

  /** 计算迁移后恢复组合摘要的显式 Rust 端口。 */
  public interface PortV1 {
    /** 从完整初始 lane、策略与显式组件列表派生组合摘要。 */
    String recoverPortfolioCompositionHash(
        String runtimeId,
        GenerationId generationId,
        RuntimeFillPortfolioSnapshotV1 portfolio,
        FillImpactTransitionPolicyV1 impactPolicy,
        OrderReservationPolicyV1 reservationPolicy,
        List<String> componentIds);

    /** 返回未绑定端口；任何调用都会显式失败。 */
    static PortV1 unbound() {
      return new PortV1() {
        @Override
        public String recoverPortfolioCompositionHash(
            String runtimeId,
            GenerationId generationId,
            RuntimeFillPortfolioSnapshotV1 portfolio,
            FillImpactTransitionPolicyV1 impactPolicy,
            OrderReservationPolicyV1 reservationPolicy,
            List<String> componentIds) {
          throw new IllegalStateException("runtime composition identity port is unbound");
        }
      };
    }
  }

  /**
   * 从旧完整快照生成新的联合迁移候选。
   *
   * <p>调用方必须在候选完整构造成功后才可将其编码并发布为新代次；旧快照保持只读。
   */
  public static MigrationResultV1 migrate(
      CoreSessionRuntimeSnapshotV1 source,
      CompanyCatalogMigrationPlanV1 plan,
      CompanyCatalogLifecycleMigrationV1.PortV1 lifecycleMigrationPort,
      PortV1 runtimeCompositionPort) {
    Objects.requireNonNull(source, "source");
    Objects.requireNonNull(plan, "plan");
    Objects.requireNonNull(lifecycleMigrationPort, "lifecycleMigrationPort");
    Objects.requireNonNull(runtimeCompositionPort, "runtimeCompositionPort");
    CompanyCatalogLifecycleMigrationV1.ResultV1 lifecycle =
        Objects.requireNonNull(
            lifecycleMigrationPort.migrate(source.companyLifecycle(), plan),
            "lifecycleMigrationPort result");
    CompanyCatalogInstrumentMigrationMapV1 mapping =
        CompanyCatalogInstrumentMigrationMapV1.from(plan);
    CompanyCatalogInstrumentMigrationImpactAnalyzerV1.ImpactV1 impact =
        CompanyCatalogInstrumentMigrationImpactAnalyzerV1.analyze(source, mapping);
    CompanyCatalogRuntimeInstrumentMigrationV1 instrumentMigration =
        new CompanyCatalogRuntimeInstrumentMigrationV1(mapping);
    CompanyCatalogRuntimeTerminationMigrationV1.PreparedV1 terminationPrepared =
        CompanyCatalogRuntimeTerminationMigrationV1.prepare(
            source.terminationEvents(), source.terminationStore(), lifecycle, instrumentMigration);
    instrumentMigration.bindTerminationBatchIdentityRemap(
        terminationPrepared.terminationBatchIdentityRemap());
    org.sectorbourse.contracts.runtime.RuntimeLedgerSnapshotV1 ledger =
        instrumentMigration.migrateLedger(source.ledger());
    org.sectorbourse.contracts.runtime.RuntimePositionSnapshotV1 positions =
        instrumentMigration.migratePositions(source.positions());
    org.sectorbourse.contracts.runtime.RuntimeCashOrderSnapshotV1 orders =
        instrumentMigration.migrateOrders(source.orders());
    org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1 fills =
        instrumentMigration.migrateFillPortfolio(source.fillPortfolio());
    CompanyCatalogRuntimeTerminationMigrationV1.ResultV1 termination =
        CompanyCatalogRuntimeTerminationMigrationV1.migrate(
            source.terminationStore(), terminationPrepared, lifecycle, instrumentMigration);
    String compositionHash =
        Objects.requireNonNull(
            runtimeCompositionPort.recoverPortfolioCompositionHash(
                source.runtimeId(),
                source.generationId(),
                fills,
                source.impactTransitionPolicy(),
                source.reservationPolicy(),
                source.componentIds()),
            "runtimeCompositionPort result");
    CoreSessionRuntimeSnapshotV1 candidate =
        new CoreSessionRuntimeSnapshotV1(
            source.runtimeId(),
            source.generationId(),
            source.componentIds(),
            compositionHash,
            source.impactTransitionPolicy(),
            source.reservationPolicy(),
            ledger,
            positions,
            orders,
            fills,
            lifecycle.snapshot(),
            termination.events(),
            termination.store());
    CompanyCatalogRustRekeyMappingV1 rustRekeyMapping =
        buildRustRekeyMapping(source, plan, lifecycle, instrumentMigration, terminationPrepared);
    return new MigrationResultV1(
        candidate,
        impact,
        lifecycle.changedCompanies(),
        lifecycle.changedStates(),
        mapping.size(),
        lifecycle.companyIdsByLegacyId(),
        lifecycle.stateHashesByLegacyHash(),
        lifecycle.eventHashesByLegacyHash(),
        rustRekeyMapping);
  }

  private static CompanyCatalogRustRekeyMappingV1 buildRustRekeyMapping(
      CoreSessionRuntimeSnapshotV1 source,
      CompanyCatalogMigrationPlanV1 plan,
      CompanyCatalogLifecycleMigrationV1.ResultV1 lifecycle,
      CompanyCatalogRuntimeInstrumentMigrationV1 instrumentMigration,
      CompanyCatalogRuntimeTerminationMigrationV1.PreparedV1 terminationPrepared) {
    Map<String, String> instrumentIds = new TreeMap<String, String>();
    for (CompanyCatalogMigrationPlanV1.ItemV1 item : plan.items()) {
      instrumentIds.put(item.legacyInstrumentId(), item.targetInstrumentId());
    }

    Map<String, String> terminationPlanIds = new TreeMap<String, String>();
    for (TerminationExecutionPlanV1 terminationPlan : source.terminationStore().plans()) {
      terminationPlanIds.put(terminationPlan.planId(), terminationPlan.planId());
    }
    Map<String, String> terminationQuoteIds = new TreeMap<String, String>();
    Map<String, String> terminationMarketEvidenceHashes = new TreeMap<String, String>();
    for (TerminationLiquidityQuoteV1 quote : source.terminationStore().quotes()) {
      terminationQuoteIds.put(quote.quoteId(), quote.quoteId());
      terminationMarketEvidenceHashes.put(quote.marketEvidenceHash(), quote.marketEvidenceHash());
    }
    for (TerminationExecutionBatchV1 batch : source.terminationStore().batches()) {
      terminationMarketEvidenceHashes.put(batch.marketEvidenceHash(), batch.marketEvidenceHash());
    }
    Map<String, String> terminationCompanyStateHashes =
        new TreeMap<String, String>(lifecycle.stateHashesByLegacyHash());
    for (org.sectorbourse.contracts.settlement.TerminationStoreSnapshotV1.SettlementEntryV1 entry :
        source.terminationStore().settlementEntries()) {
      terminationMarketEvidenceHashes.put(
          entry.command().expectedMarketEvidenceHash(),
          entry.command().expectedMarketEvidenceHash());
      terminationCompanyStateHashes.putIfAbsent(
          entry.command().expectedCompanyStateHash(), entry.command().expectedCompanyStateHash());
    }
    return new CompanyCatalogRustRekeyMappingV1(
        instrumentIds,
        lifecycle.companyIdsByLegacyId(),
        instrumentMigration.impactStateHashRemap(),
        instrumentMigration.participantOpenInputHashRemap(),
        instrumentMigration.positionPayloadHashRemap(),
        terminationPlanIds,
        terminationQuoteIds,
        terminationPrepared.quoteHashRemap(),
        terminationCompanyStateHashes,
        terminationMarketEvidenceHashes,
        terminationPrepared.terminationBatchIdentityRemap());
  }

  /** 一次完整联合迁移的不可变结果。 */
  public static final class MigrationResultV1 {
    private final CoreSessionRuntimeSnapshotV1 candidate;
    private final CompanyCatalogInstrumentMigrationImpactAnalyzerV1.ImpactV1 impact;
    private final int remappedCompanies;
    private final int remappedCompanyStates;
    private final int remappedInstruments;
    private final Map<String, String> companyIdsByLegacyId;
    private final Map<String, String> stateHashesByLegacyHash;
    private final Map<String, String> eventHashesByLegacyHash;
    private final CompanyCatalogRustRekeyMappingV1 rustRekeyMapping;

    private MigrationResultV1(
        CoreSessionRuntimeSnapshotV1 candidate,
        CompanyCatalogInstrumentMigrationImpactAnalyzerV1.ImpactV1 impact,
        int remappedCompanies,
        int remappedCompanyStates,
        int remappedInstruments,
        Map<String, String> companyIdsByLegacyId,
        Map<String, String> stateHashesByLegacyHash,
        Map<String, String> eventHashesByLegacyHash,
        CompanyCatalogRustRekeyMappingV1 rustRekeyMapping) {
      this.candidate = candidate;
      this.impact = impact;
      this.remappedCompanies = remappedCompanies;
      this.remappedCompanyStates = remappedCompanyStates;
      this.remappedInstruments = remappedInstruments;
      this.companyIdsByLegacyId =
          Collections.unmodifiableMap(new TreeMap<String, String>(companyIdsByLegacyId));
      this.stateHashesByLegacyHash =
          Collections.unmodifiableMap(new TreeMap<String, String>(stateHashesByLegacyHash));
      this.eventHashesByLegacyHash =
          Collections.unmodifiableMap(new TreeMap<String, String>(eventHashesByLegacyHash));
      this.rustRekeyMapping = Objects.requireNonNull(rustRekeyMapping, "rustRekeyMapping");
    }

    /** 返回已经过完整跨 owner 构造校验的新候选。 */
    public CoreSessionRuntimeSnapshotV1 candidate() {
      return candidate;
    }

    /** 返回基于旧快照计算的主键引用影响报告。 */
    public CompanyCatalogInstrumentMigrationImpactAnalyzerV1.ImpactV1 impact() {
      return impact;
    }

    public int remappedCompanies() {
      return remappedCompanies;
    }

    public int remappedCompanyStates() {
      return remappedCompanyStates;
    }

    public int remappedInstruments() {
      return remappedInstruments;
    }

    /** 返回旧公司身份到迁移后公司身份的只读映射。 */
    public Map<String, String> companyIdsByLegacyId() {
      return companyIdsByLegacyId;
    }

    /** 返回旧公司生命周期状态哈希到新状态哈希的只读映射。 */
    public Map<String, String> stateHashesByLegacyHash() {
      return stateHashesByLegacyHash;
    }

    /** 返回旧生命周期事件哈希到新事件哈希的只读映射。 */
    public Map<String, String> eventHashesByLegacyHash() {
      return eventHashesByLegacyHash;
    }

    /** 返回 Java Core 与 Rust HISTORY 共享的完整不可变重键映射。 */
    public CompanyCatalogRustRekeyMappingV1 rustRekeyMapping() {
      return rustRekeyMapping;
    }
  }
}
