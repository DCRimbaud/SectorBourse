/*
 * 职责：承载 Rust ABI155 已校验、排序并计算观察/状态哈希的停产基线 DTO。
 * 边界：设施唯一性、排序、哈希与日期校验由 Rust 单源完成。
 */
package org.sectorbourse.contracts.economy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractIndustryDisruptionFacilityV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractIndustryDisruptionLedgerInputV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractIndustryDisruptionLedgerRequestV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractIndustryDisruptionLedgerResultV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** 停产恢复差分使用的不可变已提交基线。 */
public final class IndustryDisruptionLedgerSnapshotV1 {
  private final long lastGameDay;
  private final String observationHash;
  private final List<IndustryDisruptionFacilityEvidenceV1> facilities;
  private final String stateHash;

  public IndustryDisruptionLedgerSnapshotV1(
      long lastGameDay, List<IndustryDisruptionFacilityEvidenceV1> source) {
    this(project("CREATE", ledgerInput(lastGameDay, source)));
  }

  private IndustryDisruptionLedgerSnapshotV1(
      SxbCompanyEconomyEquityClosureContractIndustryDisruptionLedgerResultV1T source) {
    this.lastGameDay = source.getLastGameDay();
    this.observationHash = Objects.requireNonNull(source.getObservationHash(), "observationHash");
    SxbCompanyEconomyEquityClosureContractIndustryDisruptionFacilityV1T[] rows =
        source.getFacilities();
    if (rows == null) {
      throw new IllegalStateException("industry disruption facilities are missing");
    }
    List<IndustryDisruptionFacilityEvidenceV1> copied =
        new ArrayList<IndustryDisruptionFacilityEvidenceV1>(rows.length);
    for (SxbCompanyEconomyEquityClosureContractIndustryDisruptionFacilityV1T row : rows) {
      if (row == null) {
        throw new IllegalStateException("industry disruption facility is missing");
      }
      copied.add(
          IndustryDisruptionFacilityEvidenceV1.of(
              row.getFacilityId(),
              optionalLong(row.getHasMonthlyIncomeMinorUnits(), row.getMonthlyIncomeMinorUnits()),
              optionalLong(
                  row.getHasRemainingDisruptedDaysMilli(), row.getRemainingDisruptedDaysMilli()),
              optionalLong(
                  row.getHasPermanentDamageMinorUnits(), row.getPermanentDamageMinorUnits()),
              optionalLong(row.getHasRestartCostMinorUnits(), row.getRestartCostMinorUnits()),
              row.getFunctional(),
              row.getDisrupted()));
    }
    this.facilities = Collections.unmodifiableList(copied);
    this.stateHash = Objects.requireNonNull(source.getStateHash(), "stateHash");
  }

  private IndustryDisruptionLedgerSnapshotV1(
      long lastGameDay,
      String observationHash,
      List<IndustryDisruptionFacilityEvidenceV1> facilities,
      String stateHash) {
    this.lastGameDay = lastGameDay;
    this.observationHash = Objects.requireNonNull(observationHash, "observationHash");
    this.facilities =
        Collections.unmodifiableList(
            new ArrayList<IndustryDisruptionFacilityEvidenceV1>(facilities));
    this.stateHash = Objects.requireNonNull(stateHash, "stateHash");
  }

  /** 原样映射 Rust 已校验的基线字段与哈希。 */
  public static IndustryDisruptionLedgerSnapshotV1 fromAuthoritativeFields(
      long lastGameDay,
      String observationHash,
      List<IndustryDisruptionFacilityEvidenceV1> facilities,
      String stateHash) {
    return new IndustryDisruptionLedgerSnapshotV1(
        lastGameDay, observationHash, facilities, stateHash);
  }

  public static IndustryDisruptionLedgerSnapshotV1 empty() {
    return new IndustryDisruptionLedgerSnapshotV1(project("EMPTY", null));
  }

  public long lastGameDay() {
    return lastGameDay;
  }

  public String observationHash() {
    return observationHash;
  }

  public List<IndustryDisruptionFacilityEvidenceV1> facilities() {
    return Collections.unmodifiableList(
        new ArrayList<IndustryDisruptionFacilityEvidenceV1>(facilities));
  }

  public boolean isEmpty() {
    return lastGameDay < 0L;
  }

  public String stateHash() {
    return stateHash;
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || other instanceof IndustryDisruptionLedgerSnapshotV1
            && stateHash.equals(((IndustryDisruptionLedgerSnapshotV1) other).stateHash);
  }

  @Override
  public int hashCode() {
    return stateHash.hashCode();
  }

  private static SxbCompanyEconomyEquityClosureContractIndustryDisruptionLedgerResultV1T project(
      String operation,
      SxbCompanyEconomyEquityClosureContractIndustryDisruptionLedgerInputV1T ledger) {
    SxbCompanyEconomyEquityClosureContractIndustryDisruptionLedgerRequestV1T payload =
        new SxbCompanyEconomyEquityClosureContractIndustryDisruptionLedgerRequestV1T();
    payload.setOperation(operation);
    payload.setLedger(ledger);
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1.request(
            "INDUSTRY_DISRUPTION_LEDGER");
    request.setIndustryDisruptionLedger(payload);
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T result =
        org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1.project(request);
    if (result.getDisruptionLedger() == null) {
      throw new IllegalStateException("industry disruption ledger projection is missing");
    }
    return result.getDisruptionLedger();
  }

