/*
 * 职责：构建并解码 Stage 1 六域规范扁平 JSON 测试摘要，交叉核对 Rust 冻结的预检向量、账本和钱包意图。
 * 边界：不是生产 codec；严格拒绝重复键、非规范字段顺序、schema 漂移、缺失域和非 ASCII 测试字符串。
 * 最近修改：2026-12-19
 */
package org.sectorbourse.integration;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.wallet.WalletIntent;
import org.sectorbourse.modules.accounting.LedgerSnapshot;

/**
 * 仅用于组合一个 Stage 1 StateStore generation 的规范测试摘要。
 *
 * <p>这里不是生产存档协议。每个域 part 都是只含可见 ASCII 字符串的严格扁平 JSON；校验会重新解析精确 part 文本，并与 Rust
 * 冻结的预检向量、账户账本快照和持久钱包意图交叉核对。字段顺序、重复键、schema、缺失域和非规范编码必须 fail closed，避免测试夹具自身掩盖序列化漂移。
 */
final class Stage1PersistenceSnapshot {
  /** 六份确定性集成 part 使用的规范 schema。 */
  private static final String MARKET_SCHEMA = "stage1.market.v1";

  private static final String ACCOUNTS_SCHEMA = "stage1.accounts.v1";
  private static final String COMPANIES_SCHEMA = "stage1.companies.v1";
  private static final String CORPORATE_SCHEMA = "stage1.corporate.v1";
  private static final String HISTORY_SCHEMA = "stage1.history.v1";

  /** 阻止实例化无状态快照辅助类。 */
  private Stage1PersistenceSnapshot() {}

