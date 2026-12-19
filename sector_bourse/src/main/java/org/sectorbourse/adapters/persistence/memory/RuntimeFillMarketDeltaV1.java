/*
 * 职责：把 fill 市场历史物理编码为首状态加排序路径补丁，并在解码时恢复完整状态。
 * 边界：只改 StateStore canonical 载体；不修改成交记录、市场业务结构或状态哈希。
 * 失败语义：补丁非排序、路径缺失、类型不符或恢复后闭包不成立时直接拒绝，不猜测默认值。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;

/** fill 市场历史的可逆路径差量编码。 */
final class RuntimeFillMarketDeltaV1 {
  private static final Set<String> DELTA_KEYS = CanonicalSnapshotJson.keys("changes");
  private static final Set<String> CHANGE_KEYS = CanonicalSnapshotJson.keys("path", "value");
  private static final Comparator<Change> CHANGE_ORDER = Comparator.comparing(Change::path);

  private RuntimeFillMarketDeltaV1() {}

  /** 追加首状态完整对象与后续状态的排序路径补丁数组。 */
  static void appendHistory(StringBuilder result, List<FillStagedCommitMarketStateV1> history) {
    Objects.requireNonNull(result, "result");
    Objects.requireNonNull(history, "history");
    if (history.isEmpty()) {
      throw new IllegalArgumentException("market_history must not be empty");
    }
    result.append('[');
    Map<String, Object> previous = null;
    for (FillStagedCommitMarketStateV1 state : history) {
      FillStagedCommitMarketStateV1 checked = Objects.requireNonNull(state, "marketState");
      Map<String, Object> current = RuntimeFillSnapshotCodec.encodeMarketStateObject(checked);
      if (previous == null) {
        appendValue(result, current);
      } else {
        List<Change> changes = diff(previous, current);
        if (changes.isEmpty()) {
          throw new IllegalArgumentException("market history contains an unchanged delta");
        }
        result.append(',');
        result.append('{');
        CanonicalSnapshotJson.appendKey(result, "changes", true);
        result.append('[');
        boolean first = true;
        for (Change change : changes) {
          if (!first) {
            result.append(',');
          }
          result.append('{');
          CanonicalSnapshotJson.appendString(result, "path", change.path(), true);
          CanonicalSnapshotJson.appendKey(result, "value", false);
          appendValue(result, change.value());
          result.append('}');
          first = false;
        }
        result.append("]}");
      }
      previous = current;
    }
    result.append(']');
  }

  /** 从首状态完整对象和后续差量恢复全部不可变市场状态。 */
  static List<FillStagedCommitMarketStateV1> decodeHistory(Object value) {
    List<Object> encoded = CanonicalSnapshotJson.requireArray(value, "market_history");
    if (encoded.isEmpty()) {
      throw new IllegalArgumentException("market_history must not be empty");
    }
    List<FillStagedCommitMarketStateV1> result =
        new ArrayList<FillStagedCommitMarketStateV1>(encoded.size());
    Map<String, Object> current =
        deepCopyMap(CanonicalSnapshotJson.requireObject(encoded.get(0), "market delta base"));
    result.add(RuntimeFillSnapshotCodec.decodeMarketStateObject(current));
    for (int index = 1; index < encoded.size(); index++) {
      Map<String, Object> delta =
          CanonicalSnapshotJson.requireObject(encoded.get(index), "market delta");
      CanonicalSnapshotJson.requireExactKeys(delta, DELTA_KEYS, "market delta");
      List<Object> encodedChanges =
          CanonicalSnapshotJson.requireArray(delta.get("changes"), "changes");
      if (encodedChanges.isEmpty()) {
        throw new IllegalArgumentException("market delta changes must not be empty");
      }
      List<Change> changes = new ArrayList<Change>(encodedChanges.size());
      for (Object encodedChange : encodedChanges) {
        Map<String, Object> change =
            CanonicalSnapshotJson.requireObject(encodedChange, "market delta change");
        CanonicalSnapshotJson.requireExactKeys(change, CHANGE_KEYS, "market delta change");
        changes.add(
            new Change(
                CanonicalSnapshotJson.requireString(change.get("path"), "path"),
                deepCopy(change.get("value"))));
      }
      for (int changeIndex = 1; changeIndex < changes.size(); changeIndex++) {
        if (CHANGE_ORDER.compare(changes.get(changeIndex - 1), changes.get(changeIndex)) >= 0) {
          throw new IllegalArgumentException("market delta changes are not strictly sorted");
        }
      }
      for (Change change : changes) {
        current = apply(current, change.path(), change.value());
      }
      result.add(RuntimeFillSnapshotCodec.decodeMarketStateObject(current));
    }
    return Collections.unmodifiableList(result);
  }

  private static List<Change> diff(Object previous, Object current) {
    List<Change> changes = new ArrayList<Change>();
    collectDiff(previous, current, "", changes);
    Collections.sort(changes, CHANGE_ORDER);
    return changes;
  }

  private static void collectDiff(
      Object previous, Object current, String path, List<Change> changes) {
    if (previous instanceof Map && current instanceof Map) {
      Map<String, Object> before = StrictJson.asObject(previous);
      Map<String, Object> after = StrictJson.asObject(current);
      if (!before.keySet().equals(after.keySet())) {
        changes.add(new Change(path, deepCopy(after)));
        return;
      }
      Set<String> keys = new TreeSet<String>(before.keySet());
      for (String key : keys) {
        collectDiff(before.get(key), after.get(key), childPath(path, key), changes);
      }
      return;
    }
    if (previous instanceof List && current instanceof List) {
      List<Object> before = StrictJson.asArray(previous);
      List<Object> after = StrictJson.asArray(current);
      if (before.size() != after.size()) {
        changes.add(new Change(path, deepCopy(after)));
        return;
      }
      for (int index = 0; index < before.size(); index++) {
        collectDiff(
            before.get(index), after.get(index), childPath(path, Integer.toString(index)), changes);
      }
      return;
    }
    if (!Objects.equals(previous, current)) {
      changes.add(new Change(path, deepCopy(current)));
    }
  }

