/*
 * 职责：集中声明 0.10.1 离线 UI 预览场景，并为渲染脚本和构建门禁提供同一份清单。
 * 边界：只描述预览名称、工作区、属性与额外参数，不构造业务状态，也不替代生产 retained 场景。
 * 不变量：名称唯一且可作为稳定文件名；玩家可见工作区、账户活动模式和公司研究页签都必须有场景。
 * 失败语义：清单自检或产物核验不通过时直接返回非零退出码，禁止缺失主题/语言图或带诊断的图通过门禁。
 */
package org.sectorbourse.preview;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.sectorbourse.ui.AccountActivityModeV1;
import org.sectorbourse.ui.CompanyResearchSectionV1;
import org.sectorbourse.ui.WorkspaceId;

/** 预览场景唯一注册表；PowerShell 渲染器与 Gradle 门禁均通过命令行读取。 */
public final class PreviewScenarioCatalogV1 {
  private static final Pattern SAFE_NAME = Pattern.compile("^[a-z0-9]+(?:-[a-z0-9]+)*$");
  private static final Pattern SAFE_PROPERTY =
      Pattern.compile("^sxb\\.preview\\.[a-zA-Z0-9]+=[A-Za-z0-9._-]+$");
  private static final List<String> LOCALES =
      Collections.unmodifiableList(Arrays.asList("zh-Hans", "en-US"));
  private static final List<String> THEMES =
      Collections.unmodifiableList(Arrays.asList("light", "dark"));
  private static final List<ScenarioV1> SCENARIOS = scenarios();

  private PreviewScenarioCatalogV1() {}

  /** 命令行入口：默认输出 TSV；自检仅检查声明闭合，产物核验检查实际 PNG 与 README。 */
  public static void main(String[] args) throws IOException {
    String command = args.length == 0 ? "--print-tsv" : args[0];
    if ("--print-tsv".equals(command)) {
      printTsv();
      return;
    }
    if ("--self-test".equals(command)) {
      selfTest();
      System.out.println("PREVIEW_SCENARIO_CATALOG=PASS scenarios=" + SCENARIOS.size());
      return;
    }
    if ("--verify-artifacts".equals(command)) {
      if (args.length < 2) {
        throw new IllegalArgumentException(
            "usage: --verify-artifacts <preview-root> [--jobs name1,name2]");
      }
      Set<String> selected = selectedJobs(args);
      verifyArtifacts(Paths.get(args[1]).toAbsolutePath().normalize(), selected);
      System.out.println(
          "PREVIEW_ARTIFACTS=PASS scenarios="
              + selected.size()
              + " locales="
              + LOCALES.size()
              + " themes="
              + THEMES.size());
      return;
    }
    throw new IllegalArgumentException("unknown preview catalog command: " + command);
  }