  /**
   * 从已提交 Stage 1 证据构建精确 part 文本。
   *
   * @param preview Rust 冻结的成功预检向量
   * @param ledger 已提交的账户分区账本快照
   * @param intent 已完成持久钱包意图
   * @return 包含所有 generation 域的不可变 Map
   */
  static Map<GenerationDomain, String> create(
      Stage1LegacyImportVector preview, LedgerSnapshot ledger, WalletIntent intent) {
    Objects.requireNonNull(preview, "preview");
    Objects.requireNonNull(ledger, "ledger");
    Objects.requireNonNull(intent, "intent");
    String sourceHash = preview.sourceHash();

    EnumMap<GenerationDomain, String> parts =
        new EnumMap<GenerationDomain, String>(GenerationDomain.class);
    parts.put(
        GenerationDomain.MARKET,
        encode(
            fields(
                "schema",
                MARKET_SCHEMA,
                "gameDay",
                Integer.toString(preview.day()),
                "legacySeed",
                Long.toString(preview.seed()),
                "legacyMoment",
                Long.toString(preview.moment()),
                "sourceHash",
                sourceHash)));
    parts.put(
        GenerationDomain.ACCOUNTS,
        encode(
            fields(
                "schema",
                ACCOUNTS_SCHEMA,
                "accountId",
                ledger.accountId(),
                "ledgerHash",
                ledger.ledgerHash(),
                "transactionCount",
                Integer.toString(ledger.transactionCount()),
                "latestTick",
                ledger.lastTick().isPresent()
                    ? Long.toString(ledger.lastTick().getAsLong())
                    : "none",
                "cashFreeMinorUnits",
                Long.toString(
                    ledger
                        .accountProjection()
                        .balanceOf(AccountCode.CASH_FREE)
                        .netDebit()
                        .minorUnits()),
                "externalFleetMinorUnits",
                Long.toString(
                    ledger
                        .accountProjection()
                        .balanceOf(AccountCode.EXTERNAL_FLEET)
                        .netDebit()
                        .minorUnits()))));
    parts.put(
        GenerationDomain.COMPANIES,
        encode(
            fields(
                "schema",
                COMPANIES_SCHEMA,
                "legacySourceHash",
                sourceHash,
                "legacyStatus",
                preview.status(),
                "legacyVersion",
                Integer.toString(preview.sourceVersion()),
                "legacySeed",
                Long.toString(preview.seed()),
                "legacyDay",
                Integer.toString(preview.day()),
                "legacyMoment",
                Long.toString(preview.moment()),
                "listedCount",
                Integer.toString(preview.listedCount()),
                "delistedCount",
                Integer.toString(preview.delistedCount()))));
    parts.put(
        GenerationDomain.CORPORATE,
        encode(
            fields(
                "schema",
                CORPORATE_SCHEMA,
                "companyCount",
                Integer.toString(preview.companyCount()),
                "founderPendingCount",
                Integer.toString(preview.founderPendingCount()))));
    parts.put(
        GenerationDomain.HISTORY,
        encode(
            fields(
                "schema",
                HISTORY_SCHEMA,
                "committedWalletTransactions",
                Integer.toString(ledger.transactionCount()),
                "latestTick",
                ledger.lastTick().isPresent()
                    ? Long.toString(ledger.lastTick().getAsLong())
                    : "none",
                "walletIntentId",
                intent.walletIntentId(),
                "intentAccountId",
                intent.accountId(),
                "walletState",
                intent.state().name(),
                "requestedWalletDebitMinorUnits",
                Long.toString(intent.requestedWalletDebit().minorUnits()),
                "expectedWalletDeltaMinorUnits",
                Long.toString(intent.expectedWalletDelta().minorUnits()),
                "expectedDepositMinorUnits",
                Long.toString(intent.expectedDeposit().minorUnits()),
                "preWalletBalanceMinorUnits",
                Long.toString(intent.preWalletSnapshot().balance().minorUnits()),
                "postWalletBalanceMinorUnits",
                Long.toString(intent.postWalletSnapshot().balance().minorUnits()),
                "ledgerTick",
                Long.toString(intent.ledgerTick()),
                "mode",
                intent.mode().name(),
                "repaymentIntentId",
                intent.repaymentIntentId().orElse("none"),
                "unfundedMandatoryObligationMinorUnits",
                Long.toString(intent.unfundedMandatoryObligation().minorUnits()),
                "actionId",
                intent.actionId(),
                "depositTransactionId",
                intent.depositTransactionId(),
                "debtTransactionId",
                intent.repaymentTransactionId(),
                "loanTransactionId",
                intent.loanRepaymentTransactionId(),
                "compensationId",
                intent.compensationId(),
                "observedDepositMinorUnits",
                intent.observedDelta().isPresent()
                    ? Long.toString(intent.observedDelta().get().minorUnits())
                    : "none")));
    parts.put(GenerationDomain.JOURNAL, Stage1IntegrationFixtures.journalText());
    return Collections.unmodifiableMap(parts);
  }

