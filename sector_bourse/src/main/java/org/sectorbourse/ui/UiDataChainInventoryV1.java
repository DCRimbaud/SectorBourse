/*
 * 职责：保存由生产场景自动收集的 UI 数据链清单，执行 Java 侧门禁并输出 Rust 同口径严格 JSON。
 * 边界：不定义生产控件全集；全集只能由共享 retained 场景构造时登记的真实绑定汇总。
 * 失败语义：缺失来源、消费者、真实处理器、后置条件或静默截断都返回稳定错误码，调用方必须上报 incident。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 生产 UI 数据链清单与运行时契约载体。 */
public final class UiDataChainInventoryV1 {
  public static final String SCHEMA_VERSION = "SXB_UI_DATA_CHAIN_MANIFEST_V1";
  public static final String MANIFEST_ID = "terminal-production";
  private static final List<String> STATES =
      Arrays.asList("AVAILABLE", "EMPTY", "UNAVAILABLE", "STALE", "UNSUPPORTED", "UNBOUND");

  private final List<Entry> entries;
  private final Map<String, String> decorations;
  private final List<String> collectionConflicts;

  private UiDataChainInventoryV1(
      List<Entry> entries, Map<String, String> decorations, List<String> collectionConflicts) {
    this.entries = Collections.unmodifiableList(new ArrayList<Entry>(entries));
    this.decorations = Collections.unmodifiableMap(new LinkedHashMap<String, String>(decorations));
    this.collectionConflicts = new ArrayList<String>(collectionConflicts);
  }

  /** 由调用方收集的真实生产绑定构造清单，不提供任何手写摘要入口。 */
  public static UiDataChainInventoryV1 of(List<Entry> entries, Map<String, String> decorations) {
    return new UiDataChainInventoryV1(
        entries == null ? Collections.<Entry>emptyList() : entries,
        decorations == null ? Collections.<String, String>emptyMap() : decorations,
        Collections.<String>emptyList());
  }

  void recordCollectionConflicts(List<String> conflicts) {
    collectionConflicts.clear();
    if (conflicts != null) {
      collectionConflicts.addAll(conflicts);
    }
  }

  /** 返回不可变条目列表。 */
  public List<Entry> entries() {
    return entries;
  }

  public Map<String, String> decorations() {
    return decorations;
  }

  /** 校验清单不存在无来源、无消费者、假处理器、常量冒充或静默截断。 */
  public Report validate() {
    List<Violation> violations = new ArrayList<Violation>();
    if (entries.isEmpty()) {
      violations.add(new Violation("SXB-UI-CHAIN-INVENTORY-INCOMPLETE", null, "entries"));
    }
    for (String conflict : collectionConflicts) {
      violations.add(new Violation("SXB-UI-CHAIN-ENTRY-DUPLICATE", conflict, "collector"));
    }
    Set<String> ids = new LinkedHashSet<String>();
    Set<String> viewModelFields = new LinkedHashSet<String>();
    for (Entry entry : entries) {
      if (!ids.add(entry.id)) {
        violations.add(new Violation("SXB-UI-CHAIN-ENTRY-DUPLICATE", entry.id, "entries.id"));
      }
      if (entry.viewModelField != null && entry.readOnly) {
        viewModelFields.add(entry.viewModelField);
      }
    }
    for (Entry entry : entries) {
      validateEntry(entry, viewModelFields, violations);
    }
    Collections.sort(
        violations,
        (left, right) -> {
          int code = left.code.compareTo(right.code);
          if (code != 0) {
            return code;
          }
          String leftId = left.entryId == null ? "" : left.entryId;
          String rightId = right.entryId == null ? "" : right.entryId;
          return leftId.compareTo(rightId);
        });
    return new Report(violations, entries.size());
  }