  static List<ScenarioV1> scenarios() {
    List<ScenarioV1> output = new ArrayList<ScenarioV1>();
    output.add(scenario("account-ledger", "account", props("sxb.preview.accountTab=ledger")));
    output.add(
        scenario(
            "account-fills",
            "account",
            props("sxb.preview.accountTab=fills", "sxb.preview.scroll=bottom")));
    output.add(
        scenario(
            "account-risk-events",
            "account",
            props("sxb.preview.accountTab=risk", "sxb.preview.scroll=bottom")));
    output.add(
        scenario(
            "account-calendar-month-amount",
            "account",
            props("sxb.preview.accountCalendar=month", "sxb.preview.calendarMetric=amount")));
    output.add(
        scenario(
            "account-calendar-month-percent",
            "account",
            props("sxb.preview.accountCalendar=month", "sxb.preview.calendarMetric=percent")));
    output.add(
        scenario(
            "account-calendar-year-amount",
            "account",
            props("sxb.preview.accountCalendar=year", "sxb.preview.calendarMetric=amount")));
    output.add(
        scenario(
            "account-calendar-year-percent",
            "account",
            props("sxb.preview.accountCalendar=year", "sxb.preview.calendarMetric=percent")));
    output.add(scenario("orders-active", "orders", props()));
    output.add(scenario("orders-history", "orders", props("sxb.preview.ordersHistory=true")));
    output.add(
        scenario(
            "company-overview",
            "company",
            props("sxb.preview.companySection=overview", "sxb.preview.companyFilter=faction")));
    output.add(
        scenario(
            "company-operations",
            "company",
            props(
                "sxb.preview.companySection=operations_assets",
                "sxb.preview.companyFilter=industry")));
    output.add(
        scenario(
            "company-financials",
            "company",
            props("sxb.preview.companySection=financials", "sxb.preview.companyFilter=faction")));
    output.add(
        scenario(
            "company-ownership",
            "company",
            props("sxb.preview.companySection=ownership", "sxb.preview.companyFilter=faction")));
    output.add(
        scenario(
            "company-news",
            "company",
            props("sxb.preview.companySection=news", "sxb.preview.companyFilter=faction")));
    output.add(
        scenario(
            "company-news-detail",
            "company",
            props(
                "sxb.preview.companySection=news",
                "sxb.preview.companyFilter=faction",
                "sxb.preview.companyNewsDetail=true")));
    output.add(
        scenario(
            "company-filter-faction",
            "company",
            props("sxb.preview.companyFilterPopover=faction")));
    output.add(
        scenario(
            "company-filter-industry",
            "company",
            props("sxb.preview.companyFilterPopover=industry")));
    output.add(scenario("porthole", "porthole", props()));
    output.add(scenario("trading", "trading", props()));
    output.add(scenario("markets-list", "markets", props("sxb.preview.marketView=list")));
    output.add(
        scenario(
            "markets-grouped", "markets", props("sxb.preview.marketView=list"), extras("grouped")));
    output.add(scenario("markets-heatmap", "markets", props("sxb.preview.marketView=heatmap")));
    output.add(
        scenario(
            "markets-heatmap-companies",
            "markets",
            props("sxb.preview.marketView=heatmap", "sxb.preview.marketHeatmapScope=company")));
    output.add(
        scenario(
            "markets-ranking-sectors",
            "markets",
            props("sxb.preview.marketView=heatmap", "sxb.preview.marketRanking=sectors")));
    output.add(
        scenario(
            "markets-ranking-companies",
            "markets",
            props(
                "sxb.preview.marketView=heatmap",
                "sxb.preview.marketHeatmapScope=company",
                "sxb.preview.marketRanking=companies")));
    output.add(
        scenario(
            "company-candidate", "company-candidate", props("sxb.preview.companyCandidate=true")));
    output.add(scenario("input", "input", props()));
    output.add(scenario("exit-plan", "exit-plan", props()));
    output.add(scenario("company-migration", "company-migration", props()));
    output.add(scenario("company-migration-blocked", "company-migration-blocked", props()));
    output.add(scenario("company-migration-failed", "company-migration-failed", props()));
    return Collections.unmodifiableList(output);
  }

  private static void printTsv() {
    for (ScenarioV1 scenario : SCENARIOS) {
      System.out.println(
          scenario.name
              + "\t"
              + scenario.workspace
              + "\t"
              + joinOrDash(scenario.extras)
              + "\t"
              + joinOrDash(scenario.properties));
    }
  }

  private static void selfTest() {
    List<String> failures = new ArrayList<String>();
    Set<String> names = new LinkedHashSet<String>();
    Set<String> workspaces = new HashSet<String>();
    for (ScenarioV1 scenario : SCENARIOS) {
      if (!names.add(scenario.name)) {
        failures.add("duplicate preview scenario name: " + scenario.name);
      }
      if (!SAFE_NAME.matcher(scenario.name).matches()) {
        failures.add("unsafe preview scenario name: " + scenario.name);
      }
      if (!TradingWorkstationPreview.Workspace.supports(scenario.workspace)) {
        failures.add("unknown preview workspace: " + scenario.name + " -> " + scenario.workspace);
      }
      workspaces.add(scenario.workspace);
      for (String property : scenario.properties) {
        if (!SAFE_PROPERTY.matcher(property).matches()) {
          failures.add("invalid preview property for " + scenario.name + ": " + property);
        }
      }
      for (String extra : scenario.extras) {
        if (!"grouped".equals(extra)) {
          failures.add("unsupported preview extra for " + scenario.name + ": " + extra);
        }
      }
    }
    for (TradingWorkstationPreview.Workspace workspace :
        TradingWorkstationPreview.Workspace.values()) {
      if (workspace.requiresPlayerPreview() && !workspaces.contains(workspace.id())) {
        failures.add("player-facing preview workspace has no scenario: " + workspace.id());
      }
    }
    for (WorkspaceId workspace : WorkspaceId.values()) {
      if (workspace == WorkspaceId.OVERVIEW || workspace == WorkspaceId.DIAGNOSTICS) {
        continue;
      }
      String expected = previewWorkspaceFor(workspace);
      if (expected == null) {
        failures.add("workspace lacks explicit preview mapping: " + workspace.id());
      } else if (!workspaces.contains(expected)) {
        failures.add("workspace has no preview scenario: " + workspace.id() + " -> " + expected);
      }
    }
    verifyAccountActivityCoverage(failures);
    verifyCompanyResearchCoverage(failures);
    if (!failures.isEmpty()) {
      throw new IllegalStateException(
          "preview scenario catalog is incomplete: " + String.join("; ", failures));
    }
  }

