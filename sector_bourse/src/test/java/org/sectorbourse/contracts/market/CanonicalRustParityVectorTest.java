// 读取跨语言共享固定装置文件，验证规范编码字节与 SHA-256 摘要完全一致。
// 保护跨语言编码不变量：大端无符号整数、有符号长整型与 UTF-8 文本前缀长度在两侧必须逐字节相同。
// 失败诊断方向：先确认固定装置文件路径与属性完整，再逐段比对字节输出定位编码分歧。

package org.sectorbourse.contracts.market;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.CanonicalByteArrayOutputStream;

class CanonicalRustParityVectorTest {
  @Test
  void sharedCanonicalFixtureMatchesJavaBytesAndSha256()
      throws IOException, NoSuchAlgorithmException {
    Properties fixture = loadFixture("rust/fixtures/canonical/simple-v1.properties");
    CanonicalByteArrayOutputStream output = new CanonicalByteArrayOutputStream();
    writeText(output, fixture.getProperty("domain"));
    writeText(output, fixture.getProperty("unsignedTag"));
    writeUnsignedInt(output, Integer.parseInt(fixture.getProperty("unsignedValue")));
    writeText(output, fixture.getProperty("longTag"));
    writeSignedLong(output, Long.parseLong(fixture.getProperty("longValue")));

    byte[] digest = MessageDigest.getInstance("SHA-256").digest(output.toByteArray());
    StringBuilder hex = new StringBuilder(64);
    for (byte value : digest) {
      hex.append(Character.forDigit((value >>> 4) & 0x0f, 16));
      hex.append(Character.forDigit(value & 0x0f, 16));
    }
    assertEquals(fixture.getProperty("expectedSha256"), hex.toString());
  }

  private static Properties loadFixture(String path) throws IOException {
    Properties properties = new Properties();
    try (InputStream input = Files.newInputStream(Paths.get(path))) {
      properties.load(input);
    }
    return properties;
  }

  private static void writeText(CanonicalByteArrayOutputStream output, String value) {
    byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
    writeUnsignedInt(output, utf8.length);
    output.write(utf8);
  }

  private static void writeUnsignedInt(CanonicalByteArrayOutputStream output, int value) {
    output.write((value >>> 24) & 0xff);
    output.write((value >>> 16) & 0xff);
    output.write((value >>> 8) & 0xff);
    output.write(value & 0xff);
  }

  private static void writeSignedLong(CanonicalByteArrayOutputStream output, long value) {
    output.write((int) (value >>> 56) & 0xff);
    output.write((int) (value >>> 48) & 0xff);
    output.write((int) (value >>> 40) & 0xff);
    output.write((int) (value >>> 32) & 0xff);
    output.write((int) (value >>> 24) & 0xff);
    output.write((int) (value >>> 16) & 0xff);
    output.write((int) (value >>> 8) & 0xff);
    output.write((int) value & 0xff);
  }
}