  /**
   * 将快照字段与当前 Stage 1 证据交叉核对。
   *
   * @param parts 精确的已加载或候选 generation part
   * @param preview 构建状态时使用的 Rust 冻结预检向量
   * @param ledger 构建状态时使用的账户账本快照
   * @param intent 构建状态时使用的已完成钱包意图
   * @return 稳定不匹配码；仅当所有摘要一致时为空
   */
  static List<String> verify(
      Map<GenerationDomain, String> parts,
      Stage1LegacyImportVector preview,
      LedgerSnapshot ledger,
      WalletIntent intent) {
    Objects.requireNonNull(parts, "parts");
    Objects.requireNonNull(preview, "preview");
    Objects.requireNonNull(ledger, "ledger");
    Objects.requireNonNull(intent, "intent");
    List<String> errors = new ArrayList<String>();
    requireParts(parts, errors);
    if (!ledger.accountId().equals(intent.accountId())) {
      errors.add("ledger-intent-account-mismatch");
    }

    Map<String, String> market = decodePart(parts, GenerationDomain.MARKET, MARKET_SCHEMA, errors);
    Map<String, String> accounts =
        decodePart(parts, GenerationDomain.ACCOUNTS, ACCOUNTS_SCHEMA, errors);
    Map<String, String> companies =
        decodePart(parts, GenerationDomain.COMPANIES, COMPANIES_SCHEMA, errors);
    Map<String, String> corporate =
        decodePart(parts, GenerationDomain.CORPORATE, CORPORATE_SCHEMA, errors);
    Map<String, String> history =
        decodePart(parts, GenerationDomain.HISTORY, HISTORY_SCHEMA, errors);

    String sourceHash = preview.sourceHash();
    if (market != null) {
      expect(errors, "market-game-day", value(market, "gameDay"), Integer.toString(preview.day()));
      expect(
          errors, "market-legacy-seed", value(market, "legacySeed"), Long.toString(preview.seed()));
      expect(
          errors,
          "market-legacy-moment",
          value(market, "legacyMoment"),
          Long.toString(preview.moment()));
      expect(errors, "market-source-hash", value(market, "sourceHash"), sourceHash);
    }
    if (companies != null) {
      expect(
          errors, "legacy-source-hash-mismatch", value(companies, "legacySourceHash"), sourceHash);
      expect(errors, "legacy-status-mismatch", value(companies, "legacyStatus"), preview.status());
      expect(
          errors,
          "legacy-version-mismatch",
          value(companies, "legacyVersion"),
          Integer.toString(preview.sourceVersion()));
      expect(
          errors,
          "legacy-seed-mismatch",
          value(companies, "legacySeed"),
          Long.toString(preview.seed()));
      expect(
          errors,
          "legacy-day-mismatch",
          value(companies, "legacyDay"),
          Integer.toString(preview.day()));
      expect(
          errors,
          "legacy-moment-mismatch",
          value(companies, "legacyMoment"),
          Long.toString(preview.moment()));
      expect(
          errors,
          "legacy-listed-count-mismatch",
          value(companies, "listedCount"),
          Integer.toString(preview.listedCount()));
      expect(
          errors,
          "legacy-delisted-count-mismatch",
          value(companies, "delistedCount"),
          Integer.toString(preview.delistedCount()));
    }
    if (accounts != null) {
      expect(errors, "ledger-account-mismatch", value(accounts, "accountId"), ledger.accountId());
      expect(errors, "ledger-hash-mismatch", value(accounts, "ledgerHash"), ledger.ledgerHash());
      expect(
          errors,
          "ledger-transaction-count-mismatch",
          value(accounts, "transactionCount"),
          Integer.toString(ledger.transactionCount()));
      expect(
          errors,
          "ledger-latest-tick-mismatch",
          value(accounts, "latestTick"),
          ledger.lastTick().isPresent() ? Long.toString(ledger.lastTick().getAsLong()) : "none");
      expect(
          errors,
          "ledger-cash-free-mismatch",
          value(accounts, "cashFreeMinorUnits"),
          Long.toString(
              ledger.accountProjection().balanceOf(AccountCode.CASH_FREE).netDebit().minorUnits()));
      expect(
          errors,
          "ledger-external-fleet-mismatch",
          value(accounts, "externalFleetMinorUnits"),
          Long.toString(
              ledger
                  .accountProjection()
                  .balanceOf(AccountCode.EXTERNAL_FLEET)
                  .netDebit()
                  .minorUnits()));
    }
    if (corporate != null) {
      expect(
          errors,
          "corporate-company-count-mismatch",
          value(corporate, "companyCount"),
          Integer.toString(preview.companyCount()));
      expect(
          errors,
          "corporate-founder-pending-count-mismatch",
          value(corporate, "founderPendingCount"),
          Integer.toString(preview.founderPendingCount()));
    }
    if (history != null) {
      expect(
          errors,
          "history-transaction-count-mismatch",
          value(history, "committedWalletTransactions"),
          Integer.toString(ledger.transactionCount()));
      expect(
          errors,
          "history-latest-tick-mismatch",
          value(history, "latestTick"),
          ledger.lastTick().isPresent() ? Long.toString(ledger.lastTick().getAsLong()) : "none");
      expect(
          errors,
          "wallet-intent-id-mismatch",
          value(history, "walletIntentId"),
          intent.walletIntentId());
      expect(
          errors,
          "wallet-intent-account-mismatch",
          value(history, "intentAccountId"),
          intent.accountId());
      expect(errors, "wallet-state-mismatch", value(history, "walletState"), intent.state().name());
      expect(
          errors,
          "wallet-requested-debit-mismatch",
          value(history, "requestedWalletDebitMinorUnits"),
          Long.toString(intent.requestedWalletDebit().minorUnits()));
      expect(
          errors,
          "wallet-expected-delta-mismatch",
          value(history, "expectedWalletDeltaMinorUnits"),
          Long.toString(intent.expectedWalletDelta().minorUnits()));
      expect(
          errors,
          "wallet-expected-deposit-mismatch",
          value(history, "expectedDepositMinorUnits"),
          Long.toString(intent.expectedDeposit().minorUnits()));
      expect(
          errors,
          "wallet-pre-balance-mismatch",
          value(history, "preWalletBalanceMinorUnits"),
          Long.toString(intent.preWalletSnapshot().balance().minorUnits()));
      expect(
          errors,
          "wallet-post-balance-mismatch",
          value(history, "postWalletBalanceMinorUnits"),
          Long.toString(intent.postWalletSnapshot().balance().minorUnits()));
      expect(
          errors,
          "wallet-ledger-tick-mismatch",
          value(history, "ledgerTick"),
          Long.toString(intent.ledgerTick()));
      expect(errors, "wallet-mode-mismatch", value(history, "mode"), intent.mode().name());
      expect(
          errors,
          "wallet-repayment-intent-id-mismatch",
          value(history, "repaymentIntentId"),
          intent.repaymentIntentId().orElse("none"));
      expect(
          errors,
          "wallet-unfunded-obligation-mismatch",
          value(history, "unfundedMandatoryObligationMinorUnits"),
          Long.toString(intent.unfundedMandatoryObligation().minorUnits()));
      expect(errors, "wallet-action-id-mismatch", value(history, "actionId"), intent.actionId());
      expect(
          errors,
          "wallet-deposit-transaction-id-mismatch",
          value(history, "depositTransactionId"),
          intent.depositTransactionId());
      expect(
          errors,
          "wallet-debt-transaction-id-mismatch",
          value(history, "debtTransactionId"),
          intent.repaymentTransactionId());
      expect(
          errors,
          "wallet-loan-transaction-id-mismatch",
          value(history, "loanTransactionId"),
          intent.loanRepaymentTransactionId());
      expect(
          errors,
          "wallet-compensation-id-mismatch",
          value(history, "compensationId"),
          intent.compensationId());
      expect(
          errors,
          "wallet-observed-deposit-mismatch",
          value(history, "observedDepositMinorUnits"),
          intent.observedDelta().isPresent()
              ? Long.toString(intent.observedDelta().get().minorUnits())
              : "none");
      LedgerTransaction depositTransaction =
          findTransaction(ledger, value(history, "depositTransactionId"));
      if (depositTransaction == null) {
        errors.add("wallet-deposit-transaction-missing");
      } else if (!depositTransaction.accountId().equals(intent.accountId())) {
        errors.add("wallet-deposit-transaction-account-mismatch");
      }
    }
    return Collections.unmodifiableList(errors);
  }

