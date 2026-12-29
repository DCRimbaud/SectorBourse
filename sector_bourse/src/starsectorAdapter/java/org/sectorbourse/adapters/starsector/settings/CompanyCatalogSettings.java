/*
 * 职责：读取原版公司目录、本模组目录和当前启用第三方 Mod 的目录分片，并应用玩家名称覆盖。
 * 边界：只通过游戏宿主 CSV API 和确定性候选路径读取分片，不直接访问文件系统；不改写规范 SourceModId 或 CompanyId。
 * 失败语义：核心目录读取失败返回空目录；候选缺失静默跳过，已存在分片解析失败或匹配歧义记录 warning 并跳过；最终目录校验沿用 ABI155 fail-closed。
 * 生命周期：缓存由当前 Campaign 会话持有，在安装、替换、F8 和关闭时随会话释放；无会话调用不缓存。
 */
package org.sectorbourse.adapters.starsector.settings;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModSpecAPI;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import org.apache.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.sectorbourse.adapters.starsector.SectorBourseModPlugin;
import org.sectorbourse.adapters.starsector.settings.StarsectorPlayerSettingsPolicyProjectionV1.CompanyCatalogOverridesPolicyV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;

/** 读取运行时公司目录资源的宿主适配器。 */
public final class CompanyCatalogSettings {
  private static final String MOD_ID = "sector_bourse";
  private static final String VANILLA_MOD_ID = "vanilla";
  private static final String CATALOG_PATH = "data/config/sector_bourse/company_catalog.csv";
  private static final String CATALOG_DIRECTORY = "data/config/sector_bourse/company_catalog.d";
  private static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";
  private static final Logger LOG = Global.getLogger(CompanyCatalogSettings.class);

  /** 本模组随包发布的全部分片文件名，覆盖运行时可直接读取的内置公司目录。 */
  private static final List<String> BUILTIN_CATALOG_FILE_NAMES =
      Collections.unmodifiableList(
          Arrays.asList(
              "adversary.csv",
              "apex_design.csv",
              "ArcLightBureau.csv",
              "Avali_Mod_Core.csv",
              "blackrock_driveyards.csv",
              "BlueSeaFisher.csv",
              "CFT.csv",
              "CjyToyBox.csv",
              "Dia_TheBlueGlacier.csv",
              "diableavionics.csv",
              "domainReformed.csv",
              "domhist.csv",
              "EmergentThreats_IX_Revival.csv",
              "Eridani_Combine.csv",
              "FarsightDrive.csv",
              "fob.csv",
              "FSF_MilitaryCorporation.csv",
              "Goat_Aviation_Bureau.csv",
              "HaloDynamicsShipIndustry.csv",
              "Hdbyunm.csv",
              "HMI_brighton.csv",
              "HMI.csv",
              "Imperium.csv",
              "Jadeite_design.csv",
              "JKF.csv",
              "JYD.csv",
              "kadur_remnant.csv",
              "kk.csv",
              "knights_of_ludd.csv",
              "kyeltziv.csv",
              "LLI.csv",
              "looted_sector_cn.csv",
              "Mayasuran Navy.csv",
              "mayorate.csv",
              "mik.csv",
              "misaier.csv",
              "MPS.csv",
              "Nightcross.csv",
              "nomads.csv",
              "ORK.csv",
              "Polaris_Prime.csv",
              "Red_stripe.csv",
              "roider.csv",
              "SCY.csv",
              "sector_bourse.csv",
              "SGB.csv",
              "shadow_ships.csv",
              "sikr.csv",
              "Silence_K1eer4y.csv",
              "stardustventures.csv",
              "Sylphon_RnD.csv",
              "TouchOfVanilla_vri.csv",
              "TTSC.csv",
              "XhanEmpire.csv"));

  private static final CatalogSource PRODUCTION_SOURCE = new ProductionCatalogSource();

  private CompanyCatalogSettings() {}

  /** 返回当前会话目录；成功读取后缓存，无会话时直接读取，失败时返回空目录。 */
  public static CompanyCatalogV1 load() {
    CacheV1 cache = SectorBourseModPlugin.currentCampaignCompanyCatalogCache();
    if (cache != null) {
      return cache.load();
    }
    return read(PRODUCTION_SOURCE);
  }

