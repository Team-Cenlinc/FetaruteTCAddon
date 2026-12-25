package org.fetarute.fetaruteTCAddon.command;

import java.util.List;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.fetarute.fetaruteTCAddon.passport.PassportService;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.parser.standard.IntegerParser;

/** 玩家仅可查看本人的护照，图鉴及成就列表支持直接指定页码。 */
public final class FtaPassportCommand {
  private FtaPassportCommand() {}

  public static void register(CommandManager<CommandSender> manager, PassportService service) {
    var root =
        manager
            .commandBuilder("fta")
            .literal("passport")
            .permission("fetarute.passport")
            .senderType(Player.class);
    manager.command(root.handler(ctx -> service.open((Player) ctx.sender(), "summary", 1)));
    manager.command(root.literal("book").handler(ctx -> service.issue((Player) ctx.sender())));
    for (String section :
        List.of("achievements", "career", "stations", "models", "variants", "lines", "patterns")) {
      manager.command(
          root.literal(section)
              .optional("page", IntegerParser.integerParser(1))
              .handler(
                  ctx ->
                      service.open(
                          (Player) ctx.sender(),
                          section,
                          ctx.<Integer>optional("page").orElse(1))));
    }
  }
}