  /**
   * 从交替的键/值参数创建有序字段 Map。
   *
   * @param values 交替出现的必需字符串键和值
   * @return 有序字段 Map
   */
  private static Map<String, String> fields(String... values) {
    if (values.length == 0 || values.length % 2 != 0) {
      throw new IllegalArgumentException("Fields require alternating key/value arguments");
    }
    Map<String, String> fields = new LinkedHashMap<String, String>();
    for (int index = 0; index < values.length; index += 2) {
      String key = values[index];
      String value = values[index + 1];
      if (fields.put(
              Objects.requireNonNull(key, "field key"),
              Objects.requireNonNull(value, "field value"))
          != null) {
        throw new IllegalArgumentException("Duplicate field key: " + key);
      }
    }
    return fields;
  }

  /**
   * 编码一个规范扁平 JSON 对象。
   *
   * @param fields 有序字段 Map
   * @return 精确规范 JSON 文本
   */
  private static String encode(Map<String, String> fields) {
    Objects.requireNonNull(fields, "fields");
    StringBuilder result = new StringBuilder("{");
    boolean first = true;
    for (Map.Entry<String, String> entry : fields.entrySet()) {
      if (!first) {
        result.append(',');
      }
      appendString(result, entry.getKey());
      result.append(':');
      appendString(result, entry.getValue());
      first = false;
    }
    return result.append('}').toString();
  }

