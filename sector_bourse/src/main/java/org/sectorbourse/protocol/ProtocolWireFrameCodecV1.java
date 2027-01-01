/*
 * 职责：在 Java 侧编码/校验 16 字节 FlatBuffers 小帧、握手和显式分片。
 * 边界：只处理生成协议类型和固定 wire 帧，不解释业务字符串键，不执行领域映射。
 * 失败语义：magic、ABI、schema、长度、union、分片元数据或摘要不符时立即拒绝。
 */
package org.sectorbourse.protocol;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import sxb.protocol.FrameDirection;
import sxb.protocol.HandshakeV1;
import sxb.protocol.HandshakeV1T;
import sxb.protocol.LiveStatus;
import sxb.protocol.MessageBody;
import sxb.protocol.MessageBodyUnion;
import sxb.protocol.MessageKind;
import sxb.protocol.PayloadFragmentV1;
import sxb.protocol.PayloadFragmentV1T;
import sxb.protocol.ProtocolEnvelope;
import sxb.protocol.ProtocolEnvelopeT;
import sxb.protocol.RequestEnvelopeV1T;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SmallFrameBody;
import sxb.protocol.SmallFrameBodyUnion;
import sxb.protocol.SmallFrameV1;
import sxb.protocol.SmallFrameV1T;

/** Java 8 核心使用的 typed FlatBuffers 帧编解码器。 */
public final class ProtocolWireFrameCodecV1 {
  public static final int ABI_VERSION = 40;
  public static final int CORE_VERSION = 1;
  public static final int SCHEMA_VERSION = 1;
  public static final String BUILD_ID = "sector-bourse-core-0.1.0-protocol-v1";
  public static final int FRAME_HEADER_BYTES = 16;
  public static final int MAX_SMALL_FRAME_PAYLOAD_BYTES = 64 * 1024;
  public static final int MAX_FRAGMENT_CHUNK_BYTES = 64 * 1024;
  public static final int MAX_TRANSFER_ID_BYTES = 128;
  public static final int MAX_LOGICAL_FRAME_BYTES = 512 * 1024 * 1024;
  public static final int MAX_ENCODED_FRAME_BYTES =
      FRAME_HEADER_BYTES + MAX_FRAGMENT_CHUNK_BYTES + 2048;
  private static final int MAX_HANDSHAKE_ENCODED_BYTES = 2048;
  private static final int MAX_FRAGMENT_ENCODED_BYTES = MAX_FRAGMENT_CHUNK_BYTES + 2048;
  private static final int MAX_READ_ONLY_MARKET_QUOTE_ENCODED_BYTES = 2048;

  private static final byte[] FRAME_MAGIC = {'S', 'X', 'B', 'P'};
  private static final byte[] FILE_IDENTIFIER = {'S', 'X', 'P', 'B'};
  // 编译期冻结协议指纹，避免脚本类加载器在运行时禁止 JAR 资源访问。
  private static final String PROTOCOL_FINGERPRINT_HEX =
      "d4cec460cae1b741baadb26c0a6a786cc23ab2d0fcd6174f869c175d6c0444a2";
  private static final byte[] PROTOCOL_FINGERPRINT = parseFingerprint(PROTOCOL_FINGERPRINT_HEX);
  private static final int REQUIRED_LENGTH_BYTES = 4;

  private ProtocolWireFrameCodecV1() {}

  /** 返回当前 schema 源字节的协议指纹。 */
  public static byte[] protocolFingerprint() {
    return PROTOCOL_FINGERPRINT.clone();
  }

  /** 编码一份固定握手外层帧。 */
  public static byte[] encodeHandshakeFrame() {
    HandshakeV1T handshake = new HandshakeV1T();
    handshake.setAbiVersion(ABI_VERSION);
    handshake.setCoreVersion(CORE_VERSION);
    handshake.setBuildId(BUILD_ID);
    handshake.setSchemaVersion(SCHEMA_VERSION);
    handshake.setMinSupportedSchemaVersion(SCHEMA_VERSION);
    handshake.setMaxSupportedSchemaVersion(SCHEMA_VERSION);
    handshake.setProtocolFingerprint(toUnsignedInts(protocolFingerprint()));
    ProtocolEnvelopeT envelope = new ProtocolEnvelopeT();
    MessageBodyUnion body = new MessageBodyUnion();
    body.setType(MessageBody.HandshakeV1);
    body.setValue(handshake);
    envelope.setBody(body);
    return appendWireFrame(MessageKind.Handshake, envelope.serializeToBinary());
  }

