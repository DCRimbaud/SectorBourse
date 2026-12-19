/*
 * 职责：从 StateStore 加载结果生成玩家可读迁移预览和稳定确认令牌。
 * 输入/输出：只读 LoadOutcome、公司目录和 locale 输出端口不可变预览；不写存档。
 * 不变量：预览绑定当前根提交、源 MARKET 版本和完整映射项；只返回有限目标名称样本。
 * 边界：不持有 StateStore、不执行确认、不访问游戏 API 或内部显示键。
 * 失败语义：缺失根、空域、非法源版本或非目录化缺项明确返回不可用/阻断，不伪造令牌。
 */
package org.sectorbourse.bootstrap.runtime;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.adapters.persistence.memory.CoreSessionRuntimeStateStoreMapper;
import org.sectorbourse.contracts.company.CompanyCatalogAliasV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogMigrationPlanV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.LoadOutcome;
import org.sectorbourse.contracts.persistence.LoadStatus;
import org.sectorbourse.uireadmodel.CompanyCatalogMigrationUiPort.BlockReasonV1;
import org.sectorbourse.uireadmodel.CompanyCatalogMigrationUiPort.PreviewV1;
import org.sectorbourse.uireadmodel.CompanyCatalogMigrationUiPort.StateV1;
import org.sectorbourse.uireadmodel.CompanyCatalogMigrationUiPort.TargetCompanyV1;

/** 公司目录迁移 UI 的确定性只读投影。 */
public final class CompanyCatalogMigrationUiLogic {
  private static final int MAX_TARGET_COMPANIES = 6;

  private CompanyCatalogMigrationUiLogic() {}

  /** 从当前加载结果生成迁移预览。 */
  public static PreviewV1 inspect(LoadOutcome loaded, CompanyCatalogV1 catalog, String locale) {
    Objects.requireNonNull(loaded, "loaded");
    Objects.requireNonNull(catalog, "catalog");
    Optional<CompanyCatalogMigrationPlanV1> plan =
        CompanyCatalogIdentityMigrationTransactionV1.previewPending(loaded, catalog);
    return inspectPlan(loaded, plan.orElse(null), catalog, locale);
  }

  /** 使用已取得的迁移计划生成同一份严格预览，供确认前重新计算摘要。 */
  public static PreviewV1 inspectPlan(
      LoadOutcome loaded,
      CompanyCatalogMigrationPlanV1 plan,
      CompanyCatalogV1 catalog,
      String locale) {
    Objects.requireNonNull(loaded, "loaded");
    Objects.requireNonNull(catalog, "catalog");
    if (plan == null) {
      if (loaded.status() == LoadStatus.NEW) {
        return none();
      }
      if (!loaded.root().isPresent() || loaded.selectedPartTexts().isEmpty()) {
        return unavailable();
      }
      return none();
    }
    if (!loaded.root().isPresent() || loaded.selectedPartTexts().isEmpty()) {
      return unavailable();
    }
    Map<GenerationDomain, String> parts = loaded.selectedPartTexts();
    int sourceMarketVersion = CoreSessionRuntimeStateStoreMapper.marketEncodingVersion(parts);
    int mapped = 0;
    int alreadyCatalogBacked = 0;
    int independentMarkets = 0;
    int missing = 0;
    List<TargetCompanyV1> targets = new ArrayList<TargetCompanyV1>();
    for (CompanyCatalogMigrationPlanV1.ItemV1 item : plan.items()) {
      switch (item.status()) {
        case MAPPED:
          mapped++;
          if (targets.size() < MAX_TARGET_COMPANIES && item.alias().isPresent()) {
            Optional<CompanyCatalogEntryV1> entry =
                catalog.findByCompanyId(item.alias().get().portableCompanyId());
            if (entry.isPresent()) {
              targets.add(
                  new TargetCompanyV1(
                      entry.get().chineseName(), entry.get().englishName(), entry.get().ticker()));
            }
          }
          break;
        case ALREADY_CATALOG_BACKED:
          alreadyCatalogBacked++;
          break;
        case INDEPENDENT_MARKET_UNCHANGED:
          independentMarkets++;
          break;
        case CATALOG_ENTRY_MISSING:
          missing++;
          break;
        default:
          throw new IllegalStateException("unsupported company migration status");
      }
    }
    BlockReasonV1 blockReason = BlockReasonV1.NONE;
    StateV1 state = StateV1.READY;
    if (sourceMarketVersion == 5) {
      state = StateV1.BLOCKED;
      blockReason = BlockReasonV1.SEALED_ARCHIVE;
    } else if (sourceMarketVersion < 1 || sourceMarketVersion > 4) {
      state = StateV1.BLOCKED;
      blockReason = BlockReasonV1.UNSUPPORTED_SOURCE;
    } else if (missing > 0) {
      state = StateV1.BLOCKED;
      blockReason = BlockReasonV1.CATALOG_ENTRY_MISSING;
    } else if (mapped == 0) {
      return new PreviewV1(
          StateV1.NONE,
          BlockReasonV1.NONE,
          "",
          plan.items().size(),
          0,
          alreadyCatalogBacked,
          independentMarkets,
          0,
          targets);
    }
    String token =
        state == StateV1.READY ? confirmationToken(loaded, sourceMarketVersion, plan) : "";
    return new PreviewV1(
        state,
        blockReason,
        token,
        plan.items().size(),
        mapped,
        alreadyCatalogBacked,
        independentMarkets,
        missing,
        targets);
  }

