package org.fetarute.fetaruteTCAddon.passport;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Optional;
import java.util.function.UnaryOperator;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.utils.ConfigUpdater;

/** 成就目录里只有线路白名单使用运营商代码。保留原文以复核、备份并在 SQL 提交失败时精确恢复。 */
public record AchievementLineRename(Path file, String before, String after, int count) {
  public static Optional<AchievementLineRename> preview(Path folder, UnaryOperator<String> rename) {
    Path path = folder.resolve(PassportService.FILE);
    if (Files.notExists(path)) {
      return Optional.empty();
    }
    try {
      String text = Files.readString(path);
      var config = parse(text);
      int count = 0;
      var entries = config.getConfigurationSection("achievements");
      if (entries == null) {
        return Optional.empty();
      }
      for (String id : entries.getKeys(false)) {
        String key = id + ".condition.lines";
        if (!entries.isList(key)) {
          continue;
        }
        var lines = new ArrayList<String>();
        for (String line : entries.getStringList(key)) {
          String next = rename.apply(line);
          if (!next.equals(line)) {
            count++;
          }
          lines.add(next);
        }
        entries.set(key, lines);
      }
      if (count == 0) {
        return Optional.empty();
      }
      String after = config.saveToString();
      AchievementBook.parse(parse(after));
      return Optional.of(new AchievementLineRename(path, text, after, count));
    } catch (IOException ex) {
      throw new StorageException("无法读取成就目录", ex);
    }
  }

  private static YamlConfiguration parse(String text) {
    try {
      var config = new YamlConfiguration();
      config.loadFromString(text);
      return config;
    } catch (InvalidConfigurationException ex) {
      throw new StorageException("成就配置无效", ex);
    }
  }

  /** 仅在文件仍和预览一致时写入。恢复时也不覆盖管理员刚保存的改动。 */
  public void write(boolean restore) {
    try {
      if (!Files.readString(file).equals(restore ? after : before)) {
        throw new StorageException("成就目录已变化，请重新核对");
      }
      if (!restore) {
        Files.copy(
            file,
            file.resolveSibling(file.getFileName() + ".bak"),
            StandardCopyOption.REPLACE_EXISTING);
      }
      ConfigUpdater.replaceFile(file, restore ? before : after);
    } catch (IOException ex) {
      throw new StorageException("更新成就目录失败", ex);
    }
  }

  AchievementBook rules() {
    return AchievementBook.parse(parse(after));
  }
}