  /** 校验 Rust 返回的固定握手帧。 */
  @SuppressFBWarnings(
      value = "BC_UNCONFIRMED_CAST_OF_RETURN_VALUE",
      justification = "先校验 FlatBuffers union bodyType，再按生成协议的唯一子类型解包。")
  public static HandshakeV1T decodeHandshakeFrame(byte[] frame) {
    byte[] payload = framePayload(frame, MessageKind.Handshake);
    ProtocolEnvelope envelope = rootEnvelope(payload);
    if (envelope.bodyType() != MessageBody.HandshakeV1) {
      throw new ProtocolWireException("handshake frame body type mismatch");
    }
    HandshakeV1 table = (HandshakeV1) envelope.body(new HandshakeV1());
    if (table == null) {
      throw new ProtocolWireException("handshake body is missing");
    }
    HandshakeV1T handshake = table.unpack();
    byte[] expectedFingerprint = protocolFingerprint();
    if (handshake.getAbiVersion() != ABI_VERSION
        || handshake.getCoreVersion() != CORE_VERSION
        || !BUILD_ID.equals(handshake.getBuildId())
        || handshake.getSchemaVersion() != SCHEMA_VERSION
        || handshake.getMinSupportedSchemaVersion() != SCHEMA_VERSION
        || handshake.getMaxSupportedSchemaVersion() != SCHEMA_VERSION
        || !Arrays.equals(
            fromUnsignedInts(handshake.getProtocolFingerprint()), expectedFingerprint)) {
      throw new ProtocolWireException("handshake identity mismatch");
    }
    return handshake;
  }

  /**
   * 把 typed request 编码成一个或多个外层帧。
   *
   * <p>小帧载荷不超过 64 KiB；更大载荷只通过具名 PayloadFragmentV1 分片承载。
   */
  public static List<byte[]> encodeRequestFrames(
      long messageId, int operation, RequestEnvelopeV1T request) {
    if (operation < 0 || operation >= sxb.protocol.LiveOperation.names.length) {
      throw new ProtocolWireException("operation is outside the generated range");
    }
    if (request == null
        || request.getSchemaVersion() != SCHEMA_VERSION
        || request.getOperation() != operation) {
      throw new ProtocolWireException("request envelope identity mismatch");
    }
    boolean hasLow =
        request.getBody() != null
            && request.getBody().getType() != 0
            && request.getBody().getValue() != null;
    boolean hasHigh =
        request.getHighBody() != null
            && request.getHighBody().getType() != 0
            && request.getHighBody().getValue() != null;
    if (hasLow == hasHigh || (operation < 110 ? !hasLow : !hasHigh)) {
      throw new ProtocolWireException("request must contain exactly one operation body");
    }
    SmallFrameV1T frame = new SmallFrameV1T();
    frame.setMessageId(messageId);
    frame.setCorrelationId(0L);
    frame.setKind(1);
    frame.setFlags(0);
    frame.setOperation(operation);
    frame.setDirection(FrameDirection.Request);
    frame.setSchemaVersion(SCHEMA_VERSION);
    SmallFrameBodyUnion body = new SmallFrameBodyUnion();
    body.setType(SmallFrameBody.RequestEnvelopeV1);
    body.setValue(request);
    frame.setBody(body);

    ProtocolEnvelopeT envelope = new ProtocolEnvelopeT();
    MessageBodyUnion envelopeBody = new MessageBodyUnion();
    envelopeBody.setType(MessageBody.SmallFrameV1);
    envelopeBody.setValue(frame);
    envelope.setBody(envelopeBody);
    byte[] payload = envelope.serializeToBinary();
    if (payload.length > MAX_LOGICAL_FRAME_BYTES) {
      throw new ProtocolWireException("request payload exceeds protocol safety boundary");
    }
    if (payload.length <= MAX_SMALL_FRAME_PAYLOAD_BYTES) {
      List<byte[]> frames = new ArrayList<byte[]>(1);
      frames.add(appendWireFrame(MessageKind.SmallFrame, payload));
      return frames;
    }

    String transferId = "request-" + operation + "-" + messageId;
    byte[] digest = sha256(payload);
    int chunkCount = (payload.length + MAX_FRAGMENT_CHUNK_BYTES - 1) / MAX_FRAGMENT_CHUNK_BYTES;
    List<byte[]> frames = new ArrayList<byte[]>(chunkCount);
    for (int index = 0; index < chunkCount; index++) {
      int offset = index * MAX_FRAGMENT_CHUNK_BYTES;
      int length = Math.min(MAX_FRAGMENT_CHUNK_BYTES, payload.length - offset);
      PayloadFragmentV1T fragment = new PayloadFragmentV1T();
      fragment.setTransferId(transferId);
      fragment.setTotalBytes(payload.length);
      fragment.setPayloadOffset(offset);
      fragment.setChunkIndex(index);
      fragment.setChunkCount(chunkCount);
      fragment.setPayloadSha256(toUnsignedInts(digest));
      fragment.setChunk(toUnsignedInts(Arrays.copyOfRange(payload, offset, offset + length)));
      fragment.setOperation(operation);
      fragment.setDirection(FrameDirection.Request);
      fragment.setSchemaVersion(SCHEMA_VERSION);
      ProtocolEnvelopeT fragmentEnvelope = new ProtocolEnvelopeT();
      MessageBodyUnion fragmentBody = new MessageBodyUnion();
      fragmentBody.setType(MessageBody.PayloadFragmentV1);
      fragmentBody.setValue(fragment);
      fragmentEnvelope.setBody(fragmentBody);
      frames.add(
          appendWireFrame(MessageKind.PayloadFragment, fragmentEnvelope.serializeToBinary()));
    }
    return frames;
  }