  private static PreviewV1 none() {
    return new PreviewV1(
        StateV1.NONE,
        BlockReasonV1.NONE,
        "",
        0,
        0,
        0,
        0,
        0,
        java.util.Collections.<TargetCompanyV1>emptyList());
  }

  private static PreviewV1 unavailable() {
    return new PreviewV1(
        StateV1.UNAVAILABLE,
        BlockReasonV1.NONE,
        "",
        0,
        0,
        0,
        0,
        0,
        java.util.Collections.<TargetCompanyV1>emptyList());
  }

  private static String confirmationToken(
      LoadOutcome loaded, int sourceMarketVersion, CompanyCatalogMigrationPlanV1 plan) {
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException("SHA-256 is unavailable", failure);
    }
    appendField(digest, "sxb-company-catalog-migration-preview-v1");
    appendField(digest, loaded.root().get().rootCommitId().value());
    appendField(digest, Integer.toString(sourceMarketVersion));
    appendField(digest, Integer.toString(plan.items().size()));
    for (CompanyCatalogMigrationPlanV1.ItemV1 item : plan.items()) {
      appendField(digest, item.legacyCompanyId());
      appendField(digest, item.status().name());
      appendField(digest, item.legacyInstrumentId());
      appendField(digest, item.targetInstrumentId());
      Optional<CompanyCatalogAliasV1> alias = item.alias();
      if (!alias.isPresent()) {
        appendField(digest, "");
        continue;
      }
      CompanyCatalogAliasV1 value = alias.get();
      appendField(digest, value.portableCompanyId());
      appendField(digest, value.sourceModId());
      appendField(digest, value.factionId());
      appendField(digest, value.categoryId());
      appendField(digest, value.profileId());
      appendField(digest, value.ticker());
      appendField(digest, value.catalogRuntimeState());
    }
    byte[] bytes = digest.digest();
    char[] hex = "0123456789abcdef".toCharArray();
    char[] output = new char[bytes.length * 2];
    for (int index = 0; index < bytes.length; index++) {
      int value = bytes[index] & 0xff;
      output[index * 2] = hex[value >>> 4];
      output[index * 2 + 1] = hex[value & 0x0f];
    }
    return new String(output);
  }

  private static void appendField(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    byte[] length = Integer.toString(bytes.length).getBytes(StandardCharsets.US_ASCII);
    digest.update(length);
    digest.update((byte) ':');
    digest.update(bytes);
    digest.update((byte) ';');
  }
}