  /**
   * 返回不含显示层覆盖的权威目录，供 Rust 目录生成、旧档追加、日观察和 ABI 快照比较使用。
   *
   * <p>显示名覆盖只属于当前宿主的展示视图，绝不能写入 committed 目录或参与 Rust 身份摘要。 有活动 Campaign 缓存时读取已安装的 canonical
   * 运行时目录；没有缓存时才重新读取静态分片。 该方法返回的条目仍可能带旧版本已误写入的覆盖值，用于保持与现有 Rust 快照逐字段一致； 新代码传给 Rust 的静态 additions 来自
   * {@link #readCanonical(CatalogSource)}，不会新增覆盖。
   */
  public static CompanyCatalogV1 loadCanonical() {
    CacheV1 cache = SectorBourseModPlugin.currentCampaignCompanyCatalogCache();
    if (cache != null) {
      // 活动会话必须优先使用 Rust 已提交/本次生成的目录，不能重新扫描 CSV 得到另一份身份序列。
      return cache.loadCanonical();
    }
    return readCanonical(PRODUCTION_SOURCE);
  }

  /** 清除当前会话缓存，供终端重开或调试刷新重新读取 CSV。 */
  public static void invalidate() {
    CacheV1 cache = SectorBourseModPlugin.currentCampaignCompanyCatalogCache();
    if (cache != null) {
      cache.invalidate();
    }
  }

  /**
   * 把 Rust 已提交/已生成的目录安装进当前 Campaign 会话缓存。
   *
   * <p>显示名覆盖只在展示层应用；目录身份、完整条目与状态仍以 Rust 返回值为权威。
   */
  public static CompanyCatalogV1 installRuntimeCatalog(CompanyCatalogV1 catalog) {
    Objects.requireNonNull(catalog, "catalog");
    CacheV1 cache = SectorBourseModPlugin.currentCampaignCompanyCatalogCache();
    if (cache != null) {
      cache.installRuntime(catalog);
      return cache.load();
    }
    return withRuntimeOverrides(catalog);
  }

  private static CompanyCatalogV1 withRuntimeOverrides(CompanyCatalogV1 catalog) {
    try {
      // 先剥离旧版本可能误写入 committed 目录的显示覆盖，再只按当前设置重新投影。
      // 这样用户清空覆盖后展示值会恢复 CSV 名称，而传回 Rust 的 canonical 目录仍保持不变。
      return CompanyCatalogV1.of(
          applyDisplayNameOverrides(
              stripDisplayNameOverrides(catalog.entries()), PRODUCTION_SOURCE));
    } catch (Exception | LinkageError failure) {
      LOG.warn("[SXB][CATALOG] Runtime catalog display override projection failed.", failure);
      return catalog;
    }
  }

  private static CompanyCatalogV1 read(CatalogSource source) {
    try {
      // 展示目录 = 原始 CSV 分片 + 当前会话显示覆盖；覆盖仅存在于本返回值，不进入持久化。
      List<CompanyCatalogEntryV1> entries = readEntries(source);
      return CompanyCatalogV1.of(applyDisplayNameOverrides(entries, source));
    } catch (Exception | LinkageError failure) {
      LOG.warn("[SXB][CATALOG] Company catalog could not be loaded.", failure);
      return CompanyCatalogV1.empty();
    }
  }

  static CompanyCatalogV1 readCanonical(CatalogSource source) {
    try {
      // canonical 路径只构造 CSV 原始条目，明确不读取或应用 displayNameOverrides。
      // 后续若把这些条目送进 Rust committed 状态，显示设置变化不会改变目录哈希或旧档身份。
      return CompanyCatalogV1.of(readEntries(source));
    } catch (Exception | LinkageError failure) {
      LOG.warn("[SXB][CATALOG] Canonical company catalog could not be loaded.", failure);
      return CompanyCatalogV1.empty();
    }
  }

  static List<CompanyCatalogEntryV1> stripDisplayNameOverrides(
      List<CompanyCatalogEntryV1> entries) {
    Objects.requireNonNull(entries, "entries");
    // 只重建显示字段，CompanyId、名称基准、Ticker、来源和业务状态全部原样保留。
    List<CompanyCatalogEntryV1> result = new ArrayList<CompanyCatalogEntryV1>(entries.size());
    for (CompanyCatalogEntryV1 entry : entries) {
      result.add(entry.withDisplayNameOverride(null));
    }
    return result;
  }

