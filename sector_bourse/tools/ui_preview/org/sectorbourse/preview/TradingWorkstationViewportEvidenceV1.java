/*
 * 职责：在统一 1920×1080 逻辑画布上验证生产共享 retained 场景，并核对三目标视口的等比缩放落界。
 * 边界：使用生产 UiRoot/Content/View 与真实文本度量，不缩放 1920 位图；真实 GL/DPI/字体文件/IME 仍归实机验收。
 * 失败语义：任一区域结构越界、文本截断/重叠、可见交互节点命中丢失或生产绑定缺失时拒绝输出证据。
 */
package org.sectorbourse.preview;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.sectorbourse.adapters.starsector.ui.framework.Button;
import org.sectorbourse.adapters.starsector.ui.framework.GlyphButton;
import org.sectorbourse.adapters.starsector.ui.framework.PriceChartCanvasV1;
import org.sectorbourse.adapters.starsector.ui.framework.ScrollView;
import org.sectorbourse.adapters.starsector.ui.framework.SectorHeatmapV1;
import org.sectorbourse.adapters.starsector.ui.framework.Table;
import org.sectorbourse.adapters.starsector.ui.framework.Tabs;
import org.sectorbourse.adapters.starsector.ui.framework.Text;
import org.sectorbourse.adapters.starsector.ui.framework.TradingSliderV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingTextFieldV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingWorkstationProductionSceneV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiContainer;
import org.sectorbourse.adapters.starsector.ui.framework.UiLayerV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiNode;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.ui.UiDataChainBindingV1;
import org.sectorbourse.ui.UiDataChainInventoryV1;

/** 三目标视口的完整生产 retained 结构、文本与命中一致性证据生成器。 */
public final class TradingWorkstationViewportEvidenceV1 {
  private static final int[][] VIEWPORTS = {
    {1366, 768},
    {1920, 1080},
    {2560, 1440},
  };

  private TradingWorkstationViewportEvidenceV1() {}

  public static void main(String[] args) throws IOException {
    PriceChartPreviewTransportV1.install();
    Path output = Path.of(args.length == 0 ? "." : args[0]).toAbsolutePath();
    Files.createDirectories(output);
    for (int[] viewport : VIEWPORTS) {
      String json = evidence(viewport[0], viewport[1]);
      String name = "ui-structure-" + viewport[0] + "x" + viewport[1] + ".json";
      Files.write(output.resolve(name), json.getBytes(StandardCharsets.UTF_8));
      System.out.println(output.resolve(name) + " structure=PASS text=PASS hit=PASS");
    }
  }

  /** 自动测试入口：成功返回完整 JSON，任一生产区域/文本/命中失败则抛出异常。 */
  public static String evidence(int width, int height) {
    UiDataChainInventoryV1 inventory = TradingWorkstationProductionSceneV1.productionInventory();
    UiDataChainInventoryV1.Report report = inventory.validate();
    if (!report.passed()) {
      throw new IllegalStateException(report.summary());
    }
    TradingWorkstationLayoutV1.Bounds window =
        TradingWorkstationLayoutV1.centeredWindow(width, height);
    float scale = TradingWorkstationLayoutV1.uniformScaleFor(window.width(), window.height());
    if (TradingWorkstationLayoutV1.BASE_WIDTH * scale > window.width() + 0.5f
        || TradingWorkstationLayoutV1.BASE_HEIGHT * scale > window.height() + 0.5f) {
      throw new IllegalStateException("logical canvas does not fit centered workstation window");
    }
    TradingWorkstationProductionSceneV1.SceneV1 scene =
        TradingWorkstationProductionSceneV1.scene(
            Math.round(TradingWorkstationLayoutV1.BASE_WIDTH),
            Math.round(TradingWorkstationLayoutV1.BASE_HEIGHT),
            actionId -> {});
    List<RegionEvidence> regions = new ArrayList<RegionEvidence>();
    for (TradingWorkstationProductionSceneV1.SurfaceV1 surface : scene.surfaces) {
      regions.add(inspect(scene, surface));
    }
    if (regions.size() < 20) {
      throw new IllegalStateException("production scene is missing required regions");
    }

    StringBuilder json = new StringBuilder(262144);
    json.append("{\n  \"evidence_kind\": \"PRODUCTION_RETAINED_HEADLESS_LAYOUT\",\n")
        .append("  \"inventory\": {\"entries\": ")
        .append(inventory.entries().size())
        .append(", \"complete\": true},\n")
        .append("  \"viewport\": {\"width\": ")
        .append(width)
        .append(", \"height\": ")
        .append(height)
        .append("},\n  \"logical_canvas\": {\"width\": ")
        .append(Math.round(TradingWorkstationLayoutV1.BASE_WIDTH))
        .append(", \"height\": ")
        .append(Math.round(TradingWorkstationLayoutV1.BASE_HEIGHT))
        .append(", \"scale\": ")
        .append(String.format(java.util.Locale.ROOT, "%.6f", scale))
        .append("},\n  \"regions\": [\n");
    for (int index = 0; index < regions.size(); index++) {
      if (index > 0) {
        json.append(",\n");
      }
      json.append(regions.get(index).toJson());
    }
    json.append("\n  ],\n  \"result\": {\"structure\": true, \"text\": true, \"hit\": true}\n}\n");
    return json.toString();
  }

