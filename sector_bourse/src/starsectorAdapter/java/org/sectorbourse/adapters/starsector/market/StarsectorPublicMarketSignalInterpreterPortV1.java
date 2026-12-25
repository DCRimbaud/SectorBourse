/*
 * 职责：把公开市场信号批次转发给无状态 Rust ABI83 typed 操作，并消费参与者事件。
 * 边界：只映射原始字段、校验生成结果和构造合同 DTO，不缩放、不聚合、不派生分配 ID。
 * 失败语义：Rust 拒绝或畸形响应 fail-closed，禁止回退到 Java 解释器。
 */
package org.sectorbourse.adapters.starsector.market;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantEventInputV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalInterpreterPortV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp083InterpretPublicMarketSignalRequestV1T;
import sxb.protocol.SxbPublicMarketSignalInterpreterBatchRequestV1T;
import sxb.protocol.SxbPublicMarketSignalInterpreterEventResultV1T;
import sxb.protocol.SxbPublicMarketSignalInterpreterSignalRequestV1T;

/** 公开市场信号解释的 Starsector Rust 端口。 */
public final class StarsectorPublicMarketSignalInterpreterPortV1
    implements PublicMarketSignalInterpreterPortV1 {
  /** 生产单例；无状态且线程安全。 */
  public static final StarsectorPublicMarketSignalInterpreterPortV1 INSTANCE =
      new StarsectorPublicMarketSignalInterpreterPortV1(
          StarsectorPublicMarketSignalInterpreterPortV1::invokeTyped);

  private final Function<SxbOp083InterpretPublicMarketSignalRequestV1T, TypedProjectionV1>
      nativeCall;

  /**
   * 使用显式原生调用函数创建协议测试端口。
   *
   * @param nativeCall 接收生成 typed 请求的假或真实原生调用
   */
  StarsectorPublicMarketSignalInterpreterPortV1(
      Function<SxbOp083InterpretPublicMarketSignalRequestV1T, TypedProjectionV1> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  @Override
  public Optional<ParticipantEventInputV1> interpret(
      String instrumentId, long dayId, long tick, PublicMarketSignalBatchV1 batch) {
    Objects.requireNonNull(batch, "batch");
    TypedProjectionV1 response;
    try {
      response = nativeCall.apply(request(instrumentId, dayId, tick, batch));
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("public market signal native call failed", failure);
    }
    return validate(response);
  }

  static SxbOp083InterpretPublicMarketSignalRequestV1T request(
      String instrumentId, long dayId, long tick, PublicMarketSignalBatchV1 batch) {
    Objects.requireNonNull(batch, "batch");
    SxbPublicMarketSignalInterpreterSignalRequestV1T[] signals =
        new SxbPublicMarketSignalInterpreterSignalRequestV1T[batch.signals().size()];
    int index = 0;
    for (PublicMarketSignalV1 signal : batch.signals()) {
      SxbPublicMarketSignalInterpreterSignalRequestV1T target =
          new SxbPublicMarketSignalInterpreterSignalRequestV1T();
      target.setSourceDay(signal.sourceDay());
      target.setExpiresAfterDays(signal.expiresAfterDays());
      target.setAttentionDeltaPpm(signal.attentionDeltaPpm().ppm());
      target.setPressureDeltaBps(signal.pressureDeltaBps().minorUnits());
      target.setFactionActivationPpm(signal.factionActivationPpm().ppm());
      target.setLiquidityReductionPpm(signal.liquidityReductionPpm().ppm());
      target.setSourceWeightPpm(signal.sourceWeightPpm().ppm());
      signals[index++] = target;
    }
    SxbPublicMarketSignalInterpreterBatchRequestV1T batchTarget =
        new SxbPublicMarketSignalInterpreterBatchRequestV1T();
    batchTarget.setInstrumentId(batch.instrumentId());
    batchTarget.setBatchHash(batch.batchHash());
    batchTarget.setSignals(signals);
    SxbOp083InterpretPublicMarketSignalRequestV1T request =
        new SxbOp083InterpretPublicMarketSignalRequestV1T();
    request.setInstrumentId(instrumentId);
    request.setDayId(dayId);
    request.setTick(tick);
    request.setBatch(batchTarget);
    return request;
  }

  static Optional<ParticipantEventInputV1> validate(TypedProjectionV1 response) {
    if (response == null) {
      throw new IllegalStateException("public market signal typed result is null");
    }
    if (response.status == LiveStatus.EMPTY) {
      if (response.event != null) {
        throw new IllegalStateException("public market signal empty payload is inconsistent");
      }
      return Optional.empty();
    }
    if (response.status != LiveStatus.INTERPRETED || response.event == null) {
      throw new IllegalStateException("public market signal success payload is inconsistent");
    }
    SxbPublicMarketSignalInterpreterEventResultV1T event = response.event;
    String eventId = requireText(event.getEventId(), "eventId");
    String eventInstrumentId = requireText(event.getInstrumentId(), "instrumentId");
    long eventDayId = requireLong(event.getDayId(), "dayId", 0L);
    long eventTick = requireLong(event.getTick(), "tick", 0L);
    long attention =
        requireSignedLong(event.getAttentionDeltaPpm(), "attentionDeltaPpm", 100_000_000L);
    long pressure =
        requireSignedLong(event.getPressureDeltaBps(), "pressureDeltaBps", 100_000_000L);
    long faction = requireLong(event.getFactionActivationPpm(), "factionActivationPpm", 0L);
    if (faction > 1_000_000L) {
      throw new IllegalStateException("public market signal faction activation is out of range");
    }
    long liquidity = requireLong(event.getLiquidityReductionPpm(), "liquidityReductionPpm", 0L);
    if (liquidity > 1_000_000L) {
      throw new IllegalStateException("public market signal liquidity reduction is out of range");
    }
    return Optional.of(
        ParticipantEventInputV1.fromRustProjection(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            eventId,
            eventInstrumentId,
            eventDayId,
            eventTick,
            RatePpm.ofPpm(attention),
            RateBps.ofMinorUnits(pressure),
            RatePpm.ofUnitInterval(faction),
            RatePpm.ofUnitInterval(liquidity),
            requireHash(event.getInputHash(), "inputHash")));
  }

  private static String requireHash(String value, String label) {
    if (value == null || !value.matches("[0-9a-f]{64}")) {
      throw new IllegalStateException("public market signal " + label + " is invalid");
    }
    return value;
  }

  private static String requireText(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalStateException("public market signal " + label + " is invalid");
    }
    return value;
  }

  private static long requireLong(long value, String label, long minimum) {
    if (value < minimum) {
      throw new IllegalStateException("public market signal " + label + " is invalid");
    }
    return value;
  }

  private static long requireSignedLong(long value, String label, long absoluteLimit) {
    if (value < -absoluteLimit || value > absoluteLimit) {
      throw new IllegalStateException("public market signal " + label + " is invalid");
    }
    return value;
  }

  private static TypedProjectionV1 invokeTyped(
      SxbOp083InterpretPublicMarketSignalRequestV1T request) {
    ResponseEnvelopeV1T response =
        LiveRuntimeTypedInvocationV1.invoke(
            LiveOperation.INTERPRET_PUBLIC_MARKET_SIGNAL,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "interpret-public-signal:"
                + Objects.toString(request.getInstrumentId(), "")
                + ":"
                + request.getDayId()
                + ":"
                + request.getTick());
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.INTERPRETED, LiveStatus.EMPTY);
    return new TypedProjectionV1(
        response.getStatus(),
        GeneratedLiveOperationBindingsV1.requireResultOp083(response).getEvent());
  }

  static final class TypedProjectionV1 {
    private final int status;
    private final SxbPublicMarketSignalInterpreterEventResultV1T event;

    TypedProjectionV1(int status, SxbPublicMarketSignalInterpreterEventResultV1T event) {
      this.status = status;
      this.event = event;
    }
  }
}
