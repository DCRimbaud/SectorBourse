/*
 * 职责：适应公司所有者分阶段定居过渡到结算港。
 * 边界：终止结算要求公司、报价、批次和账本引用闭合；失败不得发布半结算或孤儿预占。
 */
package org.sectorbourse.modules.settlement;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.company.CompanyLifecycleSettlementPort;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.settlement.TerminationCompanyLifecyclePort;

/** 适应公司所有者分阶段定居过渡到结算港。 */
public final class StagedCompanyLifecycleTerminationAdapter
    implements TerminationCompanyLifecyclePort {
  private final CompanyLifecycleSettlementPort companies;

  /**
   * 在确切的公司生命周期所有者上创建一个终止适配器。
   *
   * @param companies 公司生命周期结算所有者
   */
  public StagedCompanyLifecycleTerminationAdapter(CompanyLifecycleSettlementPort companies) {
    this.companies = Objects.requireNonNull(companies, "companies");
  }

  /** {@inheritDoc} */
  @Override
  public Optional<CompanyLifecycleStateV1> find(String companyId) {
    return companies.find(companyId);
  }

  /** {@inheritDoc} */
  @Override
  public TerminationCompanySettlementCandidate prepareSettled(
      String companyId,
      String expectedStateHash,
      String settlementId,
      String settlementEvidenceHash,
      long gameDay) {
    return new Candidate(
        companies.prepareSettled(
            companyId, expectedStateHash, settlementId, settlementEvidenceHash, gameDay));
  }

  /** {@inheritDoc} */
  @Override
  public void publishPrepared(TerminationCompanySettlementCandidate candidate) {
    companies.publishPrepared(requireCandidate(candidate).delegate);
  }

  /** {@inheritDoc} */
  @Override
  public void rollbackPrepared(TerminationCompanySettlementCandidate candidate) {
    companies.rollbackPrepared(requireCandidate(candidate).delegate);
  }

  /** {@inheritDoc} */
  @Override
  public MutationBarrierV1 mutationBarrier() {
    return companies.mutationBarrier();
  }

  private static Candidate requireCandidate(TerminationCompanySettlementCandidate candidate) {
    if (!(candidate instanceof StagedCompanyLifecycleTerminationAdapter.Candidate)) {
      throw new IllegalArgumentException("unknown company termination candidate capability");
    }
    return (Candidate) candidate;
  }

  /** 一张不透明的包装纸保留了公司所有者的确切候选人。 */
  private static final class Candidate implements TerminationCompanySettlementCandidate {
    private final CompanyLifecycleSettlementPort.CompanySettlementCandidate delegate;

    private Candidate(CompanyLifecycleSettlementPort.CompanySettlementCandidate delegate) {
      this.delegate = Objects.requireNonNull(delegate, "delegate");
    }
  }
}