  /**
   * 读取基础原版表、本模组表和当前启用第三方分片，供运行时与包内测试复用。
   *
   * <p>内置分片由固定文件名清单驱动，第三方分片按 Mod ID 及其规范化文件名候选读取；行内 SourceModId 始终是规范身份， 不随启用 Mod ID 改写。匹配先精确，再对
   * NFKC、Locale.ROOT 小写并仅保留 Unicode 字母数字的 key 做唯一性回退； 启用 ID 集合或候选规范来源出现歧义时记录 warning
   * 并跳过。第三方外部文件优先，外部没有匹配时才读取内置回退。 单个第三方文件失败不阻断其它来源；核心表和本模组表失败向上抛出，由 {@link #read(CatalogSource)}
   * 失败关闭。
   */
  static List<CompanyCatalogEntryV1> readEntries(CatalogSource source) throws Exception {
    Objects.requireNonNull(source, "source");
    List<CompanyCatalogEntryV1> entries = new ArrayList<CompanyCatalogEntryV1>();
    entries.addAll(parseRows(source.loadCsv(CATALOG_PATH, MOD_ID), VANILLA_MOD_ID));
    entries.addAll(
        parseRows(source.loadCsv(CATALOG_DIRECTORY + "/" + MOD_ID + ".csv", MOD_ID), MOD_ID));

    List<String> enabledModIds = source.enabledModIds();
    if (enabledModIds == null || enabledModIds.isEmpty()) {
      return entries;
    }

    Set<String> seenEnabled = new HashSet<String>();
    seenEnabled.add(VANILLA_MOD_ID);
    seenEnabled.add(MOD_ID);
    Map<String, Integer> enabledKeyCounts = new LinkedHashMap<String, Integer>();
    incrementKey(enabledKeyCounts, VANILLA_MOD_ID);
    incrementKey(enabledKeyCounts, MOD_ID);
    List<String> enabledThirdParty = new ArrayList<String>();
    for (String modId : enabledModIds) {
      if (modId == null || modId.trim().isEmpty() || !seenEnabled.add(modId)) {
        continue;
      }
      if (!isSafeModIdentity(modId)) {
        LOG.warn("[SXB][CATALOG] Skipping unsafe enabled mod id: " + modId);
        continue;
      }
      enabledThirdParty.add(modId);
      incrementKey(enabledKeyCounts, modId);
    }
    if (enabledThirdParty.isEmpty()) {
      return entries;
    }

    List<CatalogFragment> builtinFragments = null;
    for (String modId : enabledThirdParty) {
      List<CatalogFragment> externalFragments = loadFragments(source, modId);
      List<CatalogFragment> exactExternal = exactFragments(externalFragments, modId);
      if (!exactExternal.isEmpty()) {
        addValidated(
            entries, source, singleFragment(exactExternal, modId, "exact external"), modId);
        continue;
      }

      if (builtinFragments == null) {
        builtinFragments = loadFragments(source, MOD_ID);
      }
      List<CatalogFragment> exactBuiltin = exactFragments(builtinFragments, modId);
      if (!exactBuiltin.isEmpty()) {
        addValidated(entries, source, singleFragment(exactBuiltin, modId, "exact builtin"), modId);
        continue;
      }

      String normalizedKey = normalizeModIdKey(modId);
      Integer enabledCount = enabledKeyCounts.get(normalizedKey);
      if (normalizedKey.isEmpty() || enabledCount == null || enabledCount != 1) {
        LOG.warn("[SXB][CATALOG] Skipping ambiguous normalized enabled mod id: " + modId);
        continue;
      }

      List<CatalogFragment> normalizedExternal =
          normalizedFragments(externalFragments, normalizedKey);
      List<CatalogFragment> normalizedBuiltin =
          normalizedFragments(builtinFragments, normalizedKey);
      Set<String> canonicalSourceIds = new LinkedHashSet<String>();
      for (CatalogFragment fragment : normalizedExternal) {
        canonicalSourceIds.add(fragment.canonicalSourceModId);
      }
      for (CatalogFragment fragment : normalizedBuiltin) {
        canonicalSourceIds.add(fragment.canonicalSourceModId);
      }
      if (canonicalSourceIds.isEmpty()) {
        continue;
      }
      if (canonicalSourceIds.size() > 1) {
        LOG.warn(
            "[SXB][CATALOG] Skipping ambiguous normalized catalog sources for enabled mod "
                + modId
                + ".");
        continue;
      }

      String canonicalSourceId = canonicalSourceIds.iterator().next();
      List<CatalogFragment> externalCandidates =
          withCanonicalSource(normalizedExternal, canonicalSourceId);
      List<CatalogFragment> builtinCandidates =
          withCanonicalSource(normalizedBuiltin, canonicalSourceId);
      List<CatalogFragment> selectedCandidates =
          !externalCandidates.isEmpty() ? externalCandidates : builtinCandidates;
      CatalogFragment selected =
          singleFragment(selectedCandidates, modId, "normalized " + canonicalSourceId);
      if (selected != null) {
        addValidated(entries, source, selected, modId);
      }
    }
    return entries;
  }

