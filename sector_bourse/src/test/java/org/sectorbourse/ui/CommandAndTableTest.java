/*
 * 职责：验证命令可用性、导航目标和表格列规格的一致性。
 * 失败诊断：优先检查禁用原因、列宽顺序、文本溢出策略和非颜色可访问性编码。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CommandAndTableTest {
  @Test
  void disabledCommandsAlwaysCarryReasonAndEnabledCommandsDoNot() {
    CommandDescriptor disabled =
        CommandDescriptor.disabled(
            "submit",
            CommandIntent.SUBMIT,
            UiResourceKeys.COMMAND_DISABLED_PREVIEW_REQUIRED,
            Optional.<WorkspaceId>empty());
    CommandDescriptor enabled =
        CommandDescriptor.enabled("preview", CommandIntent.PREVIEW, Optional.<WorkspaceId>empty());

    assertFalse(disabled.isEnabled());
    assertEquals(
        Optional.of(UiResourceKeys.COMMAND_DISABLED_PREVIEW_REQUIRED),
        disabled.disabledReasonKey());
    assertTrue(enabled.isEnabled());
    assertFalse(enabled.disabledReasonKey().isPresent());
  }

  @Test
  void commandMetadataRejectsInconsistentAvailabilityAndNavigation() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new CommandDescriptor(
                "preview",
                CommandIntent.PREVIEW,
                CommandIntent.PREVIEW.labelKey(),
                CommandIntent.PREVIEW.accessibilityKey(),
                true,
                Optional.of(UiResourceKeys.COMMAND_DISABLED_NO_SELECTION),
                Optional.<WorkspaceId>empty(),
                Optional.<String>empty()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new CommandDescriptor(
                "nav",
                CommandIntent.NAVIGATE,
                CommandIntent.NAVIGATE.labelKey(),
                CommandIntent.NAVIGATE.accessibilityKey(),
                true,
                Optional.<String>empty(),
                Optional.<WorkspaceId>empty(),
                Optional.<String>empty()));
  }

  @Test
  void defaultCommandBarHasUniqueTypedIntents() {
    List<CommandDescriptor> commands = UiCommandCatalog.commandBar();
    Set<String> ids = new HashSet<String>();
    for (CommandDescriptor command : commands) {
      assertTrue(ids.add(command.id()));
      assertNotNull(command.intent());
      assertTrue(UiResourceKey.isValid(command.labelKey()));
      assertTrue(UiResourceKey.isValid(command.accessibilityKey()));
      if (!command.isEnabled()) {
        assertTrue(command.disabledReasonKey().isPresent());
      }
      if (command.intent() == CommandIntent.NAVIGATE) {
        assertTrue(command.destination().isPresent());
      }
    }
    assertTrue(ids.contains("refresh"));
    assertTrue(ids.contains("export_diagnostics"));
  }

  @Test
  void tableColumnsAreUniqueAndWidthsAreStable() {
    for (WorkspaceId workspace : WorkspaceId.navigationOrder()) {
      List<TableColumnSpec> columns = UiTableCatalog.columnsFor(workspace);
      assertFalse(columns.isEmpty());
      Set<String> ids = new HashSet<String>();
      for (TableColumnSpec column : columns) {
        assertTrue(ids.add(column.columnId()));
        assertTrue(column.minWidth() <= column.preferredWidth());
        assertTrue(column.preferredWidth() <= column.maxWidth());
        assertTrue(column.maxWidth() <= UiLayoutSpec.MAX_COLUMN_WIDTH);
        assertTrue(UiResourceKey.isValid(column.headerKey()));
      }
    }
  }

  @Test
  void longTextUsesDeclaredOverflowPolicy() {
    TableColumnSpec name = findColumn(UiTableCatalog.columnsFor(WorkspaceId.MARKETS), "name");
    StringBuilder longName = new StringBuilder();
    for (int index = 0; index < name.maxTextLength() + 1; index++) {
      longName.append('A');
    }

    assertFalse(name.fitsText(longName.toString()));
    assertEquals(TableColumnSpec.OverflowPolicy.ELLIPSIS_WITH_TOOLTIP, name.overflowPolicy());
  }

  @Test
  void accessibilityRequiresMultipleNonColorEncodings() {
    assertEquals(WorkspaceId.navigationOrder(), UiAccessibilitySpec.workspaceFocusOrder());
    assertTrue(UiAccessibilitySpec.nonColorEncodings().size() >= 3);
    assertTrue(UiAccessibilitySpec.nonColorEncodings().contains(UiAccessibilitySpec.Encoding.TEXT));
    assertTrue(UiAccessibilitySpec.keyboardNavigation().contains("SHIFT+TAB"));
  }

  private static TableColumnSpec findColumn(List<TableColumnSpec> columns, String columnId) {
    for (TableColumnSpec column : columns) {
      if (columnId.equals(column.columnId())) {
        return column;
      }
    }
    throw new AssertionError("missing column: " + columnId);
  }
}
