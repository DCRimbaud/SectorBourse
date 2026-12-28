/*
 * 职责：读取本模组内置及第三方 Mod 分片的势力公司准入政策 CSV，并输出去重后的显式政策表。
 * 边界：只读取 SourceModId/FactionId/Policy 三列；政策语义、优先级与最终准入由 Rust ABI155 判定。
 * 失败语义：单个外部文件缺失或格式错误记录 warning 并跳过；重复键保留先出现项。
 * 生命周期：纯读取工具，不缓存跨会话对象；调用方在启动/读档时一次读取并交给 Rust。
 */
package org.sectorbourse.adapters.starsector.settings;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModSpecAPI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.apache.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONObject;

/** 势力公司准入政策 CSV 的宿主读取器。 */
public final class CompanyFactionPolicySettings {
  private static final String MOD_ID = "sector_bourse";
  private static final String BUILTIN_PATH = "data/config/sector_bourse/faction_company_policy.csv";
  private static final String DIRECTORY = "data/config/sector_bourse/faction_company_policy.d";
  private static final Logger LOG = Global.getLogger(CompanyFactionPolicySettings.class);

  private CompanyFactionPolicySettings() {}

  /** 返回当前会话可用的显式政策；核心文件失败时返回空表，外部文件失败只跳过自身。 */
  public static List<PolicyEntryV1> load() {
    LinkedHashMap<String, PolicyEntryV1> entries = new LinkedHashMap<String, PolicyEntryV1>();
    try {
      JSONArray builtin = Global.getSettings().loadCSV(BUILTIN_PATH, MOD_ID);
      readRows(builtin, null, BUILTIN_PATH, entries);
    } catch (Exception | LinkageError failure) {
      LOG.warn("[SXB][POLICY] Could not load built-in faction company policy table.", failure);
    }
    ModManagerAPI manager = Global.getSettings().getModManager();
    if (manager == null) {
      return immutableValues(entries);
    }
    List<ModSpecAPI> mods = manager.getEnabledModsCopy();
    if (mods == null) {
      return immutableValues(entries);
    }
    Set<String> enabled = new LinkedHashSet<String>();
    for (ModSpecAPI mod : mods) {
      if (mod != null && mod.getId() != null && !mod.getId().trim().isEmpty()) {
        enabled.add(mod.getId());
      }
    }
    for (String modId : enabled) {
      if (MOD_ID.equals(modId) || "vanilla".equals(modId)) {
        continue;
      }
      for (String relativePath : candidatePaths(modId)) {
        try {
          JSONArray rows = Global.getSettings().loadCSV(relativePath, modId);
          readRows(rows, modId, relativePath, entries);
        } catch (RuntimeException missing) {
          if (!CompanyCatalogSettings.isMissingCatalogResource(missing)) {
            LOG.warn("[SXB][POLICY] Could not load faction policy " + relativePath, missing);
          }
        } catch (Exception | LinkageError failure) {
          LOG.warn("[SXB][POLICY] Skipping malformed faction policy " + relativePath, failure);
        }
      }
    }
    return immutableValues(entries);
  }

  private static void readRows(
      JSONArray rows, String expectedSourceModId, String path, Map<String, PolicyEntryV1> entries) {
    if (rows == null) {
      return;
    }
    for (int index = 0; index < rows.length(); index++) {
      JSONObject row = rows.optJSONObject(index);
      if (row == null || row.length() != 3) {
        LOG.warn("[SXB][POLICY] Skipping malformed row in " + path);
        continue;
      }
      String sourceModId = trim(row.optString("SourceModId", ""));
      String factionId = trim(row.optString("FactionId", ""));
      String policy = trim(row.optString("Policy", "")).toUpperCase(Locale.ROOT);
      if (sourceModId.isEmpty() || factionId.isEmpty() || !isPolicy(policy)) {
        LOG.warn("[SXB][POLICY] Skipping invalid row in " + path);
        continue;
      }
      if (expectedSourceModId != null && !expectedSourceModId.equals(sourceModId)) {
        LOG.warn("[SXB][POLICY] External policy sourceModId does not match file owner in " + path);
        continue;
      }
      String key = sourceModId + "\u0000" + factionId;
      PolicyEntryV1 existing = entries.get(key);
      if (existing != null) {
        if (!existing.policy().equals(policy)) {
          LOG.warn(
              "[SXB][POLICY] Conflicting duplicate policy for "
                  + sourceModId
                  + "/"
                  + factionId
                  + "; keeping first value.");
        }
        continue;
      }
      entries.put(key, new PolicyEntryV1(sourceModId, factionId, policy));
    }
  }

  private static boolean isPolicy(String value) {
    return "PUBLIC_CANDIDATE".equals(value)
        || "PRIVATE_ONLY".equals(value)
        || "NO_COMPANY".equals(value);
  }

  private static List<String> candidatePaths(String modId) {
    LinkedHashSet<String> tokens = new LinkedHashSet<String>();
    addToken(tokens, modId);
    String lower = modId.toLowerCase(Locale.ROOT);
    addToken(tokens, lower);
    addToken(tokens, lower.replace(' ', '-'));
    addToken(tokens, lower.replace(' ', '_'));
    List<String> paths = new ArrayList<String>(tokens.size());
    for (String token : tokens) {
      paths.add(DIRECTORY + "/" + token + ".csv");
    }
    return paths;
  }

  private static void addToken(Set<String> tokens, String candidate) {
    if (CompanyCatalogSettings.isSafeToken(candidate)) {
      tokens.add(candidate);
    }
  }

  private static String trim(String value) {
    return value == null ? "" : value.trim();
  }

  private static List<PolicyEntryV1> immutableValues(Map<String, PolicyEntryV1> entries) {
    return Collections.unmodifiableList(new ArrayList<PolicyEntryV1>(entries.values()));
  }

  /** 单条显式势力公司政策。 */
  public static final class PolicyEntryV1 {
    private final String sourceModId;
    private final String factionId;
    private final String policy;

    public PolicyEntryV1(String sourceModId, String factionId, String policy) {
      this.sourceModId = Objects.requireNonNull(sourceModId, "sourceModId");
      this.factionId = Objects.requireNonNull(factionId, "factionId");
      this.policy = Objects.requireNonNull(policy, "policy");
    }

    public String sourceModId() {
      return sourceModId;
    }

    public String factionId() {
      return factionId;
    }

    public String policy() {
      return policy;
    }
  }
}
