/*
 * 职责：把 Java 公司目录按 `sxb-canonical` 的版本化二进制快照编码给 Rust typed ABI。
 * 边界：只写固定宽度 bincode 字段和 SXBS 完整性头，不接受或生成 JSON 业务载荷。
 * 失败语义：UTF-8、字段长度、封装长度或摘要任一失败都立即抛出，不写出部分结果。
 * 线程与生命周期：静态无状态函数，结果由调用方持有。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;

/** Rust `sxb-corporate` 公司目录二进制快照的严格编码器。 */
final class CompanyCatalogBinarySnapshotV1 {
  private static final int FORMAT_VERSION = 1;
  private static final int COMPANY_CATALOG_KIND = 4;
  private static final int HEADER_BYTES = 44;

  private CompanyCatalogBinarySnapshotV1() {}

  static byte[] encode(CompanyCatalogV1 catalog) {
    Objects.requireNonNull(catalog, "catalog");
    List<CompanyCatalogEntryV1> entries = catalog.entries();
    Writer payload = new Writer();
    payload.writeU64(entries.size(), "company catalog entry count");
    for (CompanyCatalogEntryV1 entry : entries) {
      Objects.requireNonNull(entry, "company catalog entry");
      payload.writeString(entry.companyId(), "companyId");
      payload.writeString(entry.profileId(), "profileId");
      payload.writeString(entry.sourceModId(), "sourceModId");
      payload.writeString(entry.factionId(), "factionId");
      payload.writeString(entry.categoryId(), "categoryId");
      payload.writeString(entry.chineseName(), "chineseName");
      payload.writeString(entry.englishName(), "englishName");
      payload.writeString(entry.ticker(), "ticker");
      payload.writeString(entry.catalogSource(), "catalogSource");
      payload.writeString(entry.runtimeState(), "runtimeState");
      if (entry.displayNameOverride().isPresent()) {
        payload.writeByte(1);
        payload.writeString(entry.displayNameOverride().get(), "displayNameOverride");
      } else {
        payload.writeByte(0);
      }
    }
    byte[] body = payload.toByteArray();
    if (body.length > Integer.MAX_VALUE - HEADER_BYTES) {
      throw new IllegalArgumentException("company catalog binary snapshot is too large");
    }
    byte[] digest = sha256(body);
    ByteBuffer output =
        ByteBuffer.allocate(HEADER_BYTES + body.length).order(java.nio.ByteOrder.LITTLE_ENDIAN);
    output.put((byte) 'S');
    output.put((byte) 'X');
    output.put((byte) 'B');
    output.put((byte) 'S');
    output.putShort((short) FORMAT_VERSION);
    output.putShort((short) COMPANY_CATALOG_KIND);
    output.putInt(body.length);
    output.put(digest);
    output.put(body);
    return output.array();
  }

  private static byte[] sha256(byte[] source) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(source);
    } catch (NoSuchAlgorithmException unavailable) {
      throw new IllegalStateException("SHA-256 is unavailable", unavailable);
    }
  }

  private static byte[] utf8(String value, String label) {
    Objects.requireNonNull(value, label);
    try {
      ByteBuffer encoded =
          StandardCharsets.UTF_8
              .newEncoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .encode(CharBuffer.wrap(value));
      byte[] bytes = new byte[encoded.remaining()];
      encoded.get(bytes);
      return bytes;
    } catch (CharacterCodingException failure) {
      throw new IllegalArgumentException(label + " is not valid UTF-8 text", failure);
    }
  }

  private static final class Writer {
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();

    void writeByte(int value) {
      output.write(value & 0xff);
    }

    void writeU32(long value, String label) {
      if (value < 0L || value > 0xffff_ffffL) {
        throw new IllegalArgumentException(label + " exceeds u32");
      }
      for (int shift = 0; shift < 32; shift += 8) {
        output.write((int) (value >>> shift) & 0xff);
      }
    }

    void writeU64(long value, String label) {
      if (value < 0L) {
        throw new IllegalArgumentException(label + " exceeds u64");
      }
      for (int shift = 0; shift < 64; shift += 8) {
        output.write((int) (value >>> shift) & 0xff);
      }
    }

    void writeString(String value, String label) {
      byte[] bytes = utf8(value, label);
      writeU64(bytes.length, label + " length");
      output.write(bytes, 0, bytes.length);
    }

    byte[] toByteArray() {
      return output.toByteArray();
    }
  }
}
