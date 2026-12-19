/*
 * 职责：验证 nativebridge 确定性 JSON writer 的容器顺序、字符串转义和失败封闭。
 * 输入输出：受控 Map/List/String/数值输入产生精确紧凑 JSON，不支持的值类型被拒绝。
 * 边界：不验证游戏 JNI、业务 schema 或响应解析，只锁定共享编码基础。
 * 失败语义：非法对象键或未支持类型必须抛 IllegalArgumentException，不能静默降级。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LiveRuntimeJsonWriteV1Test {
  @Test
  void preservesLinkedMapAndListOrder() {
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("generation", "0000000001");
    body.put("sequence", Long.valueOf(7L));
    body.put("enabled", Boolean.TRUE);
    body.put("values", Arrays.asList(Integer.valueOf(1), null, "x"));

    assertEquals(
        "{\"generation\":\"0000000001\",\"sequence\":7,\"enabled\":true,\"values\":[1,null,\"x\"]}",
        LiveRuntimeJsonWriteV1.write(body));
  }

  @Test
  void escapesJsonControlAndUnicodeCharacters() {
    assertEquals(
        "\"quote=\\\" slash=\\\\ tab=\\t line=\\n unit=\\u0001 中文\"",
        LiveRuntimeJsonWriteV1.write("quote=\" slash=\\ tab=\t line=\n unit=\u0001 中文"));
  }

  @Test
  void rejectsUnsupportedValuesAndNonStringKeys() {
    assertThrows(IllegalArgumentException.class, () -> LiveRuntimeJsonWriteV1.write(new Object()));

    Map<Object, Object> invalid = new LinkedHashMap<Object, Object>();
    invalid.put(Integer.valueOf(1), "value");
    assertThrows(IllegalArgumentException.class, () -> LiveRuntimeJsonWriteV1.write(invalid));
  }
}