  /** 解码并校验一次请求对应的所有响应帧。 */
  public static ResponseEnvelopeV1T decodeResponseFrames(
      List<byte[]> frames, long requestMessageId, int expectedOperation) {
    if (frames == null || frames.isEmpty()) {
      throw new ProtocolWireException("response frame sequence is empty");
    }
    FragmentAssembler assembler = null;
    ResponseEnvelopeV1T response = null;
    for (byte[] frame : frames) {
      int kind = readUnsignedShortLittleEndian(frame, 8);
      if (kind == MessageKind.SmallFrame) {
        if (assembler != null || response != null) {
          throw new ProtocolWireException("response frame mix is invalid");
        }
        response =
            decodeSmallFrameResponse(
                framePayload(frame, MessageKind.SmallFrame), requestMessageId, expectedOperation);
      } else if (kind == MessageKind.PayloadFragment) {
        if (response != null) {
          throw new ProtocolWireException("fragment followed a complete response");
        }
        PayloadFragmentV1T fragment =
            decodePayloadFragment(framePayload(frame, MessageKind.PayloadFragment));
        if (assembler == null) {
          assembler = new FragmentAssembler(fragment, expectedOperation);
        }
        assembler.accept(fragment);
        if (assembler.isComplete()) {
          response =
              decodeSmallFrameResponse(assembler.assemble(), requestMessageId, expectedOperation);
        }
      } else {
        throw new ProtocolWireException("unexpected response frame kind: " + kind);
      }
    }
    if (response == null) {
      throw new ProtocolWireException("response fragment sequence is incomplete");
    }
    return response;
  }

  /** 返回外层帧的 MessageKind。 */
  public static int frameKind(byte[] frame) {
    validateHeader(frame, -1);
    return readUnsignedShortLittleEndian(frame, 8);
  }

  /** 读取 Rust 在“响应缓冲区过小”状态中写入的长度。 */
  public static int requiredResponseLength(byte[] prefix) {
    if (prefix == null || prefix.length < REQUIRED_LENGTH_BYTES) {
      throw new ProtocolWireException("required length prefix is missing");
    }
    long required =
        ((long) (prefix[0] & 0xff) << 24)
            | ((long) (prefix[1] & 0xff) << 16)
            | ((long) (prefix[2] & 0xff) << 8)
            | (long) (prefix[3] & 0xff);
    if (required <= 0L || required > MAX_ENCODED_FRAME_BYTES) {
      throw new ProtocolWireException("required response length is outside protocol boundary");
    }
    return (int) required;
  }