  private static RegionEvidence inspect(
      TradingWorkstationProductionSceneV1.SceneV1 scene,
      TradingWorkstationProductionSceneV1.SurfaceV1 surface) {
    int width = Math.max(1, Math.round(surface.shellBounds.width()));
    int height = Math.max(1, Math.round(surface.shellBounds.height()));
    UiRoot root = surface.root;
    BufferedImage image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
    Graphics2D graphics = image.createGraphics();
    try {
      Java2DUiRenderContext context = new Java2DUiRenderContext(graphics, 0L);
      UiRect viewport = UiRect.viewport(width, height);
      root.layout(viewport, context);
      context.clearTextDraws();
      root.paint(context);

      List<NodeEvidence> nodes = new ArrayList<NodeEvidence>();
      List<String> failures = new ArrayList<String>();
      collect(
          root.content(),
          root,
          viewport,
          surface.id,
          nodes,
          failures,
          null,
          new ArrayList<TextEvidence>());
      UiLayerV1 layer = root.topLayer().orElse(null);
      if (layer != null) {
        collect(
            layer.node(),
            root,
            viewport,
            surface.id + ":layer",
            nodes,
            failures,
            null,
            new ArrayList<TextEvidence>());
      }
      List<DrawnTextEvidence> drawnTexts = new ArrayList<DrawnTextEvidence>();
      List<Java2DUiRenderContext.OpaqueSurfaceDrawV1> opaqueSurfaces = context.opaqueSurfaceDraws();
      for (Java2DUiRenderContext.TextDrawV1 draw : context.textDraws()) {
        UiRect visibleBounds =
            draw.clipBounds == null ? draw.bounds : draw.bounds.intersection(draw.clipBounds);
        // 滚动视口外的行仍会被 Text 节点提交到绘制上下文，但实际被 clip 完全裁掉，不参与可见文字重叠。
        if (visibleBounds.width() <= 0.5f || visibleBounds.height() <= 0.5f) {
          continue;
        }
        DrawnTextEvidence evidence = new DrawnTextEvidence(draw, visibleBounds);
        for (Java2DUiRenderContext.OpaqueSurfaceDrawV1 opaqueSurface : opaqueSurfaces) {
          if (opaqueSurface.sequence > draw.sequence) {
            evidence.subtract(opaqueSurface.bounds);
          }
        }
        // 上层不透明浮卡或面板盖住的底层文字不进入最终画面，不能误报为可见文字重叠。
        if (!evidence.hasVisibleFragments()) {
          continue;
        }
        drawnTexts.add(evidence);
        if (draw.measuredWidth > draw.bounds.width() + 0.75f) {
          failures.add(
              "drawn text exceeds bounds: \""
                  + draw.text
                  + "\" measured="
                  + draw.measuredWidth
                  + " width, bounds="
                  + draw.bounds);
        }
        boolean verticalRangeIntersectsClip =
            draw.visualBottom > draw.clipTop + 0.75f && draw.visualTop < draw.clipBottom - 0.75f;
        // 只有由普通组件拥有的裁剪边界才算削字；滚动视口拥有的上下边界允许半行滚入/滚出。
        boolean clippedByNormalTop = !draw.clipTopIsScroll && draw.visualTop < draw.clipTop - 0.75f;
        boolean clippedByNormalBottom =
            !draw.clipBottomIsScroll && draw.visualBottom > draw.clipBottom + 0.75f;
        if (draw.hasClip
            && verticalRangeIntersectsClip
            && (clippedByNormalTop || clippedByNormalBottom)) {
          failures.add(
              "drawn text clipped vertically: \""
                  + draw.text
                  + "\" visual=["
                  + draw.visualTop
                  + ","
                  + draw.visualBottom
                  + "] clip=["
                  + draw.clipTop
                  + ","
                  + draw.clipBottom
                  + "]");
        }
        for (DrawnTextEvidence previous : drawnTexts) {
          if (previous == evidence) {
            continue;
          }
          if (evidence.overlaps(previous)) {
            failures.add(
                "drawn text overlap: \""
                    + draw.text
                    + "\" "
                    + draw.bounds
                    + " visible="
                    + evidence.primaryVisibleBounds()
                    + " clip="
                    + draw.clipBounds
                    + " / \""
                    + previous.text
                    + "\" "
                    + previous.bounds
                    + " visible="
                    + previous.primaryVisibleBounds()
                    + " clip="
                    + previous.clipBounds);
          }
        }
      }
      if (nodes.isEmpty()) {
        failures.add(surface.id + " produced no retained nodes");
      }
      return new RegionEvidence(
          surface.id, surface.group, surface.shellBounds, nodes, drawnTexts, failures);
    } finally {
      graphics.dispose();
    }
  }