  private static List<CompanyCatalogEntryV1> parseRows(JSONArray rows, String expectedSourceModId)
      throws Exception {
    ParsedFragment parsed = parseFragmentRows(rows);
    if (!expectedSourceModId.equals(parsed.sourceModId)) {
      throw new IllegalArgumentException(
          "company catalog SourceModId does not match file owner: " + parsed.sourceModId);
    }
    return parsed.entries;
  }

  private static ParsedFragment parseFragmentRows(JSONArray rows) throws Exception {
    if (rows == null || rows.length() == 0) {
      throw new IllegalArgumentException("company catalog rows are missing");
    }
    String canonicalSourceModId = null;
    List<CompanyCatalogEntryV1> entries = new ArrayList<CompanyCatalogEntryV1>(rows.length());
    // 同一 Mod 分片可登记多个势力（包括其动态分裂势力），但每行 SourceModId 必须一致且等于分片归属 Mod。
    for (int index = 0; index < rows.length(); index++) {
      JSONObject row = rows.getJSONObject(index);
      if (row == null || row.length() != 10) {
        throw new IllegalArgumentException("company catalog row must contain exactly 10 columns");
      }
      String sourceModId = row.getString("SourceModId");
      if (!isSafeModIdentity(sourceModId)) {
        throw new IllegalArgumentException("company catalog has unsafe SourceModId");
      }
      if (canonicalSourceModId == null) {
        canonicalSourceModId = sourceModId;
      } else if (!canonicalSourceModId.equals(sourceModId)) {
        throw new IllegalArgumentException(
            "company catalog fragment mixes SourceModId values: " + sourceModId);
      }
      entries.add(
          new CompanyCatalogEntryV1(
              row.getString("CompanyId"),
              row.getString("ProfileId"),
              sourceModId,
              row.getString("FactionId"),
              row.getString("CategoryId"),
              row.getString("ChineseName"),
              row.getString("EnglishName"),
              row.getString("Ticker"),
              row.getString("CatalogSource"),
              row.getString("RuntimeState")));
    }
    return new ParsedFragment(canonicalSourceModId, entries);
  }

  private static List<CatalogFragment> loadFragments(CatalogSource source, String ownerModId) {
    List<String> relativePaths;
    try {
      relativePaths = source.catalogCandidatePaths(ownerModId);
    } catch (Exception | LinkageError failure) {
      LOG.warn(
          "[SXB][CATALOG] Could not build company catalog candidates for mod " + ownerModId + ".",
          failure);
      return Collections.emptyList();
    }
    if (relativePaths == null || relativePaths.isEmpty()) {
      return Collections.emptyList();
    }
    List<CatalogFragment> fragments = new ArrayList<CatalogFragment>();
    for (String relativePath : relativePaths) {
      if (relativePath == null) {
        continue;
      }
      if (MOD_ID.equals(ownerModId)
          && relativePath.equals(CATALOG_DIRECTORY + "/" + MOD_ID + ".csv")) {
        continue;
      }
      if (!isSafeCatalogPath(relativePath)) {
        LOG.warn("[SXB][CATALOG] Skipping unsafe company catalog path: " + relativePath);
        continue;
      }
      CatalogFragment fragment = loadFragment(source, ownerModId, relativePath);
      if (fragment != null) {
        fragments.add(fragment);
      }
    }
    return fragments;
  }

  private static CatalogFragment loadFragment(
      CatalogSource source, String ownerModId, String relativePath) {
    try {
      JSONArray rows = source.loadOptionalCsv(relativePath, ownerModId);
      if (rows == null) {
        return null;
      }
      ParsedFragment parsed = parseFragmentRows(rows);
      return new CatalogFragment(relativePath, parsed.sourceModId, parsed.entries);
    } catch (Exception | LinkageError failure) {
      LOG.warn(
          "[SXB][CATALOG] Skipping malformed company catalog "
              + relativePath
              + " from mod "
              + ownerModId
              + ".",
          failure);
      return null;
    }
  }