  @SuppressFBWarnings(
      value = "BC_UNCONFIRMED_CAST_OF_RETURN_VALUE",
      justification = "SmallFrame bodyType 已校验为 ResponseEnvelopeV1 后才执行生成类型解包。")
  private static ResponseEnvelopeV1T decodeSmallFrameResponse(
      byte[] payload, long requestMessageId, int expectedOperation) {
    ProtocolEnvelope envelope = rootEnvelope(payload);
    if (envelope.bodyType() != MessageBody.SmallFrameV1) {
      throw new ProtocolWireException("small frame body type mismatch");
    }
    SmallFrameV1 frame = (SmallFrameV1) envelope.body(new SmallFrameV1());
    if (frame == null) {
      throw new ProtocolWireException("small frame body is missing");
    }
    if (frame.messageId() != requestMessageId + 1L
        || frame.correlationId() != requestMessageId
        || frame.flags() != 0
        || frame.operation() != expectedOperation
        || frame.direction() != FrameDirection.Response
        || frame.schemaVersion() != SCHEMA_VERSION
        || frame.bodyType() != SmallFrameBody.ResponseEnvelopeV1) {
      throw new ProtocolWireException("small frame response identity mismatch");
    }
    sxb.protocol.ResponseEnvelopeV1 body =
        (sxb.protocol.ResponseEnvelopeV1) frame.body(new sxb.protocol.ResponseEnvelopeV1());
    if (body == null) {
      throw new ProtocolWireException("response envelope body is missing");
    }
    ResponseEnvelopeV1T response = body.unpack();
    boolean hasLow =
        response.getResult() != null
            && response.getResult().getType() != 0
            && response.getResult().getValue() != null;
    boolean hasHigh =
        response.getHighResult() != null
            && response.getHighResult().getType() != 0
            && response.getHighResult().getValue() != null;
    boolean isError = response.getStatus() == LiveStatus.ERROR;
    boolean hasErrorContract = response.getErrorContract() != null;
    boolean resultShapeValid =
        isError ? !hasLow && !hasHigh && hasErrorContract : hasLow != hasHigh && !hasErrorContract;
    if (response.getSchemaVersion() != SCHEMA_VERSION
        || response.getOperation() != expectedOperation
        || !resultShapeValid) {
      throw new ProtocolWireException(
          "response envelope identity or union is invalid (schema="
              + response.getSchemaVersion()
              + ", operation="
              + response.getOperation()
              + ", status="
              + response.getStatus()
              + ", low="
              + hasLow
              + ", high="
              + hasHigh
              + ", errorContract="
              + hasErrorContract
              + ")");
    }
    return response;
  }

  @SuppressFBWarnings(
      value = "BC_UNCONFIRMED_CAST_OF_RETURN_VALUE",
      justification = "入参 bodyType 已校验为 PayloadFragmentV1 后才执行生成类型解包。")
  private static PayloadFragmentV1T decodePayloadFragment(byte[] payload) {
    ProtocolEnvelope envelope = rootEnvelope(payload);
    if (envelope.bodyType() != MessageBody.PayloadFragmentV1) {
      throw new ProtocolWireException("payload fragment body type mismatch");
    }
    PayloadFragmentV1 table = (PayloadFragmentV1) envelope.body(new PayloadFragmentV1());
    if (table == null) {
      throw new ProtocolWireException("payload fragment body is missing");
    }
    return table.unpack();
  }

  private static ProtocolEnvelope rootEnvelope(byte[] payload) {
    if (payload == null || payload.length < 8) {
      throw new ProtocolWireException("FlatBuffers payload is too short");
    }
    for (int index = 0; index < FILE_IDENTIFIER.length; index++) {
      if (payload[4 + index] != FILE_IDENTIFIER[index]) {
        throw new ProtocolWireException("FlatBuffers file identifier mismatch");
      }
    }
    try {
      ByteBuffer buffer = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
      if (!ProtocolEnvelope.ProtocolEnvelopeBufferHasIdentifier(buffer)) {
        throw new ProtocolWireException("FlatBuffers file identifier mismatch");
      }
      return ProtocolEnvelope.getRootAsProtocolEnvelope(buffer);
    } catch (RuntimeException failure) {
      throw new ProtocolWireException("FlatBuffers envelope is malformed", failure);
    }
  }

  private static byte[] appendWireFrame(int messageKind, byte[] payload) {
    if (payload == null
        || payload.length > MAX_LOGICAL_FRAME_BYTES
        || FRAME_HEADER_BYTES + (long) payload.length > MAX_ENCODED_FRAME_BYTES) {
      throw new ProtocolWireException("wire frame exceeds protocol safety boundary");
    }
    ByteBuffer output = ByteBuffer.allocate(FRAME_HEADER_BYTES + payload.length);
    output.order(ByteOrder.LITTLE_ENDIAN);
    output.put(FRAME_MAGIC);
    output.putShort((short) ABI_VERSION);
    output.putShort((short) SCHEMA_VERSION);
    output.putShort((short) messageKind);
    output.putShort((short) 0);
    output.putInt(payload.length);
    output.put(payload);
    return output.array();
  }