  private static SxbCompanyEconomyEquityClosureContractIndustryDisruptionLedgerInputV1T ledgerInput(
      long lastGameDay, List<IndustryDisruptionFacilityEvidenceV1> source) {
    SxbCompanyEconomyEquityClosureContractIndustryDisruptionLedgerInputV1T target =
        new SxbCompanyEconomyEquityClosureContractIndustryDisruptionLedgerInputV1T();
    target.setLastGameDay(lastGameDay);
    Objects.requireNonNull(source, "facilities");
    SxbCompanyEconomyEquityClosureContractIndustryDisruptionFacilityV1T[] encoded =
        new SxbCompanyEconomyEquityClosureContractIndustryDisruptionFacilityV1T[source.size()];
    for (int index = 0; index < encoded.length; index++) {
      IndustryDisruptionFacilityEvidenceV1 facility =
          Objects.requireNonNull(source.get(index), "facilityEvidence");
      SxbCompanyEconomyEquityClosureContractIndustryDisruptionFacilityV1T item =
          new SxbCompanyEconomyEquityClosureContractIndustryDisruptionFacilityV1T();
      item.setFacilityId(facility.facilityId());
      setOptionalLong(
          facility.monthlyIncomeMinorUnits(),
          item::setHasMonthlyIncomeMinorUnits,
          item::setMonthlyIncomeMinorUnits);
      setOptionalLong(
          facility.remainingDisruptedDaysMilli(),
          item::setHasRemainingDisruptedDaysMilli,
          item::setRemainingDisruptedDaysMilli);
      setOptionalLong(
          facility.permanentDamageMinorUnits(),
          item::setHasPermanentDamageMinorUnits,
          item::setPermanentDamageMinorUnits);
      setOptionalLong(
          facility.restartCostMinorUnits(),
          item::setHasRestartCostMinorUnits,
          item::setRestartCostMinorUnits);
      item.setFunctional(facility.functional());
      item.setDisrupted(facility.disrupted());
      encoded[index] = item;
    }
    target.setFacilities(encoded);
    return target;
  }

  private static void setOptionalLong(
      OptionalLong value,
      java.util.function.Consumer<Boolean> hasSetter,
      java.util.function.LongConsumer valueSetter) {
    Objects.requireNonNull(value, "optionalLong");
    hasSetter.accept(Boolean.valueOf(value.isPresent()));
    if (value.isPresent()) {
      valueSetter.accept(value.getAsLong());
    }
  }

  private static OptionalLong optionalLong(boolean present, long value) {
    return present ? OptionalLong.of(value) : OptionalLong.empty();
  }

  /** 停产现金流暴露与差分重估的窄 Rust 权威端口。 */
  public interface IndustryDisruptionValuationPortV1 {
    IndustryDisruptionProjectionV1 project(List<IndustryDisruptionFacilityEvidenceV1> evidence);

    IndustryDisruptionProjectionV1 projectFromObservations(
        List<EconomyIndustryObservationV1> observations);

    IndustryDisruptionProjectionV1 projectForCompany(
        EconomyCompanyProjectionV1 projection, EconomySectorClassificationBatchV1 classifications);

    Map<String, IndustryDisruptionProjectionV1> projectForCompanies(
        EconomyCompanyProjectionBatchV1 projections,
        EconomySectorClassificationBatchV1 classifications);

    IndustryDisruptionRevaluationV1 revalue(
        IndustryDisruptionProjectionV1 previous,
        IndustryDisruptionProjectionV1 current,
        long elapsedDays);

    static IndustryDisruptionValuationPortV1 unbound() {
      return new IndustryDisruptionValuationPortV1() {
        @Override
        public IndustryDisruptionProjectionV1 project(
            List<IndustryDisruptionFacilityEvidenceV1> evidence) {
          throw new IllegalStateException("industry disruption valuation port is unbound");
        }

        @Override
        public IndustryDisruptionProjectionV1 projectFromObservations(
            List<EconomyIndustryObservationV1> observations) {
          throw new IllegalStateException("industry disruption valuation port is unbound");
        }

        @Override
        public IndustryDisruptionProjectionV1 projectForCompany(
            EconomyCompanyProjectionV1 projection,
            EconomySectorClassificationBatchV1 classifications) {
          throw new IllegalStateException("industry disruption valuation port is unbound");
        }

        @Override
        public Map<String, IndustryDisruptionProjectionV1> projectForCompanies(
            EconomyCompanyProjectionBatchV1 projections,
            EconomySectorClassificationBatchV1 classifications) {
          throw new IllegalStateException("industry disruption valuation port is unbound");
        }

        @Override
        public IndustryDisruptionRevaluationV1 revalue(
            IndustryDisruptionProjectionV1 previous,
            IndustryDisruptionProjectionV1 current,
            long elapsedDays) {
          throw new IllegalStateException("industry disruption valuation port is unbound");
        }
      };
    }
  }
}
