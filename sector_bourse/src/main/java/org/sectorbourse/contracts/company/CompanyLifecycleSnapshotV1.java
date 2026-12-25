/*
 * 职责：承载 Rust ABI155 已排序、闭合校验并计算 stateHash 的公司生命周期快照 DTO。
 * 边界：Java 只保存不可变 states/events/batches 与显式哈希，不排序、不重算或解析动态字段树。
 */
package org.sectorbourse.contracts.company;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyLifecycleBatchRecordResultV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyLifecycleEventV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyLifecycleSnapshotInputV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyLifecycleSnapshotRequestV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyLifecycleSnapshotResultV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyLifecycleStateV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** 完整 NPC 公司生命周期内核的不可变规范快照。 */
public final class CompanyLifecycleSnapshotV1 {
  private final List<CompanyLifecycleStateV1> states;
  private final List<CompanyLifecycleEventV1> events;
  private final List<CompanyLifecycleBatchRecordV1> batches;
  private final long environmentGeneration;
  private final String stateHash;

  /** 通过 ABI155 校验排序、唯一性、事件闭包并计算快照哈希。 */
  public CompanyLifecycleSnapshotV1(
      List<CompanyLifecycleStateV1> states,
      List<CompanyLifecycleEventV1> events,
      List<CompanyLifecycleBatchRecordV1> batches,
      long environmentGeneration) {
    this(project(candidate(states, events, batches, environmentGeneration)));
  }

  private CompanyLifecycleSnapshotV1(
      SxbCompanyEconomyEquityClosureContractCompanyLifecycleSnapshotResultV1T source) {
    SxbCompanyEconomyEquityClosureContractCompanyLifecycleStateV1T[] stateValues =
        source.getStates();
    SxbCompanyEconomyEquityClosureContractCompanyLifecycleEventV1T[] eventValues =
        source.getEvents();
    SxbCompanyEconomyEquityClosureContractCompanyLifecycleBatchRecordResultV1T[] batchValues =
        source.getBatches();
    if (stateValues == null || eventValues == null || batchValues == null) {
      throw new IllegalStateException("company lifecycle snapshot collections are missing");
    }
    List<CompanyLifecycleStateV1> decodedStates =
        new ArrayList<CompanyLifecycleStateV1>(stateValues.length);
    for (SxbCompanyEconomyEquityClosureContractCompanyLifecycleStateV1T value : stateValues) {
      decodedStates.add(CompanyLifecycleStateV1.fromWire(Objects.requireNonNull(value, "state")));
    }
    List<CompanyLifecycleEventV1> decodedEvents =
        new ArrayList<CompanyLifecycleEventV1>(eventValues.length);
    for (SxbCompanyEconomyEquityClosureContractCompanyLifecycleEventV1T value : eventValues) {
      decodedEvents.add(CompanyLifecycleEventV1.fromWire(Objects.requireNonNull(value, "event")));
    }
    List<CompanyLifecycleBatchRecordV1> decodedBatches =
        new ArrayList<CompanyLifecycleBatchRecordV1>(batchValues.length);
    for (SxbCompanyEconomyEquityClosureContractCompanyLifecycleBatchRecordResultV1T value :
        batchValues) {
      decodedBatches.add(
          CompanyLifecycleBatchRecordV1.fromWire(Objects.requireNonNull(value, "batchRecord")));
    }
    this.states = Collections.unmodifiableList(decodedStates);
    this.events = Collections.unmodifiableList(decodedEvents);
    this.batches = Collections.unmodifiableList(decodedBatches);
    this.environmentGeneration = source.getEnvironmentGeneration();
    this.stateHash = Objects.requireNonNull(source.getStateHash(), "stateHash");
  }

  private CompanyLifecycleSnapshotV1(
      List<CompanyLifecycleStateV1> states,
      List<CompanyLifecycleEventV1> events,
      List<CompanyLifecycleBatchRecordV1> batches,
      long environmentGeneration,
      String stateHash) {
    this.states =
        Collections.unmodifiableList(
            new ArrayList<CompanyLifecycleStateV1>(Objects.requireNonNull(states, "states")));
    this.events =
        Collections.unmodifiableList(
            new ArrayList<CompanyLifecycleEventV1>(Objects.requireNonNull(events, "events")));
    this.batches =
        Collections.unmodifiableList(
            new ArrayList<CompanyLifecycleBatchRecordV1>(
                Objects.requireNonNull(batches, "batches")));
    this.environmentGeneration = environmentGeneration;
    this.stateHash = Objects.requireNonNull(stateHash, "stateHash");
  }

  /** 原样映射 Rust 已校验的 wire 顺序与显式 stateHash。 */
  public static CompanyLifecycleSnapshotV1 fromAuthoritativeFields(
      List<CompanyLifecycleStateV1> states,
      List<CompanyLifecycleEventV1> events,
      List<CompanyLifecycleBatchRecordV1> batches,
      long environmentGeneration,
      String stateHash) {
    return new CompanyLifecycleSnapshotV1(
        states, events, batches, environmentGeneration, stateHash);
  }

