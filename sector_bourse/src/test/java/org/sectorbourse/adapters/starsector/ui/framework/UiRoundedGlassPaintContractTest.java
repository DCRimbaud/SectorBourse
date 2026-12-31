/*
 * 测试职责：验证共享扁平圆角原语提交真实圆角填充/描边，且高光保持静态克制、不恢复棱镜扫光。
 * 边界：只检查绘制命令，不读取游戏、字体或正式存档。
 * 最近修改：2026-12-16。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class UiRoundedGlassPaintContractTest {
  @Test
  void roundedFillSubmitsOneSmoothShapeWithRequestedRadius() {
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiRect bounds = UiRect.hostBounds(0.4f, 0.6f, 47.2f, 23.7f);
    UiRoundedGlassPaintV1.fill(context, bounds, 0xff112233, 1f, 8f);

    assertEquals(1, context.roundedFills().size());
    assertTrue(context.roundedFills().get(0).contains(":r=8.0"));
    assertTrue(context.roundedFills().get(0).contains("ff112233"));
  }

  @Test
  void roundedOutlineSubmitsOneSmoothStrokeWithoutPixelBandFills() {
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiRect bounds = UiRect.hostBounds(0f, 0f, 120f, 80f);
    UiRoundedGlassPaintV1.outline(context, bounds, 0xff445566, 1f, 1f, 16f);

    assertEquals(1, context.roundedStrokes().size());
    assertTrue(context.roundedStrokes().get(0).contains(":r=16.0"));
    assertTrue(context.roundedStrokes().get(0).contains("ff445566"));
    assertTrue(context.roundedFills().isEmpty());
    assertTrue(context.strokes().isEmpty());
  }

  @Test
  void circleKnobUsesSmoothRoundedPrimitivesInsteadOfDiamonds() {
    UiFrameworkTestSupport.RecordingRenderContext fillContext =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiRoundedGlassPaintV1.fillCircle(fillContext, 30f, 30f, 6f, 0xff7cc3ff, 1f);
    assertEquals(1, fillContext.roundedFills().size());
    assertTrue(fillContext.roundedFills().get(0).contains(":r=6.0"));

    UiFrameworkTestSupport.RecordingRenderContext outlineContext =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiRoundedGlassPaintV1.outlineCircle(outlineContext, 30f, 30f, 8f, 0xff7cc3ff, 1f, 1f);
    assertEquals(1, outlineContext.roundedStrokes().size());
    assertTrue(outlineContext.roundedStrokes().get(0).contains(":r=8.0"));
  }

  @Test
  void layeredArmorContainerPaintsThicknessBandsInsteadOfRepeatedOutlineStrokes() {
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiRect bounds = UiRect.hostBounds(0f, 0f, 420f, 260f);

    UiRoundedGlassPaintV1.fillArmorLayered(context, bounds, 0xfff7fafc, 1f, 18f);

    // 外沿、亮倒角、暗槽、内嵌面各是一层实心凸八边形；不再提交任何细描边冒充体积。
    assertEquals(4, context.chamferedFillBounds().size());
    assertTrue(context.chamferedStrokes().isEmpty());
    assertTrue(context.roundedStrokes().isEmpty());
    assertTrue(
        context.chamferedFillBounds().get(0).width()
            > context.chamferedFillBounds().get(3).width() + 10f);
  }

  @Test
  void panelSurfaceBuildsThreeSolidArmorBandsWithoutRepeatedOutlineStroke() {
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiRect bounds = UiRect.hostBounds(12f, 18f, 360f, 148f);

    UiRoundedGlassPaintV1.fillPanel(context, bounds, 0xfff7fafc, 1f, 14f);

    // 卡片由结构外圈、亮倒角、真实面层三块实心八边形组成；任何额外细描边都会退回便签观感。
    assertEquals(3, context.chamferedFillBounds().size());
    assertTrue(context.chamferedStrokes().isEmpty());
    assertTrue(context.roundedStrokes().isEmpty());
    assertTrue(
        context.chamferedFillBounds().get(0).width()
            > context.chamferedFillBounds().get(2).width() + 5f);
    assertTrue(context.chamferedFills().get(2).contains(Integer.toHexString(0xfff7fafc)));
  }

  @Test
  void buttonControlSurfaceBuildsBeveledThicknessWithoutOutlineStroke() {
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiRect bounds = UiRect.hostBounds(4f, 6f, 120f, 32f);

    UiRoundedGlassPaintV1.fillArmorControl(
        context, bounds, 7f, 2.4f, 7f, 2.4f, 0xffdceaf2, 1f, 0xff1f5e70, 0.25f);

    assertEquals(3, context.chamferedFillBounds().size());
    assertTrue(context.chamferedStrokes().isEmpty());
    assertTrue(
        context.chamferedFillBounds().get(0).height()
            > context.chamferedFillBounds().get(2).height() + 3f);
  }

  @Test
  void recessedControlsAndGroovesUseTwoSolidLayersWithoutThinFrame() {
    UiFrameworkTestSupport.RecordingRenderContext inputContext =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiRect inputBounds = UiRect.hostBounds(0f, 0f, 220f, 30f);
    UiRoundedGlassPaintV1.fillRecessedControl(
        inputContext, inputBounds, 0xffedf4fa, 0.94f, 6f, 0xff1f5e70);

    assertEquals(2, inputContext.chamferedFillBounds().size());
    assertTrue(inputContext.chamferedStrokes().isEmpty());

    UiFrameworkTestSupport.RecordingRenderContext grooveContext =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiRoundedGlassPaintV1.groove(grooveContext, UiRect.hostBounds(0f, 0f, 260f, 34f), 6f);
    assertEquals(2, grooveContext.chamferedFillBounds().size());
    assertTrue(grooveContext.chamferedStrokes().isEmpty());
  }

  @Test
  void armorWithRoundedHoleKeepsOuterChamferAndCircularOpeningOnOnePrimitive() {
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiRect bounds = UiRect.hostBounds(0f, 0f, 420f, 260f);
    UiRect hole = UiRect.hostBounds(110f, 60f, 180f, 96f);

    UiRoundedGlassPaintV1.fillArmorWithRoundedHole(context, bounds, 0xfff7fafc, 1f, 16f, hole, 20f);

    assertEquals(1, context.chamferedRoundedHoleFills().size());
    assertTrue(context.chamferedRoundedHoleFills().get(0).contains(":cuts="));
    assertTrue(context.chamferedRoundedHoleFills().get(0).contains(":rh=20.0"));
    assertTrue(context.roundedHoleFills().isEmpty());
  }

  @Test
  void armorWithRectHolesPublishesBothTransparentSafetyBeltsOnce() {
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiRect bounds = UiRect.hostBounds(0f, 0f, 720f, 420f);
    UiRect first = UiRect.hostBounds(70f, 80f, 160f, 110f);
    UiRect second = UiRect.hostBounds(430f, 210f, 190f, 120f);

    UiRoundedGlassPaintV1.fillArmorWithRectHoles(
        context, bounds, 0xfff7fafc, 0.96f, 18f, first, second);

    assertEquals(1, context.chamferedRectHoleFills().size());
    assertTrue(context.chamferedRectHoleFills().get(0).contains(first.toString()));
    assertTrue(context.chamferedRectHoleFills().get(0).contains(second.toString()));
  }

  @Test
  void layeredPanelWithHolesKeepsAllArmorThicknessBands() {
    UiFrameworkTestSupport.RecordingRenderContext rectContext =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiRect bounds = UiRect.hostBounds(0f, 0f, 720f, 420f);
    UiRect first = UiRect.hostBounds(70f, 80f, 160f, 110f);
    UiRect second = UiRect.hostBounds(430f, 210f, 190f, 120f);

    UiRoundedGlassPaintV1.fillPanelWithRectHoles(
        rectContext, bounds, 0xfff7fafc, 1f, 18f, first, second);

    // 主面板扣孔时也必须保留外圈、倒角、面层三段实心结构，不能退回单层底板加一条外框。
    assertEquals(3, rectContext.chamferedRectHoleFills().size());
    assertTrue(rectContext.chamferedStrokes().isEmpty());
  }

  @Test
  void glassAccentsAreRestrainedStaticSheenWithoutFlowOrStrokes() {
    UiRect bounds = UiRect.hostBounds(10f, 20f, 180f, 80f);
    UiFrameworkTestSupport.RecordingRenderContext first =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults(), 0L);
    UiRoundedGlassPaintV1.paintGlassAccents(
        first, bounds, 0xff7cc3ff, 0xffcdacff, 0xffe1b84c, 0.92f, 16f);
    UiRoundedGlassPaintV1.paintGlassSheen(
        first, bounds, 0xff7cc3ff, 0xffcdacff, 0xffe1b84c, 0.92f, 16f);

    assertTrue(!first.roundedFills().isEmpty());
    assertTrue(first.roundedFills().size() <= 6);
    assertTrue(first.lineSegments().isEmpty());
    assertTrue(first.roundedStrokes().isEmpty());
    assertTrue(first.fillBounds().size() == first.roundedFills().size());
    UiFrameworkTestSupport.RecordingRenderContext later =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults(), 6_000_000_000L);
    UiRoundedGlassPaintV1.paintGlassAccents(
        later, bounds, 0xff7cc3ff, 0xffcdacff, 0xffe1b84c, 0.92f, 16f);
    UiRoundedGlassPaintV1.paintGlassSheen(
        later, bounds, 0xff7cc3ff, 0xffcdacff, 0xffe1b84c, 0.92f, 16f);
    assertTrue(first.roundedFills().equals(later.roundedFills()));
    assertTrue(later.lineSegments().isEmpty());
  }
}
