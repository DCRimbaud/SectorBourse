/*
 * 职责：把一组自选加减号放置项构建成共享 retained 覆盖层，并保留稳定 ID、符号和动作。
 * 输入/输出：视口尺寸与放置项输出可测量的容器、真实子按钮和焦点目标。
 * 不变量：放置项 ID 唯一；按钮 bounds 与声明一致；容器不越过自身视口。
 * 边界：不读取行情、不排序公司、不持久化自选；动作由宿主注入。
 * 失败语义：空 ID、重复 ID、负坐标或非正尺寸立即拒绝。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 自选列表加减号的共享覆盖层。 */
public final class WatchlistToggleViewV1 extends UiContainer {
  /** 单个稳定放置项。 */
  public static final class Item {
    private final String id;
    private final int x;
    private final int y;
    private final int width;
    private final int height;
    private final GlyphButton.Kind kind;
    private final int colorArgb;
    private final boolean enabled;
    private final GlyphButton.Activation activation;

    public Item(
        String id,
        int x,
        int y,
        int width,
        int height,
        GlyphButton.Kind kind,
        int colorArgb,
        boolean enabled,
        GlyphButton.Activation activation) {
      String checkedId = Objects.requireNonNull(id, "id").trim();
      if (checkedId.isEmpty() || checkedId.length() > 96) {
        throw new IllegalArgumentException("id must contain 1 to 96 characters");
      }
      if (x < 0 || y < 0 || width <= 0 || height <= 0) {
        throw new IllegalArgumentException("toggle item bounds must be non-negative and positive");
      }
      this.id = checkedId;
      this.x = x;
      this.y = y;
      this.width = width;
      this.height = height;
      this.kind = Objects.requireNonNull(kind, "kind");
      this.colorArgb = colorArgb;
      this.enabled = enabled;
      this.activation = Objects.requireNonNull(activation, "activation");
    }

    public String id() {
      return id;
    }
  }

  private final int width;
  private final int height;
  private final List<Item> items;
  private final List<GlyphButton> buttons;
  private final Map<String, GlyphButton> byId;

  /** 构建一次覆盖层；放置项在视口外时仍按声明保留，由根裁剪负责可见性。 */
  public WatchlistToggleViewV1(int width, int height, List<Item> items) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0 || items == null) {
      throw new IllegalArgumentException("toggle view requires positive size and non-null items");
    }
    this.width = width;
    this.height = height;
    UiProductionDataChainV1.bindField(this, "watchlist.preferences");
    UiProductionDataChainV1.bindField(this, "market.watchlist.rows");
    UiProductionDataChainV1.bindField(this, "market.watchlist.total_count");
    List<Item> copied = new ArrayList<Item>(items.size());
    List<GlyphButton> createdButtons = new ArrayList<GlyphButton>(items.size());
    Map<String, GlyphButton> createdById = new HashMap<String, GlyphButton>();
    for (Item item : items) {
      Item checked = Objects.requireNonNull(item, "item");
      if (checked.x + checked.width > width || checked.y + checked.height > height) {
        throw new IllegalArgumentException("toggle item exceeds view bounds: " + checked.id);
      }
      GlyphButton button =
          new GlyphButton(
              checked.id,
              checked.width,
              checked.height,
              checked.kind,
              checked.colorArgb,
              1f,
              1.8f,
              checked.activation);
      UiProductionDataChainV1.bindControl(button, "@market-row-watchlist");
      button.setEnabled(checked.enabled);
      if (createdById.put(checked.id, button) != null) {
        throw new IllegalArgumentException("duplicate toggle id: " + checked.id);
      }
      copied.add(checked);
      createdButtons.add(button);
      addChild(button);
    }
    this.items = Collections.unmodifiableList(copied);
    this.buttons = Collections.unmodifiableList(createdButtons);
    this.byId = Collections.unmodifiableMap(createdById);
  }

  public List<GlyphButton> buttons() {
    return buttons;
  }

  public GlyphButton button(String id) {
    GlyphButton button = byId.get(id);
    if (button == null) {
      throw new IllegalArgumentException("unknown toggle id: " + id);
    }
    return button;
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return UiSizing.resolve(style(), widthSpec, heightSpec, width, height);
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    // 覆盖层坐标已经由列表行布局解析，这里只把稳定本地坐标写回共享子按钮。
    for (int index = 0; index < items.size(); index++) {
      Item item = items.get(index);
      UiLayoutPass.layoutChild(
          buttons.get(index), UiRect.of(item.x, item.y, item.width, item.height), context);
    }
  }
}
