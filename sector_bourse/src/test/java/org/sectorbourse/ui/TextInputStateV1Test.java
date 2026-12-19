/*
 * 测试职责：验证自绘输入状态的 Unicode 光标、选区、模式过滤、粘贴和长度上限。
 * 失败不变量：数值模式不得接受字母或第二个小数点，任何编辑都不得越过光标边界。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TextInputStateV1Test {
  @Test
  void unicodeCursorAndSelectionEditByCodePoint() {
    TextInputStateV1 state = new TextInputStateV1("A天B", 16, TextInputStateV1.ModeV1.TEXT);

    assertTrue(state.moveCursor(-2, false));
    assertTrue(state.delete());
    assertEquals("AB", state.text());
    assertEquals(1, state.cursorCodePointIndex());

    assertTrue(state.moveCursorEnd(true));
    assertEquals("B", state.selectedText());
    assertTrue(state.replaceSelection("星"));
    assertEquals("A星", state.text());
    assertEquals(2, state.cursorCodePointIndex());
  }

  @Test
  void integerModeFiltersLettersPunctuationAndPasteNoise() {
    TextInputStateV1 state = new TextInputStateV1(24, TextInputStateV1.ModeV1.POSITIVE_INTEGER);

    assertTrue(state.insertText("1,2a3\n4"));
    assertEquals("1234", state.text());
  }

  @Test
  void decimalModeAllowsOnePointAndUsesSelectionWhenPasting() {
    TextInputStateV1 state =
        new TextInputStateV1("12.34", 24, TextInputStateV1.ModeV1.POSITIVE_DECIMAL);

    assertTrue(state.selectAll());
    assertEquals("12.34", state.selectedText());
    assertTrue(state.replaceSelection("56.7.8"));
    assertEquals("56.78", state.text());
    assertEquals(5, state.cursorCodePointIndex());
  }

  @Test
  void maximumLengthStopsAtCodePointBoundaryWithoutCorruptingText() {
    TextInputStateV1 state =
        new TextInputStateV1("12", 4, TextInputStateV1.ModeV1.POSITIVE_INTEGER);

    assertTrue(state.insertText("3456"));
    assertEquals("1234", state.text());
    assertEquals(4, state.cursorCodePointIndex());
    assertFalse(state.delete());
    assertTrue(state.backspace());
    assertEquals("123", state.text());
  }

  @Test
  void clearKeepsFocusAndBlurPreventsFurtherEditing() {
    TextInputStateV1 state =
        new TextInputStateV1("1000", 24, TextInputStateV1.ModeV1.POSITIVE_INTEGER);

    assertTrue(state.clear());
    assertTrue(state.focused());
    assertEquals("", state.text());
    assertTrue(state.blur());
    assertFalse(state.insertText("9"));
    assertEquals("", state.text());
  }
}
