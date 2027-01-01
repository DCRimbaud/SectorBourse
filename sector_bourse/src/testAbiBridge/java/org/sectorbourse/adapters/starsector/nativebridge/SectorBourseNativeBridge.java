/*
 * 测试职责：在普通 JVM 测试中按 Rust JNI 导出的精确类名加载 release DLL，并以无上下文
 * 无状态 typed 小帧调用 ABI154/155 真实投影。
 * 边界：本类只存在于 testAbiBridge 源集，不进入生产 JAR；不读写游戏、存档或 live handle。
 * 失败语义：库加载、握手、分片或响应身份任一失败都直接抛出，禁止回退到手写假算法。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import org.sectorbourse.protocol.ProtocolWireFrameCodecV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.RequestEnvelopeV1T;
import sxb.protocol.ResponseEnvelopeV1T;

/** 仅测试源集可见的 ABI 原生桥，提供无状态投影调用的最小实现。 */
public final class SectorBourseNativeBridge {
  private static final int PROTOCOL_STATUS_RESPONSE_TOO_SMALL = -3;
  private static final int INITIAL_BUFFER_BYTES = 128 * 1024;
  private static final AtomicLong NEXT_MESSAGE_ID = new AtomicLong(1L);
  private static final ThreadLocal<ByteBuffer> REQUEST_BUFFER =
      ThreadLocal.withInitial(() -> ByteBuffer.allocateDirect(INITIAL_BUFFER_BYTES));
  private static final ThreadLocal<ByteBuffer> RESPONSE_BUFFER =
      ThreadLocal.withInitial(() -> ByteBuffer.allocateDirect(INITIAL_BUFFER_BYTES));
  private static final boolean LOADED = loadConfiguredLibrary();

  static {
    // 类首次真正加载 DLL 时立即完成握手；失败会在静态初始化阶段直接关闭测试。
    verifyHandshake();
  }

  private SectorBourseNativeBridge() {}

  /**
   * 执行一次 handle 0 无状态 typed 操作。
   *
   * @param operation 生成的 live operation 枚举值
   * @param body 生成的 typed request DTO
   * @return 已通过协议身份校验的原始响应信封
   */
  public static ResponseEnvelopeV1T invokeStateless(int operation, Object body) {
    Objects.requireNonNull(body, "body");
    ensureLoaded();
    long messageId = NEXT_MESSAGE_ID.getAndIncrement();
    if (messageId <= 0L) {
      throw new IllegalStateException("test ABI message id overflow");
    }
    // 无状态投影不依赖 operate context；Rust dispatch 允许缺省 context，响应仍走统一信封。
    RequestEnvelopeV1T request =
        GeneratedLiveOperationBindingsV1.request(operation, body, null, 0L);
    List<byte[]> requestFrames =
        ProtocolWireFrameCodecV1.encodeRequestFrames(messageId, operation, request);
    List<byte[]> responseFrames = new ArrayList<byte[]>();
    try {
      for (int index = 0; index < requestFrames.size(); index++) {
        byte[] response = invokeLiveProtocolFrame(0L, requestFrames.get(index));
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
        byte[] next = pullLiveProtocolFrame(0L);
        if (next == null) {
          break;
        }
        responseFrames.add(next);
      }
      return ProtocolWireFrameCodecV1.decodeResponseFrames(responseFrames, messageId, operation);
    } finally {
      clearLiveProtocolPendingNative(0L);
    }
  }

  private static boolean loadConfiguredLibrary() {
    String path = System.getProperty("sxb.testNativeLibrary", "").trim();
    if (path.isEmpty()) {
      return false;
    }
    System.load(path);
    return true;
  }

  private static void ensureLoaded() {
    if (!LOADED) {
      throw new IllegalStateException("sxb.testNativeLibrary is not configured");
    }
  }