  private static byte[] framePayload(byte[] frame, int expectedKind) {
    int payloadLength = validateHeader(frame, expectedKind);
    return Arrays.copyOfRange(frame, FRAME_HEADER_BYTES, FRAME_HEADER_BYTES + payloadLength);
  }

  private static int validateHeader(byte[] frame, int expectedKind) {
    if (frame == null || frame.length < FRAME_HEADER_BYTES) {
      throw new ProtocolWireException("wire frame is shorter than the 16-byte header");
    }
    if (frame.length > MAX_ENCODED_FRAME_BYTES) {
      throw new ProtocolWireException("wire frame exceeds protocol safety boundary");
    }
    for (int index = 0; index < FRAME_MAGIC.length; index++) {
      if (frame[index] != FRAME_MAGIC[index]) {
        throw new ProtocolWireException("wire frame magic mismatch");
      }
    }
    int abi = readUnsignedShortLittleEndian(frame, 4);
    int schema = readUnsignedShortLittleEndian(frame, 6);
    int kind = readUnsignedShortLittleEndian(frame, 8);
    int flags = readUnsignedShortLittleEndian(frame, 10);
    long declared =
        ((long) (frame[12] & 0xff))
            | ((long) (frame[13] & 0xff) << 8)
            | ((long) (frame[14] & 0xff) << 16)
            | ((long) (frame[15] & 0xff) << 24);
    if (abi != ABI_VERSION || schema != SCHEMA_VERSION || flags != 0) {
      throw new ProtocolWireException("wire frame ABI, schema or flags mismatch");
    }
    if (expectedKind >= 0 && kind != expectedKind) {
      throw new ProtocolWireException("wire frame kind mismatch");
    }
    if (declared > maximumPayloadBytes(kind)) {
      throw new ProtocolWireException("wire frame payload exceeds kind-specific boundary");
    }
    if (declared != frame.length - FRAME_HEADER_BYTES) {
      throw new ProtocolWireException("wire frame declared length mismatch");
    }
    return (int) declared;
  }

  private static int maximumPayloadBytes(int kind) {
    switch (kind) {
      case MessageKind.Handshake:
        return MAX_HANDSHAKE_ENCODED_BYTES;
      case MessageKind.SmallFrame:
        return MAX_SMALL_FRAME_PAYLOAD_BYTES;
      case MessageKind.PayloadFragment:
        return MAX_FRAGMENT_ENCODED_BYTES;
      case MessageKind.ReadOnlyMarketQuote:
        return MAX_READ_ONLY_MARKET_QUOTE_ENCODED_BYTES;
      default:
        throw new ProtocolWireException("unknown wire frame kind: " + kind);
    }
  }

  private static int readUnsignedShortLittleEndian(byte[] source, int offset) {
    return (source[offset] & 0xff) | ((source[offset + 1] & 0xff) << 8);
  }

  private static int[] toUnsignedInts(byte[] source) {
    int[] output = new int[source.length];
    for (int index = 0; index < source.length; index++) {
      output[index] = source[index] & 0xff;
    }
    return output;
  }

  @SuppressFBWarnings(
      value = "PZLA_PREFER_ZERO_LENGTH_ARRAYS",
      justification = "null 专门表示生成 FlatBuffers 向量字段缺失，不能与合法空字节数组混淆。")
  private static byte[] fromUnsignedInts(int[] source) {
    if (source == null) {
      return null;
    }
    byte[] output = new byte[source.length];
    for (int index = 0; index < source.length; index++) {
      if (source[index] < 0 || source[index] > 255) {
        throw new ProtocolWireException("generated byte vector element is outside 0..255");
      }
      output[index] = (byte) source[index];
    }
    return output;
  }

  private static byte[] parseFingerprint(String hex) {
    if (hex.length() != 64) {
      throw new IllegalArgumentException("protocol fingerprint must be 32 bytes");
    }
    byte[] output = new byte[32];
    for (int index = 0; index < output.length; index++) {
      int high = Character.digit(hex.charAt(index * 2), 16);
      int low = Character.digit(hex.charAt(index * 2 + 1), 16);
      if (high < 0 || low < 0) {
        throw new IllegalArgumentException("protocol fingerprint must be lowercase hex");
      }
      output[index] = (byte) ((high << 4) | low);
    }
    return output;
  }

