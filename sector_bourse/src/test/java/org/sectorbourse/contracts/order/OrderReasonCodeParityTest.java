/*
 * 测试职责：锁定 Java OrderReasonCode 与 Rust sxb-orders 持久化名称全集一致。
 * 边界：只读仓库契约源，不加载原生库、不启动游戏或访问存档。
 * 最近修改：2026-12-28。
 */
package org.sectorbourse.contracts.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class OrderReasonCodeParityTest {
  private static final Pattern RUST_IMPL_ARM = Pattern.compile("\"([A-Z][A-Z0-9_]+)\"");

  @Test
  void javaEnumMatchesEveryRustPersistedWireName() throws IOException {
    Path source = rustContractsSource();
    String text = new String(Files.readAllBytes(source), StandardCharsets.UTF_8);
    int implStart = text.indexOf("impl OrderReasonCode");
    int implEnd = text.indexOf("\n}", implStart);
    assertFalse(implStart < 0 || implEnd < 0, "Rust OrderReasonCode impl missing");
    Matcher matcher = RUST_IMPL_ARM.matcher(text.substring(implStart, implEnd));
    Set<String> rust = new TreeSet<String>();
    while (matcher.find()) {
      rust.add(matcher.group(1));
    }
    Set<String> java = new TreeSet<String>();
    for (OrderReasonCode code : OrderReasonCode.values()) {
      java.add(code.name());
    }
    assertEquals(rust, java);
    assertEquals(40, java.size());
  }

  private static Path rustContractsSource() {
    Path direct = Paths.get("rust", "crates", "sxb-orders", "src", "contracts.rs");
    if (Files.isRegularFile(direct)) {
      return direct;
    }
    Path nested = Paths.get("sector_bourse", "rust", "crates", "sxb-orders", "src", "contracts.rs");
    if (Files.isRegularFile(nested)) {
      return nested;
    }
    throw new IllegalStateException("cannot locate Rust OrderReasonCode source");
  }
}
