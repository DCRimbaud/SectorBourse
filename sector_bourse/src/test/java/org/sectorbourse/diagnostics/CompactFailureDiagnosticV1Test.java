/*
 * 测试职责：保护异常类型链在输出点的直接预编码和稳定去重。
 * 失败不变量：错误路径不得读取消息、复制完整堆栈或生成超过上限的日志。
 */
package org.sectorbourse.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CompactFailureDiagnosticV1Test {
  @Test
  void formatsOnlyStableCodesWithoutReadingTheExceptionMessage() {
    IllegalStateException failure =
        new IllegalStateException(
            new SecurityException("message must not be copied into the error log"));

    String first = CompactFailureDiagnosticV1.format("sxb save runtime", "before save", failure);
    String second = CompactFailureDiagnosticV1.format("sxb save runtime", "before save", failure);

    assertEquals(first, second);
    assertEquals("SXB1|E=SXB-SAVE-RUNTIME|C=BEFORE-SAVE|X=ISE>SE|D=1", first);
    assertFalse(first.contains("message"));
    assertFalse(first.contains("\n"));
    assertFalse(first.contains("\t"));
    assertTrue(first.length() <= CompactFailureDiagnosticV1.MAX_FORMAT_CHARS);
  }

  @Test
  void veryLongArgumentsAreReducedToBoundedCodesWithoutCopyingThem() {
    String context = new String(new char[20_000]).replace('\0', 'x');
    String message = new String(new char[20_000]).replace('\0', 'x');
    String formatted =
        CompactFailureDiagnosticV1.format("SXB-LONG", context, new RuntimeException(message));

    assertFalse(formatted.contains(message));
    assertTrue(formatted.length() <= CompactFailureDiagnosticV1.MAX_FORMAT_CHARS);
    assertEquals(
        CompactFailureDiagnosticV1.fingerprint("SXB-LONG", context, null),
        CompactFailureDiagnosticV1.fingerprint("SXB-LONG", context, null));
  }
}