  private static Map<String, Object> apply(Map<String, Object> root, String path, Object value) {
    if (path.isEmpty()) {
      return deepCopyMap(CanonicalSnapshotJson.requireObject(value, "market delta root"));
    }
    String[] segments = path.split("/", -1);
    Object current = root;
    for (int index = 0; index < segments.length - 1; index++) {
      String segment = segments[index];
      if (segment.isEmpty()) {
        throw new IllegalArgumentException("market delta path contains an empty segment");
      }
      if (current instanceof Map) {
        Map<String, Object> object = StrictJson.asObject(current);
        if (!object.containsKey(segment)) {
          throw new IllegalArgumentException("market delta path is missing: " + path);
        }
        current = object.get(segment);
      } else if (current instanceof List) {
        List<Object> array = StrictJson.asArray(current);
        current = array.get(parseIndex(segment, array.size(), path));
      } else {
        throw new IllegalArgumentException("market delta path traverses a scalar: " + path);
      }
    }
    String leaf = segments[segments.length - 1];
    if (leaf.isEmpty()) {
      throw new IllegalArgumentException("market delta path contains an empty segment");
    }
    if (current instanceof Map) {
      Map<String, Object> object = StrictJson.asObject(current);
      if (!object.containsKey(leaf)) {
        throw new IllegalArgumentException("market delta leaf is missing: " + path);
      }
      object.put(leaf, deepCopy(value));
    } else if (current instanceof List) {
      List<Object> array = StrictJson.asArray(current);
      array.set(parseIndex(leaf, array.size(), path), deepCopy(value));
    } else {
      throw new IllegalArgumentException("market delta leaf parent is a scalar: " + path);
    }
    return root;
  }

  private static int parseIndex(String value, int size, String path) {
    if (value.isEmpty() || (value.length() > 1 && value.charAt(0) == '0')) {
      throw new IllegalArgumentException("market delta array index is not canonical: " + path);
    }
    int index;
    try {
      index = Integer.parseInt(value);
    } catch (NumberFormatException failure) {
      throw new IllegalArgumentException("market delta array index is invalid: " + path, failure);
    }
    if (index < 0 || index >= size) {
      throw new IllegalArgumentException("market delta array index is outside range: " + path);
    }
    return index;
  }

  private static String childPath(String path, String segment) {
    if (!segment.isEmpty()
        && segment.indexOf('/') < 0
        && !segment.equals(".")
        && !segment.equals("..")
        && (segment.length() == 1 || segment.charAt(0) != '0' || !isDigits(segment))) {
      return path.isEmpty() ? segment : path + "/" + segment;
    }
    throw new IllegalArgumentException("market delta path segment is not canonical: " + segment);
  }

  private static boolean isDigits(String value) {
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < '0' || character > '9') {
        return false;
      }
    }
    return true;
  }

  private static void appendValue(StringBuilder result, Object value) {
    if (value == null) {
      result.append("null");
    } else if (value instanceof String) {
      CanonicalSnapshotJson.appendStringValue(result, (String) value);
    } else if (value instanceof Long) {
      result.append(((Long) value).longValue());
    } else if (value instanceof Boolean) {
      result.append(((Boolean) value).booleanValue() ? "true" : "false");
    } else if (value instanceof List) {
      result.append('[');
      boolean first = true;
      for (Object element : StrictJson.asArray(value)) {
        if (!first) {
          result.append(',');
        }
        appendValue(result, element);
        first = false;
      }
      result.append(']');
    } else if (value instanceof Map) {
      result.append('{');
      boolean first = true;
      for (Map.Entry<String, Object> entry : StrictJson.asObject(value).entrySet()) {
        CanonicalSnapshotJson.appendKey(result, entry.getKey(), first);
        appendValue(result, entry.getValue());
        first = false;
      }
      result.append('}');
    } else {
      throw new IllegalArgumentException(
          "unsupported market delta value type: " + value.getClass().getName());
    }
  }

  private static Object deepCopy(Object value) {
    if (value instanceof Map) {
      return deepCopyMap(StrictJson.asObject(value));
    }
    if (value instanceof List) {
      List<Object> source = StrictJson.asArray(value);
      List<Object> copied = new ArrayList<Object>(source.size());
      for (Object element : source) {
        copied.add(deepCopy(element));
      }
      return copied;
    }
    if (value == null
        || value instanceof String
        || value instanceof Long
        || value instanceof Boolean) {
      return value;
    }
    throw new IllegalArgumentException(
        "unsupported market delta value type: " + value.getClass().getName());
  }

  private static Map<String, Object> deepCopyMap(Map<String, Object> source) {
    Map<String, Object> copied = new LinkedHashMap<String, Object>();
    for (Map.Entry<String, Object> entry : source.entrySet()) {
      copied.put(entry.getKey(), deepCopy(entry.getValue()));
    }
    return copied;
  }

  private static final class Change {
    private final String path;
    private final Object value;

    private Change(String path, Object value) {
      this.path = Objects.requireNonNull(path, "path");
      this.value = value;
    }

    private String path() {
      return path;
    }

    private Object value() {
      return value;
    }
  }
}