  private void validateEntry(Entry entry, Set<String> viewModelFields, List<Violation> violations) {
    if (entry.kind == Kind.DECORATION_CONSTANT) {
      String allowed = decorations.get(entry.decorationKey);
      if (allowed == null || !allowed.equals(entry.constantValue)) {
        violations.add(
            new Violation("SXB-UI-CHAIN-DECORATION-NOT-WHITELISTED", entry.id, "decoration"));
      }
      if (entry.sourceOwner != null
          || entry.abiField != null
          || entry.viewModelField != null
          || entry.drawHandlerRef != null
          || entry.hitHandlerRef != null) {
        violations.add(new Violation("SXB-UI-CHAIN-DECORATION-DYNAMIC-FIELD", entry.id, "kind"));
      }
      return;
    }
    if (!"RUST_COMMITTED_SNAPSHOT".equals(entry.sourceOwner) || !entry.sourceReadOnly) {
      violations.add(
          new Violation(
              "LEGACY_JAVA_STATE".equals(entry.sourceOwner)
                  ? "SXB-UI-CHAIN-LEGACY-JAVA-STATE"
                  : "CONSTANT".equals(entry.sourceOwner)
                      ? "SXB-UI-CHAIN-CONSTANT-AS-DYNAMIC"
                      : "SXB-UI-CHAIN-SOURCE-MUTABLE",
              entry.id,
              "source"));
    }
    if (entry.sourceName == null || entry.sourceName.isEmpty()) {
      violations.add(new Violation("SXB-UI-CHAIN-SOURCE-MISSING", entry.id, "source"));
    }
    if (entry.abiField == null || entry.abiField.isEmpty()) {
      violations.add(new Violation("SXB-UI-CHAIN-ABI-FIELD-MISSING", entry.id, "abi"));
    }
    if (entry.parser == null || entry.parser.isEmpty()) {
      violations.add(new Violation("SXB-UI-CHAIN-PARSER-MISSING", entry.id, "parser"));
    }
    if (entry.viewModelField == null || !entry.readOnly || entry.consumers.isEmpty()) {
      violations.add(new Violation("SXB-UI-CHAIN-VIEW-MODEL-MISSING", entry.id, "viewModel"));
    }
    if (entry.drawHandler == null) {
      violations.add(new Violation("SXB-UI-CHAIN-DRAW-HANDLER-MISSING", entry.id, "draw"));
    } else if (entry.drawHandlerRef == null
        || !entry.drawHandler.equals(entry.drawHandlerRef.canonicalName())) {
      violations.add(new Violation("SXB-UI-CHAIN-HANDLER-UNRESOLVED", entry.id, "draw"));
    }
    if (entry.kind == Kind.INTERACTIVE_CONTROL && entry.hitHandler == null) {
      violations.add(new Violation("SXB-UI-CHAIN-HIT-HANDLER-MISSING", entry.id, "hit"));
    } else if (entry.kind == Kind.INTERACTIVE_CONTROL
        && (entry.hitHandlerRef == null
            || !entry.hitHandler.equals(entry.hitHandlerRef.canonicalName()))) {
      violations.add(new Violation("SXB-UI-CHAIN-HANDLER-UNRESOLVED", entry.id, "hit"));
    }
    if (entry.kind == Kind.INTERACTIVE_CONTROL
        && (entry.actionId == null
            || entry.changedFields.isEmpty()
            || !entry.requiresCommittedRefresh)) {
      violations.add(new Violation("SXB-UI-CHAIN-CLICK-WITHOUT-EFFECT", entry.id, "action"));
    }
    if (entry.drawHandler != null && !entry.consumers.contains(entry.drawHandler)) {
      violations.add(new Violation("SXB-UI-CHAIN-HANDLER-NOT-CONSUMER", entry.id, "draw"));
    }
    if (entry.hitHandler != null && !entry.consumers.contains(entry.hitHandler)) {
      violations.add(new Violation("SXB-UI-CHAIN-HANDLER-NOT-CONSUMER", entry.id, "hit"));
    }
    for (String field : entry.changedFields) {
      if (!viewModelFields.contains(field)) {
        violations.add(
            new Violation("SXB-UI-CHAIN-POSTCONDITION-FIELD", entry.id, "postcondition"));
      }
    }
    if (entry.viewportCapacity > 0) {
      if ("SILENT_TRUNCATE".equals(entry.overflowPolicy)) {
        violations.add(
            new Violation("SXB-UI-CHAIN-VIEWPORT-SILENT-TRUNCATION", entry.id, "viewport"));
      }
      if (entry.totalCountField == null
          || entry.visibleCountField == null
          || entry.totalCountField.equals(entry.visibleCountField)
          || !viewModelFields.contains(entry.totalCountField)
          || !viewModelFields.contains(entry.visibleCountField)) {
        violations.add(
            new Violation("SXB-UI-CHAIN-VIEWPORT-OVERFLOW-SEMANTICS", entry.id, "viewport"));
      }
    }
    for (String state : STATES) {
      String semantics = entry.stateSemantics.get(state);
      if (semantics == null) {
        violations.add(new Violation("SXB-UI-CHAIN-STATE-SEMANTICS-MISSING", entry.id, state));
      } else if (semantics.trim().isEmpty()) {
        violations.add(new Violation("SXB-UI-CHAIN-STATE-SEMANTIC-EMPTY", entry.id, state));
      }
    }
  }