  private static void verifyHandshake() {
    if (!LOADED) {
      return;
    }
    byte[] request = ProtocolWireFrameCodecV1.encodeHandshakeFrame();
    ByteBuffer requestBuffer = REQUEST_BUFFER.get();
    requestBuffer.clear();
    requestBuffer.put(request);
    requestBuffer.flip();
    ByteBuffer responseBuffer = RESPONSE_BUFFER.get();
    responseBuffer.clear();
    int written = invokeLiveProtocolFrameNative(0L, request.length, requestBuffer, responseBuffer);
    if (written <= 0) {
      throw new IllegalStateException("test ABI handshake failed: status=" + written);
    }
    byte[] response = copyDirectBuffer(responseBuffer, written);
    ProtocolWireFrameCodecV1.decodeHandshakeFrame(response);
  }

  private static byte[] invokeLiveProtocolFrame(long handleId, byte[] requestFrame) {
    ensureLoaded();
    ByteBuffer requestBuffer = REQUEST_BUFFER.get();
    requestBuffer.clear();
    requestBuffer.put(requestFrame);
    requestBuffer.flip();
    ByteBuffer responseBuffer = RESPONSE_BUFFER.get();
    responseBuffer.clear();
    int written =
        invokeLiveProtocolFrameNative(handleId, requestFrame.length, requestBuffer, responseBuffer);
    return decodeNativeResponse(written, responseBuffer, true);
  }

  private static byte[] pullLiveProtocolFrame(long handleId) {
    ensureLoaded();
    ByteBuffer responseBuffer = RESPONSE_BUFFER.get();
    responseBuffer.clear();
    int written = pullLiveProtocolFrameNative(handleId, responseBuffer);
    return decodeNativeResponse(written, responseBuffer, false);
  }

  @SuppressFBWarnings(
      value = "PZLA_PREFER_ZERO_LENGTH_ARRAYS",
      justification = "测试桥用 null 表示分片无即时响应或队列为空，不能伪装成合法空帧。")
  private static byte[] decodeNativeResponse(
      int written, ByteBuffer responseBuffer, boolean allowNull) {
    if (written == 0 && allowNull) {
      return null;
    }
    if (written == 0) {
      return null;
    }
    if (written < 0) {
      if (written == PROTOCOL_STATUS_RESPONSE_TOO_SMALL) {
        responseBuffer.position(0);
        responseBuffer.limit(4);
        byte[] prefix = new byte[4];
        responseBuffer.get(prefix);
        int required = ProtocolWireFrameCodecV1.requiredResponseLength(prefix);
        throw new IllegalStateException(
            "test ABI native response buffer too small: required=" + required);
      }
      throw new IllegalStateException("test ABI native frame failed: status=" + written);
    }
    if (written > responseBuffer.capacity()
        || written > ProtocolWireFrameCodecV1.MAX_ENCODED_FRAME_BYTES) {
      throw new IllegalStateException("test ABI native response length is out of range");
    }
    return copyDirectBuffer(responseBuffer, written);
  }

  private static byte[] copyDirectBuffer(ByteBuffer buffer, int length) {
    byte[] copied = new byte[length];
    ByteBuffer duplicate = buffer.duplicate();
    duplicate.position(0);
    duplicate.limit(length);
    duplicate.get(copied);
    return copied;
  }

  private static native int invokeLiveProtocolFrameNative(
      long handleId, int requestLength, ByteBuffer requestBuffer, ByteBuffer responseBuffer);

  private static native int pullLiveProtocolFrameNative(long handleId, ByteBuffer responseBuffer);

  private static native void clearLiveProtocolPendingNative(long handleId);

  /**
   * 测试桥仅覆盖 handle 0 无状态投影，不创建真实 live handle。
   *
   * <p>若离线测试误触生产 worker 租约路径，必须立即失败而不是伪造线程转移成功。
   */
  static long beginLiveHandleLease(long handleId) {
    throw new UnsupportedOperationException("test ABI bridge does not own live handles");
  }

  /** 测试桥不支持真实 live handle worker 租约。 */
  static void claimLiveHandleLease(long handleId, long leaseToken) {
    throw new UnsupportedOperationException("test ABI bridge does not own live handles");
  }

  /** 测试桥不支持真实 live handle worker 租约。 */
  static void releaseLiveHandleLease(long handleId, long leaseToken) {
    throw new UnsupportedOperationException("test ABI bridge does not own live handles");
  }
}
