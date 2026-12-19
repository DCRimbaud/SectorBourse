/*
 * 职责：提供根元数据、规范日志和受保护 Map 等 Stage 1 集成夹具。
 * 边界：只生成内存夹具，不处理 v3 文本；GuardedStorage 记录写入并拒绝旧版状态键，防止只读证据被伪装成迁移。
 * 最近修改：2026-12-19
 */
package org.sectorbourse.integration;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.sectorbourse.adapters.persistence.memory.SectorBourseJournalCodec;
import org.sectorbourse.contracts.journal.SectorBourseJournalSnapshotV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.opening.OpeningBalanceIntentJournalSnapshotV1;
import org.sectorbourse.contracts.persistence.CompatibilitySeal;
import org.sectorbourse.contracts.persistence.DiagnosticsSummary;
import org.sectorbourse.contracts.persistence.EconomySampleSeal;
import org.sectorbourse.contracts.persistence.RiskPolicy;
import org.sectorbourse.contracts.persistence.RootMetadata;
import org.sectorbourse.contracts.persistence.StateStore;
import org.sectorbourse.contracts.wallet.MandatoryObligationsPort;
import org.sectorbourse.contracts.wallet.WalletSagaPortException;

/**
 * 不依赖文件系统或游戏进程的确定性 Stage 1 集成夹具。
 *
 * <p>提供根元数据、规范日志、受保护 Map 和零强制义务桩；受保护 Map 会记录每次写入并拒绝旧版状态键，确保离线往返不会把只读证据伪装成生产迁移。
 */
final class Stage1IntegrationFixtures {
  /** 钱包、账本和快照共用的稳定账户身份。 */
  static final String ACCOUNT_ID = "player-fleet-stage1";

  /** 命令、日志和快照共用的稳定钱包意图身份。 */
  static final String WALLET_INTENT_ID = "wallet-stage1-intent";

  /** 集成保存往返使用的稳定保存尝试身份。 */
  static final String SAVE_ATTEMPT_ID = "stage1-integration-save";

  /** 测试根元数据使用的稳定 lineage 身份。 */
  static final String LINEAGE_ID = "stage1-integration-lineage";

  /** 测试根元数据使用的稳定 branch 身份。 */
  static final String BRANCH_ID = "stage1-integration-branch";

  /** 测试元数据和规范日志 part 共用的稳定期初基准。 */
  static final String OPENING_BASIS_ID = "stage1-integration-opening";

  /** 阻止实例化无状态夹具持有类。 */
  private Stage1IntegrationFixtures() {}

  /**
   * 为一次 Stage 1 集成保存创建确定性根元数据。
   *
   * @param gameDay 保存状态表示的非负游戏日
   * @return 不可变根元数据
   */
  static RootMetadata metadata(long gameDay) {
    Map<String, Integer> extensionSchema = new TreeMap<String, Integer>();
    extensionSchema.put("compatibility", Integer.valueOf(1));
    extensionSchema.put("diagnostics", Integer.valueOf(1));
    extensionSchema.put("economy_sample", Integer.valueOf(1));
    return new RootMetadata(
        "0.1.0-stage1",
        LINEAGE_ID,
        BRANCH_ID,
        OPENING_BASIS_ID,
        extensionSchema,
        new CompatibilitySeal(
            1,
            "C1",
            "0.98a-RC8",
            sha256("stage1-environment"),
            sha256("stage1-mod-order"),
            sha256("stage1-settings")),
        new RiskPolicy("risk-v1", 10, false),
        new EconomySampleSeal("economy-stage1", gameDay, sha256("stage1-economy")),
        new DiagnosticsSummary(1, "diagnostics-stage1", sha256("stage1-diagnostics"), gameDay),
        gameDay);
  }

  /**
   * 返回绑定 Stage 1 期初基准的规范空日志。
   *
   * @return 精确规范日志文本
   */
  static String journalText() {
    return SectorBourseJournalCodec.encode(
        new SectorBourseJournalSnapshotV1(
            new OpeningBalanceIntentJournalSnapshotV1(
                OPENING_BASIS_ID, java.util.Collections.emptyList())));
  }

  /**
   * 创建记录写入键并拒绝任何旧版状态键写入的内存 Map。
   *
   * @return 空受保护存储
   */
  static GuardedStorage guardedStorage() {
    return new GuardedStorage();
  }

  /**
   * 返回 Stage 1 钱包命令使用的定点金额。
   *
   * @param wholeCredits 整信用点数量
   * @return 定点金额
   */
  static Money credits(long wholeCredits) {
    return Money.ofCredits(wholeCredits);
  }

  /**
   * 创建零强制义务夹具，并拒绝读取其他账户。
   *
   * @return 无状态义务夹具
   */
  static MandatoryObligationsPort zeroObligations() {
    return new ZeroObligations();
  }

  /**
   * 为元数据封印计算带前缀的小写 SHA-256。
   *
   * @param text 精确 UTF-8 输入
   * @return 带规范 {@code sha256:} 前缀的摘要
   */
  static String sha256(String text) {
    Objects.requireNonNull(text, "text");
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
      StringBuilder result = new StringBuilder("sha256:");
      for (byte value : digest) {
        result.append(Character.forDigit((value >>> 4) & 0x0f, 16));
        result.append(Character.forDigit(value & 0x0f, 16));
      }
      return result.toString();
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  /** 用于证明集成流程绝不写入旧版键的确定性 Map 包装。 */
  static final class GuardedStorage extends AbstractMap<String, String> {
    /** 唯一后端 Map。 */
    private final Map<String, String> delegate = new LinkedHashMap<String, String>();

    /** 传给 {@link #put(String, String)} 的每个键。 */
    private final List<String> attemptedKeys = new ArrayList<String>();

    /** 创建空受保护存储。 */
    private GuardedStorage() {}

    /**
     * 写入一个非旧版键；遇到禁止的旧版键写入时立即失败。
     *
     * @param key 存储键
     * @param value 精确存储值
     * @return 原值
     */
    @Override
    public String put(String key, String value) {
      attemptedKeys.add(Objects.requireNonNull(key, "key"));
      if (StateStore.LEGACY_STATE_KEY.equals(key)) {
        throw new IllegalArgumentException("Stage 1 integration must not write the legacy key");
      }
      return delegate.put(key, Objects.requireNonNull(value, "value"));
    }

    /**
     * 返回所有尝试写入键的不可变快照。
     *
     * @return 按调用顺序排列的尝试键
     */
    List<String> attemptedKeys() {
      return java.util.Collections.unmodifiableList(new ArrayList<String>(attemptedKeys));
    }

    /**
     * 判断是否有操作尝试写入旧版键。
     *
     * @return 尝试过禁止写入时返回 {@code true}
     */
    boolean attemptedLegacyWrite() {
      return attemptedKeys.contains(StateStore.LEGACY_STATE_KEY);
    }

    @Override
    public Set<Entry<String, String>> entrySet() {
      return delegate.entrySet();
    }
  }

  /** 仅接受集成账户读取的零强制义务夹具。 */
  private static final class ZeroObligations implements MandatoryObligationsPort {
    @Override
    public Money unfundedMandatoryObligation(String accountId) throws WalletSagaPortException {
      if (!ACCOUNT_ID.equals(accountId)) {
        throw new WalletSagaPortException("Unexpected account in zero-obligation fixture");
      }
      return Money.zero();
    }
  }
}