  /** 生成与 Rust validator 完全一致的严格 JSON；字段顺序固定，便于哈希与门禁比较。 */
  public String toJson() {
    StringBuilder output = new StringBuilder(32768);
    output.append("{\n");
    output.append("  \"schema_version\": \"").append(SCHEMA_VERSION).append("\",\n");
    output.append("  \"manifest_id\": \"").append(MANIFEST_ID).append("\",\n");
    output.append("  \"inventory\": {\"complete\": true, \"expected\": [\n");
    List<Entry> expected = new ArrayList<Entry>();
    for (Entry entry : entries) {
      if (entry.kind != Kind.DECORATION_CONSTANT) {
        expected.add(entry);
      }
    }
    for (int index = 0; index < expected.size(); index++) {
      Entry entry = expected.get(index);
      output
          .append("    {\"id\": ")
          .append(quote(entry.id))
          .append(", \"surface\": ")
          .append(quote(entry.surface))
          .append(", \"kind\": ")
          .append(quote(entry.kind.name()))
          .append("}")
          .append(index + 1 == expected.size() ? "\n" : ",\n");
    }
    output.append("  ]},\n");
    output.append("  \"decoration_constants\": [");
    int decorationIndex = 0;
    for (Map.Entry<String, String> decoration : decorations.entrySet()) {
      if (decorationIndex++ > 0) {
        output.append(", ");
      }
      output
          .append("{\"key\": ")
          .append(quote(decoration.getKey()))
          .append(", \"value\": ")
          .append(quote(decoration.getValue()))
          .append("}");
    }
    output.append("],\n");
    output.append("  \"entries\": [\n");
    for (int index = 0; index < entries.size(); index++) {
      Entry entry = entries.get(index);
      output.append("    {\n");
      output.append("      \"id\": ").append(quote(entry.id)).append(",\n");
      output.append("      \"kind\": ").append(quote(entry.kind.name())).append(",\n");
      if (entry.kind == Kind.DECORATION_CONSTANT) {
        output
            .append("      \"decoration_key\": ")
            .append(quote(entry.decorationKey))
            .append(",\n");
        output.append("      \"constant_value\": ").append(quote(entry.constantValue)).append("\n");
      } else {
        output
            .append("      \"sources\": [{\"name\": ")
            .append(quote(entry.sourceName))
            .append(", \"owner\": ")
            .append(quote(entry.sourceOwner))
            .append(", \"read_only\": ")
            .append(entry.sourceReadOnly)
            .append("}],\n");
        output.append("      \"abi_field\": ").append(quote(entry.abiField)).append(",\n");
        output
            .append("      \"parser\": {\"name\": ")
            .append(quote(entry.parser))
            .append(", \"strict\": true},\n");
        output
            .append("      \"view_model\": {\"field\": ")
            .append(quote(entry.viewModelField))
            .append(", \"read_only\": true, \"consumers\": [");
        for (int consumer = 0; consumer < entry.consumers.size(); consumer++) {
          if (consumer > 0) {
            output.append(", ");
          }
          output.append(quote(entry.consumers.get(consumer)));
        }
        output.append("]},\n");
        output.append("      \"handlers\": {");
        boolean hasHandler = false;
        if (entry.drawHandler != null) {
          output.append("\"draw\": ").append(quote(entry.drawHandler));
          hasHandler = true;
        }
        if (entry.hitHandler != null) {
          if (hasHandler) {
            output.append(", ");
          }
          output.append("\"hit\": ").append(quote(entry.hitHandler));
        }
        output.append("},\n");
        output.append("      \"state_semantics\": {");
        for (int state = 0; state < STATES.size(); state++) {
          if (state > 0) {
            output.append(", ");
          }
          String stateName = STATES.get(state);
          output
              .append(quote(stateName))
              .append(": ")
              .append(quote(entry.stateSemantics.get(stateName)));
        }
        output.append("},\n");
        if (entry.actionId != null) {
          output
              .append("      \"action\": {\"action_id\": ")
              .append(quote(entry.actionId))
              .append(", \"postcondition\": {\"changed_view_model_fields\": [");
          for (int field = 0; field < entry.changedFields.size(); field++) {
            if (field > 0) {
              output.append(", ");
            }
            output.append(quote(entry.changedFields.get(field)));
          }
          output
              .append("], \"requires_committed_refresh\": ")
              .append(entry.requiresCommittedRefresh)
              .append("}},\n");
        }
        if (entry.viewportCapacity > 0) {
          output
              .append("      \"viewport\": {\"capacity\": ")
              .append(entry.viewportCapacity)
              .append(", \"overflow_policy\": ")
              .append(quote(entry.overflowPolicy))
              .append(", \"total_count_field\": ")
              .append(quote(entry.totalCountField))
              .append(", \"visible_count_field\": ")
              .append(quote(entry.visibleCountField))
              .append("}\n");
        } else {
          int length = output.length();
          if (length >= 2 && output.charAt(length - 2) == ',') {
            output.deleteCharAt(length - 2);
          }
        }
      }
      output.append(index + 1 == entries.size() ? "    }\n" : "    },\n");
    }
    output.append("  ]\n}\n");
    return output.toString();
  }

