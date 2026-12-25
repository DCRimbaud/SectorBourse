// 公司生命周期追加事件：记录前后状态、观察日、来源证据、策略和事件哈希。
// 事件身份、状态闭包、幂等性与 eventHash 由 Rust ABI155 单源校验和计算；Java 只映射字段。
package org.sectorbourse.contracts.company;

import java.util.Objects;
import java.util.Optional;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyLifecycleEventV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** 不可变的仅追加公司生命周期事件。 */
public final class CompanyLifecycleEventV1 {
  private final String eventId;
  private final String idempotencyKey;
  private final String companyId;
  private final Optional<CompanyLifecycleStateV1> beforeState;
  private final CompanyLifecycleStateV1 afterState;
  private final long gameDay;
  private final String sourceObservationHash;
  private final CompanyLifecycleReasonCodeV1 reasonCode;
  private final String policyHash;
  private final String eventHash;

  /**
   * 创建一个仅追加的公司生命周期事件。
   *
   * @param eventId 稳定的事件标识
   * @param idempotencyKey 稳定的事件幂等键
   * @param companyId 受影响的公司标识
   * @param beforeState 可选的先前状态
   * @param afterState 事件提交后的状态
   * @param gameDay 非负的游戏天数
   * @param sourceObservationHash 来源观察证据哈希
   * @param reasonCode 稳定的原因
   * @param policyHash 用于该转换的策略哈希
   * @throws NullPointerException 如果必需参数为 {@code null}
   */
  public CompanyLifecycleEventV1(
      String eventId,
      String idempotencyKey,
      String companyId,
      Optional<CompanyLifecycleStateV1> beforeState,
      CompanyLifecycleStateV1 afterState,
      long gameDay,
      String sourceObservationHash,
      CompanyLifecycleReasonCodeV1 reasonCode,
      String policyHash) {
    this(
        project(
            candidate(
                eventId,
                idempotencyKey,
                companyId,
                beforeState,
                afterState,
                gameDay,
                sourceObservationHash,
                reasonCode,
                policyHash)));
  }

  private CompanyLifecycleEventV1(
      SxbCompanyEconomyEquityClosureContractCompanyLifecycleEventV1T source) {
    this(
        source.getEventId(),
        source.getIdempotencyKey(),
        source.getCompanyId(),
        source.getBeforeState() == null
            ? Optional.<CompanyLifecycleStateV1>empty()
            : Optional.of(CompanyLifecycleStateV1.fromWire(source.getBeforeState())),
        CompanyLifecycleStateV1.fromWire(source.getAfterState()),
        source.getGameDay(),
        source.getSourceObservationHash(),
        CompanyLifecycleReasonCodeV1.valueOf(source.getReasonCode()),
        source.getPolicyHash(),
        source.getEventHash());
  }

  private CompanyLifecycleEventV1(
      String eventId,
      String idempotencyKey,
      String companyId,
      Optional<CompanyLifecycleStateV1> beforeState,
      CompanyLifecycleStateV1 afterState,
      long gameDay,
      String sourceObservationHash,
      CompanyLifecycleReasonCodeV1 reasonCode,
      String policyHash,
      String eventHash) {
    this.eventId = eventId;
    this.idempotencyKey = idempotencyKey;
    this.companyId = companyId;
    this.beforeState = beforeState;
    this.afterState = afterState;
    this.gameDay = gameDay;
    this.sourceObservationHash = sourceObservationHash;
    this.reasonCode = reasonCode;
    this.policyHash = policyHash;
    this.eventHash = eventHash;
  }

  /** 原样映射 Rust 已校验事件字段，不重算 eventHash 或重复状态闭包校验。 */
  public static CompanyLifecycleEventV1 fromAuthoritativeFields(
      String eventId,
      String idempotencyKey,
      String companyId,
      Optional<CompanyLifecycleStateV1> beforeState,
      CompanyLifecycleStateV1 afterState,
      long gameDay,
      String sourceObservationHash,
      CompanyLifecycleReasonCodeV1 reasonCode,
      String policyHash,
      String eventHash) {
    return new CompanyLifecycleEventV1(
        eventId,
        idempotencyKey,
        companyId,
        beforeState,
        afterState,
        gameDay,
        sourceObservationHash,
        reasonCode,
        policyHash,
        eventHash);
  }

  /**
   * 返回稳定的事件标识。
   *
   * @return 稳定的事件标识
   */
  public String eventId() {
    return eventId;
  }

  /**
   * 返回稳定的事件幂等键。
   *
   * @return 稳定的事件幂等键
   */
  public String idempotencyKey() {
    return idempotencyKey;
  }

  /**
   * 返回受影响的公司标识。
   *
   * @return 受影响的公司标识
   */
  public String companyId() {
    return companyId;
  }

