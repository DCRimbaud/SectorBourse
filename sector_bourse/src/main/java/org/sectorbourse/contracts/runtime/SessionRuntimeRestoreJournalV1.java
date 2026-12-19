// 单个核心会话运行时的不可变确定性恢复证据，存储按提交顺序排列的已接受变更命令及每个账户的终端身份哈希。
// 恢复时以相同组合输入重建运行时并重放命令，要求每个终端账户哈希全部匹配后才发布；上限为 10 万条命令、1 万个账户身份。
// 构造时校验可见 ASCII 身份与 64 位小写十六进制哈希，深拷贝并冻结集合，按带域分隔的 SHA-256 规范编码计算 journalHash。
// 仅是进程内恢复证据，不提供外部持久性，也不保证多键 Starsector 存档的原子性。

package org.sectorbourse.contracts.runtime;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.CashTradingTickCommandV1;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.persistence.GenerationId;

/**
 * 单个核心会话运行时的不可变确定性恢复证据。
 *
 * <p>日志仅存储已提交的变更命令，以及每个已知账户最终观察到的账本、持仓和 市场身份哈希。恢复过程使用相同的组合输入重建全新运行时，通过生产应用
 * 边界重放该命令序列，并要求每个终端账户哈希在发布运行时之前全部匹配。
 *
 * <p>这是语义上的进程内恢复证据。它不会使源命令列表 具备外部持久性，也不证明多键 Starsector 存档的原子性。
 */
public final class SessionRuntimeRestoreJournalV1 {
  /** 单个日志中可接受的最大命令条目数。 */
  public static final int MAX_ENTRIES = 100_000;

  /** 单个日志中可接受的最大终端账户身份数。 */
  public static final int MAX_ACCOUNT_IDENTITIES = 10_000;

  /** 单个编码日志的最大规范 Java 字符大小。 */
  public static final int MAX_CANONICAL_JAVA_CHARS = 4 * 1024 * 1024;

  private static final String HASH_DOMAIN = "SECTOR_BOURSE_SESSION_RUNTIME_RESTORE_JOURNAL_V1";

  private final String runtimeId;
  private final GenerationId generationId;
  private final String compositionHash;
  private final List<SessionRuntimeRestoreJournalEntryV1> entries;
  private final Map<String, String> accountIdentityHashes;
  private final String journalHash;

  /**
   * 创建一个完整的恢复日志。
   *
   * @param runtimeId 可见 ASCII 运行时身份
   * @param generationId 持久代际围栏
   * @param compositionHash 规范运行时组合哈希
   * @param entries 按提交顺序排列的已接受变更命令
   * @param accountIdentityHashes 每个已知账户的最终快照身份哈希
   * @throws NullPointerException 如果必需参数或集合元素为 {@code null}
   * @throws IllegalArgumentException 如果身份、哈希或账户键无效
   */
  public SessionRuntimeRestoreJournalV1(
      String runtimeId,
      GenerationId generationId,
      String compositionHash,
      List<SessionRuntimeRestoreJournalEntryV1> entries,
      Map<String, String> accountIdentityHashes) {
    this.runtimeId = requireIdentifier(runtimeId, "runtimeId", 128);
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.compositionHash = requireSha256(compositionHash, "compositionHash");
    Objects.requireNonNull(entries, "entries");
    if (entries.size() > MAX_ENTRIES) {
      throw new IllegalArgumentException("restore journal has too many entries");
    }
    List<SessionRuntimeRestoreJournalEntryV1> copiedEntries =
        new ArrayList<SessionRuntimeRestoreJournalEntryV1>(entries.size());
    for (SessionRuntimeRestoreJournalEntryV1 entry : entries) {
      copiedEntries.add(Objects.requireNonNull(entry, "entry"));
    }
    this.entries = Collections.unmodifiableList(copiedEntries);
    Objects.requireNonNull(accountIdentityHashes, "accountIdentityHashes");
    if (accountIdentityHashes.size() > MAX_ACCOUNT_IDENTITIES) {
      throw new IllegalArgumentException("restore journal has too many account identities");
    }
    Map<String, String> copiedIdentities = new TreeMap<String, String>();
    for (Map.Entry<String, String> entry : accountIdentityHashes.entrySet()) {
      String accountId = requireIdentifier(entry.getKey(), "accountId", 64);
      String identityHash = requireSha256(entry.getValue(), "accountIdentityHash");
      copiedIdentities.put(accountId, identityHash);
    }
    this.accountIdentityHashes = Collections.unmodifiableMap(copiedIdentities);
    this.journalHash =
        computeHash(
            this.runtimeId,
            this.generationId,
            this.compositionHash,
            this.entries,
            this.accountIdentityHashes);
  }