  private static void collect(
      UiNode node,
      UiRoot root,
      UiRect visibilityClip,
      String region,
      List<NodeEvidence> output,
      List<String> failures,
      UiNode parent,
      List<TextEvidence> siblingTexts) {
    UiRect bounds = node.bounds();
    String kind = node.getClass().getSimpleName();
    if (!Float.isFinite(bounds.x())
        || !Float.isFinite(bounds.y())
        || !Float.isFinite(bounds.width())
        || !Float.isFinite(bounds.height())
        || bounds.width() < 0f
        || bounds.height() < 0f) {
      failures.add(region + " node has invalid bounds: " + kind + " " + bounds);
    }
    if (bounds.isPositive()
        && parent != null
        && parent.bounds().isPositive()
        && !(parent instanceof ScrollView)) {
      UiRect clipped = bounds.intersection(parent.bounds());
      if (clipped.width() + 0.5f < bounds.width() || clipped.height() + 0.5f < bounds.height()) {
        failures.add(
            region
                + " child exceeds parent bounds: "
                + kind
                + " "
                + bounds
                + " parent="
                + parent.bounds());
      }
    }
    UiRect childClip =
        node instanceof ScrollView
            ? visibilityClip.intersection(((ScrollView) node).contentViewport())
            : visibilityClip;
    boolean interactive = isInteractive(node);
    if (interactive && node.dataChainBindings().isEmpty()) {
      // 所有 retained 交互节点都必须声明数据源/动作后置条件；禁止把未接线控件带进生产场景。
      failures.add(
          region + " interactive node lacks production data-chain binding: " + kind + " " + bounds);
    }
    boolean hitOk = true;
    String hitKind = null;
    if (interactive && bounds.isPositive()) {
      float x = (bounds.x() + bounds.right()) * 0.5f;
      float y = (bounds.y() + bounds.bottom()) * 0.5f;
      boolean visible = childClip.contains(x, y);
      if (visible) {
        UiNode hit = root.hitTest(x, y);
        hitKind = hit == null ? null : hit.getClass().getSimpleName();
        hitOk = hit == node;
        if (!hitOk) {
          failures.add(
              region
                  + " visible interactive node lost hit: "
                  + kind
                  + " "
                  + bounds
                  + " hit="
                  + hitKind);
        }
      }
    }
    TextEvidence text = null;
    if (node instanceof Text && bounds.isPositive()) {
      Text textNode = (Text) node;
      float availableWidth = Math.max(1f, bounds.width() - node.style().padding() * 2f);
      float availableHeight = Math.max(1f, bounds.height() - node.style().padding() * 2f);
      if (textNode.textLayout().truncated()
          || textNode.textLayout().width() > availableWidth + 0.75f
          || textNode.textLayout().height() > availableHeight + 0.75f
          || textNode.textLayout().lines().isEmpty()) {
        failures.add(region + " text truncated outside bounds: " + textNode.text() + " " + bounds);
      }
      text =
          new TextEvidence(
              textNode.text(),
              bounds,
              textNode.textLayout().lines(),
              textNode.textLayout().truncated());
      if (siblingTexts != null) {
        for (TextEvidence other : siblingTexts) {
          UiRect overlap = bounds.intersection(other.bounds);
          if (overlap.width() > 0.5f && overlap.height() > 0.5f) {
            failures.add(region + " sibling text overlap: " + textNode.text() + " / " + other.text);
          }
        }
        siblingTexts.add(text);
      }
    }
    List<String> bindings = new ArrayList<String>();
    for (UiDataChainBindingV1 binding : node.dataChainBindings()) {
      bindings.add(binding.id);
    }
    output.add(
        new NodeEvidence(
            kind,
            bounds,
            text,
            interactive,
            hitOk,
            hitKind,
            bindings,
            node.dataChainBindings().isEmpty()));
    if (node instanceof UiContainer) {
      List<TextEvidence> localTexts = new ArrayList<TextEvidence>();
      for (UiNode child : ((UiContainer) node).children()) {
        collect(child, root, childClip, region, output, failures, node, localTexts);
      }
    }
  }

