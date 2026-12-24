/*
 * 职责：描述一条生产 UI 字段或交互控件的来源、解析、ViewModel 消费、真实处理器和动作后置条件。
 * 边界：声明本身不读取业务状态；处理器名在构造时绑定到真实 Java 类型和方法，防止手写假字符串通过门禁。
 * 失败语义：缺失真实方法、空来源/消费者或交互动作缺少 committed 后置条件时立即拒绝。
 */
package org.sectorbourse.ui;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 生产控件与动态字段共用的不可变数据链声明。 */
public final class UiDataChainBindingV1 {
  /** 解析到真实类型成员方法的绘制/命中处理器引用。 */
  public static final class HandlerV1 {
    private final Class<?> owner;
    private final String methodName;
    private final Class<?>[] parameterTypes;
    private final String canonicalName;

    private HandlerV1(Class<?> owner, String methodName, Class<?>... parameterTypes) {
      Objects.requireNonNull(owner, "owner");
      this.methodName = requireNonEmpty(methodName, "handler method");
      this.parameterTypes = parameterTypes == null ? new Class<?>[0] : parameterTypes.clone();
      Class<?> foundOwner = null;
      for (Class<?> current = owner; current != null; current = current.getSuperclass()) {
        try {
          Method method = current.getDeclaredMethod(this.methodName, this.parameterTypes);
          if (method != null) {
            foundOwner = current;
            break;
          }
        } catch (NoSuchMethodException ignored) {
          // 继续沿继承链解析真实绘制/命中入口。
        }
      }
      if (foundOwner == null) {
        throw new IllegalArgumentException(
            "unknown production UI handler: " + owner.getSimpleName() + "." + this.methodName);
      }
      this.owner = foundOwner;
      canonicalName = foundOwner.getSimpleName() + "." + this.methodName;
    }

    public static HandlerV1 of(Class<?> owner, String methodName, Class<?>... parameterTypes) {
      return new HandlerV1(owner, methodName, parameterTypes);
    }

    public Class<?> owner() {
      return owner;
    }

    public String methodName() {
      return methodName;
    }

    public String canonicalName() {
      return canonicalName;
    }

    public boolean matches(Class<?> actualOwner, String actualMethod) {
      return owner == actualOwner && methodName.equals(actualMethod);
    }
  }

  public final String id;
  public final String surface;
  public final UiDataChainInventoryV1.Kind kind;
  public final String sourceName;
  public final String abiField;
  public final String parser;
  public final String viewModelField;
  public final List<String> consumers;
  public final HandlerV1 drawHandler;
  public final HandlerV1 hitHandler;
  public final String actionId;
  public final List<String> changedFields;
  public final boolean requiresCommittedRefresh;
  public final int viewportCapacity;
  public final String overflowPolicy;
  public final String totalCountField;
  public final String visibleCountField;
  private final Map<String, String> stateSemantics;

  private UiDataChainBindingV1(BuilderV1 builder) {
    id = requireNonEmpty(builder.id, "id");
    surface = requireNonEmpty(builder.surface, "surface");
    kind = Objects.requireNonNull(builder.kind, "kind");
    sourceName = requireNonEmpty(builder.sourceName, "sourceName");
    abiField = requireNonEmpty(builder.abiField, "abiField");
    parser = requireNonEmpty(builder.parser, "parser");
    viewModelField = requireNonEmpty(builder.viewModelField, "viewModelField");
    drawHandler = Objects.requireNonNull(builder.drawHandler, "drawHandler");
    hitHandler = builder.hitHandler;
    List<String> allConsumers = new ArrayList<String>();
    allConsumers.add(drawHandler.canonicalName());
    if (hitHandler != null) {
      allConsumers.add(hitHandler.canonicalName());
    }
    for (String consumer : builder.consumers) {
      String checked = requireNonEmpty(consumer, "consumer");
      if (!allConsumers.contains(checked)) {
        allConsumers.add(checked);
      }
    }
    consumers = Collections.unmodifiableList(allConsumers);
    if (kind == UiDataChainInventoryV1.Kind.INTERACTIVE_CONTROL) {
      if (hitHandler == null) {
        throw new IllegalArgumentException("interactive control requires a hit handler: " + id);
      }
      actionId = requireNonEmpty(builder.actionId, "actionId");
      if (builder.changedFields.isEmpty()) {
        throw new IllegalArgumentException(
            "interactive control requires changed ViewModel fields: " + id);
      }
      if (!builder.requiresCommittedRefresh) {
        throw new IllegalArgumentException(
            "interactive control requires committed refresh postcondition: " + id);
      }
      changedFields = Collections.unmodifiableList(new ArrayList<String>(builder.changedFields));
    } else {
      if (hitHandler != null) {
        throw new IllegalArgumentException("dynamic field must not declare a hit handler: " + id);
      }
      if (!builder.changedFields.isEmpty() || builder.actionId != null) {
        throw new IllegalArgumentException("dynamic field must not declare an action: " + id);
      }
      actionId = null;
      changedFields = Collections.emptyList();
    }
    requiresCommittedRefresh =
        kind == UiDataChainInventoryV1.Kind.INTERACTIVE_CONTROL && builder.requiresCommittedRefresh;
    viewportCapacity = Math.max(0, builder.viewportCapacity);
    overflowPolicy = requireNonEmpty(builder.overflowPolicy, "overflowPolicy");
    if (viewportCapacity > 0) {
      totalCountField = builder.totalCountField;
      visibleCountField = builder.visibleCountField;
    } else {
      totalCountField = null;
      visibleCountField = null;
    }
    Map<String, String> states = new LinkedHashMap<String, String>();
    states.put("AVAILABLE", "已提交快照可读并由当前控件绘制");
    states.put("EMPTY", "来源成功但当前集合或字段为空");
    states.put("UNAVAILABLE", "来源当前不可用，保留显式状态文案");
    states.put("STALE", "仅展示最后一次 committed 快照并禁用写入");
    states.put("UNSUPPORTED", "当前输入形态不支持并显式说明");
    states.put("UNBOUND", "来源或消费者未绑定，必须上报数据链 mismatch");
    stateSemantics = Collections.unmodifiableMap(states);
  }

