/*
 * 职责：构造固定导航与基础命令描述符，并为暂不可用命令提供明确原因。
 * 边界：目录不查询账户、权限或预览状态；动态可用性由 ViewModel/后端覆盖。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/** 固定命令栏目录；每个描述符显式声明可用性。 */
public final class UiCommandCatalog {
  private UiCommandCatalog() {}

  /** 返回固定的工作区导航命令。 */
  public static List<CommandDescriptor> navigationCommands() {
    List<CommandDescriptor> commands = new ArrayList<CommandDescriptor>();
    for (WorkspaceId workspace : WorkspaceId.navigationOrder()) {
      commands.add(CommandDescriptor.navigation(workspace));
    }
    return Collections.unmodifiableList(commands);
  }

  /** 返回默认命令栏，并为不可用命令提供显式禁用原因。 */
  public static List<CommandDescriptor> commandBar() {
    List<CommandDescriptor> commands = new ArrayList<CommandDescriptor>(navigationCommands());
    commands.add(
        CommandDescriptor.enabled("refresh", CommandIntent.REFRESH, Optional.<WorkspaceId>empty()));
    commands.add(
        CommandDescriptor.enabled(
            "export_diagnostics", CommandIntent.EXPORT_DIAGNOSTICS, Optional.<WorkspaceId>empty()));
    commands.add(
        CommandDescriptor.disabled(
            "preview",
            CommandIntent.PREVIEW,
            UiResourceKeys.COMMAND_DISABLED_NO_SELECTION,
            Optional.<WorkspaceId>empty()));
    commands.add(
        CommandDescriptor.disabled(
            "submit",
            CommandIntent.SUBMIT,
            UiResourceKeys.COMMAND_DISABLED_PREVIEW_REQUIRED,
            Optional.<WorkspaceId>empty()));
    commands.add(
        CommandDescriptor.disabled(
            "cancel",
            CommandIntent.CANCEL,
            UiResourceKeys.COMMAND_DISABLED_NO_SELECTION,
            Optional.<WorkspaceId>empty()));
    return Collections.unmodifiableList(commands);
  }
}