  private static void addValidated(
      List<CompanyCatalogEntryV1> entries,
      CatalogSource source,
      CatalogFragment fragment,
      String enabledModId) {
    if (fragment == null) {
      return;
    }
    try {
      List<CompanyCatalogEntryV1> validated = source.validateFile(fragment.entries);
      if (validated == null) {
        throw new IllegalArgumentException("validated company catalog is missing");
      }
      entries.addAll(validated);
    } catch (Exception | LinkageError failure) {
      LOG.warn(
          "[SXB][CATALOG] Skipping malformed company catalog for enabled mod "
              + enabledModId
              + " ("
              + fragment.relativePath
              + ").",
          failure);
    }
  }

  private static List<CatalogFragment> exactFragments(
      List<CatalogFragment> fragments, String enabledModId) {
    List<CatalogFragment> matches = new ArrayList<CatalogFragment>();
    for (CatalogFragment fragment : fragments) {
      if (enabledModId.equals(fragment.canonicalSourceModId)) {
        matches.add(fragment);
      }
    }
    return matches;
  }

  private static List<CatalogFragment> normalizedFragments(
      List<CatalogFragment> fragments, String normalizedKey) {
    List<CatalogFragment> matches = new ArrayList<CatalogFragment>();
    for (CatalogFragment fragment : fragments) {
      if (normalizedKey.equals(normalizeModIdKey(fragment.canonicalSourceModId))) {
        matches.add(fragment);
      }
    }
    return matches;
  }

  private static List<CatalogFragment> withCanonicalSource(
      List<CatalogFragment> fragments, String canonicalSourceModId) {
    List<CatalogFragment> matches = new ArrayList<CatalogFragment>();
    for (CatalogFragment fragment : fragments) {
      if (canonicalSourceModId.equals(fragment.canonicalSourceModId)) {
        matches.add(fragment);
      }
    }
    return matches;
  }

  private static CatalogFragment singleFragment(
      List<CatalogFragment> fragments, String enabledModId, String matchKind) {
    if (fragments.size() == 1) {
      return fragments.get(0);
    }
    if (fragments.size() > 1) {
      LOG.warn(
          "[SXB][CATALOG] Skipping ambiguous company catalog files for enabled mod "
              + enabledModId
              + " ("
              + matchKind
              + ").");
    }
    return null;
  }

  private static boolean isSafeCatalogPath(String relativePath) {
    String prefix = CATALOG_DIRECTORY + "/";
    if (!relativePath.startsWith(prefix)) {
      return false;
    }
    String fileName = relativePath.substring(prefix.length());
    if (fileName.isEmpty() || fileName.indexOf('/') >= 0 || fileName.indexOf('\\') >= 0) {
      return false;
    }
    if (!fileName.toLowerCase(Locale.ROOT).endsWith(".csv")) {
      return false;
    }
    String token = fileName.substring(0, fileName.length() - 4);
    return isSafeToken(token);
  }

  private static void incrementKey(Map<String, Integer> counts, String value) {
    String key = normalizeModIdKey(value);
    if (key.isEmpty()) {
      return;
    }
    Integer current = counts.get(key);
    counts.put(key, current == null ? 1 : current + 1);
  }

  private static List<CompanyCatalogEntryV1> applyDisplayNameOverrides(
      List<CompanyCatalogEntryV1> entries, CatalogSource source) {
    CompanyCatalogOverridesPolicyV1 policy;
    try {
      policy = source.loadOverrides();
    } catch (Exception | LinkageError failure) {
      LOG.warn("[SXB][CATALOG] Company display overrides could not be read.", failure);
      return entries;
    }
    if (policy == null) {
      return entries;
    }
    for (String warning : policy.warnings()) {
      LOG.warn("[SXB][CATALOG] " + warning);
    }
    if (policy.overrides().isEmpty()) {
      return entries;
    }
    try {
      return applyOverrides(entries, policy.overrides());
    } catch (RuntimeException failure) {
      LOG.warn("[SXB][CATALOG] Company display override validation failed.", failure);
      return entries;
    }
  }

  static List<CompanyCatalogEntryV1> applyOverrides(
      List<CompanyCatalogEntryV1> entries, Map<String, String> overrides) {
    Objects.requireNonNull(entries, "entries");
    Objects.requireNonNull(overrides, "overrides");
    List<CompanyCatalogEntryV1> result = new ArrayList<CompanyCatalogEntryV1>(entries.size());
    for (CompanyCatalogEntryV1 entry : entries) {
      String override = overrides.get(entry.companyId());
      result.add(override == null ? entry : entry.withDisplayNameOverride(override));
    }
    return result;
  }

