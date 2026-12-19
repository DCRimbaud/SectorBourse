/*
 * 职责：验证账户持仓表在标准、紧凑和极窄宽度下的像素列预算。
 * 输入输出：可用宽度产生确定列宽；非法宽度 fail closed。
 * 边界：不验证 TooltipMaker 表格渲染、字体测量或点击。
 * 失败语义：列数错误、列宽溢出或公司列被无理由压缩都会使测试失败。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class AccountPositionTableLayoutV1Test {
  @Test
  void standardAccountWidthGivesCompanyMostOfTheSpace() {
    AccountPositionTableLayoutV1.LayoutV1 layout = AccountPositionTableLayoutV1.compute(900f);

    assertEquals(AccountPositionTableLayoutV1.COLUMN_COUNT, layout.columnCount());
    assertTrue(layout.companyWidth() >= 240f);
    assertEquals(892f, layout.totalWidth(), 0.01f);
  }

  @Test
  void compactWidthKeepsAllColumnsReadable() {
    AccountPositionTableLayoutV1.LayoutV1 layout = AccountPositionTableLayoutV1.compute(600f);

    assertTrue(layout.companyWidth() >= 160f);
    for (int column = 0; column < layout.columnCount(); column++) {
      assertTrue(layout.width(column) > 0f);
    }
    assertEquals(592f, layout.totalWidth(), 0.01f);
  }

  @Test
  void extremelyNarrowWidthScalesInsteadOfOverflowing() {
    AccountPositionTableLayoutV1.LayoutV1 layout = AccountPositionTableLayoutV1.compute(300f);

    assertTrue(layout.totalWidth() <= 292.01f);
    for (int column = 0; column < layout.columnCount(); column++) {
      assertTrue(layout.width(column) > 0f);
    }
  }

  @Test
  void invalidWidthFailsClosed() {
    assertThrows(IllegalArgumentException.class, () -> AccountPositionTableLayoutV1.compute(0f));
    assertThrows(
        IllegalArgumentException.class,
        () -> AccountPositionTableLayoutV1.compute(Float.POSITIVE_INFINITY));
  }
}
