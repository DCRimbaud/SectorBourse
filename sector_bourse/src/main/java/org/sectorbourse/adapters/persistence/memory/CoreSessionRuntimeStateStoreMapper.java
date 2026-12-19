/*
 * 文件职责：在跨所有者运行时快照与六个规范代际域之间转换，统一兼容 MARKET v1-v5。
 * 关键契约：MARKET、ACCOUNTS、CORPORATE、JOURNAL、HISTORY 等 part 必须属于同一 generation 并完整闭合。
 * 输入输出：不可变 runtime 快照与同代域文本 map 双向映射。
 * 失败语义：任一域缺失、跨域身份不一致或子 codec 失败时 fail closed，不构造半快照。
 * 最近修改：2026-12-12。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSealedSnapshotV1;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeAccountsPersistenceSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSealedMigrationV1;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSealedPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSealedSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeLedgerSnapshotV1;

/**
 * 将跨 owner 运行时快照映射到规范 StateStore 代际域。
 *
 * <p>MARKET 保存成交市场历史与记录；ACCOUNTS 保存运行时身份、预占策略、持仓和订单； CORPORATE 原子保存终止事件与执行状态；JOURNAL
 * 保存已提交账本交易。历史域兼容旧规范占位，也可携带经过摘要绑定的 Rust 实时运行时过渡载体；真实 Rust JSON 闭包仍由原生所有者验证。
 */
public final class CoreSessionRuntimeStateStoreMapper {
  private CoreSessionRuntimeStateStoreMapper() {}

  /**
   * 将旧 v1-v4 完整 MARKET 文本迁移为 sealed v5 的只读预览。
   *
   * <p>源文本经对应旧版本严格解码，目标同时生成展开和最终编码文本，并把最终文本重新解码为 sealed portfolio 与内存目标等值核对。本方法不写
   * StateStore，也不修改源文本或活动根。
   *
   * @param marketPartText 精确旧 MARKET 域文本，可为单市场旧格式或多 lane portfolio v1-v4
   * @param ledger 同代完整账本快照，供事务引用解析
   * @param retainedStatesPerLane 每个 lane 保留的近期完整市场状态数
   * @return 带计数、哈希和 v5 目标文本的不可变迁移预览
   * @throws IllegalArgumentException 源已为 v5、版本不支持、账本引用缺失或目标回读不一致时抛出
   */
  public static RuntimeFillPortfolioSealedMigrationV1 previewSealedMarketMigration(
      String marketPartText, RuntimeLedgerSnapshotV1 ledger, int retainedStatesPerLane) {
    Objects.requireNonNull(marketPartText, "marketPartText");
    Objects.requireNonNull(ledger, "ledger");
    if (retainedStatesPerLane < 1) {
      throw new IllegalArgumentException("retainedStatesPerLane must be positive");
    }
    Map<String, Object> sourceRoot = StrictJson.parseObject(marketPartText);
    int sourceEncodingVersion =
        CanonicalSnapshotJson.requireInt(
            sourceRoot.get("canonical_encoding_version"), "canonical_encoding_version");
    if (sourceEncodingVersion < 1 || sourceEncodingVersion > 4) {
      throw new IllegalArgumentException(
          "sealed market migration requires a complete v1-v4 source");
    }
    boolean sourceCompressed = sourceRoot.containsKey("payload");
    RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex =
        RuntimeLedgerSnapshotCodec.indexTransactions(ledger);
    RuntimeFillPortfolioSnapshotV1 full = decodeMarketPart(marketPartText, transactionIndex);
    RuntimeFillSealedPortfolioSnapshotV1 sealed =
        RuntimeFillSealedPortfolioSnapshotV1.fromFull(full, retainedStatesPerLane);
    String expandedTarget =
        RuntimeFillPortfolioSnapshotCodec.encodeSealedReferenced(sealed, transactionIndex);
    String encodedTarget =
        RuntimeFillPortfolioSnapshotCodec.encodeCompactSealedReferenced(sealed, transactionIndex);
    RuntimeFillSealedPortfolioSnapshotV1 decodedTarget =
        RuntimeFillPortfolioSnapshotCodec.decodeSealedCompactWithLedger(
            encodedTarget, transactionIndex);
    if (!decodedTarget.equals(sealed)) {
      throw new IllegalStateException("sealed migration target did not close against its source");
    }

    int sourceStates = 0;
    int sourceRecords = 0;
    for (RuntimeFillSnapshotV1 lane : full.markets().values()) {
      sourceStates = Math.addExact(sourceStates, lane.marketHistory().size());
      sourceRecords = Math.addExact(sourceRecords, lane.records().size());
    }
    int retainedStates = 0;
    int retainedRecords = 0;
    int archivedRecords = 0;
    for (Map.Entry<String, RuntimeFillSealedSnapshotV1> lane : sealed.markets().entrySet()) {
      RuntimeFillSnapshotV1 sourceLane = full.markets().get(lane.getKey());
      if (sourceLane == null
          || sourceLane.records().size()
              != lane.getValue().retainedRecords().size()
                  + lane.getValue().archivedRecords().size()) {
        throw new IllegalStateException("sealed migration lane record partition is inconsistent");
      }
      retainedStates = Math.addExact(retainedStates, lane.getValue().retainedHistory().size());
      retainedRecords = Math.addExact(retainedRecords, lane.getValue().retainedRecords().size());
      archivedRecords = Math.addExact(archivedRecords, lane.getValue().archivedRecords().size());
    }
    return new RuntimeFillPortfolioSealedMigrationV1(
        sourceEncodingVersion,
        sourceCompressed,
        full.stateHash(),
        sealed.stateHash(),
        retainedStatesPerLane,
        full.markets().size(),
        sourceStates,
        retainedStates,
        sourceRecords,
        retainedRecords,
        archivedRecords,
        marketPartText.length(),
        expandedTarget.length(),
        encodedTarget.length(),
        encodedTarget.length() < expandedTarget.length(),
        encodedTarget);
  }

