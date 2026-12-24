/*
 * 测试职责：为共享图表 UI 测试绑定 typed ABI135/136 响应桩，隔离真实 DLL 与宿主。
 * 边界：只使用测试源码中的生成 DTO 构造器，不解析 JSON、不接触生产传输。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import org.sectorbourse.ui.PriceChartTestSupportV1;

final class PriceChartFrameworkTestTransportV1 {
  private PriceChartFrameworkTestTransportV1() {}

  static void install() {
    PriceChartTestSupportV1.installRenderSeriesStub();
  }
}
