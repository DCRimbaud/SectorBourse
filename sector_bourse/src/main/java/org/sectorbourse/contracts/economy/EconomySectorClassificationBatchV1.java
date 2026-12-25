/*
 * 职责：承载 Rust ABI155 已排序、去重并计算批次哈希的行业分类批次 DTO。
 * 边界：来源唯一性、排序与 observationSetHash/classificationHash 由 Rust 单源完成。
 */
package org.sectorbourse.contracts.economy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractEconomyClassificationBatchV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractEconomySectorClassificationV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** 针对任意观测集的不可变确定性分类结果。 */
public final class EconomySectorClassificationBatchV1 {
  private final List<EconomySectorClassificationV1> results;
  private final String observationSetHash;
  private final String classificationHash;

  /** 通过 ABI155 拒绝重复来源并按权威顺序排列。 */
  public EconomySectorClassificationBatchV1(List<EconomySectorClassificationV1> results) {
    this(project(candidate(results)));
  }

  private EconomySectorClassificationBatchV1(
      SxbCompanyEconomyEquityClosureContractEconomyClassificationBatchV1T source) {
    SxbCompanyEconomyEquityClosureContractEconomySectorClassificationV1T[] rows =
        source.getResults();
    if (rows == null) {
      throw new IllegalStateException("classification batch results are missing");
    }
    List<EconomySectorClassificationV1> decoded =
        new ArrayList<EconomySectorClassificationV1>(rows.length);
    for (SxbCompanyEconomyEquityClosureContractEconomySectorClassificationV1T row : rows) {
      decoded.add(
          EconomySectorClassificationV1.fromWire(Objects.requireNonNull(row, "classification")));
    }
    this.results = Collections.unmodifiableList(decoded);
    this.observationSetHash =
        Objects.requireNonNull(source.getObservationSetHash(), "observationSetHash");
    this.classificationHash =
        Objects.requireNonNull(source.getClassificationHash(), "classificationHash");
  }

  private EconomySectorClassificationBatchV1(
      List<EconomySectorClassificationV1> results,
      String observationSetHash,
      String classificationHash) {
    this.results =
        Collections.unmodifiableList(new ArrayList<EconomySectorClassificationV1>(results));
    this.observationSetHash = Objects.requireNonNull(observationSetHash, "observationSetHash");
    this.classificationHash = Objects.requireNonNull(classificationHash, "classificationHash");
  }

  /** 原样映射 Rust 已排序结果与显式哈希。 */
  public static EconomySectorClassificationBatchV1 fromAuthoritativeFields(
      List<EconomySectorClassificationV1> results,
      String observationSetHash,
      String classificationHash) {
    return new EconomySectorClassificationBatchV1(results, observationSetHash, classificationHash);
  }

  static SxbCompanyEconomyEquityClosureContractEconomyClassificationBatchV1T encodeWire(
      EconomySectorClassificationBatchV1 value) {
    return candidate(value.results);
  }

  static EconomySectorClassificationBatchV1 fromWire(
      SxbCompanyEconomyEquityClosureContractEconomyClassificationBatchV1T source) {
    return new EconomySectorClassificationBatchV1(source);
  }

  public List<EconomySectorClassificationV1> results() {
    return results;
  }

  public String observationSetHash() {
    return observationSetHash;
  }

  public String classificationHash() {
    return classificationHash;
  }

  public int classifiedCount() {
    return count(EconomyClassificationStatusV1.CLASSIFIED);
  }

  public int unclassifiedCount() {
    return count(EconomyClassificationStatusV1.UNCLASSIFIED);
  }

  public int conflictCount() {
    return count(EconomyClassificationStatusV1.CONFLICT);
  }

  private int count(EconomyClassificationStatusV1 status) {
    int count = 0;
    for (EconomySectorClassificationV1 result : results) {
      if (result.status() == status) {
        count++;
      }
    }
    return count;
  }

  private static SxbCompanyEconomyEquityClosureContractEconomyClassificationBatchV1T candidate(
      List<EconomySectorClassificationV1> results) {
    Objects.requireNonNull(results, "results");
    SxbCompanyEconomyEquityClosureContractEconomyClassificationBatchV1T target =
        new SxbCompanyEconomyEquityClosureContractEconomyClassificationBatchV1T();
    SxbCompanyEconomyEquityClosureContractEconomySectorClassificationV1T[] encoded =
        new SxbCompanyEconomyEquityClosureContractEconomySectorClassificationV1T[results.size()];
    for (int index = 0; index < encoded.length; index++) {
      encoded[index] =
          EconomySectorClassificationV1.encodeWire(
              Objects.requireNonNull(results.get(index), "result"));
    }
    target.setResults(encoded);
    return target;
  }

  private static SxbCompanyEconomyEquityClosureContractEconomyClassificationBatchV1T project(
      SxbCompanyEconomyEquityClosureContractEconomyClassificationBatchV1T candidate) {
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1.request(
            "ECONOMY_CLASSIFICATION_BATCH");
    request.setEconomyClassificationBatch(candidate);
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T result =
        org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1.project(request);
    if (result.getClassificationBatch() == null) {
      throw new IllegalStateException("economy classification batch projection is missing");
    }
    return result.getClassificationBatch();
  }
}