  public static BuilderV1 field(
      String id,
      String surface,
      String sourceName,
      String abiField,
      String parser,
      String viewModelField,
      HandlerV1 drawHandler) {
    return new BuilderV1(
        UiDataChainInventoryV1.Kind.DYNAMIC_FIELD,
        id,
        surface,
        sourceName,
        abiField,
        parser,
        viewModelField,
        drawHandler);
  }

  public static BuilderV1 control(
      String id,
      String surface,
      String sourceName,
      String abiField,
      String parser,
      String viewModelField,
      HandlerV1 drawHandler,
      HandlerV1 hitHandler,
      String actionId,
      String... changedFields) {
    BuilderV1 builder =
        new BuilderV1(
            UiDataChainInventoryV1.Kind.INTERACTIVE_CONTROL,
            id,
            surface,
            sourceName,
            abiField,
            parser,
            viewModelField,
            drawHandler);
    builder.hitHandler = Objects.requireNonNull(hitHandler, "hitHandler");
    builder.actionId = requireNonEmpty(actionId, "actionId");
    if (changedFields != null) {
      builder.changedFields.addAll(Arrays.asList(changedFields));
    }
    builder.requiresCommittedRefresh = true;
    return builder;
  }

  public BuilderV1 toBuilder() {
    BuilderV1 builder =
        new BuilderV1(kind, id, surface, sourceName, abiField, parser, viewModelField, drawHandler);
    builder.consumers.addAll(consumers);
    builder.hitHandler = hitHandler;
    builder.actionId = actionId;
    builder.changedFields.addAll(changedFields);
    builder.requiresCommittedRefresh = requiresCommittedRefresh;
    builder.viewportCapacity = viewportCapacity;
    builder.overflowPolicy = overflowPolicy;
    builder.totalCountField = totalCountField;
    builder.visibleCountField = visibleCountField;
    return builder;
  }

  /** 转换为 Rust 验证器消费的严格清单条目，同时保留已解析的处理器引用供 Java 门禁复核。 */
  public UiDataChainInventoryV1.Entry toEntry() {
    return UiDataChainInventoryV1.Entry.dynamic(
        id,
        surface,
        kind,
        sourceName,
        "RUST_COMMITTED_SNAPSHOT",
        true,
        abiField,
        parser,
        viewModelField,
        true,
        consumers,
        drawHandler.canonicalName(),
        hitHandler == null ? null : hitHandler.canonicalName(),
        actionId,
        changedFields,
        requiresCommittedRefresh,
        viewportCapacity,
        overflowPolicy,
        totalCountField,
        visibleCountField,
        stateSemantics,
        drawHandler,
        hitHandler);
  }

  public static final class BuilderV1 {
    private final UiDataChainInventoryV1.Kind kind;
    private final String id;
    private final String surface;
    private final String sourceName;
    private final String abiField;
    private final String parser;
    private final String viewModelField;
    private final HandlerV1 drawHandler;
    private HandlerV1 hitHandler;
    private String actionId;
    private final List<String> consumers = new ArrayList<String>();
    private final List<String> changedFields = new ArrayList<String>();
    private boolean requiresCommittedRefresh;
    private int viewportCapacity;
    private String overflowPolicy = "SCROLL";
    private String totalCountField;
    private String visibleCountField;

    private BuilderV1(
        UiDataChainInventoryV1.Kind kind,
        String id,
        String surface,
        String sourceName,
        String abiField,
        String parser,
        String viewModelField,
        HandlerV1 drawHandler) {
      this.kind = kind;
      this.id = id;
      this.surface = surface;
      this.sourceName = sourceName;
      this.abiField = abiField;
      this.parser = parser;
      this.viewModelField = viewModelField;
      this.drawHandler = drawHandler;
    }

    public BuilderV1 consumer(String value) {
      consumers.add(value);
      return this;
    }

    public BuilderV1 viewport(int capacity, String policy, String totalField, String visibleField) {
      viewportCapacity = capacity;
      overflowPolicy = requireNonEmpty(policy, "overflowPolicy");
      totalCountField = totalField;
      visibleCountField = visibleField;
      return this;
    }

    public UiDataChainBindingV1 build() {
      return new UiDataChainBindingV1(this);
    }
  }

  private static String requireNonEmpty(String value, String label) {
    String checked = Objects.requireNonNull(value, label).trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return checked;
  }
}