  private static String quote(String value) {
    if (value == null) {
      return "null";
    }
    return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
  }

  /** 数据链条目类型，区分动态字段、交互控件与装饰常量。 */
  public enum Kind {
    DYNAMIC_FIELD,
    INTERACTIVE_CONTROL,
    DECORATION_CONSTANT
  }

  /** 单个清单条目；字段与 Rust `UiDataChainEntryV1` 保持一一对应。 */
  public static final class Entry {
    public final String id;
    public final String surface;
    public final Kind kind;
    public final String sourceName;
    public final String sourceOwner;
    public final boolean sourceReadOnly;
    public final String abiField;
    public final String parser;
    public final String viewModelField;
    public final boolean readOnly;
    public final List<String> consumers;
    public final String drawHandler;
    public final String hitHandler;
    public final String actionId;
    public final List<String> changedFields;
    public final boolean requiresCommittedRefresh;
    public final int viewportCapacity;
    public final String overflowPolicy;
    public final String totalCountField;
    public final String visibleCountField;
    public final String decorationKey;
    public final String constantValue;
    public final Map<String, String> stateSemantics;
    private final UiDataChainBindingV1.HandlerV1 drawHandlerRef;
    private final UiDataChainBindingV1.HandlerV1 hitHandlerRef;

    private Entry(
        String id,
        String surface,
        Kind kind,
        String sourceName,
        String sourceOwner,
        boolean sourceReadOnly,
        String abiField,
        String parser,
        String viewModelField,
        boolean readOnly,
        List<String> consumers,
        String drawHandler,
        String hitHandler,
        String actionId,
        List<String> changedFields,
        boolean requiresCommittedRefresh,
        int viewportCapacity,
        String overflowPolicy,
        String totalCountField,
        String visibleCountField,
        String decorationKey,
        String constantValue,
        Map<String, String> stateSemantics,
        UiDataChainBindingV1.HandlerV1 drawHandlerRef,
        UiDataChainBindingV1.HandlerV1 hitHandlerRef) {
      this.id = Objects.requireNonNull(id, "id");
      this.surface = surface;
      this.kind = kind;
      this.sourceName = sourceName;
      this.sourceOwner = sourceOwner;
      this.sourceReadOnly = sourceReadOnly;
      this.abiField = abiField;
      this.parser = parser;
      this.viewModelField = viewModelField;
      this.readOnly = readOnly;
      this.consumers =
          Collections.unmodifiableList(
              consumers == null ? new ArrayList<String>() : new ArrayList<String>(consumers));
      this.drawHandler = drawHandler;
      this.hitHandler = hitHandler;
      this.actionId = actionId;
      this.changedFields =
          Collections.unmodifiableList(
              changedFields == null
                  ? new ArrayList<String>()
                  : new ArrayList<String>(changedFields));
      this.requiresCommittedRefresh = requiresCommittedRefresh;
      this.viewportCapacity = viewportCapacity;
      this.overflowPolicy = overflowPolicy;
      this.totalCountField = totalCountField;
      this.visibleCountField = visibleCountField;
      this.decorationKey = decorationKey;
      this.constantValue = constantValue;
      this.stateSemantics =
          Collections.unmodifiableMap(
              stateSemantics == null
                  ? Collections.<String, String>emptyMap()
                  : new LinkedHashMap<String, String>(stateSemantics));
      this.drawHandlerRef = drawHandlerRef;
      this.hitHandlerRef = hitHandlerRef;
    }