  /**
   * 追加一个不含引号和反斜杠的可见 ASCII JSON 字符串值。
   *
   * @param destination 输出 builder
   * @param value 字符串值
   */
  private static void appendString(StringBuilder destination, String value) {
    Objects.requireNonNull(value, "value");
    destination.append('"');
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x20 || character > 0x7e || character == '"' || character == '\\') {
        throw new IllegalArgumentException(
            "Stage 1 snapshot strings must be quote-free visible ASCII");
      }
      destination.append(character);
    }
    destination.append('"');
  }

  /**
   * 解码并校验一个规范扁平 JSON part。
   *
   * @param parts generation 域 part 文本
   * @param domain 请求域
   * @param schema 期望 schema 标识
   * @param errors 目标错误列表
   * @return 解码字段；解析失败时返回 {@code null}
   */
  private static Map<String, String> decodePart(
      Map<GenerationDomain, String> parts,
      GenerationDomain domain,
      String schema,
      List<String> errors) {
    String text = parts.get(domain);
    if (text == null) {
      return null;
    }
    try {
      Map<String, String> decoded = decode(text);
      if (!schema.equals(decoded.get("schema"))) {
        errors.add(domain.keySuffix() + "-schema-mismatch");
        return null;
      }
      return decoded;
    } catch (IllegalArgumentException exception) {
      errors.add(domain.keySuffix() + "-parse-invalid");
      return null;
    }
  }

  /**
   * 为冷启动重建解码一个必需测试快照 part。
   *
   * @param parts 已加载或候选 generation part
   * @param domain 必需 generation 域
   * @return 不可变解码字段
   * @throws IllegalArgumentException 域缺失或非法
   */
  static Map<String, String> decodeRequired(
      Map<GenerationDomain, String> parts, GenerationDomain domain) {
    List<String> errors = new ArrayList<String>();
    Map<String, String> decoded = decodePart(parts, domain, schemaFor(domain), errors);
    if (decoded == null || !errors.isEmpty()) {
      throw new IllegalArgumentException(
          "Cannot decode required Stage 1 fixture domain " + domain.keySuffix());
    }
    return decoded;
  }

  /**
   * 解析一个不接受转义或重复键的规范扁平 JSON 对象。
   *
   * @param text 精确 JSON 文本
   * @return 有序不可变字段
   */
  private static Map<String, String> decode(String text) {
    Objects.requireNonNull(text, "text");
    Cursor cursor = new Cursor(text);
    cursor.expect('{');
    Map<String, String> fields = new LinkedHashMap<String, String>();
    if (!cursor.peek('}')) {
      while (true) {
        String key = cursor.readString();
        cursor.expect(':');
        String value = cursor.readString();
        if (fields.put(key, value) != null) {
          throw new IllegalArgumentException("Duplicate JSON field");
        }
        if (cursor.peek('}')) {
          break;
        }
        cursor.expect(',');
      }
    }
    cursor.expect('}');
    cursor.requireEnd();
    if (!encode(fields).equals(text)) {
      throw new IllegalArgumentException("Flat JSON is not canonical");
    }
    return Collections.unmodifiableMap(fields);
  }

  /**
   * 要求 {@link GenerationDomain#isRequired()} 为真的每个域都存在。
   *
   * <p>通用 schema 允许 HISTORY 可选，但该 Stage 1 钱包恢复夹具将其视为必需证据；所有必需域和 HISTORY 都必须提供非空 part 文本。
   *
   * @param parts generation 域 part 文本
   * @param errors 目标错误列表
   */
  private static void requireParts(Map<GenerationDomain, String> parts, List<String> errors) {
    for (GenerationDomain domain : GenerationDomain.values()) {
      if ((domain.isRequired() || domain == GenerationDomain.HISTORY)
          && parts.get(domain) == null) {
        errors.add("missing-domain-" + domain.keySuffix());
      }
    }
  }

  /**
   * 比较一个字符串字段，在不等时记录稳定错误码。
   *
   * @param errors 目标错误列表
   * @param code 稳定错误码
   * @param actual 已解析实际值；缺失时为 {@code null}
   * @param expected 当前期望值；缺失时为 {@code null}
   */
  private static void expect(List<String> errors, String code, String actual, String expected) {
    if (!Objects.equals(actual, expected)) {
      errors.add(code);
    }
  }

  /**
   * 读取一个字段值，将缺失键视为无证据。
   *
   * @param fields 已解码字段
   * @param key 字段名
   * @return 存储值或 {@code null}
   */
  private static String value(Map<String, String> fields, String key) {
    return fields == null ? null : fields.get(key);
  }

  /**
   * 判断账户账本快照是否包含指定交易身份。
   *
   * @param ledger 账户账本快照
   * @param transactionId 期望交易身份
   * @return 精确身份已提交时返回对应交易，否则返回 {@code null}
   */
  private static LedgerTransaction findTransaction(LedgerSnapshot ledger, String transactionId) {
    if (transactionId == null) {
      return null;
    }
    for (LedgerTransaction transaction : ledger.transactions()) {
      if (transactionId.equals(transaction.transactionId())) {
        return transaction;
      }
    }
    return null;
  }

  /** 返回受支持测试快照域的固定 schema 标识。 */
  private static String schemaFor(GenerationDomain domain) {
    switch (domain) {
      case MARKET:
        return MARKET_SCHEMA;
      case ACCOUNTS:
        return ACCOUNTS_SCHEMA;
      case COMPANIES:
        return COMPANIES_SCHEMA;
      case CORPORATE:
        return CORPORATE_SCHEMA;
      case HISTORY:
        return HISTORY_SCHEMA;
      default:
        throw new IllegalArgumentException("Unsupported Stage 1 fixture domain: " + domain);
    }
  }

  /** 规范扁平 JSON 测试语法使用的最小游标。 */
  private static final class Cursor {
    /** 待解析源文本。 */
    private final String text;

    /** 当前从零开始的字符偏移。 */
    private int offset;

    /**
     * 在源字符串起点创建游标。
     *
     * @param text 精确源文本
     */
    private Cursor(String text) {
      this.text = text;
    }

    /**
     * 判断下一个字符是否等于期望值。
     *
     * @param expected 期望字符
     * @return 输入未结束且下一字符匹配时返回 {@code true}
     */
    private boolean peek(char expected) {
      return offset < text.length() && text.charAt(offset) == expected;
    }

    /**
     * 消费一个必需字符。
     *
     * @param expected 期望字符
     */
    private void expect(char expected) {
      if (!peek(expected)) {
        throw new IllegalArgumentException("Expected character: " + expected);
      }
      offset++;
    }

    /**
     * 读取一个不含引号和反斜杠的可见 ASCII JSON 字符串。
     *
     * @return 解码字符串值
     */
    private String readString() {
      expect('"');
      int start = offset;
      while (offset < text.length() && text.charAt(offset) != '"') {
        char character = text.charAt(offset);
        if (character < 0x20 || character > 0x7e || character == '\\') {
          throw new IllegalArgumentException("Unsupported flat JSON String character");
        }
        offset++;
      }
      if (offset >= text.length()) {
        throw new IllegalArgumentException("Unterminated flat JSON String");
      }
      String value = text.substring(start, offset);
      offset++;
      return value;
    }

    /** 要求游标消费完整源文本。 */
    private void requireEnd() {
      if (offset != text.length()) {
        throw new IllegalArgumentException("Trailing flat JSON text");
      }
    }
  }
}
