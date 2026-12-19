/*
 * 职责：向交易终端提供不依赖 nativebridge 类型的只读指数水平视图。
 * 边界：只读；不得创建指数市场、提交订单、推进时钟或修改账户状态。
 * 失败语义：缺少权威读取时返回空，调用方不得补造指数值或缺失成分。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

/** 终端指数水平窄端口。 */
@FunctionalInterface
public interface IndexLevelUiProvider {
  /** 最多展示和读取的指数数量，与产品目录软预算上限保持独立。 */
  int MAX_INDEX_LEVELS = 128;

  /**
   * 读取一次当前已提交指数水平。
   *
   * @return 权威指数目录存在时的不可变视图
   */
  Optional<IndexLevelUiViewV1> read();

  /** 一次指数水平读取的不可变 UI 视图。 */
  final class IndexLevelUiViewV1 {
    private static final Comparator<IndexLevelV1> INDEX_ORDER =
        Comparator.comparing(IndexLevelV1::indexId);

    private final long authoritySequence;
    private final String catalogStateHash;
    private final long gameDay;
    private final List<IndexLevelV1> indices;

    /** 创建经过排序、去重和状态耦合校验的视图。 */
    public IndexLevelUiViewV1(
        long authoritySequence, String catalogStateHash, long gameDay, List<IndexLevelV1> indices) {
      if (authoritySequence < 0L || gameDay < 0L) {
        throw new IllegalArgumentException("index level counters must be non-negative");
      }
      this.authoritySequence = authoritySequence;
      this.catalogStateHash = requireHash(catalogStateHash, "catalogStateHash");
      this.gameDay = gameDay;
      List<IndexLevelV1> copied =
          new ArrayList<IndexLevelV1>(Objects.requireNonNull(indices, "indices"));
      if (copied.size() > MAX_INDEX_LEVELS) {
        throw new IllegalArgumentException("too many index levels");
      }
      Set<String> identities = new HashSet<String>();
      for (IndexLevelV1 index : copied) {
        if (!identities.add(Objects.requireNonNull(index, "index").indexId())) {
          throw new IllegalArgumentException("duplicate index level identity");
        }
      }
      Collections.sort(copied, INDEX_ORDER);
      this.indices = Collections.unmodifiableList(copied);
    }

    /** 返回读取时绑定的权威 sequence。 */
    public long authoritySequence() {
      return authoritySequence;
    }

    /** 返回产品目录状态哈希。 */
    public String catalogStateHash() {
      return catalogStateHash;
    }

    /** 返回指数水平计算游戏日。 */
    public long gameDay() {
      return gameDay;
    }

    /** 返回按 indexId 排序的指数水平。 */
    public List<IndexLevelV1> indices() {
      return indices;
    }
  }

  /** 单个指数水平或明确的不可用状态。 */
  final class IndexLevelV1 {
    private final String indexId;
    private final Kind kind;
    private final Status status;
    private final OptionalLong levelRaw;
    private final List<String> missingComponentIds;

    /** 创建状态与水平严格耦合的指数值。 */
    public IndexLevelV1(
        String indexId,
        Kind kind,
        Status status,
        OptionalLong levelRaw,
        List<String> missingComponentIds) {
      this.indexId = requireText(indexId, "indexId");
      this.kind = Objects.requireNonNull(kind, "kind");
      this.status = Objects.requireNonNull(status, "status");
      this.levelRaw = Objects.requireNonNull(levelRaw, "levelRaw");
      List<String> copied =
          new ArrayList<String>(Objects.requireNonNull(missingComponentIds, "missingComponentIds"));
      Set<String> unique = new HashSet<String>();
      for (String missing : copied) {
        String checked = requireText(missing, "missingComponentId");
        if (!unique.add(checked)) {
          throw new IllegalArgumentException("missing component identity is duplicated");
        }
      }
      Collections.sort(copied);
      this.missingComponentIds = Collections.unmodifiableList(copied);
      if (status == Status.AVAILABLE) {
        if (!levelRaw.isPresent() || levelRaw.getAsLong() <= 0L || !copied.isEmpty()) {
          throw new IllegalArgumentException("available index must have one positive level");
        }
      } else if (levelRaw.isPresent() || copied.isEmpty()) {
        throw new IllegalArgumentException(
            "unavailable index must omit its level and name missing components");
      }
    }

    /** 返回指数身份。 */
    public String indexId() {
      return indexId;
    }

    /** 返回指数类别。 */
    public Kind kind() {
      return kind;
    }

    /** 返回可用性。 */
    public Status status() {
      return status;
    }

    /** 返回可选指数水平原始价格。 */
    public OptionalLong levelRaw() {
      return levelRaw;
    }

    /** 返回缺失成分身份。 */
    public List<String> missingComponentIds() {
      return missingComponentIds;
    }
  }

  /** 产品目录指数类别。 */
  enum Kind {
    COMPOSITE,
    INDUSTRY,
    FACTION_READ_ONLY
  }

  /** 指数水平可用性。 */
  enum Status {
    AVAILABLE,
    UNAVAILABLE
  }

  /** 校验稳定文本。 */
  static String requireText(String value, String name) {
    Objects.requireNonNull(value, name);
    String checked = value.trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(name + " must not be empty");
    }
    return checked;
  }

  /** 校验小写 SHA-256 文本。 */
  static String requireHash(String value, String name) {
    String checked = requireText(value, name);
    if (checked.length() != 64) {
      throw new IllegalArgumentException(name + " must be a SHA-256 value");
    }
    for (int index = 0; index < checked.length(); index++) {
      char current = checked.charAt(index);
      if (!((current >= '0' && current <= '9') || (current >= 'a' && current <= 'f'))) {
        throw new IllegalArgumentException(name + " must be lower-case hexadecimal");
      }
    }
    return checked;
  }
}