    public static Entry dynamic(
        String id,
        String surface,
        Kind kind,
        String sourceName,
        String sourceOwner,
        boolean sourceReadOnly,
        String abiField,
        String parser,
        String viewModelField,
        boolean readOnly,
        List<String> consumers,
        String drawHandler,
        String hitHandler,
        String actionId,
        List<String> changedFields,
        boolean requiresCommittedRefresh,
        int viewportCapacity,
        String overflowPolicy,
        String totalCountField,
        String visibleCountField,
        Map<String, String> stateSemantics,
        UiDataChainBindingV1.HandlerV1 drawHandlerRef,
        UiDataChainBindingV1.HandlerV1 hitHandlerRef) {
      return new Entry(
          id,
          surface,
          kind,
          sourceName,
          sourceOwner,
          sourceReadOnly,
          abiField,
          parser,
          viewModelField,
          readOnly,
          consumers,
          drawHandler,
          hitHandler,
          actionId,
          changedFields,
          requiresCommittedRefresh,
          viewportCapacity,
          overflowPolicy,
          totalCountField,
          visibleCountField,
          null,
          null,
          stateSemantics,
          drawHandlerRef,
          hitHandlerRef);
    }

    static Entry decoration(String key, String value) {
      return new Entry(
          key,
          "shell",
          Kind.DECORATION_CONSTANT,
          null,
          null,
          false,
          null,
          null,
          null,
          false,
          Collections.<String>emptyList(),
          null,
          null,
          null,
          Collections.<String>emptyList(),
          false,
          0,
          "PAGE",
          null,
          null,
          key,
          value,
          null,
          null,
          null);
    }
  }

  /** 单条数据链清单校验失败及其关联条目路径。 */
  public static final class Violation {
    public final String code;
    public final String entryId;
    public final String path;

    Violation(String code, String entryId, String path) {
      this.code = code;
      this.entryId = entryId;
      this.path = path;
    }
  }

  /** 一次 UI 数据链清单校验的不可变结果汇总。 */
  public static final class Report {
    public final List<Violation> violations;
    private final int entryCount;

    Report(List<Violation> violations, int entryCount) {
      this.violations = Collections.unmodifiableList(new ArrayList<Violation>(violations));
      this.entryCount = entryCount;
    }

    public boolean passed() {
      return violations.isEmpty();
    }

    public String summary() {
      if (passed()) {
        return "UI DATA CHAIN PASS entries=" + entryCount + " complete=true";
      }
      StringBuilder output = new StringBuilder("UI DATA CHAIN FAIL");
      for (Violation violation : violations) {
        output
            .append(' ')
            .append(violation.code)
            .append(':')
            .append(violation.entryId == null ? "manifest" : violation.entryId);
      }
      return output.toString();
    }
  }
}
