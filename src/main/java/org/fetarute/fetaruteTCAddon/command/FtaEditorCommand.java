package org.fetarute.fetaruteTCAddon.command;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.fetarute.fetaruteTCAddon.editor.EditorService;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.parser.standard.StringParser;

/** 游戏内的编辑器入口。配对参数必须原样粘贴，禁止补全其他玩家的房间或指纹。 */
public final class FtaEditorCommand {
  private FtaEditorCommand() {}

  public static void register(CommandManager<CommandSender> manager, EditorService editor) {
    var root =
        manager
            .commandBuilder("fta")
            .literal("editor")
            .permission(EditorService.PERMISSION)
            .senderType(Player.class);
    manager.command(root.handler(ctx -> editor.open((Player) ctx.sender())));
    manager.command(root.literal("close").handler(ctx -> editor.close((Player) ctx.sender())));
    for (String action : java.util.List.of("confirm", "cancel")) {
      manager.command(
          root.literal(action)
              .required("preview", StringParser.stringParser())
              .handler(
                  ctx ->
                      editor.decide(
                          (Player) ctx.sender(), ctx.get("preview"), action.equals("confirm"))));
    }
    manager.command(
        root.literal("status")
            .required("preview", StringParser.stringParser())
            .handler(ctx -> editor.status((Player) ctx.sender(), ctx.get("preview"))));
    manager.command(
        root.literal("pair")
            .required("room", StringParser.stringParser())
            .required("sign", StringParser.stringParser())
            .required("enc", StringParser.stringParser())
            .handler(
                ctx ->
                    editor.pair(
                        (Player) ctx.sender(), ctx.get("room"), ctx.get("sign"), ctx.get("enc"))));
  }
}
