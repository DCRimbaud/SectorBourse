/*
 * 测试职责：验证公司显示名覆盖 DTO 按语言和稳定公司 ID 解析，且不修改调用方映射。
 * 失败不变量：显示名覆盖不得改变公司 ID，也不得把中文名当成英文回退。
 */
package org.sectorbourse.contracts.company;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CompanyDisplayNameOverridesV1Test {
  @Test
  void resolvesLanguageSpecificNamesByStableCompanyId() {
    CompanyDisplayNameOverridesV1 overrides =
        CompanyDisplayNameOverridesV1.ofCanonicalMaps(
            map("company.a", "蓝海一号", "company.b", "蓝海二号"),
            map("company.a", "Blue Sea One", "company.b", "Blue Sea Two"));

    assertEquals("蓝海一号", overrides.resolve("company.a", "zh-Hans", "fallback"));
    assertEquals("Blue Sea One", overrides.resolve("company.a", "en-US", "fallback"));
    assertEquals("Blue Sea Two", overrides.resolve("company.b", "en-US", "fallback"));
  }

  @Test
  void fallsBackForUnknownOrMissingLanguageEntry() {
    CompanyDisplayNameOverridesV1 overrides =
        CompanyDisplayNameOverridesV1.ofCanonicalMaps(
            map("company.a", "中文"), map("company.a", "English"));

    assertEquals("中文", overrides.resolve("company.a", "zh-Hans", "fallback"));
    assertEquals("English", overrides.resolve("company.a", "en-US", "fallback"));
    assertEquals("fallback", overrides.resolve("company.missing", "zh-Hans", "fallback"));
    assertEquals("fallback", overrides.resolve("other", "zh-Hans", "fallback"));
  }

  @Test
  void acceptsLegacyHexCompanyIds() {
    String legacyId = "c8a7cf95111db2ad985f9449998de3b8c5f8b9460a28624f7d91d16266369aa2";
    CompanyDisplayNameOverridesV1 overrides =
        CompanyDisplayNameOverridesV1.ofCanonicalMaps(
            map(legacyId, "旧编号公司"), map(legacyId, "Legacy ID Company"));

    assertEquals("旧编号公司", overrides.resolve(legacyId, "zh-Hans", "fallback"));
    assertEquals("Legacy ID Company", overrides.resolve(legacyId, "en-US", "fallback"));
  }

  @Test
  void nameAliasLetsEveryVisibleCompanyBeRenamedWithoutUsingInternalIds() {
    CompanyDisplayNameOverridesV1 overrides =
        CompanyDisplayNameOverridesV1.ofCanonicalMaps(
            map("name:天工集团", "新天工智造", "name:科尔文材料集团", "新科尔文材料"),
            map("name:TianGong Group", "New TianGong Works"));

    assertEquals("新天工智造", overrides.resolve("unknown-id", "zh-Hans", "天工集团"));
    assertEquals("新科尔文材料", overrides.resolve("unknown-id-2", "zh-Hans", "科尔文材料集团"));
    assertEquals("New TianGong Works", overrides.resolve("unknown-id", "en-US", "TianGong Group"));
    assertEquals("不同公司", overrides.resolve("unknown-id", "zh-Hans", "不同公司"));
  }

  @Test
  void copiesCanonicalMapsAndRejectsEmptyEntries() {
    Map<String, String> source = map("company.a", "蓝海一号");
    CompanyDisplayNameOverridesV1 overrides =
        CompanyDisplayNameOverridesV1.ofCanonicalMaps(source, map());
    source.put("company.a", "被外部改写");
    assertEquals("蓝海一号", overrides.resolve("company.a", "zh-Hans", "fallback"));
    assertThrows(
        IllegalArgumentException.class,
        () -> CompanyDisplayNameOverridesV1.ofCanonicalMaps(map("company.a", ""), map()));
  }

  private static Map<String, String> map(String... entries) {
    Map<String, String> result = new LinkedHashMap<String, String>();
    for (int index = 0; index + 1 < entries.length; index += 2) {
      result.put(entries[index], entries[index + 1]);
    }
    return result;
  }
}