  /** 返回 Rust ABI155 规范化的空快照。 */
  public static CompanyLifecycleSnapshotV1 empty() {
    SxbCompanyEconomyEquityClosureContractCompanyLifecycleSnapshotRequestV1T payload =
        new SxbCompanyEconomyEquityClosureContractCompanyLifecycleSnapshotRequestV1T();
    payload.setEmpty(true);
    return new CompanyLifecycleSnapshotV1(project(payload));
  }

  public List<CompanyLifecycleStateV1> states() {
    return Collections.unmodifiableList(new ArrayList<CompanyLifecycleStateV1>(states));
  }

  public List<CompanyLifecycleEventV1> events() {
    return Collections.unmodifiableList(new ArrayList<CompanyLifecycleEventV1>(events));
  }

  public List<CompanyLifecycleBatchRecordV1> batches() {
    return Collections.unmodifiableList(new ArrayList<CompanyLifecycleBatchRecordV1>(batches));
  }

  public long environmentGeneration() {
    return environmentGeneration;
  }

  public String stateHash() {
    return stateHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CompanyLifecycleSnapshotV1)) {
      return false;
    }
    CompanyLifecycleSnapshotV1 that = (CompanyLifecycleSnapshotV1) other;
    return environmentGeneration == that.environmentGeneration
        && states.equals(that.states)
        && events.equals(that.events)
        && batches.equals(that.batches)
        && stateHash.equals(that.stateHash);
  }

  @Override
  public int hashCode() {
    return stateHash.hashCode();
  }

  static SxbCompanyEconomyEquityClosureContractCompanyLifecycleSnapshotInputV1T encodeInputWire(
      CompanyLifecycleSnapshotV1 value) {
    return candidate(
        value.states(), value.events(), value.batches(), value.environmentGeneration());
  }

  private static SxbCompanyEconomyEquityClosureContractCompanyLifecycleSnapshotInputV1T candidate(
      List<CompanyLifecycleStateV1> states,
      List<CompanyLifecycleEventV1> events,
      List<CompanyLifecycleBatchRecordV1> batches,
      long environmentGeneration) {
    Objects.requireNonNull(states, "states");
    Objects.requireNonNull(events, "events");
    Objects.requireNonNull(batches, "batches");
    SxbCompanyEconomyEquityClosureContractCompanyLifecycleSnapshotInputV1T target =
        new SxbCompanyEconomyEquityClosureContractCompanyLifecycleSnapshotInputV1T();
    SxbCompanyEconomyEquityClosureContractCompanyLifecycleStateV1T[] encodedStates =
        new SxbCompanyEconomyEquityClosureContractCompanyLifecycleStateV1T[states.size()];
    for (int index = 0; index < encodedStates.length; index++) {
      encodedStates[index] =
          CompanyLifecycleStateV1.encodeWire(Objects.requireNonNull(states.get(index), "state"));
    }
    target.setStates(encodedStates);
    SxbCompanyEconomyEquityClosureContractCompanyLifecycleEventV1T[] encodedEvents =
        new SxbCompanyEconomyEquityClosureContractCompanyLifecycleEventV1T[events.size()];
    for (int index = 0; index < encodedEvents.length; index++) {
      encodedEvents[index] =
          CompanyLifecycleEventV1.encodeWire(Objects.requireNonNull(events.get(index), "event"));
    }
    target.setEvents(encodedEvents);
    sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyLifecycleBatchRecordInputV1T[]
        encodedBatches =
            new sxb.protocol
                    .SxbCompanyEconomyEquityClosureContractCompanyLifecycleBatchRecordInputV1T
                [batches.size()];
    for (int index = 0; index < encodedBatches.length; index++) {
      encodedBatches[index] =
          CompanyLifecycleBatchRecordV1.encodeInputWire(
              Objects.requireNonNull(batches.get(index), "batchRecord"));
    }
    target.setBatches(encodedBatches);
    target.setEnvironmentGeneration(environmentGeneration);
    return target;
  }

  private static SxbCompanyEconomyEquityClosureContractCompanyLifecycleSnapshotResultV1T project(
      SxbCompanyEconomyEquityClosureContractCompanyLifecycleSnapshotInputV1T candidate) {
    SxbCompanyEconomyEquityClosureContractCompanyLifecycleSnapshotRequestV1T payload =
        new SxbCompanyEconomyEquityClosureContractCompanyLifecycleSnapshotRequestV1T();
    payload.setSnapshot(candidate);
    return project(payload);
  }

  private static SxbCompanyEconomyEquityClosureContractCompanyLifecycleSnapshotResultV1T project(
      SxbCompanyEconomyEquityClosureContractCompanyLifecycleSnapshotRequestV1T payload) {
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        CompanyEconomyEquityContractProtocolV1.request("COMPANY_LIFECYCLE_SNAPSHOT");
    request.setCompanyLifecycleSnapshot(payload);
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T result =
        CompanyEconomyEquityContractProtocolV1.project(request);
    if (result.getLifecycleSnapshot() == null) {
      throw new IllegalStateException("company lifecycle snapshot projection is missing");
    }
    return result.getLifecycleSnapshot();
  }
}
