/*
 * 职责：通过 JNI 直接缓冲发送 typed FlatBuffers 小帧与显式分片，并完成协议握手。
 * 边界：只拥有 wire 帧顺序、owner 线程内响应拉取和帧级失败关闭，不解释业务字段。
 * 失败语义：握手不匹配、帧错误、未排空响应或 JNI 状态异常均抛出且不自动重试写操作。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import org.sectorbourse.protocol.ProtocolWireFrameCodecV1;
import org.sectorbourse.protocol.ProtocolWireFrameCodecV1.ProtocolWireException;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.OperationContextV1T;
import sxb.protocol.OperationOrigin;
import sxb.protocol.RequestEnvelopeV1T;
import sxb.protocol.ResponseEnvelopeV1T;

/** 生产 typed live 请求的小帧/分片传输层。 */
final class LiveProtocolFrameTransportV1 {
  private static final AtomicLong NEXT_MESSAGE_ID = new AtomicLong(1L);
  private static final int MAX_RESPONSE_FRAME_COUNT =
      ProtocolWireFrameCodecV1.MAX_LOGICAL_FRAME_BYTES
              / ProtocolWireFrameCodecV1.MAX_FRAGMENT_CHUNK_BYTES
          + 2;

  private static volatile boolean handshakeVerified;

  private LiveProtocolFrameTransportV1() {}

  static ResponseEnvelopeV1T invoke(
      long handleId,
      int operation,
      Object body,
      LiveRuntimeOperationContextV1 context,
      long diagnosticSessionHandleId) {
    ensureHandshake();
    long messageId = nextMessageId();
    RequestEnvelopeV1T request =
        GeneratedLiveOperationBindingsV1.request(
            operation,
            Objects.requireNonNull(body, "body"),
            toWireContext(context),
            diagnosticSessionHandleId);
    List<byte[]> requestFrames =
        ProtocolWireFrameCodecV1.encodeRequestFrames(messageId, operation, request);
    List<byte[]> responseFrames = new ArrayList<byte[]>();
    try {
      for (int index = 0; index < requestFrames.size(); index++) {
        byte[] response =
            SectorBourseNativeBridge.invokeLiveProtocolFrame(handleId, requestFrames.get(index));
        boolean last = index + 1 == requestFrames.size();
        if (!last) {
          if (response != null) {
            throw new IllegalStateException(
                "typed protocol returned a response before the final request fragment");
          }
        } else {
          if (response == null) {
            throw new IllegalStateException(
                "typed protocol returned no response for the final request fragment");
          }
          responseFrames.add(response);
        }
      }
      while (true) {
        byte[] next = SectorBourseNativeBridge.pullLiveProtocolFrame(handleId);
        if (next == null) {
          break;
        }
        responseFrames.add(next);
        if (responseFrames.size() > MAX_RESPONSE_FRAME_COUNT) {
          throw new IllegalStateException("typed protocol response frame count exceeds boundary");
        }
      }
      return ProtocolWireFrameCodecV1.decodeResponseFrames(responseFrames, messageId, operation);
    } catch (ProtocolWireException failure) {
      throw failure;
    } catch (RuntimeException failure) {
      throw new IllegalStateException("typed protocol frame transport failed", failure);
    } finally {
      SectorBourseNativeBridge.clearLiveProtocolPending(handleId);
    }
  }

  static synchronized void ensureHandshake() {
    if (handshakeVerified) {
      return;
    }
    try {
      byte[] response =
          SectorBourseNativeBridge.invokeLiveProtocolFrame(
              0L, ProtocolWireFrameCodecV1.encodeHandshakeFrame());
      if (response == null) {
        throw new IllegalStateException("typed protocol handshake returned no response");
      }
      ProtocolWireFrameCodecV1.decodeHandshakeFrame(response);
      handshakeVerified = true;
    } catch (RuntimeException failure) {
      SectorBourseNativeBridge.clearLiveProtocolPending(0L);
      throw new IllegalStateException("typed protocol handshake failed", failure);
    }
  }

  private static long nextMessageId() {
    long value = NEXT_MESSAGE_ID.getAndIncrement();
    if (value <= 0L) {
      throw new IllegalStateException("typed protocol message id overflow");
    }
    return value;
  }

  private static OperationContextV1T toWireContext(LiveRuntimeOperationContextV1 source) {
    if (source == null) {
      return null;
    }
    OperationContextV1T target = new OperationContextV1T();
    target.setSchemaVersion(1L);
    target.setOrigin(toWireOrigin(Objects.requireNonNull(source.origin(), "origin")));
    target.setOperationId(source.operationId());
    target.setAttemptNumber(source.attemptNumber());
    target.setAttemptId(source.attemptId());
    target.setIncidentId(null);
    return target;
  }

  private static int toWireOrigin(LiveRuntimeOperationContextV1.Origin origin) {
    switch (origin) {
      case LOAD:
        return OperationOrigin.LOAD;
      case UI_CLICK:
        return OperationOrigin.UI_CLICK;
      case TICK:
        return OperationOrigin.TICK;
      case WALLET:
        return OperationOrigin.WALLET;
      case FEE:
        return OperationOrigin.FEE;
      case TIME_RATE_CHANGE:
        return OperationOrigin.TIME_RATE_CHANGE;
      case DIVIDEND:
        return OperationOrigin.DIVIDEND;
      case SETTLEMENT:
        return OperationOrigin.SETTLEMENT;
      case SAVE:
        return OperationOrigin.SAVE;
      case OBSERVER:
        return OperationOrigin.OBSERVER;
      case MONTHLY_REPORT:
        return OperationOrigin.MONTHLY_REPORT;
      case RESTART:
        return OperationOrigin.RESTART;
      default:
        throw new IllegalArgumentException("unsupported operation origin: " + origin);
    }
  }
}