  /**
   * 把逻辑 Mod ID 映射为安全文件名 token。
   *
   * <p>仅校验安全文件名 token；实际目录匹配由 {@link #normalizeModIdKey(String)} 与规范 SourceModId
   * 完成，允许大小写、空格和标点差异。拒绝空值、首尾空白、`.`/`..`、连续 `..`、 路径分隔符、控制字符和 Windows 禁止字符。
   */
  static String fileTokenForModId(String modId) {
    return isSafeToken(modId) ? modId : null;
  }

  /**
   * 计算 Mod ID / 规范 SourceModId 的安全规范化 key。
   *
   * <p>先做 NFKC，再按 Locale.ROOT 小写，仅保留 Unicode 字母与数字；空格、下划线、连字符、点号和其它标点 均被移除，不执行编辑距离或模糊猜测。
   */
  static String normalizeModIdKey(String value) {
    if (value == null) {
      return "";
    }
    String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    StringBuilder key = new StringBuilder(normalized.length());
    for (int index = 0; index < normalized.length(); ) {
      int codePoint = normalized.codePointAt(index);
      index += Character.charCount(codePoint);
      if (Character.isLetterOrDigit(codePoint)) {
        key.appendCodePoint(codePoint);
      }
    }
    return key.toString();
  }

  /** 校验启用 Mod ID 与规范 SourceModId 不包含路径穿越、控制字符或 Windows 禁止字符。 */
  static boolean isSafeModIdentity(String value) {
    if (!isSafeIdentityText(value) || hasEdgeWhitespace(value)) {
      return false;
    }
    String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC);
    return isSafeIdentityText(normalized) && !hasEdgeWhitespace(normalized);
  }

  private static boolean isSafeIdentityText(String value) {
    if (value == null
        || value.isEmpty()
        || ".".equals(value)
        || "..".equals(value)
        || value.contains("..")
        || value.indexOf('/') >= 0
        || value.indexOf('\\') >= 0) {
      return false;
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (Character.isISOControl(character) || "<>:\"|?*".indexOf(character) >= 0) {
        return false;
      }
    }
    return true;
  }

  private static boolean hasEdgeWhitespace(String value) {
    if (value == null || value.isEmpty()) {
      return false;
    }
    int first = value.codePointAt(0);
    int last = value.codePointBefore(value.length());
    return isWhitespace(first) || isWhitespace(last);
  }

  private static boolean isWhitespace(int codePoint) {
    return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint);
  }

  static boolean isSafeToken(String value) {
    if (value == null
        || value.isEmpty()
        || !value.equals(value.trim())
        || ".".equals(value)
        || "..".equals(value)
        || value.contains("..")
        || value.indexOf('/') >= 0
        || value.indexOf('\\') >= 0) {
      return false;
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (Character.isISOControl(character) || "<>:\"|?*".indexOf(character) >= 0) {
        return false;
      }
      boolean allowed =
          (character >= 'a' && character <= 'z')
              || (character >= 'A' && character <= 'Z')
              || (character >= '0' && character <= '9')
              || character == ' '
              || character == '.'
              || character == '_'
              || character == '-';
      if (!allowed) {
        return false;
      }
    }
    return true;
  }

  /**
   * 生成某个 Mod 的确定性公司目录候选路径。
   *
   * <p>本模组使用随包固定清单，第三方 Mod 只尝试规范 Mod ID 及大小写/空格规范化后的安全文件名； 运行期不枚举目录，缺失候选由宿主读取器返回空。
   */
  static List<String> catalogCandidatesForMod(String modId) {
    if (MOD_ID.equals(modId)) {
      List<String> paths = new ArrayList<String>(BUILTIN_CATALOG_FILE_NAMES.size());
      for (String fileName : BUILTIN_CATALOG_FILE_NAMES) {
        String relativePath = CATALOG_DIRECTORY + "/" + fileName;
        if (isSafeCatalogPath(relativePath)) {
          paths.add(relativePath);
        }
      }
      Collections.sort(paths);
      return Collections.unmodifiableList(paths);
    }
    if (!isSafeToken(modId)) {
      return Collections.emptyList();
    }
    LinkedHashSet<String> tokens = new LinkedHashSet<String>();
    addCandidateToken(tokens, modId);
    String lower = modId.toLowerCase(Locale.ROOT);
    addCandidateToken(tokens, lower);
    addCandidateToken(tokens, lower.replace(' ', '-'));
    addCandidateToken(tokens, lower.replace(' ', '_'));
    List<String> paths = new ArrayList<String>(tokens.size());
    for (String token : tokens) {
      String relativePath = CATALOG_DIRECTORY + "/" + token + ".csv";
      if (isSafeCatalogPath(relativePath)) {
        paths.add(relativePath);
      }
    }
    return Collections.unmodifiableList(paths);
  }

  private static void addCandidateToken(Set<String> tokens, String candidate) {
    if (isSafeToken(candidate)) {
      tokens.add(candidate);
    }
  }

  static boolean isMissingCatalogResource(RuntimeException failure) {
    if (failure == null) {
      return false;
    }
    String message = failure.getMessage();
    return message != null
        && message.startsWith("Error loading [")
        && message.contains("] resource, not found in [");
  }

  /** 生产环境读取端口：所有文件和启用 Mod 状态都来自真实 SettingsAPI/ModManagerAPI。 */
  interface CatalogSource {
    List<String> enabledModIds() throws Exception;

    List<String> catalogCandidatePaths(String modId) throws Exception;

    JSONArray loadCsv(String relativePath, String modId) throws Exception;

    JSONArray loadOptionalCsv(String relativePath, String modId) throws Exception;

    List<CompanyCatalogEntryV1> validateFile(List<CompanyCatalogEntryV1> entries) throws Exception;

    CompanyCatalogOverridesPolicyV1 loadOverrides() throws Exception;
  }

  private static final class ProductionCatalogSource implements CatalogSource {
    @Override
    public List<String> enabledModIds() throws Exception {
      ModManagerAPI manager = Global.getSettings().getModManager();
      if (manager == null) {
        return Collections.emptyList();
      }
      List<ModSpecAPI> mods = manager.getEnabledModsCopy();
      if (mods == null || mods.isEmpty()) {
        return Collections.emptyList();
      }
      List<String> ids = new ArrayList<String>(mods.size());
      for (ModSpecAPI mod : mods) {
        if (mod != null) {
          ids.add(mod.getId());
        }
      }
      return ids;
    }

    @Override
    public List<String> catalogCandidatePaths(String modId) {
      return catalogCandidatesForMod(modId);
    }

    @Override
    public JSONArray loadCsv(String relativePath, String modId) throws Exception {
      return Global.getSettings().loadCSV(relativePath, modId);
    }

    @Override
    public JSONArray loadOptionalCsv(String relativePath, String modId) throws Exception {
      try {
        return Global.getSettings().loadCSV(relativePath, modId);
      } catch (RuntimeException missingResource) {
        if (isMissingCatalogResource(missingResource)) {
          return null;
        }
        throw missingResource;
      }
    }

    @Override
    public List<CompanyCatalogEntryV1> validateFile(List<CompanyCatalogEntryV1> entries)
        throws Exception {
      return CompanyCatalogV1.of(entries).entries();
    }

    @Override
    public CompanyCatalogOverridesPolicyV1 loadOverrides() {
      String merged = "{}";
      try {
        merged = LunaSettingsBridge.load(SETTINGS_PATH).toString();
      } catch (Exception | LinkageError failure) {
        LOG.warn("[SXB][CATALOG] Company display overrides could not be read.", failure);
        return null;
      }
      try {
        return StarsectorPlayerSettingsPolicyProjectionV1.INSTANCE.resolveCompanyCatalogOverrides(
            merged);
      } catch (RuntimeException | LinkageError failure) {
        LOG.warn("[SXB][CATALOG] Company display overrides could not be resolved.", failure);
        return null;
      }
    }
  }

  private static final class ParsedFragment {
    private final String sourceModId;
    private final List<CompanyCatalogEntryV1> entries;

    private ParsedFragment(String sourceModId, List<CompanyCatalogEntryV1> entries) {
      this.sourceModId = sourceModId;
      this.entries = entries;
    }
  }

  private static final class CatalogFragment {
    private final String relativePath;
    private final String canonicalSourceModId;
    private final List<CompanyCatalogEntryV1> entries;

    private CatalogFragment(
        String relativePath, String canonicalSourceModId, List<CompanyCatalogEntryV1> entries) {
      this.relativePath = relativePath;
      this.canonicalSourceModId = canonicalSourceModId;
      this.entries = entries;
    }
  }

  /** 单个 Campaign 会话独占的公司目录缓存；关闭后释放目录并拒绝复活。 */
  public static final class CacheV1 implements AutoCloseable {
    private final Object lock = new Object();
    private final Supplier<CompanyCatalogV1> loader;
    private final Supplier<CompanyCatalogV1> canonicalLoader;
    private CompanyCatalogV1 value;
    private CompanyCatalogV1 canonicalValue;
    private CompanyCatalogV1 runtimeCatalog;
    private volatile boolean closed;

    public CacheV1() {
      this(() -> read(PRODUCTION_SOURCE), () -> readCanonical(PRODUCTION_SOURCE));
    }

    CacheV1(Supplier<CompanyCatalogV1> loader) {
      this.loader = Objects.requireNonNull(loader, "loader");
      // 测试注入的单 loader 同时承担展示与 canonical 语义，保持原缓存契约与调用计数不变。
      this.canonicalLoader = this.loader;
    }

    private CacheV1(Supplier<CompanyCatalogV1> loader, Supplier<CompanyCatalogV1> canonicalLoader) {
      this.loader = Objects.requireNonNull(loader, "loader");
      this.canonicalLoader = Objects.requireNonNull(canonicalLoader, "canonicalLoader");
    }

    public CompanyCatalogV1 load() {
      synchronized (lock) {
        if (closed) {
          throw new IllegalStateException("campaign company catalog cache is closed");
        }
        if (value == null) {
          // 有 Rust 运行时目录时只在其 canonical 内容上投影当前显示覆盖；否则读取静态展示目录。
          value =
              runtimeCatalog == null
                  ? Objects.requireNonNull(loader.get(), "company catalog")
                  : withRuntimeOverrides(runtimeCatalog);
        }
        return value;
      }
    }

    public CompanyCatalogV1 loadCanonical() {
      synchronized (lock) {
        if (closed) {
          throw new IllegalStateException("campaign company catalog cache is closed");
        }
        if (canonicalValue == null) {
          // Rust 已安装目录与 ABI 比较必须逐字段一致；没有运行时目录时才读取静态 canonical。
          canonicalValue =
              runtimeCatalog == null
                  ? Objects.requireNonNull(canonicalLoader.get(), "canonical company catalog")
                  : runtimeCatalog;
        }
        return canonicalValue;
      }
    }

    public void invalidate() {
      synchronized (lock) {
        if (!closed) {
          // 显示缓存始终重建；canonical 缓存只在已有 Rust 安装目录时直接复用该权威对象。
          canonicalValue = runtimeCatalog;
          value = runtimeCatalog == null ? null : withRuntimeOverrides(runtimeCatalog);
        }
      }
    }

    /**
     * 清除尚未随 authority 一起提交的运行时目录，只保留后续重新发现静态分片的能力。
     *
     * <p>生命周期边界：恢复流程可能在目录同步后、authority 接管前失败并关闭临时 live handle。此时已安装目录只属于被丢弃的候选状态，不能继续作为 canonical
     * 或展示缓存 留给下一次恢复、UI 或日观察使用；清空后两套缓存都会在下次读取时由当前静态分片重新 构建。缓存已关闭时保持幂等空操作，避免会话清理覆盖原始恢复失败。
     */
    public void clearRuntimeCatalog() {
      synchronized (lock) {
        if (closed) {
          return;
        }
        runtimeCatalog = null;
        canonicalValue = null;
        value = null;
      }
    }

    /** 用 Rust 已校验的运行时目录替换当前会话缓存；关闭后的缓存拒绝复活。 */
    public void installRuntime(CompanyCatalogV1 runtimeCatalog) {
      synchronized (lock) {
        if (closed) {
          throw new IllegalStateException("campaign company catalog cache is closed");
        }
        this.runtimeCatalog = Objects.requireNonNull(runtimeCatalog, "runtimeCatalog");
        // 安装动作同时刷新 canonical 与展示缓存，防止旧展示覆盖在 ABI162 追加后残留。
        this.canonicalValue = runtimeCatalog;
        this.value = withRuntimeOverrides(runtimeCatalog);
      }
    }

    public boolean isClosed() {
      return closed;
    }

    @Override
    public void close() {
      synchronized (lock) {
        closed = true;
        value = null;
        canonicalValue = null;
        runtimeCatalog = null;
      }
    }
  }
}