  private static byte[] sha256(byte[] source) {
    return sha256().digest(source);
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException("SHA-256 is unavailable", failure);
    }
  }

  /** 协议帧格式或身份不满足当前构建时的稳定异常。 */
  public static final class ProtocolWireException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public ProtocolWireException(String message) {
      super(message);
    }

    public ProtocolWireException(String message, Throwable cause) {
      super(message, cause);
    }
  }

  private static final class FragmentAssembler {
    private final String transferId;
    private final long totalBytes;
    private final int chunkCount;
    private final byte[] payloadSha256;
    private final int operation;
    private final int direction;
    private final int schemaVersion;
    private final byte[][] chunks;
    private int received;
    private boolean complete;

    FragmentAssembler(PayloadFragmentV1T first, int expectedOperation) {
      if (first.getTransferId() == null
          || first.getTransferId().isEmpty()
          || first.getTransferId().getBytes(StandardCharsets.UTF_8).length > MAX_TRANSFER_ID_BYTES
          || first.getTotalBytes() <= 0L
          || first.getTotalBytes() > MAX_LOGICAL_FRAME_BYTES
          || first.getChunkCount() <= 0L
          || first.getOperation() != expectedOperation
          || first.getDirection() != FrameDirection.Response
          || first.getSchemaVersion() != SCHEMA_VERSION) {
        throw new ProtocolWireException("response fragment metadata is invalid");
      }
      long expectedChunks =
          (first.getTotalBytes() + MAX_FRAGMENT_CHUNK_BYTES - 1L) / MAX_FRAGMENT_CHUNK_BYTES;
      if (first.getChunkCount() != expectedChunks
          || expectedChunks > MAX_LOGICAL_FRAME_BYTES / MAX_FRAGMENT_CHUNK_BYTES) {
        throw new ProtocolWireException("response fragment chunkCount is not canonical");
      }
      int count = (int) first.getChunkCount();
      byte[] expectedDigest = fromUnsignedInts(first.getPayloadSha256());
      if (expectedDigest == null || expectedDigest.length != 32) {
        throw new ProtocolWireException("response fragment digest length is invalid");
      }
      this.transferId = first.getTransferId();
      this.totalBytes = first.getTotalBytes();
      this.chunkCount = count;
      this.payloadSha256 = expectedDigest;
      this.operation = first.getOperation();
      this.direction = first.getDirection();
      this.schemaVersion = (int) first.getSchemaVersion();
      this.chunks = new byte[count][];
    }

    void accept(PayloadFragmentV1T fragment) {
      if (fragment.getTransferId() == null
          || !transferId.equals(fragment.getTransferId())
          || fragment.getTotalBytes() != totalBytes
          || fragment.getChunkCount() != chunkCount
          || fragment.getOperation() != operation
          || fragment.getDirection() != direction
          || fragment.getSchemaVersion() != schemaVersion
          || !Arrays.equals(payloadSha256, fromUnsignedInts(fragment.getPayloadSha256()))
          || fragment.getChunkIndex() < 0L
          || fragment.getChunkIndex() >= chunkCount
          || fragment.getPayloadOffset() < 0L) {
        throw new ProtocolWireException("response fragment metadata mismatch");
      }
      byte[] chunk = fromUnsignedInts(fragment.getChunk());
      int index = (int) fragment.getChunkIndex();
      long expectedOffset = (long) index * MAX_FRAGMENT_CHUNK_BYTES;
      int expectedLength =
          index + 1 == chunkCount ? (int) (totalBytes - expectedOffset) : MAX_FRAGMENT_CHUNK_BYTES;
      if (chunk == null
          || fragment.getPayloadOffset() != expectedOffset
          || chunk.length != expectedLength) {
        throw new ProtocolWireException("response fragment chunk range is invalid");
      }
      if (chunks[index] != null) {
        throw new ProtocolWireException("response fragment chunk is duplicated");
      }
      chunks[index] = chunk;
      received++;
      complete = received == chunkCount;
    }

    boolean isComplete() {
      return complete;
    }

    byte[] assemble() {
      if (!complete) {
        throw new ProtocolWireException("response fragments are incomplete");
      }
      byte[] output = new byte[(int) totalBytes];
      int cursor = 0;
      for (byte[] chunk : chunks) {
        if (chunk == null) {
          throw new ProtocolWireException("response fragment chunk is missing");
        }
        System.arraycopy(chunk, 0, output, cursor, chunk.length);
        cursor += chunk.length;
      }
      if (cursor != totalBytes || !Arrays.equals(payloadSha256, sha256(output))) {
        throw new ProtocolWireException("response fragment coverage or digest mismatch");
      }
      return output;
    }
  }
}
