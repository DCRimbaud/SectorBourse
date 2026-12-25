/*
 * 职责：读取原版公司目录、本模组目录和当前启用第三方 Mod 的目录分片，并应用玩家名称覆盖。
 * 边界：只做宿主 CSV/Mod 文件发现读取、安全规范化匹配、会话独占缓存和 DTO 映射；不改写规范 SourceModId 或 CompanyId。
 * 失败语义：核心目录读取失败返回空目录；单个第三方文件失败或匹配歧义记录 warning 并跳过；最终目录校验沿用 ABI155 fail-closed。
 * 生命周期：缓存由当前 Campaign 会话持有，在安装、替换、F8 和关闭时随会话释放；无会话调用不缓存。
 */
package org.sectorbourse.adapters.starsector.settings;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModSpecAPI;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.Normalizer;
import java.util.ArrayList;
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

  /** 清除当前会话缓存，供终端重开或调试刷新重新读取 CSV。 */
  public static void invalidate() {
    CacheV1 cache = SectorBourseModPlugin.currentCampaignCompanyCatalogCache();
    if (cache != null) {
      cache.invalidate();
    }
  }

  private static CompanyCatalogV1 read(CatalogSource source) {
    try {
      List<CompanyCatalogEntryV1> entries = readEntries(source);
      return CompanyCatalogV1.of(applyDisplayNameOverrides(entries, source));
    } catch (Exception | LinkageError failure) {
      LOG.warn("[SXB][CATALOG] Company catalog could not be loaded.", failure);
      return CompanyCatalogV1.empty();
    }
  }

  /**
   * 读取基础原版表、本模组表和当前启用第三方分片，供运行时与包内测试复用。
   *
   * <p>目录发现按 {@code company_catalog.d/*.csv} 扫描，行内 SourceModId 始终是规范身份，不随启用 Mod ID 改写。匹配先精确，再对
   * NFKC、Locale.ROOT 小写并仅保留 Unicode 字母数字的 key 做唯一性回退；启用 ID 集合或候选规范来源出现歧义时记录 warning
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
      relativePaths = source.listCatalogFiles(ownerModId);
    } catch (Exception | LinkageError failure) {
      LOG.warn(
          "[SXB][CATALOG] Could not list company catalog directory for mod " + ownerModId + ".",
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
      ParsedFragment parsed = parseFragmentRows(source.loadCsv(relativePath, ownerModId));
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

  /** 生产环境读取端口：所有文件和启用 Mod 状态都来自真实 SettingsAPI/ModManagerAPI。 */
  interface CatalogSource {
    List<String> enabledModIds() throws Exception;

    List<String> listCatalogFiles(String modId) throws Exception;

    JSONArray loadCsv(String relativePath, String modId) throws Exception;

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
    public List<String> listCatalogFiles(String modId) throws Exception {
      ModManagerAPI manager = Global.getSettings().getModManager();
      ModSpecAPI mod = manager == null ? null : manager.getModSpec(modId);
      if (mod == null || mod.getPath() == null || mod.getPath().trim().isEmpty()) {
        return Collections.emptyList();
      }
      Path root = Paths.get(mod.getPath()).toAbsolutePath().normalize();
      Path directory = root.resolve(CATALOG_DIRECTORY).normalize();
      if (!directory.startsWith(root) || !Files.isDirectory(directory)) {
        return Collections.emptyList();
      }
      List<String> paths = new ArrayList<String>();
      try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
        for (Path entry : stream) {
          String fileName = entry.getFileName().toString();
          if (!fileName.toLowerCase(Locale.ROOT).endsWith(".csv")) {
            continue;
          }
          Path candidate = entry.toAbsolutePath().normalize();
          if (!candidate.startsWith(directory) || !Files.isRegularFile(candidate)) {
            continue;
          }
          paths.add(CATALOG_DIRECTORY + "/" + fileName);
        }
      }
      Collections.sort(paths);
      return paths;
    }

    @Override
    public JSONArray loadCsv(String relativePath, String modId) throws Exception {
      return Global.getSettings().loadCSV(relativePath, modId);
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
    private CompanyCatalogV1 value;
    private volatile boolean closed;

    public CacheV1() {
      this(() -> read(PRODUCTION_SOURCE));
    }

    CacheV1(Supplier<CompanyCatalogV1> loader) {
      this.loader = Objects.requireNonNull(loader, "loader");
    }

    public CompanyCatalogV1 load() {
      synchronized (lock) {
        if (closed) {
          throw new IllegalStateException("campaign company catalog cache is closed");
        }
        if (value == null) {
          value = Objects.requireNonNull(loader.get(), "company catalog");
        }
        return value;
      }
    }

    public void invalidate() {
      synchronized (lock) {
        if (!closed) {
          value = null;
        }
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
      }
    }
  }
}
