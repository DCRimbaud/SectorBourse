/*
 * 职责：保护 UI Kit 的受控坐标、帧失效、主题 token、ViewModel/Action 和绝对浮层边界。
 * 关键不变量：普通组件不能公开写自由坐标；结构变化才升级 TREE；主题和绑定值不可变。
 * 失败诊断：优先检查 API 可见性、失效类别传播、帧边界合并和提交上下文校验。
 * 最近修改：2026-12-12。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.sectorbourse.ui.TerminalThemeModeV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;
import org.sectorbourse.uireadmodel.PriceDirectionColorConvention;

class UiFrameworkContractTest {
  @BeforeEach
  void resetDirectionColorTheme() {
    UiTheme.resetActiveDirectionConvention();
  }

  @Test
  void measureAndGeometryRejectNegativeOrNonFiniteValues() {
    assertThrows(IllegalArgumentException.class, () -> MeasureSpec.exactly(-1));
    assertThrows(IllegalArgumentException.class, () -> MeasureSpec.atMost(-1));
    assertThrows(IllegalArgumentException.class, () -> UiRect.viewport(-1f, 10f));
    assertThrows(IllegalArgumentException.class, () -> UiRect.of(0f, 0f, Float.NaN, 10f));
  }

  @Test
  void normalComponentsCannotAssignPublicFreeCoordinates() throws Exception {
    assertThrows(
        NoSuchMethodException.class, () -> UiNode.class.getDeclaredMethod("layout", UiRect.class));
    Method assignBounds = UiNode.class.getDeclaredMethod("assignBounds", UiRect.class);
    assertFalse(Modifier.isPublic(assignBounds.getModifiers()));

    Method rectFactory =
        UiRect.class.getDeclaredMethod("of", float.class, float.class, float.class, float.class);
    assertFalse(Modifier.isPublic(rectFactory.getModifiers()));

    Method rootLayout = UiRoot.class.getDeclaredMethod("layout", UiRect.class);
    assertTrue(Modifier.isPublic(rootLayout.getModifiers()));
  }

  @Test
  void absoluteOverlayEntryClipsWhitelistedRequestsToRootViewport() {
    Space rootContent = new Space(100, 100);
    Space overlay = new Space(80, 80);
    UiRoot root = new UiRoot(rootContent);
    root.layout(UiRect.viewport(100f, 100f));
    root.placeOverlay(overlay, UiRect.of(60f, 60f, 80f, 80f));

    assertEquals(UiRect.of(60f, 60f, 40f, 40f), overlay.bounds());
  }

  @Test
  void styleChangesUseLocalLayoutOrPaintRatherThanTreeRebuild() {
    Space space = new Space(20, 20);
    UiRoot root = new UiRoot(space);
    root.layout(MeasureSpec.exactly(100), MeasureSpec.exactly(100));

    space.setStyle(UiStyle.of().width(40).height(20));
    UiInvalidation.Frame layoutFrame = root.flushInvalidation();
    assertTrue(layoutFrame.layout());
    assertTrue(layoutFrame.measure());
    assertTrue(layoutFrame.paint());
    assertFalse(layoutFrame.tree());
    assertFalse(layoutFrame.dirtyRegions().isEmpty());

    space.setStyle(UiStyle.of().width(40).height(20).themeKey("alternate"));
    UiInvalidation.Frame paintFrame = root.flushInvalidation();
    assertFalse(paintFrame.layout());
    assertFalse(paintFrame.measure());
    assertTrue(paintFrame.paint());
    assertFalse(paintFrame.tree());
  }

  @Test
  void overlappingDirtyRegionsMergeAtFrameBoundaryAndClipToViewport() {
    Space space = new Space(100, 100);
    UiRoot root = new UiRoot(space);
    root.layout(UiRect.viewport(100f, 100f));

    space.invalidate(UiRect.of(0f, 0f, 20f, 20f));
    space.invalidate(UiRect.of(10f, 10f, 20f, 20f));
    space.invalidate(UiRect.of(150f, 150f, 10f, 10f));
    UiInvalidation.Frame frame = root.flushInvalidation();

    assertEquals(1, frame.dirtyRegions().size());
    assertEquals(UiRect.of(0f, 0f, 30f, 30f), frame.dirtyRegions().get(0));
    assertTrue(root.flushInvalidation().dirtyRegions().isEmpty());
  }

  @Test
  void structuralChangesEscalateToTreeInvalidation() {
    Space child = new Space(10, 10);
    Row row = new Row(child);
    UiRoot root = new UiRoot(row);
    root.layout(UiRect.viewport(100f, 50f));

    row.addChild(new Space(10, 10));
    UiInvalidation.Frame frame = root.flushInvalidation();
    assertTrue(frame.tree());
    assertTrue(frame.layout());
    assertTrue(frame.measure());
    assertTrue(frame.paint());
  }

  @Test
  void defaultThemeMatchesBourseGraphiteAndExposesCompleteTokens() {
    UiTheme theme = UiTheme.defaults();

    assertSame(theme, UiTheme.defaults());
    assertEquals(UiTheme.BOURSE_GRAPHITE, theme.id());
    assertEquals(TradingWorkstationPaletteV1.BACKGROUND, theme.colors().background());
    assertEquals(TradingWorkstationPaletteV1.PANEL, theme.colors().surface());
    assertEquals(TradingWorkstationPaletteV1.PANEL_ALTERNATE, theme.colors().surfaceAlternate());
    assertEquals(TradingWorkstationPaletteV1.NAV, theme.colors().rail());
    assertEquals(TradingWorkstationPaletteV1.EDGE, theme.colors().border());
    assertEquals(TradingWorkstationPaletteV1.TEXT, theme.colors().text());
    assertEquals(TradingWorkstationPaletteV1.MUTED_TEXT, theme.colors().mutedText());
    assertEquals(TradingWorkstationPaletteV1.ACCENT, theme.colors().focus());
    assertEquals(TradingWorkstationPaletteV1.INFO, theme.colors().info());
    assertEquals(TradingWorkstationPaletteV1.POSITIVE, theme.colors().positive());
    assertEquals(TradingWorkstationPaletteV1.NEGATIVE, theme.colors().negative());
    assertEquals(TradingWorkstationPaletteV1.WARNING, theme.colors().warning());
    assertEquals(TradingWorkstationPaletteV1.NEGATIVE, theme.colors().critical());
    assertEquals(TradingWorkstationPaletteV1.POSITIVE, theme.colors().success());
    assertEquals(TradingWorkstationPaletteV1.CHART_WARM, theme.colors().warm());
    assertEquals(TradingWorkstationPaletteV1.CHART_MA5, theme.colors().ma5());
    assertEquals(TradingWorkstationPaletteV1.CHART_MA10, theme.colors().ma10());
    assertEquals(TradingWorkstationPaletteV1.CHART_MA20, theme.colors().ma20());
    assertEquals(TradingWorkstationPaletteV1.DECOR_ACCENT_SOFT, theme.colors().decorAccentSoft());
    assertEquals(TradingWorkstationPaletteV1.DECOR_ACCENT, theme.colors().decorAccent());
    assertEquals(
        TradingWorkstationPaletteV1.DECOR_ACCENT_STRONG, theme.colors().decorAccentStrong());
    assertEquals(TradingWorkstationPaletteV1.DECOR_ON_ACCENT, theme.colors().decorOnAccent());
    assertEquals(22, theme.typography().titleSize());
    assertEquals(16, theme.typography().numericSize());
    assertEquals(48, theme.metrics().commandBarHeight());
    assertEquals(18, theme.borders().panelRadius());
    assertEquals(12, theme.borders().controlRadius());
    assertEquals(22, theme.borders().modalRadius());
    assertEquals(4, theme.numberFormats().moneyDecimals());
    assertEquals(2, theme.numberFormats().percentDecimals());
    assertSame(theme, UiTheme.load(() -> theme));
    assertThrows(NullPointerException.class, () -> UiTheme.load(() -> null));
  }

  @Test
  void decorTokensHaveIndependentLightAndDarkRampsAndReadableInk() {
    try {
      UiTheme.activateThemeMode(TerminalThemeModeV1.DARK);
      UiTheme.Colors dark = UiTheme.defaults().colors();
      assertEquals(TradingWorkstationPaletteV1.DECOR_ACCENT_SOFT, dark.decorAccentSoft());
      assertEquals(TradingWorkstationPaletteV1.DECOR_ACCENT, dark.decorAccent());
      assertEquals(TradingWorkstationPaletteV1.DECOR_ACCENT_STRONG, dark.decorAccentStrong());
      assertTrue(contrast(dark.decorOnAccent(), dark.decorAccentStrong()) >= 4.5d);
      assertNotEquals(dark.decorAccent(), dark.positive());
      assertNotEquals(dark.decorAccent(), dark.negative());
      assertNotEquals(dark.decorAccent(), dark.warning());

      UiTheme.activateThemeMode(TerminalThemeModeV1.LIGHT);
      UiTheme.Colors light = UiTheme.defaults().colors();
      assertEquals(TradingWorkstationPaletteV1.DECOR_ACCENT_SOFT, light.decorAccentSoft());
      assertEquals(TradingWorkstationPaletteV1.DECOR_ACCENT, light.decorAccent());
      assertEquals(TradingWorkstationPaletteV1.DECOR_ACCENT_STRONG, light.decorAccentStrong());
      assertTrue(contrast(light.decorOnAccent(), light.decorAccentStrong()) >= 4.5d);
      assertNotEquals(dark.decorAccentSoft(), light.decorAccentSoft());
      assertNotEquals(dark.decorAccent(), light.decorAccent());
      assertNotEquals(dark.decorAccentStrong(), light.decorAccentStrong());
    } finally {
      UiTheme.resetActiveDirectionConvention();
    }
  }

  @Test
  void directionalSurfaceAndInkFollowTheConfiguredThemeTokens() {
    UiTheme.Colors base = UiTheme.defaults().colors();
    UiTheme.Colors custom =
        new UiTheme.Colors(
            base.background(),
            base.surface(),
            base.surfaceAlternate(),
            base.rail(),
            base.border(),
            base.text(),
            base.mutedText(),
            base.focus(),
            base.info(),
            0xff2050d0,
            0xffd08020,
            base.warning(),
            base.critical(),
            base.success(),
            base.warm(),
            base.ma5(),
            base.ma10(),
            base.ma20());

    int positive = custom.directionalFill(UiSemanticToneV1.POSITIVE, 0.5f, false);
    int negative = custom.directionalFill(UiSemanticToneV1.NEGATIVE, 0.5f, false);

    assertTrue(blue(positive) > red(positive), "positive surface must retain configured blue hue");
    assertTrue(red(negative) > blue(negative), "negative surface must retain configured warm hue");
    assertNotEquals(
        base.directionalFill(UiSemanticToneV1.POSITIVE, 0.5f, false),
        positive,
        "surface must derive from configured colors rather than fixed red/green constants");
    assertTrue(contrast(positive, custom.directionalInk(positive)) >= 4.5d);
    assertTrue(contrast(negative, custom.directionalInk(negative)) >= 4.5d);
    assertThrows(
        IllegalArgumentException.class,
        () -> custom.directionalFill(UiSemanticToneV1.WARNING, 0.5f, false));
  }

  @Test
  void directionalDataFillRestrainsOnlyDarkProgressSurfaces() {
    try {
      UiTheme.activateThemeMode(TerminalThemeModeV1.DARK);
      UiTheme.Colors dark = UiTheme.defaults().colors();
      for (UiSemanticToneV1 tone :
          new UiSemanticToneV1[] {UiSemanticToneV1.POSITIVE, UiSemanticToneV1.NEGATIVE}) {
        int text = tone.argb(dark);
        int dataFill = dark.directionalDataFill(tone);
        double textContrast = contrast(text, dark.surface());
        double oldBarContrast = contrast(text, dark.rail());
        double barContrast = contrast(dataFill, dark.rail());
        assertTrue(textContrast >= 4.5d, "semantic text must remain readable");
        assertTrue(barContrast >= 4.0d, "progress fill must remain visible against its track");
        assertTrue(
            barContrast < oldBarContrast,
            "dark progress fill must stop reusing the much brighter text token");
      }
      assertThrows(
          IllegalArgumentException.class, () -> dark.directionalDataFill(UiSemanticToneV1.INFO));

      UiTheme.activateThemeMode(TerminalThemeModeV1.LIGHT);
      UiTheme.Colors light = UiTheme.defaults().colors();
      assertEquals(light.positive(), light.directionalDataFill(UiSemanticToneV1.POSITIVE));
      assertEquals(light.negative(), light.directionalDataFill(UiSemanticToneV1.NEGATIVE));
    } finally {
      UiTheme.resetActiveDirectionConvention();
    }
  }

  @Test
  void everyDirectionalSurfaceTierRemainsReadableInBothConventions() {
    UiTheme[] themes =
        new UiTheme[] {
          UiTheme.forDirectionConvention(PriceDirectionColorConvention.INTERNATIONAL, "en-US"),
          UiTheme.forDirectionConvention(PriceDirectionColorConvention.CHINESE, "zh-Hans")
        };
    float[] intensities = new float[] {0f, 0.33f, 0.66f, 1f};
    UiSemanticToneV1[] tones =
        new UiSemanticToneV1[] {UiSemanticToneV1.POSITIVE, UiSemanticToneV1.NEGATIVE};
    for (UiTheme theme : themes) {
      UiTheme.Colors colors = theme.colors();
      for (UiSemanticToneV1 tone : tones) {
        for (float intensity : intensities) {
          for (boolean pressed : new boolean[] {false, true}) {
            int fill = colors.directionalFill(tone, intensity, pressed);
            assertTrue(
                contrast(fill, colors.directionalInk(fill)) >= 4.5d,
                "direction surface must keep readable ink: "
                    + tone
                    + "/"
                    + intensity
                    + "/"
                    + pressed);
          }
        }
      }
    }
  }

  @Test
  void heatmapUsesVividSurfacesWhileCalendarKeepsSoftReferenceTint() {
    UiTheme.Colors colors = UiTheme.defaults().colors();
    for (UiSemanticToneV1 tone :
        new UiSemanticToneV1[] {UiSemanticToneV1.POSITIVE, UiSemanticToneV1.NEGATIVE}) {
      int heatmap = colors.directionalFill(tone, 0.5f, false);
      int calendar = colors.directionalSoftFill(tone);
      int red = (heatmap >>> 16) & 0xff;
      int green = (heatmap >>> 8) & 0xff;
      int blue = heatmap & 0xff;
      int chroma = Math.max(red, Math.max(green, blue)) - Math.min(red, Math.min(green, blue));
      assertTrue(
          chroma >= 70, "heatmap fill must retain clear directional chroma without neon glare");
      assertTrue(
          luminance(heatmap) < 0.24d,
          "heatmap fill must stay deep rather than neon-bright on the dark terminal");
      assertEquals(
          colors.directionalFill(tone, 0f, false),
          colors.directionalFill(tone, 0.32f, false),
          "soft directional bucket must be precomputed and stable");
      assertEquals(
          colors.directionalFill(tone, 0.33f, false),
          colors.directionalFill(tone, 0.65f, false),
          "medium directional bucket must be precomputed and stable");
      assertEquals(
          colors.directionalFill(tone, 0.66f, false),
          colors.directionalFill(tone, 1f, false),
          "strong directional bucket must be precomputed and stable");
      assertNotEquals(
          heatmap,
          colors.directionalFill(tone, 0.5f, true),
          "pressed directional fill must keep a distinct darker bucket");
      assertNotEquals(heatmap, calendar);
      assertTrue(contrast(calendar, colors.directionalText(tone, calendar)) >= 4.5d);
    }
  }

  @Test
  void darkThemeDirectionalSoftFillStaysDarkAndTextContrastIsComputed() {
    try {
      UiTheme.activateThemeMode(org.sectorbourse.ui.TerminalThemeModeV1.DARK);
      UiTheme.Colors colors = UiTheme.defaults().colors();
      for (UiSemanticToneV1 tone :
          new UiSemanticToneV1[] {UiSemanticToneV1.POSITIVE, UiSemanticToneV1.NEGATIVE}) {
        int calendar = colors.directionalSoftFill(tone);
        int text = colors.directionalText(tone, calendar);
        assertTrue(luminance(calendar) < 0.45d, "dark theme soft fill must not mix toward white");
        assertTrue(contrast(calendar, text) >= 4.5d);
      }
    } finally {
      UiTheme.resetActiveDirectionConvention();
    }
  }

  @Test
  void directionColorConventionSwapsOnlyDirectionTokens() {
    try {
      UiTheme.activateDirectionConvention(PriceDirectionColorConvention.CHINESE, "zh-CN");
      assertEquals(TradingWorkstationPaletteV1.NEGATIVE, UiTheme.defaults().colors().positive());
      assertEquals(TradingWorkstationPaletteV1.POSITIVE, UiTheme.defaults().colors().negative());
      assertEquals(TradingWorkstationPaletteV1.NEGATIVE, UiTheme.defaults().colors().critical());
      assertEquals(TradingWorkstationPaletteV1.POSITIVE, UiTheme.defaults().colors().success());
      PriceChartContentV1.PaletteV1 palette = PriceChartContentV1.PaletteV1.defaults();
      assertEquals(TradingWorkstationPaletteV1.NEGATIVE, palette.up());
      assertEquals(TradingWorkstationPaletteV1.POSITIVE, palette.down());
      assertEquals(
          TradingWorkstationPaletteV1.NEGATIVE, ContextHeaderContentV1.ToneV1.POSITIVE.argb());
      assertEquals(
          TradingWorkstationPaletteV1.POSITIVE, ContextHeaderContentV1.ToneV1.NEGATIVE.argb());
      assertEquals(
          TradingWorkstationPaletteV1.NEGATIVE, TradingFormContentV1.ToneV1.POSITIVE.argb());
      assertEquals(
          TradingWorkstationPaletteV1.POSITIVE, TradingFormContentV1.ToneV1.NEGATIVE.argb());
      assertEquals(
          TradingWorkstationPaletteV1.POSITIVE, ContextHeaderContentV1.ToneV1.SUCCESS.argb());
      assertEquals(
          TradingWorkstationPaletteV1.NEGATIVE, ContextHeaderContentV1.ToneV1.CRITICAL.argb());
      assertEquals(
          TradingWorkstationPaletteV1.POSITIVE, ReadOnlyDataContentV1.ToneV1.SUCCESS.argb());
      assertEquals(
          TradingWorkstationPaletteV1.NEGATIVE, ReadOnlyDataContentV1.ToneV1.CRITICAL.argb());
      assertEquals(
          TradingWorkstationPaletteV1.POSITIVE, TradingFormContentV1.ToneV1.SUCCESS.argb());
      assertEquals(
          TradingWorkstationPaletteV1.NEGATIVE, TradingFormContentV1.ToneV1.CRITICAL.argb());
      assertEquals(
          TradingWorkstationPaletteV1.POSITIVE, CompanyRailContentV1.ToneV1.SUCCESS.argb());
      assertEquals(
          TradingWorkstationPaletteV1.NEGATIVE, CompanyRailContentV1.ToneV1.CRITICAL.argb());
      // 公司页新增的成功/危急语义与涨跌方向解耦：中文涨红跌绿时，“正常上市/可交易”
      // 仍必须保持成功绿，不能因为 positive 被交换成红色而一起变红。
      assertEquals(
          TradingWorkstationPaletteV1.POSITIVE, CompanyResearchContentV1.ToneV1.SUCCESS.argb());
      assertEquals(
          TradingWorkstationPaletteV1.NEGATIVE, CompanyResearchContentV1.ToneV1.CRITICAL.argb());

      UiTheme.activateDirectionConvention(PriceDirectionColorConvention.AUTO, "en-US");
      assertEquals(TradingWorkstationPaletteV1.POSITIVE, UiTheme.defaults().colors().positive());
      assertEquals(TradingWorkstationPaletteV1.NEGATIVE, UiTheme.defaults().colors().negative());

      UiTheme.activateDirectionConvention(PriceDirectionColorConvention.AUTO, "zh-Hans");
      assertEquals(TradingWorkstationPaletteV1.NEGATIVE, UiTheme.defaults().colors().positive());
      assertEquals(TradingWorkstationPaletteV1.POSITIVE, UiTheme.defaults().colors().negative());
    } finally {
      UiTheme.resetActiveDirectionConvention();
    }
  }

  @Test
  void paintSurfaceDispatchesFillAndStrokeAsComponentCommands() {
    Surface surface =
        new Surface(80, 40, UiPaint.panel(0xaa101820, 0xffd6a548, 1.5f).opacity(0.8f));
    UiRoot root = new UiRoot(surface);
    root.layout(MeasureSpec.exactly(80), MeasureSpec.exactly(40));
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());

    root.paint(context);

    assertEquals(1, context.fills().size());
    assertEquals(1, context.strokes().size());
    assertTrue(context.fills().get(0).contains("aa101820"));
    assertTrue(context.strokes().get(0).contains("ffd6a548"));
  }

  @Test
  void textureDispatchSupportsFitAndNinePatchWithoutOwningResources() {
    UiTexture fit = UiTexture.fit("graphics/icons/test.png").tint(0xff88ccaa).opacity(0.75f);
    UiTexture patch =
        UiTexture.stretch("graphics/ui/frame.png").ninePatch(new UiInsets(4f, 5f, 6f, 7f));
    Surface first = new Surface(20, 20, UiPaint.none());
    Surface second = new Surface(40, 30, UiPaint.none());
    Row row = new Row(first, second);
    UiRoot root = new UiRoot(row);
    root.layout(MeasureSpec.exactly(60), MeasureSpec.exactly(30));
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());

    fit.paint(context, first.bounds());
    patch.paint(context, second.bounds());

    assertEquals(1, context.sprites().size());
    assertEquals(1, context.ninePatches().size());
    assertTrue(context.sprites().get(0).contains("FIT"));
    assertTrue(context.ninePatches().get(0).contains("frame.png"));
  }

  @Test
  void insetsAndPaintRejectInvalidVisualValues() {
    assertThrows(IllegalArgumentException.class, () -> new UiInsets(-1f, 0f, 0f, 0f));
    final UiPaint[] invalid = new UiPaint[1];
    assertThrows(
        IllegalArgumentException.class, () -> invalid[0] = UiPaint.fill(0xff000000).opacity(1.1f));
    assertNull(invalid[0]);
    assertThrows(IllegalArgumentException.class, () -> UiTexture.stretch(" "));
  }

  @Test
  void animatedFloatRetargetsFromCurrentValueAndStopsAtTarget() {
    UiAnimatedFloat animation = new UiAnimatedFloat(0f, 1f, UiEasing.LINEAR);
    animation.animateTo(1f);

    assertTrue(animation.advance(0.5f));
    assertEquals(0.5f, animation.value(), 0.0001f);
    animation.animateTo(0f);
    assertEquals(0.5f, animation.value(), 0.0001f);
    assertTrue(animation.advance(1f));
    assertEquals(0f, animation.value(), 0.0001f);
    assertFalse(animation.isAnimating());
  }

  @Test
  void zeroDurationAnimationSnapsAndInvalidTimeIsRejected() {
    UiAnimatedFloat animation = new UiAnimatedFloat(5f, 0f, UiEasing.EASE_OUT_CUBIC);
    animation.animateTo(8f);
    assertEquals(8f, animation.value(), 0.0001f);
    assertFalse(animation.isAnimating());
    assertThrows(IllegalArgumentException.class, () -> animation.advance(-0.1f));
    assertThrows(IllegalArgumentException.class, () -> animation.animateTo(Float.NaN));
  }

  @Test
  void retainedLayerStackOrdersModalAboveDrawerAndDismissesPopover() {
    Surface base = new Surface(100, 100, UiPaint.none());
    UiRoot root = new UiRoot(base);
    root.layout(UiRect.viewport(100f, 100f));
    Surface drawer = new Surface(40, 30, UiPaint.none());
    Surface popover = new Surface(25, 20, UiPaint.none());
    Surface modal = new Surface(30, 30, UiPaint.none());

    root.openLayer(UiLayerKindV1.DRAWER, drawer, UiRect.of(60f, 10f, 40f, 30f), base);
    root.openLayer(UiLayerKindV1.POPOVER, popover, UiRect.of(15f, 10f, 25f, 20f), base);
    root.openLayer(UiLayerKindV1.MODAL, modal, UiRect.of(35f, 35f, 30f, 30f), base);

    assertEquals(2, root.layerCount());
    assertTrue(root.hasModalLayer());
    assertSame(modal, root.topLayer().get().node());
    assertSame(modal, root.hitTest(40f, 40f));
    assertNull(root.hitTest(5f, 5f));
    assertSame(drawer, root.hitTest(60f, 20f));
    assertNull(root.hitTest(15f, 15f));
  }

  @Test
  void layerCloseRestoresOpenerAndOutsideClickNeverDismissesModal() {
    Surface base = new Surface(100, 100, UiPaint.none());
    UiRoot root = new UiRoot(base);
    root.layout(UiRect.viewport(100f, 100f));
    Surface drawer = new Surface(30, 20, UiPaint.none());
    Surface popover = new Surface(20, 20, UiPaint.none());
    Surface modal = new Surface(20, 20, UiPaint.none());
    root.openLayer(UiLayerKindV1.DRAWER, drawer, UiRect.of(60f, 10f, 40f, 30f), base);
    root.openLayer(UiLayerKindV1.POPOVER, popover, UiRect.of(15f, 10f, 20f, 20f), base);
    root.openLayer(UiLayerKindV1.MODAL, modal, UiRect.of(35f, 35f, 20f, 20f), base);

    assertFalse(root.outsideClick(1f, 1f).isPresent());
    assertEquals(2, root.layerCount());
    assertEquals(base, root.closeTopLayer().get());
    assertFalse(root.hasModalLayer());
    assertEquals(base, root.outsideClick(1f, 1f).get());
    assertEquals(0, root.layerCount());
  }

  @Test
  void layerReplacementAndToastBudgetKeepTheRetainedTreeBounded() {
    Surface base = new Surface(100, 100, UiPaint.none());
    UiRoot root = new UiRoot(base);
    root.layout(UiRect.viewport(100f, 100f));
    Surface first = new Surface(20, 20, UiPaint.none());
    Surface second = new Surface(20, 20, UiPaint.none());

    root.openLayer(UiLayerKindV1.POPOVER, first, UiRect.of(10f, 10f, 20f, 20f), base);
    root.openLayer(UiLayerKindV1.POPOVER, second, UiRect.of(30f, 10f, 20f, 20f), base);
    assertEquals(1, root.layerCount());
    assertSame(second, root.topLayer().get().node());
    root.closeTopLayer();

    for (int index = 0; index < 5; index++) {
      root.openLayer(
          UiLayerKindV1.TOAST,
          new Surface(10, 10, UiPaint.none()),
          UiRect.of(10f + index, 80f, 10f, 10f),
          base);
    }
    assertEquals(3, root.layerCount());
    assertSame(base, root.hitTest(12f, 85f));
    assertFalse(root.closeTopLayer().isPresent());
    assertEquals(3, root.closeAllLayers().size());
    assertEquals(0, root.layerCount());
  }

  @Test
  void failedLayerCandidateLayoutDoesNotMutateExistingLayers() {
    InputNode base = new InputNode();
    UiRoot root = new UiRoot(base);
    root.layout(UiRect.viewport(100f, 100f));
    Surface popover = new Surface(20, 20, UiPaint.none());
    root.openLayer(UiLayerKindV1.POPOVER, popover, UiRect.of(10f, 10f, 20f, 20f), base);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            root.openLayer(
                UiLayerKindV1.MODAL,
                new Surface(20, 20, UiPaint.none()),
                UiRect.of(120f, 120f, 20f, 20f),
                base));

    assertEquals(1, root.layerCount());
    assertSame(popover, root.topLayer().get().node());
  }

  @Test
  void viewportResizeClampsLayersWhilePreservingTheirRequestedBounds() {
    Surface base = new Surface(100, 100, UiPaint.none());
    UiRoot root = new UiRoot(base);
    root.layout(UiRect.viewport(100f, 100f));
    Surface popover = new Surface(20, 20, UiPaint.none());
    UiRect requested = UiRect.of(70f, 70f, 20f, 20f);
    root.openLayer(UiLayerKindV1.POPOVER, popover, requested, base);

    root.layout(UiRect.viewport(50f, 50f));

    assertEquals(UiRect.of(30f, 30f, 20f, 20f), popover.bounds());
    assertEquals(requested, root.topLayer().get().requestedBounds());
    assertSame(popover, root.hitTest(35f, 35f));

    root.layout(UiRect.viewport(100f, 100f));
    assertEquals(requested, popover.bounds());
  }

  @Test
  void failedViewportPlanDoesNotPartiallyMoveLayersOrChangeRootViewport() {
    Surface base = new Surface(100, 100, UiPaint.none());
    UiRoot root = new UiRoot(base);
    root.layout(UiRect.viewport(100f, 100f));
    Surface drawer = new Surface(20, 20, UiPaint.none());
    ResizeFailNode tooltip = new ResizeFailNode();
    root.openLayer(UiLayerKindV1.DRAWER, drawer, UiRect.of(10f, 10f, 20f, 20f), base);
    root.openLayer(UiLayerKindV1.TOOLTIP, tooltip, UiRect.of(60f, 60f, 20f, 20f), base);
    UiRect drawerBefore = drawer.bounds();
    UiRect tooltipBefore = tooltip.bounds();

    assertThrows(IllegalStateException.class, () -> root.layout(UiRect.viewport(50f, 50f)));

    assertEquals(UiRect.viewport(100f, 100f), root.viewport());
    assertEquals(drawerBefore, drawer.bounds());
    assertEquals(tooltipBefore, tooltip.bounds());
  }

  @Test
  void tooltipLayerIsExclusiveButNeverReceivesInputOrBlocksBase() {
    InputNode base = new InputNode();
    UiRoot root = new UiRoot(base);
    root.layout(UiRect.viewport(100f, 100f));
    root.openLayer(UiLayerKindV1.TOOLTIP, new Space(30, 10), UiRect.of(10f, 10f, 30f, 10f), base);
    root.openLayer(UiLayerKindV1.TOOLTIP, new Space(30, 10), UiRect.of(20f, 20f, 30f, 10f), base);

    assertEquals(1, root.layerCount());
    assertSame(base, root.hitTest(25f, 25f));
    assertFalse(root.closeTopLayer().isPresent());
    assertEquals(1, root.closeAllLayers().size());
    assertEquals(0, root.layerCount());
  }

  @Test
  void openingModalDismissesTooltipAndRestoresTooltipOpenerOnClose() {
    InputNode base = new InputNode();
    UiRoot root = new UiRoot(base);
    root.layout(UiRect.viewport(100f, 100f));
    Space tooltip = new Space(30, 10);
    root.openLayer(UiLayerKindV1.TOOLTIP, tooltip, UiRect.of(10f, 10f, 30f, 10f), base);
    InputNode modal = new InputNode();

    root.openLayer(UiLayerKindV1.MODAL, modal, UiRect.of(30f, 30f, 20f, 20f), base);

    assertEquals(1, root.layerCount());
    assertSame(modal, root.topLayer().get().node());
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_ESCAPE, 0)));
    assertEquals(0, root.layerCount());
    assertSame(base, root.keyboardFocus());
  }

  @Test
  void anchoredPopoverFlipsAboveAndClampsToTheViewport() {
    Surface base = new Surface(100, 100, UiPaint.none());
    UiRoot root = new UiRoot(base);
    root.layout(UiRect.viewport(100f, 100f));
    Surface popover = new Surface(30, 20, UiPaint.none());

    root.openAnchoredLayer(
        UiLayerKindV1.POPOVER, popover, UiRect.of(90f, 70f, 20f, 10f), 30f, 20f, base);

    assertEquals(UiRect.of(70f, 46f, 30f, 20f), popover.bounds());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            UiOverlayPlacementV1.belowOrAbove(
                UiRect.viewport(100f, 100f), UiRect.of(10f, 10f, 10f, 10f), 0f, 20f, 4f));
  }

  @Test
  void keyboardFocusAndTopModalSwallowLowerInput() {
    InputNode base = new InputNode();
    UiRoot root = new UiRoot(base);
    root.layout(UiRect.viewport(100f, 100f));
    root.requestFocus(base);
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_ENTER, 0)));
    assertEquals(1, base.inputCount());

    InputNode modal = new InputNode();
    root.openLayer(UiLayerKindV1.MODAL, modal, UiRect.of(20f, 20f, 40f, 40f), base);
    assertSame(modal, root.keyboardFocus());
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_SPACE, 0)));
    assertEquals(1, modal.inputCount());
    assertEquals(1, base.inputCount());

    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_ESCAPE, 0)));
    assertEquals(0, root.layerCount());
    assertSame(base, root.keyboardFocus());
  }

  @Test
  void tabTraversalWrapsRegisteredTargetsAndRespectsShift() {
    InputNode first = new InputNode();
    InputNode second = new InputNode();
    UiRoot root = new UiRoot(first);
    root.layout(UiRect.viewport(100f, 100f));
    root.registerFocusTarget(first);
    root.registerFocusTarget(second);
    root.requestFocus(first);

    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_TAB, 0)));
    assertSame(second, root.keyboardFocus());
    assertTrue(
        root.dispatchInput(
            UiInputEventV1.keyDown(UiInputEventV1.KEY_TAB, UiInputEventV1.MODIFIER_SHIFT)));
    assertSame(first, root.keyboardFocus());
  }

  @Test
  void modalTabTraversalCyclesOnlyModalTargetsAndRestoresBackgroundFocus() {
    InputNode baseFirst = new InputNode();
    InputNode baseSecond = new InputNode();
    Row base = new Row(baseFirst, baseSecond);
    UiRoot root = new UiRoot(base);
    root.layout(UiRect.viewport(100f, 100f));
    root.registerFocusTarget(baseFirst);
    root.registerFocusTarget(baseSecond);
    root.requestFocus(baseFirst);

    InputNode modalFirst = new InputNode();
    InputNode modalSecond = new InputNode();
    Row modal = new Row(modalFirst, modalSecond);
    root.registerFocusTarget(modalFirst);
    root.registerFocusTarget(modalSecond);
    root.openLayer(UiLayerKindV1.MODAL, modal, UiRect.of(20f, 20f, 60f, 40f), baseFirst);

    assertSame(modal, root.keyboardFocus());
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_TAB, 0)));
    assertSame(modalFirst, root.keyboardFocus());
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_TAB, 0)));
    assertSame(modalSecond, root.keyboardFocus());
    root.requestFocus(baseSecond);
    assertSame(modal, root.keyboardFocus(), "background focus request must be clamped to modal");

    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_ESCAPE, 0)));
    assertSame(baseFirst, root.keyboardFocus());
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_TAB, 0)));
    assertSame(baseSecond, root.keyboardFocus());
  }

  @Test
  void replacingPopoverClearsOldSubtreeFocusAndRestoresItsOpener() {
    InputNode base = new InputNode();
    UiRoot root = new UiRoot(base);
    root.layout(UiRect.viewport(100f, 100f));
    root.registerFocusTarget(base);
    root.requestFocus(base);

    InputNode oldField = new InputNode();
    Row oldPopover = new Row(oldField);
    root.openLayer(UiLayerKindV1.POPOVER, oldPopover, UiRect.of(60f, 10f, 20f, 20f), base);
    root.requestFocus(oldField);

    Surface replacement = new Surface(20, 20, UiPaint.none());
    root.openLayer(UiLayerKindV1.POPOVER, replacement, UiRect.of(60f, 40f, 20f, 20f), base);

    assertSame(base, root.keyboardFocus());
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_TAB, 0)));
    assertSame(base, root.keyboardFocus());
  }

  @Test
  void focusedNodeReceivesSingleChamferedArmorThemeFocusStroke() {
    InputNode base = new InputNode();
    UiRoot root = new UiRoot(base);
    root.layout(UiRect.viewport(100f, 100f));
    root.requestFocus(base);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());

    root.paint(context);

    assertTrue(context.strokes().isEmpty());
    assertTrue(context.roundedStrokes().isEmpty());
    assertEquals(1, context.chamferedStrokes().size());
    assertTrue(context.chamferedStrokes().get(0).contains(":cuts="));
    assertTrue(
        context
            .chamferedStrokes()
            .get(0)
            .contains(Integer.toHexString(TradingWorkstationPaletteV1.ACCENT)));
  }

  @Test
  void pointerDownMovesFocusToTheRegisteredOwnerUnderTheCursor() {
    InputNode first = new InputNode();
    InputNode second = new InputNode();
    Row row = new Row(first, second);
    UiRoot root = new UiRoot(row);
    root.layout(UiRect.viewport(100f, 100f));
    root.registerFocusTarget(first);
    root.registerFocusTarget(second);
    root.requestFocus(first);

    root.dispatchInput(UiInputEventV1.pointerDown(30f, 5f, 0));

    assertSame(second, root.keyboardFocus());
  }

  @Test
  void pointerFocusChoosesDeepestRegisteredOwner() {
    InputNode child = new InputNode();
    InputNode sibling = new InputNode();
    Row parent = new Row(child, sibling);
    UiRoot root = new UiRoot(parent);
    root.layout(UiRect.viewport(100f, 100f));
    root.registerFocusTarget(parent);
    root.registerFocusTarget(child);

    root.dispatchInput(UiInputEventV1.pointerDown(5f, 5f, 0));

    assertSame(child, root.keyboardFocus());
  }

  @Test
  void unregisteringCurrentFocusClearsTraversalCursorBeforeNextTab() {
    InputNode first = new InputNode();
    InputNode removed = new InputNode();
    InputNode third = new InputNode();
    UiRoot root = new UiRoot(new Row(first, removed, third));
    root.layout(UiRect.viewport(100f, 100f));
    root.registerFocusTarget(first);
    root.registerFocusTarget(removed);
    root.registerFocusTarget(third);
    root.requestFocus(removed);

    root.unregisterFocusTarget(removed);
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_TAB, 0)));

    assertSame(first, root.keyboardFocus());
  }

  @Test
  void pointerRoutingClosesOnlyNonModalOutsideAndBlocksModalContent() {
    InputNode base = new InputNode();
    UiRoot root = new UiRoot(base);
    root.layout(UiRect.viewport(100f, 100f));
    InputNode popover = new InputNode();
    root.openLayer(UiLayerKindV1.POPOVER, popover, UiRect.of(20f, 20f, 20f, 20f), base);

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(1f, 1f, 0)));
    assertEquals(0, root.layerCount());
    assertSame(base, root.keyboardFocus());

    InputNode modal = new InputNode();
    root.openLayer(UiLayerKindV1.MODAL, modal, UiRect.of(30f, 30f, 20f, 20f), base);
    int baseInputs = base.inputCount();
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(1f, 1f, 0)));
    assertEquals(0, modal.inputCount());
    assertEquals(baseInputs, base.inputCount());
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(35f, 35f, 0)));
    assertEquals(1, modal.inputCount());
    assertEquals(baseInputs, base.inputCount());
  }

  @Test
  void inputEventsRejectNonFinitePointerCoordinates() {
    assertThrows(
        IllegalArgumentException.class, () -> UiInputEventV1.pointerDown(Float.NaN, 1f, 0));
    assertThrows(
        IllegalArgumentException.class,
        () -> UiInputEventV1.wheel(1f, Float.POSITIVE_INFINITY, 1f));
  }

  @Test
  void scrollViewConsumesBubbledWheelAndArrowInputWithinItsViewport() {
    Space child = new Space(20, 200);
    ScrollView scroll = new ScrollView(UiStyle.fixed(100, 60), child);
    UiRoot root = new UiRoot(scroll);
    root.layout(UiRect.viewport(100f, 60f));

    assertTrue(root.dispatchInput(UiInputEventV1.wheel(10f, 20f, -1f)));
    assertEquals(24, scroll.scrollY());
    // ±100 与 ±120 都代表一个宿主滚轮档位，不能沿用旧的线性乘法一次跳过多页。
    root.dispatchInput(UiInputEventV1.wheel(10f, 20f, -100f));
    assertEquals(48, scroll.scrollY());
    root.dispatchInput(UiInputEventV1.wheel(10f, 20f, -10000f));
    assertEquals(140, scroll.scrollY());

    root.requestFocus(child);
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_UP, 0)));
    assertEquals(116, scroll.scrollY());
  }

  @Test
  void tabFocusRevealsOffscreenControlsAndReverseTabRestoresScroll() {
    Button first =
        new Button(
            UiStyle.fixed(160, 40),
            "first",
            UiTextStyle.singleLine("test", 12),
            UiTheme.defaults().colors().text(),
            ignored -> true);
    Button middle1 =
        new Button(
            UiStyle.fixed(160, 40),
            "middle-1",
            UiTextStyle.singleLine("test", 12),
            UiTheme.defaults().colors().text(),
            ignored -> true);
    Button middle2 =
        new Button(
            UiStyle.fixed(160, 40),
            "middle-2",
            UiTextStyle.singleLine("test", 12),
            UiTheme.defaults().colors().text(),
            ignored -> true);
    Button last =
        new Button(
            UiStyle.fixed(160, 40),
            "last",
            UiTextStyle.singleLine("test", 12),
            UiTheme.defaults().colors().text(),
            ignored -> true);
    Column content = new Column(UiStyle.of(), first, middle1, middle2, last);
    ScrollView scroll = new ScrollView(UiStyle.fixed(160, 90), content);
    UiRoot root = new UiRoot(scroll);
    root.registerFocusTarget(first);
    root.registerFocusTarget(last);
    root.layout(UiRect.viewport(160f, 90f));

    root.requestFocus(first);
    assertEquals(0, scroll.scrollY());
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_TAB, 0)));
    assertSame(last, root.keyboardFocus());
    assertTrue(scroll.scrollY() > 0, "Tab focus must reveal an offscreen control");
    UiRect viewport = scroll.contentViewport();
    UiRect focused = last.bounds();
    assertTrue(focused.y() >= viewport.y() - 0.5f);
    assertTrue(focused.bottom() <= viewport.bottom() + 0.5f);

    assertTrue(
        root.dispatchInput(
            UiInputEventV1.keyDown(UiInputEventV1.KEY_TAB, UiInputEventV1.MODIFIER_SHIFT)));
    assertSame(first, root.keyboardFocus());
    assertEquals(
        0, scroll.scrollY(), "reverse Tab must scroll the previous control back into view");
    assertTrue(first.bounds().y() >= viewport.y() - 0.5f);
  }

  @Test
  void scrollViewScrollbarJumpsDragsAndKeepsCaptureOutsideViewport() {
    Space child = new Space(100, 400);
    ScrollView scroll = new ScrollView(UiStyle.fixed(100, 60), child);
    UiRoot root = new UiRoot(scroll);
    root.layout(UiRect.viewport(100f, 60f));

    float scrollbarX = 95f;
    float scrollbarBottom = 58f;
    assertSame(scroll, root.hitTest(scrollbarX, scrollbarBottom));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(scrollbarX, scrollbarBottom, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(scrollbarX, scrollbarBottom, 0)));
    assertEquals(340, scroll.scrollY());

    scroll.scrollTo(0);
    // 从顶部滑块开始拖动，移出视口后仍由根指针捕获继续驱动同一滚动条。
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(scrollbarX, 8f, 0)));
    assertTrue(root.hasPointerCapture());
    assertTrue(root.dispatchInput(UiInputEventV1.pointerMove(scrollbarX, scrollbarBottom, 0)));
    assertEquals(340, scroll.scrollY());
    assertTrue(root.dispatchInput(UiInputEventV1.pointerMove(scrollbarX, -40f, 0)));
    assertEquals(0, scroll.scrollY());
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(scrollbarX, -40f, 0)));
    assertFalse(root.hasPointerCapture());
  }

  @Test
  void steadyScrollbarHoverConsumesMovementWithoutRepeatedInvalidation() {
    Space child = new Space(100, 400);
    ScrollView scroll = new ScrollView(UiStyle.fixed(100, 60), child);
    UiRoot root = new UiRoot(scroll);
    root.layout(UiRect.viewport(100f, 60f));
    root.flushInvalidation();

    assertTrue(root.dispatchInput(UiInputEventV1.pointerMove(95f, 30f, 0, false)));
    UiInvalidation.Frame entered = root.flushInvalidation();
    assertTrue(entered.paint());
    assertFalse(entered.dirtyRegions().isEmpty());

    // 仍停在滚动条上时继续消费移动事件，但悬停和拖动状态都没变，不能每帧重绘整块视口。
    assertTrue(root.dispatchInput(UiInputEventV1.pointerMove(95f, 31f, 0, false)));
    UiInvalidation.Frame steady = root.flushInvalidation();
    assertFalse(steady.paint());
    assertTrue(steady.dirtyRegions().isEmpty());
  }

  @Test
  void scrollingClearsContentHoverUnderStationaryPointer() {
    HoverProbeNode probe = new HoverProbeNode();
    Column content = new Column(UiStyle.of(), probe, new Space(100, 300));
    ScrollView scroll = new ScrollView(UiStyle.fixed(100, 60), content);
    UiRoot root = new UiRoot(scroll);
    root.layout(UiRect.viewport(100f, 60f));
    root.flushInvalidation();

    root.dispatchInput(UiInputEventV1.pointerMove(20f, 20f, 0, false));
    assertEquals(0, probe.pointerExits());
    assertTrue(root.dispatchInput(UiInputEventV1.wheel(20f, 20f, -1f)));
    assertTrue(scroll.scrollY() > 0);
    assertEquals(
        1,
        probe.pointerExits(),
        "wheel scrolling must clear hover on content that moved away from the stationary pointer");

    scroll.scrollTo(0);
    root.dispatchInput(UiInputEventV1.pointerMove(20f, 20f, 0, false));
    root.requestFocus(scroll);
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_DOWN, 0)));
    assertEquals(2, probe.pointerExits(), "keyboard scrolling must also clear stale content hover");
  }

  @Test
  void consumedWheelOutsideScrollDoesNotClearHover() {
    HoverProbeNode probe = new HoverProbeNode(true);
    UiRoot root = new UiRoot(probe);
    root.layout(UiRect.viewport(100f, 60f));
    root.flushInvalidation();

    root.dispatchInput(UiInputEventV1.pointerMove(20f, 20f, 0, false));
    assertTrue(root.dispatchInput(UiInputEventV1.wheel(20f, 20f, -1f)));
    assertEquals(
        0,
        probe.pointerExits(),
        "chart-style wheel zoom consumes wheel without scrolling and must keep hover readout");
  }

  @Test
  void backdropDrawsOnlyTwoLayersAndClipsToViewport() {
    UiBackdrop backdrop =
        UiBackdrop.parallax(
            UiTexture.stretch("graphics/fx/nebula.png"),
            UiTexture.stretch("graphics/fx/stars.png").blend(UiBlendMode.ADDITIVE),
            0.15f,
            0.08f);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiRect viewport = UiRect.viewport(320f, 180f);

    backdrop.advance(2f);
    backdrop.paint(context, viewport);

    assertEquals(2, context.sprites().size());
    assertEquals(1, context.pushedClips().size());
    assertEquals(1, context.popCount());
  }

  @Test
  void viewModelAndActionCarryVersionContextAndIdempotencyWithoutOwningBusinessState() {
    UiViewContext context = context('a');
    SamplePageViewModel businessViewModel = new SamplePageViewModel("committed");
    UiViewModel<SamplePageViewModel> binding =
        UiViewModel.of("trading-main", 7L, context, businessViewModel);

    assertSame(businessViewModel, binding.value());
    assertEquals("committed", binding.value().value());
    assertEquals(7L, binding.revision());
    assertTrue(binding.context().matches(context));

    UiAction<OrderIntent> action =
        UiAction.of(1, "order.preview", "preview:7:selected", context, new OrderIntent("SXB", 10));
    assertEquals("preview:7:selected", action.idempotencyKey());
    assertEquals("SXB", action.payload().get().symbol());
    assertEquals(10, action.payload().get().quantity());
    assertThrows(
        IllegalArgumentException.class,
        () -> UiAction.of(1, "order.preview", "has space", context, new OrderIntent("SXB", 10)));

    final UiAction<?>[] dispatched = new UiAction<?>[1];
    UiActionDispatcher dispatcher = value -> dispatched[0] = value;
    dispatcher.dispatch(action);
    assertSame(action, dispatched[0]);

    UiViewModel<SamplePageViewModel> nextRevision =
        UiViewModel.of("trading-main", 8L, context, businessViewModel);
    assertFalse(binding.sameBindingVersion(nextRevision));
    assertNotEquals(binding.context(), context('b'));
  }

  private static UiViewContext context(char hashChar) {
    StringBuilder hash = new StringBuilder();
    for (int index = 0; index < 64; index++) {
      hash.append(hashChar);
    }
    return new UiViewContext(1, "STAGE_3", "0000000001", hash.toString(), 20L, 10L, false);
  }

  private static int red(int argb) {
    return (argb >>> 16) & 0xff;
  }

  private static int blue(int argb) {
    return argb & 0xff;
  }

  private static double contrast(int first, int second) {
    double light = luminance(first);
    double dark = luminance(second);
    if (light < dark) {
      double swap = light;
      light = dark;
      dark = swap;
    }
    return (light + 0.05d) / (dark + 0.05d);
  }

  private static double luminance(int argb) {
    return 0.2126d * linearChannel((argb >>> 16) & 0xff)
        + 0.7152d * linearChannel((argb >>> 8) & 0xff)
        + 0.0722d * linearChannel(argb & 0xff);
  }

  private static double linearChannel(int channel) {
    double normalized = channel / 255d;
    return normalized <= 0.03928d
        ? normalized / 12.92d
        : Math.pow((normalized + 0.055d) / 1.055d, 2.4d);
  }

  private static final class SamplePageViewModel {
    private final String value;

    private SamplePageViewModel(String value) {
      this.value = value;
    }

    private String value() {
      return value;
    }
  }

  private static final class OrderIntent {
    private final String symbol;
    private final int quantity;

    private OrderIntent(String symbol, int quantity) {
      this.symbol = symbol;
      this.quantity = quantity;
    }

    private String symbol() {
      return symbol;
    }

    private int quantity() {
      return quantity;
    }
  }

  private static final class InputNode extends UiNode {
    private int inputCount;

    private InputNode() {
      super(UiStyle.fixed(20, 20));
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, 20, 20);
    }

    @Override
    public boolean handleInput(UiInputEventV1 event) {
      inputCount++;
      return true;
    }

    private int inputCount() {
      return inputCount;
    }
  }

  private static final class HoverProbeNode extends UiNode {
    private int pointerExits;
    private boolean hovered;
    private final boolean consumesWheel;

    private HoverProbeNode() {
      this(false);
    }

    private HoverProbeNode(boolean consumesWheel) {
      super(UiStyle.fixed(100, 40));
      this.consumesWheel = consumesWheel;
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, 100, 40);
    }

    @Override
    public boolean handleInput(UiInputEventV1 event) {
      if (event.kind() == UiInputEventV1.Kind.POINTER_MOVE) {
        hovered = true;
        return false;
      }
      return consumesWheel && event.kind() == UiInputEventV1.Kind.WHEEL;
    }

    @Override
    protected void onPointerExit() {
      if (hovered) {
        hovered = false;
        pointerExits++;
      }
    }

    private int pointerExits() {
      return pointerExits;
    }
  }

  private static final class ResizeFailNode extends UiNode {
    private int measureCount;

    private ResizeFailNode() {
      super(UiStyle.fixed(20, 20));
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      measureCount++;
      if (measureCount == 2) {
        throw new IllegalStateException("resize candidate failed");
      }
      return UiSizing.resolve(style(), widthSpec, heightSpec, 20, 20);
    }
  }
}
