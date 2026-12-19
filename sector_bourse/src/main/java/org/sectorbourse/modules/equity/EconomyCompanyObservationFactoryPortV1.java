/*
 * 职责：声明经济公司生命周期观察、经济公司投影、目录优选与工具链接的 Rust 只读端口。
 * 边界：不包含业务聚合、指纹、资格、目录映射、重复排除或哈希计算，实现必须委托 Rust owner。
 * 失败语义：端口未绑定、Rust 拒绝或协议异常时 fail closed，不在 Java 回退计算。
 */
package org.sectorbourse.modules.equity;

import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyObservationBatchV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.equity.EquityInstrumentLinkV1;

/** 经济公司 Rust owner 的窄只读端口集合。 */
public interface EconomyCompanyObservationFactoryPortV1 {
  /**
   * 返回未绑定端口；显式接线缺失时在调用处 fail closed。
   *
   * @return 始终拒绝的端口
   */
  static EconomyCompanyObservationFactoryPortV1 unbound() {
    return new EconomyCompanyObservationFactoryPortV1() {
      @Override
      public List<CompanyMarketObservationV1> observations(EconomyCompanyProjectionV1 projection) {
        throw unboundFailure();
      }

      @Override
      public CompanyObservationBatchV1 create(
          EconomyCompanyProjectionBatchV1 projections,
          long gameDay,
          long captureSequence,
          boolean baselineReady,
          Set<String> expectedMarketIds) {
        throw unboundFailure();
      }

      @Override
      public CompanyObservationBatchV1 createFallback(
          CompanyIdentityV1 company,
          String marketId,
          String sourceEvidenceHash,
          boolean playerOwned,
          long gameDay,
          boolean baselineReady) {
        throw unboundFailure();
      }

      private IllegalStateException unboundFailure() {
        return new IllegalStateException("economy company observation factory port is unbound");
      }
    };
  }

  /**
   * 将一家公司投影按市场聚合为确定性生命周期观察。
   *
   * @param projection 已提交经济公司投影
   * @return 不可变市场观察
   */
  List<CompanyMarketObservationV1> observations(EconomyCompanyProjectionV1 projection);

  /**
   * 从完整公司投影创建一个生命周期观察批次。
   *
   * @param projections 完整投影批次
   * @param gameDay 非负游戏日
   * @param captureSequence 非负捕获序列
   * @param baselineReady 是否存在稳定基线
   * @param expectedMarketIds 先前覆盖的市场身份
   * @return 不可变观察批次
   */
  CompanyObservationBatchV1 create(
      EconomyCompanyProjectionBatchV1 projections,
      long gameDay,
      long captureSequence,
      boolean baselineReady,
      Set<String> expectedMarketIds);

  /**
   * 创建不带预期删除市场集合的完整观察批次。
   *
   * @param projections 完整投影批次
   * @param gameDay 非负游戏日
   * @param captureSequence 非负捕获序列
   * @param baselineReady 是否存在稳定基线
   * @return 不可变观察批次
   */
  default CompanyObservationBatchV1 create(
      EconomyCompanyProjectionBatchV1 projections,
      long gameDay,
      long captureSequence,
      boolean baselineReady) {
    return create(
        Objects.requireNonNull(projections, "projections"),
        gameDay,
        captureSequence,
        baselineReady,
        Collections.<String>emptySet());
  }

  /**
   * 为无法形成基本面公司的公共市场创建非基本面 fallback 观察批次。
   *
   * @param company fallback 公司身份
   * @param marketId 来源市场
   * @param sourceEvidenceHash 规范来源市场证据哈希
   * @param playerOwned 市场是否由玩家所有
   * @param gameDay 非负游戏日
   * @param baselineReady 是否存在稳定基线
   * @return 不可变观察批次
   */
  CompanyObservationBatchV1 createFallback(
      CompanyIdentityV1 company,
      String marketId,
      String sourceEvidenceHash,
      boolean playerOwned,
      long gameDay,
      boolean baselineReady);

  /** 经济公司投影、目录优选与公司工具链接的窄只读端口。 */
  interface ProjectionPortV1 {
    /** 返回未绑定投影端口；显式接线缺失时 fail closed。 */
    static ProjectionPortV1 unbound() {
      return new ProjectionPortV1() {
        @Override
        public EconomyCompanyProjectionPolicyV1 canonicalPolicy(
            String policyVersion,
            Set<EconomySectorRoleV1> eligibleRoles,
            Set<EconomyIndustryKindV1> eligibleKinds,
            boolean allowPlayerOwned,
            boolean allowNonFunctional,
            boolean allowBuilding,
            boolean allowUpgrading) {
          throw unboundFailure();
        }

        @Override
        public EconomyCompanyProjectionBatchV1 project(
            EconomySectorClassificationBatchV1 classifications,
            EconomyCompanyProjectionPolicyV1 policy,
            CompanyCatalogV1 companyCatalog,
            long listingGameDay) {
          throw unboundFailure();
        }

        @Override
        public List<EconomyCompanyProjectionV1> selectUniqueCatalogCompanies(
            List<EconomyCompanyProjectionV1> projections, CompanyCatalogV1 companyCatalog) {
          throw unboundFailure();
        }

        @Override
        public EquityInstrumentLinkV1 createInstrumentLink(
            CompanyIdentityV1 company,
            CompanyCatalogV1 companyCatalog,
            long listingGameDay,
            long lotSizeUnits) {
          throw unboundFailure();
        }

        private IllegalStateException unboundFailure() {
          return new IllegalStateException("economy company projection port is unbound");
        }
      };
    }

    /** 由 Rust 归一政策集合并返回带规范哈希的政策 DTO。 */
    EconomyCompanyProjectionPolicyV1 canonicalPolicy(
        String policyVersion,
        Set<EconomySectorRoleV1> eligibleRoles,
        Set<EconomyIndustryKindV1> eligibleKinds,
        boolean allowPlayerOwned,
        boolean allowNonFunctional,
        boolean allowBuilding,
        boolean allowUpgrading);

    /** 由 Rust 生成闭合经济公司投影批次。 */
    EconomyCompanyProjectionBatchV1 project(
        EconomySectorClassificationBatchV1 classifications,
        EconomyCompanyProjectionPolicyV1 policy,
        CompanyCatalogV1 companyCatalog,
        long listingGameDay);

    /** 由 Rust 按目录公司身份选择唯一投影代表。 */
    List<EconomyCompanyProjectionV1> selectUniqueCatalogCompanies(
        List<EconomyCompanyProjectionV1> projections, CompanyCatalogV1 companyCatalog);

    /** 由 Rust 映射可移植公司身份并创建确定性公司工具链接。 */
    EquityInstrumentLinkV1 createInstrumentLink(
        CompanyIdentityV1 company,
        CompanyCatalogV1 companyCatalog,
        long listingGameDay,
        long lotSizeUnits);
  }
}