  private static void verifyAccountActivityCoverage(List<String> failures) {
    for (AccountActivityModeV1 mode : AccountActivityModeV1.values()) {
      if (mode == AccountActivityModeV1.CALENDAR) {
        // 全屏日历已拆成独立 2×2 组合，不再属于底部三页签活动托盘。
        continue;
      }
      // 运行时的四种活动模式都由同一个生产枚举和页签承载；预览也必须逐一覆盖该枚举。
      String selector = "sxb.preview.accountTab=" + mode.id();
      if (!anyScenarioPropertyStartsWith(selector)) {
        failures.add("localized account activity tab has no preview scenario: " + mode.id());
      }
    }
    for (String scope : new String[] {"month", "year"}) {
      for (String metric : new String[] {"amount", "percent"}) {
        if (!anyScenarioHasProperties(
            "sxb.preview.accountCalendar=" + scope, "sxb.preview.calendarMetric=" + metric)) {
          failures.add("account calendar state lacks preview scenario: " + scope + "/" + metric);
        }
      }
    }
  }

  private static boolean anyScenarioHasProperties(String... required) {
    for (ScenarioV1 scenario : SCENARIOS) {
      boolean all = true;
      for (String property : required) {
        if (!scenario.properties.contains(property)) {
          all = false;
          break;
        }
      }
      if (all) {
        return true;
      }
    }
    return false;
  }

  private static void verifyCompanyResearchCoverage(List<String> failures) {
    for (CompanyResearchSectionV1 section : CompanyResearchSectionV1.values()) {
      String selector = "sxb.preview.companySection=" + section.id();
      if (!anyScenarioPropertyStartsWith(selector)) {
        failures.add("localized company research tab has no preview scenario: " + section.id());
      }
    }
  }

  private static boolean anyScenarioPropertyStartsWith(String prefix) {
    for (ScenarioV1 scenario : SCENARIOS) {
      for (String property : scenario.properties) {
        if (property.startsWith(prefix)) {
          return true;
        }
      }
    }
    return false;
  }

  private static String previewWorkspaceFor(WorkspaceId workspace) {
    switch (workspace) {
      case INSTRUMENT:
        return "trading";
      case MARKETS:
        return "markets";
      case ORDERS:
        return "orders";
      case ACCOUNT:
        return "account";
      case COMPANY_RESEARCH:
        return "company";
      case PORTHOLE:
        return "porthole";
      default:
        return null;
    }
  }

  private static Set<String> selectedJobs(String[] args) {
    Set<String> all = new LinkedHashSet<String>();
    for (ScenarioV1 scenario : SCENARIOS) {
      all.add(scenario.name);
    }
    if (args.length < 4) {
      return all;
    }
    if (!"--jobs".equals(args[2])) {
      throw new IllegalArgumentException("unknown --verify-artifacts option: " + args[2]);
    }
    Set<String> selected = new LinkedHashSet<String>();
    for (String name : args[3].split(",", -1)) {
      String checked = name.trim();
      if (!all.contains(checked)) {
        throw new IllegalArgumentException("unknown preview scenario: " + checked);
      }
      selected.add(checked);
    }
    if (selected.isEmpty()) {
      throw new IllegalArgumentException("preview artifact verification selected no scenarios");
    }
    return selected;
  }

