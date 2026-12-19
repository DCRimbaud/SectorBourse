/*
 * 测试职责：验证公司搜索焦点、Unicode 追加、退格、长度上限和清理。
 * 失败不变量：未聚焦输入不得改变查询，控制字符不得进入持久筛选条件。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CompanySearchStateV1Test {
  @Test
  void focusedUnicodeInputBacksOffByCodePoint() {
    CompanySearchStateV1 state = new CompanySearchStateV1();
    assertFalse(state.append('天'));
    assertTrue(state.focus());
    assertTrue(state.append('天'));
    assertTrue(state.append(0x1f680));
    assertTrue(state.backspace());
    assertEquals("天", state.query());
    assertTrue(state.backspace());
    assertTrue(state.query().isEmpty());
  }

  @Test
  void queryLimitAndControlCharactersFailClosed() {
    CompanySearchStateV1 state = new CompanySearchStateV1();
    state.focus();
    for (int index = 0; index < CompanySearchStateV1.MAXIMUM_CODE_POINTS; index++) {
      assertTrue(state.append('A'));
    }
    assertFalse(state.append('B'));
    assertEquals(CompanySearchStateV1.MAXIMUM_CODE_POINTS, state.query().length());
    assertThrows(IllegalArgumentException.class, () -> state.setQuery("bad\nquery"));
  }

  @Test
  void blurFreezesInputUntilFocusReturns() {
    CompanySearchStateV1 state = new CompanySearchStateV1();
    state.focus();
    state.append('A');
    assertTrue(state.blur());
    assertFalse(state.append('B'));
    assertEquals("A", state.query());
    assertTrue(state.clear());
    assertTrue(state.query().isEmpty());
  }
}