  private static boolean isInteractive(UiNode node) {
    return node instanceof Button
        || node instanceof GlyphButton
        || node instanceof Tabs
        || node instanceof TradingTextFieldV1
        || node instanceof TradingSliderV1
        || node instanceof PriceChartCanvasV1
        || node instanceof Table && ((Table) node).isInteractive()
        || node instanceof SectorHeatmapV1 && ((SectorHeatmapV1) node).isInteractive();
  }

  private static final class RegionEvidence {
    final String name;
    final String group;
    final UiRect bounds;
    final List<NodeEvidence> nodes;
    final List<DrawnTextEvidence> drawnTexts;
    final List<String> failures;

    RegionEvidence(
        String name,
        String group,
        UiRect bounds,
        List<NodeEvidence> nodes,
        List<DrawnTextEvidence> drawnTexts,
        List<String> failures) {
      this.name = name;
      this.group = group;
      this.bounds = bounds;
      this.nodes = nodes;
      this.drawnTexts = drawnTexts;
      this.failures = failures;
      if (!failures.isEmpty()) {
        throw new IllegalStateException(name + " evidence failed: " + String.join("; ", failures));
      }
    }

    String toJson() {
      int interactive = 0;
      int bound = 0;
      for (NodeEvidence node : nodes) {
        if (node.interactive) {
          interactive++;
        }
        if (!node.bindings.isEmpty()) {
          bound++;
        }
      }
      StringBuilder output = new StringBuilder();
      output
          .append("    {\"name\": \"")
          .append(name)
          .append("\", \"group\": \"")
          .append(group)
          .append("\", \"bounds\": ")
          .append(rectJson(bounds))
          .append(", \"interactive_nodes\": ")
          .append(interactive)
          .append(", \"bound_nodes\": ")
          .append(bound)
          .append(", \"drawn_text\": [");
      for (int index = 0; index < drawnTexts.size(); index++) {
        if (index > 0) {
          output.append(',');
        }
        output.append(drawnTexts.get(index).toJson());
      }
      output.append("], \"nodes\": [");
      for (int index = 0; index < nodes.size(); index++) {
        if (index > 0) {
          output.append(',');
        }
        output.append(nodes.get(index).toJson());
      }
      return output.append("]}").toString();
    }
  }

  private static final class NodeEvidence {
    final String kind;
    final UiRect bounds;
    final TextEvidence text;
    final boolean interactive;
    final boolean hitOk;
    final String hitKind;
    final List<String> bindings;
    final boolean unbound;

    NodeEvidence(
        String kind,
        UiRect bounds,
        TextEvidence text,
        boolean interactive,
        boolean hitOk,
        String hitKind,
        List<String> bindings,
        boolean unbound) {
      this.kind = kind;
      this.bounds = bounds;
      this.text = text;
      this.interactive = interactive;
      this.hitOk = hitOk;
      this.hitKind = hitKind;
      this.bindings = new ArrayList<String>(bindings);
      this.unbound = unbound;
    }

    String toJson() {
      StringBuilder output = new StringBuilder();
      output
          .append("{\"kind\":\"")
          .append(kind)
          .append("\",\"bounds\":")
          .append(rectJson(bounds))
          .append(",\"interactive\":")
          .append(interactive)
          .append(",\"hit_ok\":")
          .append(hitOk)
          .append(",\"bound\":")
          .append(!unbound);
      if (hitKind != null) {
        output.append(",\"hit_kind\":\"").append(hitKind).append('"');
      }
      if (!bindings.isEmpty()) {
        output.append(",\"bindings\":[");
        for (int index = 0; index < bindings.size(); index++) {
          if (index > 0) {
            output.append(',');
          }
          output.append('"').append(escape(bindings.get(index))).append('"');
        }
        output.append(']');
      }
      if (text != null) {
        output.append(",\"text\":").append(text.toJson());
      }
      return output.append('}').toString();
    }
  }

