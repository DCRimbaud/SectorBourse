/*
 * 测试职责：验证共享扁平圆角原语提交真实圆角填充/描边，且高光保持静态克制、不恢复棱镜扫光。
 * 边界：只检查绘制命令，不读取游戏、字体或正式存档。
 * 最近修改：2026-12-16。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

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

    // 外沿、金属倒角、暗槽、内嵌面各是一层实心凸八边形；不再提交任何细描边冒充体积。
    assertEquals(4, context.chamferedFillBounds().size());
    assertTrue(context.chamferedStrokes().isEmpty());
    assertTrue(context.roundedStrokes().isEmpty());
    assertTrue(
        context.chamferedFillBounds().get(0).width()
            > context.chamferedFillBounds().get(3).width() + 10f);
  }

  @Test
  void layeredArmorKeepsEveryBandContinuousAroundChamferWithoutOverlap() {
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiRect bounds = UiRect.hostBounds(0f, 0f, 420f, 260f);

    UiRoundedGlassPaintV1.fillArmorLayered(context, bounds, 0xfff7fafc, 1f, 18f);

    assertEquals(4, context.chamferedFillBounds().size());
    float outerDiagonal = bottomRightDiagonal(context, 0);
    float highlightDiagonal = bottomRightDiagonal(context, 1);
    float channelDiagonal = bottomRightDiagonal(context, 2);
    float faceDiagonal = bottomRightDiagonal(context, 3);
    assertTrue(
        outerDiagonal > highlightDiagonal + 2.5f,
        "outer rim must remain a real opaque band around the chamfer");
    assertTrue(
        highlightDiagonal > channelDiagonal + 1.2f,
        "light highlight band must continue around the chamfer instead of sharing its edge");
    assertTrue(
        channelDiagonal > faceDiagonal + 2.5f,
        "final face must stay inside the dark channel without reusing its anti-aliased edge");
    assertTrue(
        cutAt(context.chamferedFills().get(1), 1) > 0.5f,
        "small chamfer of the highlight layer must remain a real parallel bevel");
  }

  @Test
  void layeredArmorWithPortholeKeepsFourHostThicknessBandsAndRoundedCutout() {
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiRect bounds = UiRect.hostBounds(0f, 0f, 420f, 320f);
    UiRect opening = UiRect.hostBounds(250f, 110f, 130f, 170f);

    UiRoundedGlassPaintV1.fillArmorLayeredWithPortholeOpening(
        context, bounds, 0xffffffff, 1f, 18f, opening);

    // 一级面板遇到舷窗时仍必须保留外圈、亮带、暗槽、面层四层实心厚度；
    // 只画宿主单色圆环或卡片级 fillPanelWithPortholeOpening 都会让实机外框层级失真。
    assertEquals(4, context.chamferedRoundedHoleFills().size());
    assertEquals(4, context.chamferedFillBounds().size());
    assertEquals(bounds, context.chamferedFillBounds().get(0));
    assertTrue(
        context.chamferedFillBounds().get(0).width() - context.chamferedFillBounds().get(3).width()
            > 10f,
        "page-level armor must preserve the host 5.6px inset instead of card thickness");
    assertTrue(context.chamferedStrokes().isEmpty());
    assertTrue(context.roundedStrokes().isEmpty());
  }

  @Test
  void panelSurfaceBuildsThreeSolidArmorBandsWithoutRepeatedOutlineStroke() {
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiRect bounds = UiRect.hostBounds(12f, 18f, 360f, 148f);

    UiRoundedGlassPaintV1.fillPanel(context, bounds, 0xfff7fafc, 1f, 14f);

    // 卡片由结构外圈、金属倒角、压暗内槽、真实面层四块严格嵌套的实心凸多边形组成；
    // 不再叠加会与边界共线的方向性多边形，避免抗锯齿白弧。没有任何独立细描边。
    assertEquals(4, context.chamferedFillBounds().size());
    assertTrue(context.chamferedStrokes().isEmpty());
    assertTrue(context.roundedStrokes().isEmpty());
    assertTrue(
        context.chamferedFillBounds().get(0).width()
            > context.chamferedFillBounds().get(3).width() + 5f);
    assertTrue(context.chamferedFills().get(3).contains(Integer.toHexString(0xfff7fafc)));
    UiRect bevel = context.chamferedFillBounds().get(1);
    UiRect channel = context.chamferedFillBounds().get(2);
    UiRect face = context.chamferedFillBounds().get(3);
    assertTrue(channel.width() < bevel.width());
    assertTrue(face.width() < channel.width());
    assertTrue(
        !context.chamferedFills().get(1).equals(context.chamferedFills().get(2)),
        "bevel and inner channel must remain distinct solid armor layers");
    assertTrue(
        !context.chamferedFills().get(2).equals(context.chamferedFills().get(3)),
        "inner channel must remain distinct from the face");
    assertTrue(bottomRightDiagonal(context, 0) > bottomRightDiagonal(context, 1) + 0.6f);
    assertTrue(bottomRightDiagonal(context, 1) > bottomRightDiagonal(context, 2) + 0.6f);
    assertTrue(bottomRightDiagonal(context, 2) > bottomRightDiagonal(context, 3) + 0.5f);
    assertTrue(
        cutAt(context.chamferedFills().get(3), 1) >= 0.5f,
        "small chamfer must stay a visible diagonal in the top face instead of collapsing to a square corner");
  }

  @Test
  void compactPanelKeepsThreeLayerArmorButScalesBandsToProtectTextHeight() {
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiRect bounds = UiRect.hostBounds(12f, 18f, 96f, 22f);

    UiRoundedGlassPaintV1.fillPanel(context, bounds, 0xfff7fafc, 1f, 6f);

    // 22px 小标签仍必须有外圈、倒角和面层三段；共享几何按高度缩到 0.72 左右，
    // 让环带保持可见而不是把可用文字高度压成一条细缝。
    assertEquals(4, context.chamferedFillBounds().size());
    assertTrue(
        context.chamferedFillBounds().get(0).height()
                - context.chamferedFillBounds().get(3).height()
            > 4f);
    assertTrue(
        context.chamferedFillBounds().get(0).width() - context.chamferedFillBounds().get(3).width()
            > 4f);
    assertTrue(context.chamferedStrokes().isEmpty());
  }

  @Test
  void sixteenPixelChartTagStillUsesThreeLayerArmor() {
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiRect bounds = UiRect.hostBounds(30f, 12f, 58f, 16f);

    UiRoundedGlassPaintV1.fillPanel(context, bounds, 0xfff7fafc, 1f, 4f, 0xff89a2b8, 0.46f);

    // 价格轴和图表浮签常为 16px 高，不能再因低于旧阈值而退回单层白块；
    // 0.5 倍环带仍能保留外圈、倒角和面层，且总厚度不足 3.5px。
    assertEquals(4, context.chamferedFillBounds().size());
    assertTrue(
        context.chamferedFillBounds().get(0).height()
                - context.chamferedFillBounds().get(3).height()
            >= 3.2f);
    assertTrue(context.chamferedStrokes().isEmpty());
  }

  @Test
  void buttonControlSurfaceBuildsBeveledThicknessWithoutOutlineStroke() {
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiRect bounds = UiRect.hostBounds(4f, 6f, 120f, 32f);

    UiRoundedGlassPaintV1.fillArmorControl(
        context, bounds, 7f, 2.4f, 7f, 2.4f, 0xffdceaf2, 1f, 0xff1f5e70, 0.25f);

    assertEquals(4, context.chamferedFillBounds().size());
    assertTrue(context.chamferedStrokes().isEmpty());
    assertTrue(
        context.chamferedFillBounds().get(0).height()
            > context.chamferedFillBounds().get(3).height() + 6f,
        "32px buttons need a real multi-pixel bevel, not a one-pixel chamfer hairline");
    assertTrue(bottomRightDiagonal(context, 0) > bottomRightDiagonal(context, 1) + 0.8f);
    assertTrue(bottomRightDiagonal(context, 1) > bottomRightDiagonal(context, 2) + 0.8f);
    assertTrue(bottomRightDiagonal(context, 2) > bottomRightDiagonal(context, 3) + 0.5f);
  }

  @Test
  void selectedDarkButtonBevelStaysInCyanMaterialFamilyInsteadOfTurningWhite() {
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiRect bounds = UiRect.hostBounds(4f, 6f, 120f, 32f);
    int selectedFace = 0xff1f5e70;

    UiRoundedGlassPaintV1.fillArmorControl(
        context, bounds, 7f, 2.4f, 7f, 2.4f, selectedFace, 1f, 0xff1f5e70, 0.20f);

    // 若把选中深青面的高光向 72% 白色混合，实机就会形成一圈近白亮边。当前配色要求
    // 外圈/暗槽比面更暗、金属倒角只比面略亮，并保持明显低于白色的亮度。
    int rim = fillColor(context, 0);
    int litBevel = fillColor(context, 1);
    int channel = fillColor(context, 2);
    double faceLuminance = TradingWorkstationPaletteV1.relativeLuminance(selectedFace);
    double bevelLuminance = TradingWorkstationPaletteV1.relativeLuminance(litBevel);
    assertTrue(
        TradingWorkstationPaletteV1.relativeLuminance(rim) < faceLuminance,
        "selected button rim must darken the deep teal face");
    assertTrue(
        bevelLuminance > faceLuminance,
        "selected button highlight must still read as a lit bevel over the face");
    assertTrue(
        bevelLuminance < 0.34d,
        "deep-face button bevel must stay in the dark cyan family instead of approaching white");
    assertTrue(
        TradingWorkstationPaletteV1.relativeLuminance(channel) < faceLuminance,
        "inner channel must remain darker than the selected face");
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
    assertTrue(bottomRightDiagonal(inputContext, 1) < bottomRightDiagonal(inputContext, 0) - 0.5f);

    UiFrameworkTestSupport.RecordingRenderContext grooveContext =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiRoundedGlassPaintV1.groove(grooveContext, UiRect.hostBounds(0f, 0f, 260f, 34f), 6f);
    assertEquals(2, grooveContext.chamferedFillBounds().size());
    assertTrue(grooveContext.chamferedStrokes().isEmpty());
    assertTrue(
        bottomRightDiagonal(grooveContext, 1) < bottomRightDiagonal(grooveContext, 0) - 0.5f);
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
  void hoverAccentDrawsThickHollowArmorRimWithoutCoveringInterior() {
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiRect bounds = UiRect.hostBounds(40f, 8f, 150f, 34f);

    UiRoundedGlassPaintV1.highlightArmorRim(context, bounds, 8f, 0xff58c6e7, 0.78f);

    // 悬停强调在子节点之后绘制，只能用带透明内孔的厚环，不能铺整块半透明色或退回 1px 描边。
    assertEquals(1, context.chamferedRoundedHoleFills().size());
    assertTrue(context.chamferedRoundedHoleFills().get(0).contains(":rh="));
    assertEquals(1, context.chamferedFills().size());
    assertTrue(context.chamferedFills().get(0).contains(">hole="));
    assertTrue(context.chamferedStrokes().isEmpty());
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

    // 主面板扣孔时也必须保留外圈、倒角、暗槽和面层四段实心结构；所有层都避让透明孔。
    assertEquals(4, rectContext.chamferedRectHoleFills().size());
    assertTrue(rectContext.chamferedStrokes().isEmpty());
  }

  private static float cutAt(String fillDescription, int index) {
    int start = fillDescription.indexOf("cuts=");
    if (start < 0) {
      throw new AssertionError("chamfer description is missing cuts: " + fillDescription);
    }
    int valueStart = start + "cuts=".length();
    int valueEnd = fillDescription.indexOf(':', valueStart);
    String[] cuts = fillDescription.substring(valueStart, valueEnd).split("/");
    return Float.parseFloat(cuts[index]);
  }

  private static int fillColor(UiFrameworkTestSupport.RecordingRenderContext context, int index) {
    String description = context.chamferedFills().get(index);
    int opacitySeparator = description.lastIndexOf(':');
    int colorSeparator = description.lastIndexOf(':', opacitySeparator - 1);
    return (int) Long.parseLong(description.substring(colorSeparator + 1, opacitySeparator), 16);
  }

  private static float bottomRightDiagonal(
      UiFrameworkTestSupport.RecordingRenderContext context, int fillIndex) {
    UiRect bounds = context.chamferedFillBounds().get(fillIndex);
    return bounds.right() + bounds.bottom() - cutAt(context.chamferedFills().get(fillIndex), 2);
  }
}