  /**
   * 将一个 sealed 跨 owner 快照编码为全部六个规范代际域。
   *
   * <p>本入口是生产整代保存使用的 sealed v5 映射；MARKET 使用 v5 分区载体，ACCOUNTS 使用现有紧凑载体， 其余域保持原规范格式。旧完整 v1-v4 编码仍由
   * {@link #encode} 保留用于兼容夹具和迁移源。
   *
   * @param snapshot 已验证 sealed 运行时快照
   * @param journalText 本代际精确规范 journal
   * @return 供一次 StateStore 请求使用的六域文本
   */
  public static Map<GenerationDomain, String> encodeSealed(
      CoreSessionRuntimeSealedSnapshotV1 snapshot, String journalText) {
    return encodeSealed(snapshot, journalText, null, null, null, null, null, null);
  }

  /**
   * 将 sealed 快照拆分为六域，并携带可选 Rust 持久化载体。
   *
   * <p>约束与完整 v4 编码一致：产品报价要求产品目录，基金状态要求产品状态，分红 runtime 要求完整 Rust live 状态；任一组合不合法即拒绝，不默默丢弃载荷。
   */
  public static Map<GenerationDomain, String> encodeSealed(
      CoreSessionRuntimeSealedSnapshotV1 snapshot,
      String journalText,
      String rustLiveSnapshotText,
      String rustProductCatalogText,
      String rustProductQuoteText,
      String rustFundBookText,
      String rustFundRuntimeText,
      String rustDividendRuntimeText) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(journalText, "journalText");
    if (rustFundBookText != null && rustFundRuntimeText != null) {
      throw new IllegalArgumentException(
          "legacy Rust fund book and fund runtime cannot be saved together");
    }
    if (rustProductQuoteText != null && rustProductCatalogText == null) {
      throw new IllegalArgumentException("Rust product quotes require a product catalog");
    }
    if ((rustFundBookText != null || rustFundRuntimeText != null)
        && (rustProductCatalogText == null || rustProductQuoteText == null)) {
      throw new IllegalArgumentException(
          "Rust fund state requires product catalog and product quotes");
    }
    if (rustDividendRuntimeText != null
        && (rustLiveSnapshotText == null
            || rustProductCatalogText == null
            || rustProductQuoteText == null)) {
      throw new IllegalArgumentException(
          "Rust dividend runtime requires live snapshot and product state");
    }
    SectorBourseJournalCodec.decode(journalText);
    RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex =
        RuntimeLedgerSnapshotCodec.indexTransactions(snapshot.ledger());
    EnumMap<GenerationDomain, String> parts =
        new EnumMap<GenerationDomain, String>(GenerationDomain.class);
    parts.put(
        GenerationDomain.MARKET,
        RuntimeFillPortfolioSnapshotCodec.encodeCompactSealedReferenced(
            snapshot.fillPortfolio(), transactionIndex));
    parts.put(
        GenerationDomain.ACCOUNTS,
        RuntimeAccountsPartCodec.encodeCompact(snapshot.accounts(), transactionIndex));
    parts.put(
        GenerationDomain.COMPANIES,
        CompanyLifecycleSnapshotCodec.encode(snapshot.companyLifecycle()));
    parts.put(
        GenerationDomain.CORPORATE,
        TerminationCorporatePartCodec.encode(
            snapshot.terminationEvents(), snapshot.terminationStore()));
    parts.put(
        GenerationDomain.HISTORY,
        rustLiveSnapshotText == null
            ? encodeMissingRustState(
                rustProductCatalogText,
                rustProductQuoteText,
                rustFundBookText,
                rustFundRuntimeText,
                rustDividendRuntimeText)
            : encodeRustHistory(
                rustLiveSnapshotText,
                rustProductCatalogText,
                rustProductQuoteText,
                rustFundBookText,
                rustFundRuntimeText,
                rustDividendRuntimeText));
    parts.put(GenerationDomain.JOURNAL, journalText);
    return parts;
  }

  /**
   * 将一个运行时快照拆分为全部六个规范代际域。
   *
   * @param snapshot 不可变运行时快照
   * @param journalText 本代际的精确规范期初余额 journal
   * @return 供一次不可变 StateStore 请求使用的可变 map
   */
  public static Map<GenerationDomain, String> encode(
      CoreSessionRuntimeSnapshotV1 snapshot, String journalText) {
    return encode(snapshot, journalText, null);
  }

  /**
   * 将一个运行时快照拆分为全部六个 canonical 代际域，并可写入 Rust live HISTORY 载体。
   *
   * @param snapshot 不可变运行时快照
   * @param journalText 本代际的精确 canonical 期初余额 journal
   * @param rustLiveSnapshotText 可选 Rust canonical live snapshot
   * @return 供一次不可变 StateStore 请求使用的可变 map
   */
  public static Map<GenerationDomain, String> encode(
      CoreSessionRuntimeSnapshotV1 snapshot, String journalText, String rustLiveSnapshotText) {
    return encode(snapshot, journalText, rustLiveSnapshotText, null);
  }

  /**
   * 将一个运行时快照拆分为全部六个 canonical 代际域，并写入 Rust live 状态载体。
   *
   * @param snapshot 不可变运行时快照
   * @param journalText 本代际的精确 canonical 期初余额 journal
   * @param rustLiveSnapshotText 可选 Rust canonical live snapshot
   * @param rustProductCatalogText 可选 canonical 产品目录
   * @return 供一次不可变 StateStore 请求使用的可变 map
   */
  public static Map<GenerationDomain, String> encode(
      CoreSessionRuntimeSnapshotV1 snapshot,
      String journalText,
      String rustLiveSnapshotText,
      String rustProductCatalogText) {
    return encode(snapshot, journalText, rustLiveSnapshotText, rustProductCatalogText, null, null);
  }

  /**
   * 将一个运行时快照拆分为全部六个 canonical 代际域，并写入 Rust live、产品目录和报价状态。
   *
   * @param snapshot 不可变运行时快照
   * @param journalText 本代际的精确 canonical 期初余额 journal
   * @param rustLiveSnapshotText 可选 Rust canonical live snapshot
   * @param rustProductCatalogText 可选 canonical 产品目录
   * @param rustProductQuoteText 可选 canonical 商品报价快照
   * @return 供一次不可变 StateStore 请求使用的可变 map
   */
  public static Map<GenerationDomain, String> encode(
      CoreSessionRuntimeSnapshotV1 snapshot,
      String journalText,
      String rustLiveSnapshotText,
      String rustProductCatalogText,
      String rustProductQuoteText) {
    return encode(
        snapshot,
        journalText,
        rustLiveSnapshotText,
        rustProductCatalogText,
        rustProductQuoteText,
        null);
  }

  /**
   * 将一个运行时快照拆分为全部六个 canonical 代际域，并写入产品与基金状态。
   *
   * @param snapshot 不可变运行时快照
   * @param journalText 本代际的精确 canonical 期初余额 journal
   * @param rustLiveSnapshotText 可选 Rust canonical live snapshot
   * @param rustProductCatalogText 可选 canonical 产品目录
   * @param rustProductQuoteText 可选 canonical 商品报价快照
   * @param rustFundBookText 可选 canonical 基金状态书
   * @return 供一次不可变 StateStore 请求使用的可变 map
   */
  public static Map<GenerationDomain, String> encode(
      CoreSessionRuntimeSnapshotV1 snapshot,
      String journalText,
      String rustLiveSnapshotText,
      String rustProductCatalogText,
      String rustProductQuoteText,
      String rustFundBookText) {
    return encode(
        snapshot,
        journalText,
        rustLiveSnapshotText,
        rustProductCatalogText,
        rustProductQuoteText,
        rustFundBookText,
        null);
  }

  /**
   * 将一个运行时快照拆分为全部六个 canonical 代际域，并写入 legacy 基金书或基金 runtime。
   *
   * @param snapshot 不可变运行时快照
   * @param journalText 本代际的精确 canonical 期初余额 journal
   * @param rustLiveSnapshotText 可选 Rust canonical live snapshot
   * @param rustProductCatalogText 可选 canonical 产品目录
   * @param rustProductQuoteText 可选 canonical 商品报价快照
   * @param rustFundBookText 可选 legacy canonical 基金状态书
   * @param rustFundRuntimeText 可选 canonical 基金 runtime
   * @return 供一次不可变 StateStore 请求使用的可变 map
   */
  public static Map<GenerationDomain, String> encode(
      CoreSessionRuntimeSnapshotV1 snapshot,
      String journalText,
      String rustLiveSnapshotText,
      String rustProductCatalogText,
      String rustProductQuoteText,
      String rustFundBookText,
      String rustFundRuntimeText) {
    return encode(
        snapshot,
        journalText,
        rustLiveSnapshotText,
        rustProductCatalogText,
        rustProductQuoteText,
        rustFundBookText,
        rustFundRuntimeText,
        null);
  }

  /**
   * 将一个运行时快照拆分为全部六个 canonical 代际域，并写入可选 NPC 分红 runtime。
   *
   * @param rustDividendRuntimeText 可选 canonical NPC 分红 runtime
   * @return 供一次不可变 StateStore 请求使用的可变 map
   */
  public static Map<GenerationDomain, String> encode(
      CoreSessionRuntimeSnapshotV1 snapshot,
      String journalText,
      String rustLiveSnapshotText,
      String rustProductCatalogText,
      String rustProductQuoteText,
      String rustFundBookText,
      String rustFundRuntimeText,
      String rustDividendRuntimeText) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(journalText, "journalText");
    if (rustFundBookText != null && rustFundRuntimeText != null) {
      throw new IllegalArgumentException(
          "legacy Rust fund book and fund runtime cannot be saved together");
    }
    if (rustProductQuoteText != null && rustProductCatalogText == null) {
      throw new IllegalArgumentException("Rust product quotes require a product catalog");
    }
    if ((rustFundBookText != null || rustFundRuntimeText != null)
        && (rustProductCatalogText == null || rustProductQuoteText == null)) {
      throw new IllegalArgumentException(
          "Rust fund state requires product catalog and product quotes");
    }
    if (rustDividendRuntimeText != null
        && (rustLiveSnapshotText == null
            || rustProductCatalogText == null
            || rustProductQuoteText == null)) {
      throw new IllegalArgumentException(
          "Rust dividend runtime requires live snapshot and product state");
    }
    SectorBourseJournalCodec.decode(journalText);
    EnumMap<GenerationDomain, String> parts =
        new EnumMap<GenerationDomain, String>(GenerationDomain.class);
    RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex =
        RuntimeLedgerSnapshotCodec.indexTransactions(snapshot.ledger());
    parts.put(
        GenerationDomain.MARKET,
        RuntimeFillPortfolioSnapshotCodec.encodeCompactDeltaReferenced(
            snapshot.fillPortfolio(), transactionIndex));
    parts.put(
        GenerationDomain.ACCOUNTS,
        RuntimeAccountsPartCodec.encodeCompact(snapshot, transactionIndex));
    parts.put(
        GenerationDomain.COMPANIES,
        CompanyLifecycleSnapshotCodec.encode(snapshot.companyLifecycle()));
    parts.put(
        GenerationDomain.CORPORATE,
        TerminationCorporatePartCodec.encode(
            snapshot.terminationEvents(), snapshot.terminationStore()));
    parts.put(
        GenerationDomain.HISTORY,
        rustLiveSnapshotText == null
            ? encodeMissingRustState(
                rustProductCatalogText,
                rustProductQuoteText,
                rustFundBookText,
                rustFundRuntimeText,
                rustDividendRuntimeText)
            : encodeRustHistory(
                rustLiveSnapshotText,
                rustProductCatalogText,
                rustProductQuoteText,
                rustFundBookText,
                rustFundRuntimeText,
                rustDividendRuntimeText));
    parts.put(GenerationDomain.JOURNAL, journalText);
    return parts;
  }

  /**
   * 为钱包 saga checkpoint 生成跨域文本：只更新 ACCOUNTS 与 JOURNAL，复用其余已提交域。
   *
   * <p>钱包操作会改变现金账本和 journal，但不会改变成交市场历史、公司生命周期、公司行为或 Rust HISTORY。完整六域重编码会让一笔小额钱包
   * 操作重新序列化全部成交历史，并可能触发 MARKET codec 的载体上限。本方法要求 runtime 身份与当前 ACCOUNTS 域一致，避免把不同运行时的 账本混入旧代际。
   *
   * @param currentParts 当前活动代际的精确六域文本
   * @param journalText 已组合期初余额与钱包 saga 的新 canonical journal
   * @return 包含新 ACCOUNTS/JOURNAL 和原 MARKET/COMPANIES/CORPORATE/HISTORY 精确文本的副本
   */
  public static Map<GenerationDomain, String> encodeWalletJournalOnlyCheckpoint(
      Map<GenerationDomain, String> currentParts, String journalText) {
    EnumMap<GenerationDomain, String> parts = copyCurrentParts(currentParts, journalText);
    parts.put(GenerationDomain.JOURNAL, journalText);
    return parts;
  }

  /**
   * 为钱包 checkpoint 生成跨域文本：更新 ACCOUNTS 与 JOURNAL，复用其余已提交域。
   *
   * @param snapshot 当前活动 runtime 的轻量账户持久化快照
   * @param currentParts 当前活动代际的精确六域文本
   * @param journalText 已组合期初余额与钱包 saga 的新 canonical journal
   * @return 包含新 ACCOUNTS/JOURNAL 和原 MARKET/COMPANIES/CORPORATE/HISTORY 精确文本的副本
   */
  public static Map<GenerationDomain, String> encodeWalletJournalCheckpoint(
      RuntimeAccountsPersistenceSnapshotV1 snapshot,
      Map<GenerationDomain, String> currentParts,
      String journalText) {
    Objects.requireNonNull(snapshot, "snapshot");
    EnumMap<GenerationDomain, String> parts = copyCurrentParts(currentParts, journalText);

    RuntimeAccountsPartCodec.DecodedAccountsPart previousAccounts =
        RuntimeAccountsPartCodec.decode(parts.get(GenerationDomain.ACCOUNTS));
    if (!previousAccounts.runtimeId().equals(snapshot.runtimeId())
        || !previousAccounts.generationId().equals(snapshot.generationId())
        || !previousAccounts.componentIds().equals(snapshot.componentIds())
        || !previousAccounts.compositionHash().equals(snapshot.compositionHash())) {
      throw new IllegalArgumentException(
          "wallet checkpoint runtime identity does not match the current ACCOUNTS domain");
    }

    parts.put(
        GenerationDomain.ACCOUNTS,
        RuntimeAccountsPartCodec.encodeCompact(
            snapshot, RuntimeLedgerSnapshotCodec.indexTransactions(snapshot.ledger())));
    parts.put(GenerationDomain.JOURNAL, journalText);
    return parts;
  }

  private static EnumMap<GenerationDomain, String> copyCurrentParts(
      Map<GenerationDomain, String> currentParts, String journalText) {
    Objects.requireNonNull(currentParts, "currentParts");
    Objects.requireNonNull(journalText, "journalText");
    SectorBourseJournalCodec.decode(journalText);
    EnumMap<GenerationDomain, String> parts =
        new EnumMap<GenerationDomain, String>(GenerationDomain.class);
    for (GenerationDomain domain : GenerationDomain.values()) {
      String text = currentParts.get(domain);
      if (domain.isRequired() && text == null) {
        throw new IllegalArgumentException(
            "wallet checkpoint requires current domain: " + domain.keySuffix());
      }
      if (text != null) {
        parts.put(domain, text);
      }
    }
    return parts;
  }

  private static String encodeMissingRustState(
      String productCatalogText,
      String productQuoteText,
      String fundBookText,
      String fundRuntimeText,
      String dividendRuntimeText) {
    if (productCatalogText != null
        || productQuoteText != null
        || fundBookText != null
        || fundRuntimeText != null
        || dividendRuntimeText != null) {
      throw new IllegalArgumentException(
          "Rust product catalog, quotes, and fund state require a live snapshot");
    }
    return RuntimeDomainPlaceholderCodec.encode(GenerationDomain.HISTORY);
  }

  private static String encodeRustHistory(
      String snapshotText,
      String productCatalogText,
      String productQuoteText,
      String fundBookText,
      String fundRuntimeText,
      String dividendRuntimeText) {
    if (fundBookText != null && dividendRuntimeText != null) {
      throw new IllegalArgumentException(
          "HISTORY v6 cannot contain a legacy fund book and dividend runtime together");
    }
    if (dividendRuntimeText != null) {
      return RustLiveHistoryPartCodec.encode(
          snapshotText,
          productCatalogText,
          productQuoteText,
          fundBookText,
          fundRuntimeText,
          dividendRuntimeText);
    }
    return fundRuntimeText == null
        ? RustLiveHistoryPartCodec.encode(
            snapshotText, productCatalogText, productQuoteText, fundBookText)
        : RustLiveHistoryPartCodec.encode(
            snapshotText, productCatalogText, productQuoteText, null, fundRuntimeText);
  }

  /**
   * 从全部 canonical 代际域重建跨 owner 运行时快照。
   *
   * @param parts 精确已选代际域文本
   * @return 不可变运行时快照
   * @throws IllegalArgumentException 任一域缺失或部分文本非法时抛出
   */
  public static CoreSessionRuntimeSnapshotV1 decode(Map<GenerationDomain, String> parts) {
    return decodeWithHistory(parts).snapshot();
  }

  /**
   * 从全部规范代际域重建显式 sealed 运行时快照。
   *
   * @param parts 精确已选代际域文本，其中 MARKET 必须为 v5
   * @return 跨 owner 闭包通过的 sealed 快照
   * @throws IllegalArgumentException 任一域缺失、版本不符或跨 owner 引用不一致时抛出
   */
  public static CoreSessionRuntimeSealedSnapshotV1 decodeSealed(
      Map<GenerationDomain, String> parts) {
    return decodeSealedWithHistory(parts).snapshot();
  }

  /**
   * 读取代次 MARKET 编码版本，供实际旧档升级入口在解码前路由。
   *
   * @param parts 已选代际域文本
   * @return MARKET 规范编码版本
   */
  public static int marketEncodingVersion(Map<GenerationDomain, String> parts) {
    Objects.requireNonNull(parts, "parts");
    String market = parts.get(GenerationDomain.MARKET);
    if (market == null) {
      throw new IllegalArgumentException("runtime generation domain is missing: market");
    }
    return marketEncodingVersion(market);
  }

  /**
   * 按 MARKET 编码版本统一重建规划用 sealed 运行时快照。
   *
   * <p>v5 保留自身有界分区；旧 v1-v4 完整快照在内存中无损转换为未裁剪 sealed 状态，确保旧档可继续读取并 在显式升级或下一次生产保存时写入 v5。任何不支持版本或跨
   * owner 不一致均 fail closed。
   */
  public static DecodedStoredRuntimeParts decodeStoredWithHistory(
      Map<GenerationDomain, String> parts) {
    int version = marketEncodingVersion(parts);
    if (version == 5) {
      DecodedSealedRuntimeParts decoded = decodeSealedWithHistory(parts);
      return new DecodedStoredRuntimeParts(
          version,
          decoded.snapshot(),
          decoded.rustLiveSnapshotText(),
          decoded.rustProductCatalogText(),
          decoded.rustProductQuoteText(),
          decoded.rustFundBookText(),
          decoded.rustFundRuntimeText(),
          decoded.rustDividendRuntimeText());
    }
    if (version < 1 || version > 4) {
      throw new IllegalArgumentException(
          "unsupported MARKET canonical encoding version: " + version);
    }
    DecodedRuntimeParts legacy = decodeWithHistory(parts);
    CoreSessionRuntimeSealedSnapshotV1 snapshot =
        CoreSessionRuntimeSealedSnapshotV1.fromFull(legacy.snapshot(), Integer.MAX_VALUE);
    return new DecodedStoredRuntimeParts(
        version,
        snapshot,
        legacy.rustLiveSnapshotText(),
        legacy.rustProductCatalogText(),
        legacy.rustProductQuoteText(),
        legacy.rustFundBookText(),
        legacy.rustFundRuntimeText(),
        legacy.rustDividendRuntimeText());
  }

  /**
   * 重建显式 sealed 运行时快照，并读取可选 Rust live HISTORY 载体。
   *
   * @param parts 精确已选代际域文本，其中 MARKET 必须为 v5
   * @return Java sealed 快照与可选 Rust live 文本
   * @throws IllegalArgumentException 任一域缺失、版本不符或跨 owner 引用不一致时抛出
   */
  public static DecodedSealedRuntimeParts decodeSealedWithHistory(
      Map<GenerationDomain, String> parts) {
    Objects.requireNonNull(parts, "parts");
    EnumMap<GenerationDomain, String> copied =
        new EnumMap<GenerationDomain, String>(GenerationDomain.class);
    for (Map.Entry<GenerationDomain, String> entry : parts.entrySet()) {
      copied.put(
          Objects.requireNonNull(entry.getKey(), "domain"),
          Objects.requireNonNull(entry.getValue(), "part text"));
    }
    for (GenerationDomain domain : GenerationDomain.values()) {
      if (!copied.containsKey(domain)) {
        throw new IllegalArgumentException(
            "runtime generation domain is missing: " + domain.keySuffix());
      }
    }

    RuntimeAccountsPartCodec.DecodedAccountsPart accounts =
        RuntimeAccountsPartCodec.decode(copied.get(GenerationDomain.ACCOUNTS));
    RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex =
        RuntimeLedgerSnapshotCodec.indexTransactions(accounts.ledger());
    RuntimeFillSealedPortfolioSnapshotV1 fillPortfolio =
        decodeSealedMarketPart(copied.get(GenerationDomain.MARKET), transactionIndex);
    org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1 companyLifecycle =
        CompanyLifecycleSnapshotCodec.decode(copied.get(GenerationDomain.COMPANIES));
    TerminationCorporatePartCodec.Snapshot corporate =
        TerminationCorporatePartCodec.decode(copied.get(GenerationDomain.CORPORATE));
    RustLiveHistoryPartCodec.Decoded rustLiveState =
        RustLiveHistoryPartCodec.decode(copied.get(GenerationDomain.HISTORY));
    SectorBourseJournalCodec.decode(copied.get(GenerationDomain.JOURNAL));
    RuntimeAccountsPersistenceSnapshotV1 accountsSnapshot =
        new RuntimeAccountsPersistenceSnapshotV1(
            accounts.runtimeId(),
            accounts.generationId(),
            accounts.componentIds(),
            accounts.compositionHash(),
            accounts.reservationPolicy(),
            accounts.positions(),
            accounts.orders(),
            accounts.ledger());

    return new DecodedSealedRuntimeParts(
        new CoreSessionRuntimeSealedSnapshotV1(
            accountsSnapshot,
            fillPortfolio,
            companyLifecycle,
            corporate.events(),
            corporate.store()),
        rustLiveState.snapshotText(),
        rustLiveState.productCatalogText(),
        rustLiveState.productQuoteText(),
        rustLiveState.fundBookText(),
        rustLiveState.fundRuntimeText(),
        rustLiveState.dividendRuntimeText());
  }

  /**
   * 重建跨 owner 运行时快照，并读取可选 Rust live HISTORY 载体。
   *
   * @param parts 精确已选代际域文本
   * @return Java 投影快照与可选 Rust live snapshot
   * @throws IllegalArgumentException 任一域缺失或部分文本非法时抛出
   */
  public static DecodedRuntimeParts decodeWithHistory(Map<GenerationDomain, String> parts) {
    Objects.requireNonNull(parts, "parts");
    EnumMap<GenerationDomain, String> copied =
        new EnumMap<GenerationDomain, String>(GenerationDomain.class);
    for (Map.Entry<GenerationDomain, String> entry : parts.entrySet()) {
      copied.put(
          Objects.requireNonNull(entry.getKey(), "domain"),
          Objects.requireNonNull(entry.getValue(), "part text"));
    }
    for (GenerationDomain domain : GenerationDomain.values()) {
      if (!copied.containsKey(domain)) {
        throw new IllegalArgumentException(
            "runtime generation domain is missing: " + domain.keySuffix());
      }
    }

    RuntimeAccountsPartCodec.DecodedAccountsPart accounts =
        RuntimeAccountsPartCodec.decode(copied.get(GenerationDomain.ACCOUNTS));
    RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex =
        RuntimeLedgerSnapshotCodec.indexTransactions(accounts.ledger());
    RuntimeFillPortfolioSnapshotV1 fillPortfolio =
        decodeMarketPart(copied.get(GenerationDomain.MARKET), transactionIndex);
    org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1 companyLifecycle =
        CompanyLifecycleSnapshotCodec.decode(copied.get(GenerationDomain.COMPANIES));
    TerminationCorporatePartCodec.Snapshot corporate =
        TerminationCorporatePartCodec.decode(copied.get(GenerationDomain.CORPORATE));
    RustLiveHistoryPartCodec.Decoded rustLiveState =
        RustLiveHistoryPartCodec.decode(copied.get(GenerationDomain.HISTORY));
    SectorBourseJournalCodec.decode(copied.get(GenerationDomain.JOURNAL));

    return new DecodedRuntimeParts(
        new CoreSessionRuntimeSnapshotV1(
            accounts.runtimeId(),
            accounts.generationId(),
            accounts.componentIds(),
            accounts.compositionHash(),
            fillPortfolio.impactTransitionPolicy(),
            accounts.reservationPolicy(),
            accounts.ledger(),
            accounts.positions(),
            accounts.orders(),
            fillPortfolio,
            companyLifecycle,
            corporate.events(),
            corporate.store()),
        rustLiveState.snapshotText(),
        rustLiveState.productCatalogText(),
        rustLiveState.productQuoteText(),
        rustLiveState.fundBookText(),
        rustLiveState.fundRuntimeText(),
        rustLiveState.dividendRuntimeText());
  }

  private static RuntimeFillPortfolioSnapshotV1 decodeMarketPart(
      String source, RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    Map<String, Object> root = StrictJson.parseObject(source);
    int canonicalEncodingVersion =
        CanonicalSnapshotJson.requireInt(
            root.get("canonical_encoding_version"), "canonical_encoding_version");
    if (root.containsKey("markets") || root.containsKey("payload")) {
      return RuntimeFillPortfolioSnapshotCodec.decodeCompactWithLedger(source, transactionIndex);
    }
    RuntimeFillSnapshotV1 legacy = RuntimeFillSnapshotCodec.decodeObject(root, transactionIndex);
    String canonical =
        canonicalEncodingVersion == 1
            ? RuntimeFillSnapshotCodec.encode(legacy)
            : canonicalEncodingVersion == 2
                ? RuntimeFillSnapshotCodec.encodeReferenced(legacy, transactionIndex)
                : RuntimeFillSnapshotCodec.encodeDeltaReferenced(legacy, transactionIndex);
    if (!canonical.equals(source)) {
      throw new IllegalArgumentException("fill snapshot is not canonical");
    }
    String instrumentId = legacy.marketHistory().get(0).snapshot().instrumentId();
    return new RuntimeFillPortfolioSnapshotV1(
        instrumentId, java.util.Collections.singletonMap(instrumentId, legacy));
  }

  private static RuntimeFillSealedPortfolioSnapshotV1 decodeSealedMarketPart(
      String source, RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    Map<String, Object> root = StrictJson.parseObject(source);
    int canonicalEncodingVersion =
        CanonicalSnapshotJson.requireInt(
            root.get("canonical_encoding_version"), "canonical_encoding_version");
    if (canonicalEncodingVersion != 5) {
      throw new IllegalArgumentException(
          "explicit sealed runtime restore requires a MARKET v5 source");
    }
    return RuntimeFillPortfolioSnapshotCodec.decodeSealedCompactWithLedger(
        source, transactionIndex);
  }

  private static int marketEncodingVersion(String marketText) {
    Objects.requireNonNull(marketText, "marketText");
    Map<String, Object> root = StrictJson.parseObject(marketText);
    return CanonicalSnapshotJson.requireInt(
        root.get("canonical_encoding_version"), "canonical_encoding_version");
  }

  /** 已解码运行时与可选 Rust live HISTORY 的不可变组合。 */
  public static final class DecodedRuntimeParts {
    private final CoreSessionRuntimeSnapshotV1 snapshot;
    private final String rustLiveSnapshotText;
    private final String rustProductCatalogText;
    private final String rustProductQuoteText;
    private final String rustFundBookText;
    private final String rustFundRuntimeText;
    private final String rustDividendRuntimeText;

    private DecodedRuntimeParts(
        CoreSessionRuntimeSnapshotV1 snapshot,
        String rustLiveSnapshotText,
        String rustProductCatalogText,
        String rustProductQuoteText,
        String rustFundBookText,
        String rustFundRuntimeText,
        String rustDividendRuntimeText) {
      this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
      this.rustLiveSnapshotText = rustLiveSnapshotText;
      this.rustProductCatalogText = rustProductCatalogText;
      this.rustProductQuoteText = rustProductQuoteText;
      this.rustFundBookText = rustFundBookText;
      this.rustFundRuntimeText = rustFundRuntimeText;
      this.rustDividendRuntimeText = rustDividendRuntimeText;
    }

    /** 返回 Java 市场/公司投影快照。 */
    public CoreSessionRuntimeSnapshotV1 snapshot() {
      return snapshot;
    }

    /** 返回可选 Rust live snapshot。 */
    public String rustLiveSnapshotText() {
      return rustLiveSnapshotText;
    }

    /** 返回可选 canonical 产品目录。 */
    public String rustProductCatalogText() {
      return rustProductCatalogText;
    }

    /** 返回可选 canonical 商品报价快照。 */
    public String rustProductQuoteText() {
      return rustProductQuoteText;
    }

    /** 返回可选 canonical 基金状态书。 */
    public String rustFundBookText() {
      return rustFundBookText;
    }

    /** 返回可选 canonical 基金 runtime。 */
    public String rustFundRuntimeText() {
      return rustFundRuntimeText;
    }

    /** 返回可选 canonical NPC 分红 runtime。 */
    public String rustDividendRuntimeText() {
      return rustDividendRuntimeText;
    }
  }

  /** 已解码 sealed 运行时与可选 Rust live HISTORY 的不可变组合。 */
  public static final class DecodedSealedRuntimeParts {
    private final CoreSessionRuntimeSealedSnapshotV1 snapshot;
    private final String rustLiveSnapshotText;
    private final String rustProductCatalogText;
    private final String rustProductQuoteText;
    private final String rustFundBookText;
    private final String rustFundRuntimeText;
    private final String rustDividendRuntimeText;

    private DecodedSealedRuntimeParts(
        CoreSessionRuntimeSealedSnapshotV1 snapshot,
        String rustLiveSnapshotText,
        String rustProductCatalogText,
        String rustProductQuoteText,
        String rustFundBookText,
        String rustFundRuntimeText,
        String rustDividendRuntimeText) {
      this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
      this.rustLiveSnapshotText = rustLiveSnapshotText;
      this.rustProductCatalogText = rustProductCatalogText;
      this.rustProductQuoteText = rustProductQuoteText;
      this.rustFundBookText = rustFundBookText;
      this.rustFundRuntimeText = rustFundRuntimeText;
      this.rustDividendRuntimeText = rustDividendRuntimeText;
    }

    /** 返回 Java sealed 市场/账户/公司投影快照。 */
    public CoreSessionRuntimeSealedSnapshotV1 snapshot() {
      return snapshot;
    }

    /** 返回可选 Rust live snapshot。 */
    public String rustLiveSnapshotText() {
      return rustLiveSnapshotText;
    }

    /** 返回可选 canonical 产品目录。 */
    public String rustProductCatalogText() {
      return rustProductCatalogText;
    }

    /** 返回可选 canonical 商品报价快照。 */
    public String rustProductQuoteText() {
      return rustProductQuoteText;
    }

    /** 返回可选 canonical 基金状态书。 */
    public String rustFundBookText() {
      return rustFundBookText;
    }

    /** 返回可选 canonical 基金 runtime。 */
    public String rustFundRuntimeText() {
      return rustFundRuntimeText;
    }

    /** 返回可选 canonical NPC 分红 runtime。 */
    public String rustDividendRuntimeText() {
      return rustDividendRuntimeText;
    }
  }

  /** 自动识别 v1-v5 后得到的不可变 sealed 运行时与 Rust 载体。 */
  public static final class DecodedStoredRuntimeParts {
    private final int marketEncodingVersion;
    private final CoreSessionRuntimeSealedSnapshotV1 snapshot;
    private final String rustLiveSnapshotText;
    private final String rustProductCatalogText;
    private final String rustProductQuoteText;
    private final String rustFundBookText;
    private final String rustFundRuntimeText;
    private final String rustDividendRuntimeText;

    private DecodedStoredRuntimeParts(
        int marketEncodingVersion,
        CoreSessionRuntimeSealedSnapshotV1 snapshot,
        String rustLiveSnapshotText,
        String rustProductCatalogText,
        String rustProductQuoteText,
        String rustFundBookText,
        String rustFundRuntimeText,
        String rustDividendRuntimeText) {
      this.marketEncodingVersion = marketEncodingVersion;
      this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
      this.rustLiveSnapshotText = rustLiveSnapshotText;
      this.rustProductCatalogText = rustProductCatalogText;
      this.rustProductQuoteText = rustProductQuoteText;
      this.rustFundBookText = rustFundBookText;
      this.rustFundRuntimeText = rustFundRuntimeText;
      this.rustDividendRuntimeText = rustDividendRuntimeText;
    }

    /** 返回源 MARKET 编码版本。 */
    public int marketEncodingVersion() {
      return marketEncodingVersion;
    }

    /** 返回统一 sealed 运行时快照。 */
    public CoreSessionRuntimeSealedSnapshotV1 snapshot() {
      return snapshot;
    }

    /** 返回可选 Rust live snapshot。 */
    public String rustLiveSnapshotText() {
      return rustLiveSnapshotText;
    }

    /** 返回可选 canonical 产品目录。 */
    public String rustProductCatalogText() {
      return rustProductCatalogText;
    }

    /** 返回可选 canonical 商品报价快照。 */
    public String rustProductQuoteText() {
      return rustProductQuoteText;
    }

    /** 返回可选 canonical 基金状态书。 */
    public String rustFundBookText() {
      return rustFundBookText;
    }

    /** 返回可选 canonical 基金 runtime。 */
    public String rustFundRuntimeText() {
      return rustFundRuntimeText;
    }

    /** 返回可选 canonical NPC 分红 runtime。 */
    public String rustDividendRuntimeText() {
      return rustDividendRuntimeText;
    }
  }
}
