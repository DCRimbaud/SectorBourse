/*
 * 职责：收集真实生产视图构造时自动登记的数据链绑定并生成唯一完整清单。
 * 边界：只持有当前一次清单构建的不可变声明副本，不保存战役、视图或回调状态。
 * 失败语义：重复 ID 声明不同契约时保留冲突记录，由清单门禁返回稳定错误。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 单次生产 UI 场景构建使用的数据链收集器。 */
public final class UiDataChainCollectorV1 {
  private final Map<String, UiDataChainBindingV1> bindings =
      new LinkedHashMap<String, UiDataChainBindingV1>();
  private final List<String> conflicts = new ArrayList<String>();
  private final Map<String, List<String>> extraConsumers =
      new LinkedHashMap<String, List<String>>();
  private final Set<String> synthesizedFields = new LinkedHashSet<String>();

  /** 登记一个真实控件或动态字段；相同绑定可重复出现，不同实现立即记录冲突。 */
  public void record(UiDataChainBindingV1 binding) {
    Objects.requireNonNull(binding, "binding");
    if (binding.kind == UiDataChainInventoryV1.Kind.INTERACTIVE_CONTROL) {
      for (String field : binding.changedFields) {
        if (!bindings.containsKey(field)) {
          bindings.put(
              field,
              UiDataChainBindingV1.field(
                      field,
                      binding.surface,
                      binding.sourceName,
                      binding.abiField,
                      binding.parser,
                      field,
                      binding.drawHandler)
                  .build());
          synthesizedFields.add(field);
        }
      }
    }
    UiDataChainBindingV1 existing = bindings.get(binding.id);
    if (existing == null) {
      bindings.put(binding.id, binding);
      return;
    }
    if (existing.kind == UiDataChainInventoryV1.Kind.DYNAMIC_FIELD
        && binding.kind == UiDataChainInventoryV1.Kind.DYNAMIC_FIELD
        && existing.viewModelField.equals(binding.viewModelField)) {
      if (synthesizedFields.contains(binding.id)
          && !existing.drawHandler.canonicalName().equals(binding.drawHandler.canonicalName())) {
        bindings.put(binding.id, binding);
        synthesizedFields.remove(binding.id);
        return;
      }
      if (!existing.drawHandler.canonicalName().equals(binding.drawHandler.canonicalName())) {
        extraConsumers
            .computeIfAbsent(binding.id, ignored -> new ArrayList<String>())
            .add(binding.drawHandler.canonicalName());
      }
      return;
    }
    if (existing.kind != binding.kind
        || !existing.viewModelField.equals(binding.viewModelField)
        || !existing.drawHandler.canonicalName().equals(binding.drawHandler.canonicalName())
        || !Objects.equals(
            existing.hitHandler == null ? null : existing.hitHandler.canonicalName(),
            binding.hitHandler == null ? null : binding.hitHandler.canonicalName())) {
      conflicts.add(binding.id);
    }
  }

  public UiDataChainBindingV1 binding(String id) {
    return bindings.get(id);
  }

  public List<UiDataChainBindingV1> bindings() {
    return Collections.unmodifiableList(new ArrayList<UiDataChainBindingV1>(bindings.values()));
  }

  public List<String> conflicts() {
    return Collections.unmodifiableList(new ArrayList<String>(conflicts));
  }

  /** 生成生产清单；装饰常量只允许携带固定白名单值。 */
  public UiDataChainInventoryV1 inventory() {
    List<UiDataChainInventoryV1.Entry> entries =
        new ArrayList<UiDataChainInventoryV1.Entry>(bindings.size() + 1);
    for (UiDataChainBindingV1 binding : bindings.values()) {
      List<String> extras = extraConsumers.get(binding.id);
      if (extras == null || extras.isEmpty()) {
        entries.add(binding.toEntry());
      } else {
        UiDataChainBindingV1.BuilderV1 builder = binding.toBuilder();
        for (String extra : extras) {
          builder.consumer(extra);
        }
        entries.add(builder.build().toEntry());
      }
    }
    Map<String, String> decorations = new LinkedHashMap<String, String>();
    decorations.put("shell.header.divider", "#374151");
    entries.add(UiDataChainInventoryV1.Entry.decoration("shell.header.divider", "#374151"));
    UiDataChainInventoryV1 inventory = UiDataChainInventoryV1.of(entries, decorations);
    inventory.recordCollectionConflicts(conflicts);
    return inventory;
  }
}