  private static void verifyArtifacts(Path root, Set<String> selected) throws IOException {
    List<String> failures = new ArrayList<String>();
    if (!Files.isDirectory(root)) {
      throw new IllegalStateException("preview artifact root does not exist: " + root);
    }
    verifyDiagnosticsLog(root, failures);
    String readme =
        Files.isRegularFile(root.resolve("README.md"))
            ? new String(Files.readAllBytes(root.resolve("README.md")), StandardCharsets.UTF_8)
            : "";
    if (readme.isEmpty()) {
      failures.add("missing preview catalog README.md");
    }
    for (ScenarioV1 scenario : SCENARIOS) {
      if (!selected.contains(scenario.name)) {
        continue;
      }
      for (String theme : THEMES) {
        for (String locale : LOCALES) {
          String relative = theme + "/" + locale;
          Path image = root.resolve(theme).resolve(locale).resolve(scenario.name + ".png");
          verifyPng(image, failures);
          String link = "](" + relative + "/" + scenario.name + ".png)";
          if (!readme.contains(link)) {
            failures.add("README.md does not reference " + relative + "/" + scenario.name + ".png");
          }
        }
      }
    }
    verifyNoUnlistedPngs(root, selected, failures);
    if (!failures.isEmpty()) {
      throw new IllegalStateException(
          "preview artifact verification failed: " + String.join("; ", failures));
    }
  }

  private static void verifyDiagnosticsLog(Path root, List<String> failures) throws IOException {
    Path log = root.resolve("preview-diagnostics.log");
    if (!Files.isRegularFile(log)) {
      failures.add("missing preview-diagnostics.log");
      return;
    }
    String content = new String(Files.readAllBytes(log), StandardCharsets.UTF_8);
    if (content.startsWith("\ufeff")) {
      content = content.substring(1);
    }
    String normalized = content.replace("\r\n", "\n").trim();
    if (!"DIAGNOSTIC_COUNT=0".equals(normalized)) {
      failures.add("preview-diagnostics.log must contain DIAGNOSTIC_COUNT=0");
    }
  }

  private static void verifyPng(Path image, List<String> failures) throws IOException {
    if (!Files.isRegularFile(image)) {
      failures.add("missing preview image: " + image.getFileName());
      return;
    }
    byte[] bytes = Files.readAllBytes(image);
    if (bytes.length < 8
        || (bytes[0] & 0xff) != 0x89
        || bytes[1] != 'P'
        || bytes[2] != 'N'
        || bytes[3] != 'G'
        || bytes[4] != 0x0d
        || bytes[5] != 0x0a
        || bytes[6] != 0x1a
        || bytes[7] != 0x0a) {
      failures.add("invalid PNG preview: " + image.getFileName());
    }
  }

  private static void verifyNoUnlistedPngs(Path root, Set<String> selected, List<String> failures)
      throws IOException {
    if (selected.size() != SCENARIOS.size()) {
      return;
    }
    for (String theme : THEMES) {
      for (String locale : LOCALES) {
        String relative = theme + "/" + locale;
        Path directory = root.resolve(theme).resolve(locale);
        if (!Files.isDirectory(directory)) {
          failures.add("missing preview theme/locale directory: " + relative);
          continue;
        }
        Set<String> expected = new HashSet<String>();
        for (ScenarioV1 scenario : SCENARIOS) {
          expected.add(scenario.name + ".png");
        }
        try (Stream<Path> files = Files.list(directory)) {
          files
              .filter(path -> path.toString().endsWith(".png"))
              .sorted()
              .forEach(
                  path -> {
                    String name = path.getFileName().toString();
                    if (!expected.contains(name)) {
                      failures.add("unlisted preview image: " + relative + "/" + name);
                    }
                  });
        }
      }
    }
  }

  private static ScenarioV1 scenario(
      String name, String workspace, List<String> properties, List<String> extras) {
    return new ScenarioV1(name, workspace, properties, extras);
  }

  private static ScenarioV1 scenario(String name, String workspace, List<String> properties) {
    return scenario(name, workspace, properties, Collections.<String>emptyList());
  }

  private static List<String> props(String... values) {
    return Collections.unmodifiableList(Arrays.asList(values));
  }

  private static List<String> extras(String... values) {
    return Collections.unmodifiableList(Arrays.asList(values));
  }

  private static String joinOrDash(List<String> values) {
    return values.isEmpty() ? "-" : String.join(";", values);
  }

  /** 不可变预览场景描述；属性与额外参数保持声明顺序，确保命令行与门禁结果确定。 */
  static final class ScenarioV1 {
    final String name;
    final String workspace;
    final List<String> properties;
    final List<String> extras;

    ScenarioV1(String name, String workspace, List<String> properties, List<String> extras) {
      this.name = name;
      this.workspace = workspace;
      this.properties = Collections.unmodifiableList(new ArrayList<String>(properties));
      this.extras = Collections.unmodifiableList(new ArrayList<String>(extras));
    }
  }
}