  /**
   * 返回可见的运行时身份。
   *
   * @return 可见 ASCII 运行时 ID
   */
  public String runtimeId() {
    return runtimeId;
  }

  /**
   * 返回持久代际围栏。
   *
   * @return 代际身份
   */
  public GenerationId generationId() {
    return generationId;
  }

  /**
   * 返回精确的运行时组合哈希。
   *
   * @return 小写 SHA-256 摘要
   */
  public String compositionHash() {
    return compositionHash;
  }

  /**
   * 返回按提交顺序排列的已接受命令序列。
   *
   * @return 不可修改的命令条目
   */
  public List<SessionRuntimeRestoreJournalEntryV1> entries() {
    return entries;
  }

  /**
   * 返回每个已知账户的终端快照身份哈希。
   *
   * @return 不可修改的账户 ID 到身份哈希的映射
   */
  public Map<String, String> accountIdentityHashes() {
    return accountIdentityHashes;
  }

  /**
   * 返回所有日志字段的规范摘要。
   *
   * @return 小写 SHA-256 摘要
   */
  public String journalHash() {
    return journalHash;
  }

  /** 比较所有日志字段及规范日志哈希。 */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof SessionRuntimeRestoreJournalV1)) {
      return false;
    }
    SessionRuntimeRestoreJournalV1 that = (SessionRuntimeRestoreJournalV1) other;
    return runtimeId.equals(that.runtimeId)
        && generationId.equals(that.generationId)
        && compositionHash.equals(that.compositionHash)
        && entries.equals(that.entries)
        && accountIdentityHashes.equals(that.accountIdentityHashes)
        && journalHash.equals(that.journalHash);
  }

  /** 返回与 {@link #equals(Object)} 一致的哈希。 */
  @Override
  public int hashCode() {
    return Objects.hash(
        runtimeId, generationId, compositionHash, entries, accountIdentityHashes, journalHash);
  }

  private static String computeHash(
      String runtimeId,
      GenerationId generationId,
      String compositionHash,
      List<SessionRuntimeRestoreJournalEntryV1> entries,
      Map<String, String> accountIdentityHashes) {
    List<String> fields = new ArrayList<String>();
    fields.add(runtimeId);
    fields.add(generationId.value());
    fields.add(compositionHash);
    fields.add(Integer.toString(entries.size()));
    for (SessionRuntimeRestoreJournalEntryV1 entry : entries) {
      appendEntry(fields, entry);
    }
    fields.add(Integer.toString(accountIdentityHashes.size()));
    for (Map.Entry<String, String> identity : accountIdentityHashes.entrySet()) {
      fields.add(identity.getKey());
      fields.add(identity.getValue());
    }
    return sha256(fields.toArray(new String[fields.size()]));
  }

  private static void appendEntry(List<String> fields, SessionRuntimeRestoreJournalEntryV1 entry) {
    fields.add(entry.kind().name());
    switch (entry.kind()) {
      case SUBMIT:
        appendSubmission(fields, entry.submissionCommand().get());
        return;
      case CANCEL:
        appendCancellation(fields, entry.cancellationCommand().get());
        return;
      case PROCESS_TICK:
        appendProcessing(fields, entry.processingCommand().get());
        return;
      case ADVANCE_MARKET_TICK:
        fields.add(Long.toString(entry.marketAdvanceTick().getAsLong()));
        if (entry.marketAdvanceAll()) {
          fields.add("ALL");
          fields.add("");
        } else if (entry.marketAdvanceInstrumentId().isPresent()) {
          fields.add("INSTRUMENT");
          fields.add(entry.marketAdvanceInstrumentId().get());
        }
        return;
      case CLOSE_MARKET_DAY:
        fields.add(Long.toString(entry.marketDayId().getAsLong()));
        return;
      case OPEN_MARKET_DAY:
        fields.add(Long.toString(entry.marketDayId().getAsLong()));
        fields.add(entry.marketDayOpenBundleHash().get());
        return;
      default:
        throw new AssertionError("unreachable journal entry kind");
    }
  }

  private static void appendSubmission(List<String> fields, OrderSubmissionCommandV1 command) {
    fields.add(command.accountId());
    fields.add(command.instrumentId());
    fields.add(command.orderType().name());
    fields.add(command.side().name());
    fields.add(Long.toString(command.requestedQuantity().units()));
    fields.add(optionalPrice(command.limitPrice().orElse(null)));
    fields.add(optionalPrice(command.triggerPrice().orElse(null)));
    fields.add(optionalRate(command.protectionBps().orElse(null)));
    fields.add(command.timeInForce().name());
    fields.add(command.generationId().value());
    fields.add(command.idempotencyKey());
    fields.add(Long.toString(command.createdMoment()));
    fields.add(Long.toString(command.globalSequenceNo()));
    if (!command
        .marginLeverage()
        .equals(org.sectorbourse.contracts.order.MarginLeverageV1.defaults())) {
      fields.add("margin-leverage");
      fields.add(Integer.toString(command.marginLeverage().halfUnits()));
    }
  }

  private static void appendCancellation(List<String> fields, OrderCancelCommandV1 command) {
    fields.add(command.accountId());
    fields.add(command.orderId());
    fields.add(Long.toString(command.expectedVersion()));
    fields.add(command.targetStatus().name());
    fields.add(command.reasonCode().name());
    fields.add(Long.toString(command.tick()));
    fields.add(command.generationId().value());
    fields.add(command.idempotencyKey());
    fields.add(Long.toString(command.globalSequenceNo()));
  }

  private static void appendProcessing(List<String> fields, CashTradingTickCommandV1 command) {
    fields.add(command.accountId());
    fields.add(command.orderId());
    fields.add(Long.toString(command.expectedOrderVersion()));
    fields.add(command.generationId().value());
    fields.add(Long.toString(command.expectedLedgerVersion()));
    fields.add(Long.toString(command.dayId()));
    fields.add(Long.toString(command.tick()));
    fields.add(command.dayTickFence().name());
    fields.add(Long.toString(command.tickBudgetRemaining().units()));
    fields.add(Long.toString(command.dayBudgetRemaining().units()));
    fields.add(Long.toString(command.lotSize().units()));
    fields.add(command.participantLiquidityInputHash());
    fields.add(command.marketBaseSnapshotHash());
    fields.add(command.transactionId());
    fields.add(command.transactionIdempotencyKey());
    fields.add(command.fillId());
    fields.add(Long.toString(command.globalSequenceNo()));
  }

  private static String optionalPrice(Price value) {
    return value == null ? "N" : Long.toString(value.raw());
  }

  private static String optionalRate(RateBps value) {
    return value == null ? "N" : Long.toString(value.minorUnits());
  }

  private static String sha256(String... values) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      update(digest, HASH_DOMAIN);
      for (String value : values) {
        update(digest, value);
      }
      byte[] bytes = digest.digest();
      char[] output = new char[bytes.length * 2];
      for (int index = 0; index < bytes.length; index++) {
        int value = bytes[index] & 0xff;
        output[index * 2] = Character.forDigit(value >>> 4, 16);
        output[index * 2 + 1] = Character.forDigit(value & 0x0f, 16);
      }
      return new String(output);
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  private static void update(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }

  private static String requireIdentifier(String value, String label, int maximumLength) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty() || value.length() > maximumLength) {
      throw new IllegalArgumentException(label + " length is invalid");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        throw new IllegalArgumentException(label + " must be visible ASCII without spaces");
      }
    }
    return value;
  }

  private static String requireSha256(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.length() != 64) {
      throw new IllegalArgumentException(label + " must contain 64 lower-case hexadecimal digits");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
        throw new IllegalArgumentException(
            label + " must contain 64 lower-case hexadecimal digits");
      }
    }
    return value;
  }
}