  private static final class DrawnTextEvidence {
    final String text;
    final UiRect bounds;
    final UiRect clipVisibleBounds;
    final List<UiRect> visibleFragments;
    final UiRect clipBounds;
    final int measuredWidth;
    final int measuredHeight;
    final String fontKey;

    DrawnTextEvidence(Java2DUiRenderContext.TextDrawV1 draw, UiRect visibleBounds) {
      text = draw.text;
      bounds = draw.bounds;
      clipVisibleBounds = visibleBounds;
      visibleFragments = new ArrayList<UiRect>(1);
      visibleFragments.add(visibleBounds);
      clipBounds = draw.clipBounds;
      measuredWidth = draw.measuredWidth;
      measuredHeight = draw.measuredHeight;
      fontKey = draw.fontKey;
    }

    /** 从当前可见片段中减去后绘制的不透明区域，避免把被浮卡盖住的底层文字算作重叠。 */
    void subtract(UiRect occluder) {
      if (visibleFragments.isEmpty() || occluder == null || !occluder.isPositive()) {
        return;
      }
      List<UiRect> replacement = new ArrayList<UiRect>(visibleFragments.size() + 2);
      for (UiRect visible : visibleFragments) {
        appendSubtractedFragments(replacement, visible, occluder);
      }
      visibleFragments.clear();
      visibleFragments.addAll(replacement);
    }

    boolean hasVisibleFragments() {
      return !visibleFragments.isEmpty();
    }

    /** 只有仍在最终画面中可见的文字片段相交才算真实重叠。 */
    boolean overlaps(DrawnTextEvidence other) {
      for (UiRect first : visibleFragments) {
        for (UiRect second : other.visibleFragments) {
          UiRect overlap = first.intersection(second);
          if (overlap.width() > 0.5f && overlap.height() > 0.5f) {
            return true;
          }
        }
      }
      return false;
    }

    UiRect primaryVisibleBounds() {
      return visibleFragments.isEmpty() ? clipVisibleBounds : visibleFragments.get(0);
    }

    String toJson() {
      return "{\"value\":\""
          + escape(text)
          + "\",\"font\":\""
          + escape(fontKey)
          + "\",\"measured_width\":"
          + measuredWidth
          + ",\"measured_height\":"
          + measuredHeight
          + ",\"bounds\":"
          + rectJson(bounds)
          + "}";
    }
  }

  private static void appendSubtractedFragments(
      List<UiRect> output, UiRect visible, UiRect occluder) {
    UiRect overlap = visible.intersection(occluder);
    if (overlap.width() <= 0.5f || overlap.height() <= 0.5f) {
      output.add(visible);
      return;
    }
    appendFragment(output, visible.x(), visible.y(), visible.width(), overlap.y() - visible.y());
    appendFragment(
        output,
        visible.x(),
        overlap.bottom(),
        visible.width(),
        visible.bottom() - overlap.bottom());
    appendFragment(output, visible.x(), overlap.y(), overlap.x() - visible.x(), overlap.height());
    appendFragment(
        output, overlap.right(), overlap.y(), visible.right() - overlap.right(), overlap.height());
  }

  private static void appendFragment(
      List<UiRect> output, float x, float y, float width, float height) {
    if (width > 0.5f && height > 0.5f) {
      output.add(UiRect.hostBounds(x, y, width, height));
    }
  }

  private static final class TextEvidence {
    final String text;
    final UiRect bounds;
    final List<String> lines;
    final boolean truncated;

    TextEvidence(String text, UiRect bounds, List<String> lines, boolean truncated) {
      this.text = text;
      this.bounds = bounds;
      this.lines = new ArrayList<String>(lines);
      this.truncated = truncated;
    }

    String toJson() {
      return "{\"value\":\""
          + escape(text)
          + "\",\"lines\":"
          + lines.size()
          + ",\"truncated\":"
          + truncated
          + ",\"bounds\":"
          + rectJson(bounds)
          + "}";
    }
  }

  private static String rectJson(UiRect value) {
    return String.format(
        java.util.Locale.ROOT,
        "{\"x\":%.2f,\"y\":%.2f,\"width\":%.2f,\"height\":%.2f}",
        value.x(),
        value.y(),
        value.width(),
        value.height());
  }

  private static String escape(String value) {
    return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
  }
}
