/*
 * 职责：验证参与者上下文替换读写器与 Java DataOutputStream/Base64 字节格式完全一致。
 * 边界：测试可使用受限类，生产代码不得引用 java.io；测试只覆盖当前规范原语。
 * 最近修改：2026-12-09 22:15:00 +08:00。
 */
package org.sectorbourse.contracts.participant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class ParticipantCanonicalBinaryV1Test {
  @Test
  void writerAndReaderMatchLegacyDataStreamBytes() throws Exception {
    String text = "\u0000\u007f\u0080\u4e2d\ud83d\ude00";
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (DataOutputStream legacy = new DataOutputStream(bytes)) {
      legacy.writeInt(0x81234567);
      legacy.writeLong(0x8123456789abcdefL);
      legacy.writeBoolean(true);
      legacy.writeBoolean(false);
      legacy.writeUTF(text);
    }

    ParticipantCanonicalBinaryV1.Writer writer = new ParticipantCanonicalBinaryV1.Writer();
    writer.writeInt(0x81234567);
    writer.writeLong(0x8123456789abcdefL);
    writer.writeBoolean(true);
    writer.writeBoolean(false);
    writer.writeUTF(text);

    String legacyBase64 = Base64.getEncoder().encodeToString(bytes.toByteArray());
    assertEquals(legacyBase64, writer.toBase64());
    ParticipantCanonicalBinaryV1.Reader reader =
        ParticipantCanonicalBinaryV1.Reader.fromBase64(legacyBase64);
    assertEquals(0x81234567, reader.readInt());
    assertEquals(0x8123456789abcdefL, reader.readLong());
    assertTrue(reader.readBoolean());
    assertEquals(false, reader.readBoolean());
    assertEquals(text, reader.readUTF());
    assertEquals(0, reader.remaining());
  }

  @Test
  void invalidBase64PaddingAndTruncationFailClosed() {
    assertThrows(
        IllegalArgumentException.class,
        () -> ParticipantCanonicalBinaryV1.Reader.fromBase64("A==="));
    ParticipantCanonicalBinaryV1.Reader truncated =
        ParticipantCanonicalBinaryV1.Reader.fromBase64(
            Base64.getEncoder().encodeToString(new byte[] {0x00}));
    assertThrows(IllegalArgumentException.class, truncated::readInt);
  }

  @Test
  void emptyBase64IsAnEmptyPayload() {
    ParticipantCanonicalBinaryV1.Reader reader = ParticipantCanonicalBinaryV1.Reader.fromBase64("");
    assertEquals(0, reader.remaining());
  }
}
