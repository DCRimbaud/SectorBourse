/*
 * 职责：承载 Rust ABI155 已校验并计算 batchHash/recordHash 的公司观察批次记录 DTO。
 * 边界：Java 只映射批次、事件与显式哈希，不重算或重复闭包校验。
 */
package org.sectorbourse.contracts.company;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyLifecycleBatchRecordInputV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyLifecycleBatchRecordRequestV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyLifecycleBatchRecordResultV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyLifecycleEventV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** 针对单个已提交公司观测批次的不可变幂等记录。 */
public final class CompanyLifecycleBatchRecordV1 {
  private final CompanyObservationBatchV1 batch;
  private final String batchHash;
  private final String policyHash;
  private final List<CompanyLifecycleEventV1> events;
  private final String recordHash;

  /** 通过 ABI155 校验批次、策略哈希与事件闭包并派生记录哈希。 */
  public CompanyLifecycleBatchRecordV1(
      CompanyObservationBatchV1 batch, String policyHash, List<CompanyLifecycleEventV1> events) {
    this(project(candidate(batch, policyHash, events)));
  }

  private CompanyLifecycleBatchRecordV1(
      SxbCompanyEconomyEquityClosureContractCompanyLifecycleBatchRecordResultV1T source) {
    if (source.getBatch() == null || source.getEvents() == null) {
      throw new IllegalStateException("company lifecycle batch record payload is incomplete");
    }
    this.batch = CompanyObservationBatchV1.fromWire(source.getBatch());
    this.batchHash = Objects.requireNonNull(source.getBatch().getBatchHash(), "batchHash");
    this.policyHash = Objects.requireNonNull(source.getPolicyHash(), "policyHash");
    List<CompanyLifecycleEventV1> copied =
        new ArrayList<CompanyLifecycleEventV1>(source.getEvents().length);
    for (SxbCompanyEconomyEquityClosureContractCompanyLifecycleEventV1T event :
        source.getEvents()) {
      copied.add(CompanyLifecycleEventV1.fromWire(Objects.requireNonNull(event, "event")));
    }
    this.events = Collections.unmodifiableList(copied);
    this.recordHash = Objects.requireNonNull(source.getRecordHash(), "recordHash");
  }

  private CompanyLifecycleBatchRecordV1(
      CompanyObservationBatchV1 batch,
      String batchHash,
      String policyHash,
      List<CompanyLifecycleEventV1> events,
      String recordHash) {
    this.batch = Objects.requireNonNull(batch, "batch");
    this.batchHash = Objects.requireNonNull(batchHash, "batchHash");
    this.policyHash = Objects.requireNonNull(policyHash, "policyHash");
    this.events =
        Collections.unmodifiableList(
            new ArrayList<CompanyLifecycleEventV1>(Objects.requireNonNull(events, "events")));
    this.recordHash = Objects.requireNonNull(recordHash, "recordHash");
  }

  /** 原样映射 Rust 已校验的批次记录字段与哈希。 */
  public static CompanyLifecycleBatchRecordV1 fromAuthoritativeFields(
      CompanyObservationBatchV1 batch,
      String batchHash,
      String policyHash,
      List<CompanyLifecycleEventV1> events,
      String recordHash) {
    return new CompanyLifecycleBatchRecordV1(batch, batchHash, policyHash, events, recordHash);
  }

  public CompanyObservationBatchV1 batch() {
    return batch;
  }

  public String batchHash() {
    return batchHash;
  }

  public String policyHash() {
    return policyHash;
  }

  public List<CompanyLifecycleEventV1> events() {
    return Collections.unmodifiableList(new ArrayList<CompanyLifecycleEventV1>(events));
  }

  public String recordHash() {
    return recordHash;
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || other instanceof CompanyLifecycleBatchRecordV1
            && recordHash.equals(((CompanyLifecycleBatchRecordV1) other).recordHash);
  }

  @Override
  public int hashCode() {
    return recordHash.hashCode();
  }

  static SxbCompanyEconomyEquityClosureContractCompanyLifecycleBatchRecordInputV1T encodeInputWire(
      CompanyLifecycleBatchRecordV1 value) {
    return candidate(value.batch(), value.policyHash(), value.events());
  }

  static CompanyLifecycleBatchRecordV1 fromWire(
      SxbCompanyEconomyEquityClosureContractCompanyLifecycleBatchRecordResultV1T source) {
    return new CompanyLifecycleBatchRecordV1(source);
  }

  private static SxbCompanyEconomyEquityClosureContractCompanyLifecycleBatchRecordInputV1T
      candidate(
          CompanyObservationBatchV1 batch,
          String policyHash,
          List<CompanyLifecycleEventV1> events) {
    Objects.requireNonNull(events, "events");
    SxbCompanyEconomyEquityClosureContractCompanyLifecycleBatchRecordInputV1T target =
        new SxbCompanyEconomyEquityClosureContractCompanyLifecycleBatchRecordInputV1T();
    target.setBatch(
        CompanyObservationBatchV1.encodeWireCandidate(Objects.requireNonNull(batch, "batch")));
    target.setPolicyHash(Objects.requireNonNull(policyHash, "policyHash"));
    SxbCompanyEconomyEquityClosureContractCompanyLifecycleEventV1T[] encoded =
        new SxbCompanyEconomyEquityClosureContractCompanyLifecycleEventV1T[events.size()];
    for (int index = 0; index < encoded.length; index++) {
      encoded[index] =
          CompanyLifecycleEventV1.encodeWire(Objects.requireNonNull(events.get(index), "event"));
    }
    target.setEvents(encoded);
    return target;
  }

  private static SxbCompanyEconomyEquityClosureContractCompanyLifecycleBatchRecordResultV1T project(
      SxbCompanyEconomyEquityClosureContractCompanyLifecycleBatchRecordInputV1T candidate) {
    SxbCompanyEconomyEquityClosureContractCompanyLifecycleBatchRecordRequestV1T payload =
        new SxbCompanyEconomyEquityClosureContractCompanyLifecycleBatchRecordRequestV1T();
    payload.setRecord(candidate);
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        CompanyEconomyEquityContractProtocolV1.request("COMPANY_LIFECYCLE_BATCH_RECORD");
    request.setCompanyLifecycleBatchRecord(payload);
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T result =
        CompanyEconomyEquityContractProtocolV1.project(request);
    if (result.getLifecycleBatchRecord() == null) {
      throw new IllegalStateException("company lifecycle batch record projection is missing");
    }
    return result.getLifecycleBatchRecord();
  }
}
