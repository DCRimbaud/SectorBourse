// 协议帧边界回归：锁定按 MessageKind 的负载上限与响应分片元数据的规范约束。
package org.sectorbourse.protocol;

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import sxb.protocol.FrameDirection;
import sxb.protocol.MessageBody;
import sxb.protocol.MessageBodyUnion;
import sxb.protocol.MessageKind;
import sxb.protocol.PayloadFragmentV1T;
import sxb.protocol.ProtocolEnvelopeT;

class ProtocolWireFrameCodecV1Test {
  @Test
  void rejectsNonCanonicalFragmentChunkCountBeforeArrayAllocation() {
    byte[] oversizedCount = responseFragmentFrame(1L, 1_000_000L, 0L, 0, new byte[] {1});
    assertThrows(
        ProtocolWireFrameCodecV1.ProtocolWireException.class,
        () ->
            ProtocolWireFrameCodecV1.decodeResponseFrames(
                Collections.singletonList(oversizedCount), 1L, 63));

    long maximumChunks =
        ProtocolWireFrameCodecV1.MAX_LOGICAL_FRAME_BYTES
            / ProtocolWireFrameCodecV1.MAX_FRAGMENT_CHUNK_BYTES;
    byte[] overUpperBound =
        responseFragmentFrame(
            ProtocolWireFrameCodecV1.MAX_LOGICAL_FRAME_BYTES,
            maximumChunks + 1L,
            0L,
            0,
            new byte[] {1});
    assertThrows(
        ProtocolWireFrameCodecV1.ProtocolWireException.class,
        () ->
            ProtocolWireFrameCodecV1.decodeResponseFrames(
                Collections.singletonList(overUpperBound), 1L, 63));
  }

  @Test
  void rejectsFragmentPayloadOffsetThatDoesNotMatchChunkIndex() {
    byte[] wrongOffset = responseFragmentFrame(1L, 1L, 1L, 0, new byte[] {1});
    assertThrows(
        ProtocolWireFrameCodecV1.ProtocolWireException.class,
        () ->
            ProtocolWireFrameCodecV1.decodeResponseFrames(
                Collections.singletonList(wrongOffset), 1L, 63));
  }

  @Test
  void validatesSmallFramePayloadWithItsKindSpecificBoundary() {
    byte[] oversizedSmallFrame =
        wireFrame(
            MessageKind.SmallFrame,
            new byte[ProtocolWireFrameCodecV1.MAX_SMALL_FRAME_PAYLOAD_BYTES + 1]);
    assertThrows(
        ProtocolWireFrameCodecV1.ProtocolWireException.class,
        () -> ProtocolWireFrameCodecV1.frameKind(oversizedSmallFrame));
  }

  private static byte[] responseFragmentFrame(
      long totalBytes, long chunkCount, long payloadOffset, int chunkIndex, byte[] chunk) {
    PayloadFragmentV1T fragment = new PayloadFragmentV1T();
    fragment.setTransferId("response-test");
    fragment.setTotalBytes(totalBytes);
    fragment.setPayloadOffset(payloadOffset);
    fragment.setChunkIndex(chunkIndex);
    fragment.setChunkCount(chunkCount);
    fragment.setPayloadSha256(new int[32]);
    fragment.setChunk(toUnsignedInts(chunk));
    fragment.setOperation(63);
    fragment.setDirection(FrameDirection.Response);
    fragment.setSchemaVersion(ProtocolWireFrameCodecV1.SCHEMA_VERSION);

    ProtocolEnvelopeT envelope = new ProtocolEnvelopeT();
    MessageBodyUnion body = new MessageBodyUnion();
    body.setType(MessageBody.PayloadFragmentV1);
    body.setValue(fragment);
    envelope.setBody(body);
    return wireFrame(MessageKind.PayloadFragment, envelope.serializeToBinary());
  }

  private static byte[] wireFrame(int kind, byte[] payload) {
    ByteBuffer output =
        ByteBuffer.allocate(ProtocolWireFrameCodecV1.FRAME_HEADER_BYTES + payload.length)
            .order(ByteOrder.LITTLE_ENDIAN);
    output.put(new byte[] {'S', 'X', 'B', 'P'});
    output.putShort((short) ProtocolWireFrameCodecV1.ABI_VERSION);
    output.putShort((short) ProtocolWireFrameCodecV1.SCHEMA_VERSION);
    output.putShort((short) kind);
    output.putShort((short) 0);
    output.putInt(payload.length);
    output.put(payload);
    return output.array();
  }

  private static int[] toUnsignedInts(byte[] source) {
    int[] output = new int[source.length];
    for (int index = 0; index < source.length; index++) {
      output[index] = source[index] & 0xff;
    }
    return output;
  }
}
