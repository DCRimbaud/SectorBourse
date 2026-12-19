/*
 * 测试职责：验证只读诊断命令只接受文档中的确定语法。
 * 失败不变量：缺参、额外参数、大小写混合和未知命令都不得被模糊接受。
 */
package org.sectorbourse.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DiagnosticCommandV1Test {
  @Test
  void parsesSupportedCommands() {
    assertEquals(DiagnosticCommandV1.CHECK, DiagnosticCommandV1.parse("sxb check"));
    assertEquals(DiagnosticCommandV1.DUMP, DiagnosticCommandV1.parse(" SXB DUMP "));
    assertEquals(
        DiagnosticCommandV1.RECOVER_INSPECT, DiagnosticCommandV1.parse("sxb recover inspect"));
    assertEquals(
        DiagnosticCommandV1.RECOVER_EXPORT, DiagnosticCommandV1.parse("sxb recover export"));
    assertEquals(DiagnosticCommandV1.HELP, DiagnosticCommandV1.parse("sxb help"));
  }

  @Test
  void rejectsUnknownMissingAndExtraArguments() {
    assertThrows(IllegalArgumentException.class, () -> DiagnosticCommandV1.parse("sxb"));
    assertThrows(IllegalArgumentException.class, () -> DiagnosticCommandV1.parse("check"));
    assertThrows(
        IllegalArgumentException.class, () -> DiagnosticCommandV1.parse("sxb check extra"));
    assertThrows(IllegalArgumentException.class, () -> DiagnosticCommandV1.parse("sxb recover"));
    assertThrows(IllegalArgumentException.class, () -> DiagnosticCommandV1.parse("sxb repair"));
  }

  @Test
  void helpAndWriteClassificationAreStable() {
    assertEquals("", DiagnosticCommandV1.HELP.fileName());
    assertTrue(DiagnosticCommandV1.DUMP.writesReport());
    assertTrue(DiagnosticCommandV1.RECOVER_EXPORT.writesReport());
    assertEquals(false, DiagnosticCommandV1.CHECK.writesReport());
    assertTrue(DiagnosticCommandV1.usage().contains("sxb recover inspect"));
  }
}