  /**
   * 返回可选的先前状态。
   *
   * @return 可选的先前状态
   */
  public Optional<CompanyLifecycleStateV1> beforeState() {
    return beforeState;
  }

  /**
   * 返回事件提交后的状态。
   *
   * @return 事件提交后的状态
   */
  public CompanyLifecycleStateV1 afterState() {
    return afterState;
  }

  /**
   * 返回游戏天数。
   *
   * @return 游戏天数
   */
  public long gameDay() {
    return gameDay;
  }

  /**
   * 返回来源观察证据哈希。
   *
   * @return 来源观察证据哈希
   */
  public String sourceObservationHash() {
    return sourceObservationHash;
  }

  /**
   * 返回稳定的生命周期原因。
   *
   * @return 稳定的生命周期原因
   */
  public CompanyLifecycleReasonCodeV1 reasonCode() {
    return reasonCode;
  }

  /**
   * 返回该事件使用的策略哈希。
   *
   * @return 该事件使用的策略哈希
   */
  public String policyHash() {
    return policyHash;
  }

  /**
   * 返回规范事件哈希。
   *
   * @return 规范事件哈希
   */
  public String eventHash() {
    return eventHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CompanyLifecycleEventV1)) {
      return false;
    }
    CompanyLifecycleEventV1 that = (CompanyLifecycleEventV1) other;
    return gameDay == that.gameDay
        && eventId.equals(that.eventId)
        && idempotencyKey.equals(that.idempotencyKey)
        && companyId.equals(that.companyId)
        && beforeState.equals(that.beforeState)
        && afterState.equals(that.afterState)
        && sourceObservationHash.equals(that.sourceObservationHash)
        && reasonCode == that.reasonCode
        && policyHash.equals(that.policyHash)
        && eventHash.equals(that.eventHash);
  }

  @Override
  public int hashCode() {
    return eventHash.hashCode();
  }

  static SxbCompanyEconomyEquityClosureContractCompanyLifecycleEventV1T encodeWire(
      CompanyLifecycleEventV1 value) {
    return candidate(
        value.eventId(),
        value.idempotencyKey(),
        value.companyId(),
        value.beforeState(),
        value.afterState(),
        value.gameDay(),
        value.sourceObservationHash(),
        value.reasonCode(),
        value.policyHash());
  }

  static CompanyLifecycleEventV1 fromWire(
      SxbCompanyEconomyEquityClosureContractCompanyLifecycleEventV1T source) {
    return new CompanyLifecycleEventV1(source);
  }

  private static SxbCompanyEconomyEquityClosureContractCompanyLifecycleEventV1T candidate(
      String eventId,
      String idempotencyKey,
      String companyId,
      Optional<CompanyLifecycleStateV1> beforeState,
      CompanyLifecycleStateV1 afterState,
      long gameDay,
      String sourceObservationHash,
      CompanyLifecycleReasonCodeV1 reasonCode,
      String policyHash) {
    SxbCompanyEconomyEquityClosureContractCompanyLifecycleEventV1T target =
        new SxbCompanyEconomyEquityClosureContractCompanyLifecycleEventV1T();
    target.setEventId(Objects.requireNonNull(eventId, "eventId"));
    target.setIdempotencyKey(Objects.requireNonNull(idempotencyKey, "idempotencyKey"));
    target.setCompanyId(Objects.requireNonNull(companyId, "companyId"));
    Objects.requireNonNull(beforeState, "beforeState")
        .ifPresent(state -> target.setBeforeState(CompanyLifecycleStateV1.encodeWire(state)));
    target.setAfterState(
        CompanyLifecycleStateV1.encodeWire(Objects.requireNonNull(afterState, "afterState")));
    target.setGameDay(gameDay);
    target.setSourceObservationHash(
        Objects.requireNonNull(sourceObservationHash, "sourceObservationHash"));
    target.setReasonCode(Objects.requireNonNull(reasonCode, "reasonCode").name());
    target.setPolicyHash(Objects.requireNonNull(policyHash, "policyHash"));
    return target;
  }

  private static SxbCompanyEconomyEquityClosureContractCompanyLifecycleEventV1T project(
      SxbCompanyEconomyEquityClosureContractCompanyLifecycleEventV1T candidate) {
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        CompanyEconomyEquityContractProtocolV1.request("COMPANY_LIFECYCLE_EVENT");
    request.setCompanyLifecycleEvent(candidate);
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T result =
        CompanyEconomyEquityContractProtocolV1.project(request);
    if (result.getLifecycleEvent() == null) {
      throw new IllegalStateException("company lifecycle event projection is missing");
    }
    return result.getLifecycleEvent();
  }
}
