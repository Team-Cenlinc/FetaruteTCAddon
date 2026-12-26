package org.fetarute.fetaruteTCAddon.company.api;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.inspector.InspectorDepotRepository;
import org.fetarute.fetaruteTCAddon.inspector.InspectorDepotRepository.Snapshot;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.utils.ConfigUpdater;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;

/** 运营商改码的列检清单。各服登记沿用 SQL 版本控制，回库股道只改本服配置。 */
public record InspectorRename(
    Map<String, Snapshot> rosters, int registrations, Optional<Tracks> tracks) {
  public static final String RETURN_TRACKS = "inspector.return-tracks";

  public InspectorRename {
    rosters = Map.copyOf(rosters);
  }

  /** 每个命中的服务器仅替换一次。目标库的遗留登记不能静默归并或扩大范围。 */
  static InspectorRename preview(
      InspectorDepotRepository repository,
      Optional<Path> folder,
      OperatorCodeReferences refs,
      Set<String> conflicts) {
    var changes = new HashMap<String, Snapshot>();
    int count = 0;
    for (var entry : repository.registered().entrySet()) {
      Snapshot before = entry.getValue();
      var scopes = before.removable(List.of());
      var next = new HashSet<String>();
      for (String selector : before.selectors()) {
        String changed = refs.inspectorDepot(selector, true);
        if (!changed.equals(selector)) {
          count++;
          if (before.accepts(changed)
              || scopes.contains(changed.toUpperCase(java.util.Locale.ROOT))) {
            conflicts.add(changed);
          }
        }
        next.add(changed);
      }
      Snapshot after = new Snapshot(before.revision() + 1, next);
      if (!after.selectors().equals(before.selectors())) {
        changes.put(entry.getKey(), after);
      }
    }
    return new InspectorRename(
        changes, count, folder.flatMap(dir -> previewTracks(dir.resolve("config.yml"), refs)));
  }

  /** 由运营商事务调用。命令异步保存的名单若已抢先落库，整笔改码回滚。 */
  void apply(InspectorDepotRepository repository) {
    rosters.forEach(
        (server, next) -> {
          if (!repository.replace(server, next.revision() - 1, next.selectors()).applied()) {
            throw new StorageException("列检登记已变化，请重新预览");
          }
        });
  }

  /** 文件原文参与二次预览的相等性校验。禁止把含连接配置的原文带入日志。 */
  public record Tracks(Path file, String before, String after, List<String> values, int count) {
    public Tracks {
      values = List.copyOf(values);
    }

    public void write(boolean restore) {
      ConfigUpdater.replaceChecked(file, before, after, restore);
    }

    @Override
    public String toString() {
      return "Tracks[count=" + count + "]";
    }
  }

  /** 按 YAML 节点定位名单，倒序只替换股道首段，保留注释、引号、换行及其他配置原文。 */
  private static Optional<Tracks> previewTracks(Path file, OperatorCodeReferences refs) {
    if (Files.notExists(file)) {
      return Optional.empty();
    }
    try {
      String before = Files.readString(file);
      List<ScalarNode> nodes = trackNodes(before);
      var values = new ArrayList<String>();
      StringBuilder text = new StringBuilder(before);
      int count = 0;
      for (int i = nodes.size() - 1; i >= 0; i--) {
        var node = nodes.get(i);
        String old = node.getValue();
        String next = refs.inspectorDepot(old, false);
        values.add(next);
        if (old.equals(next)) {
          continue;
        }
        int start = before.offsetByCodePoints(0, node.getStartMark().getIndex());
        int end = before.offsetByCodePoints(0, node.getEndMark().getIndex());
        String raw = before.substring(start, end);
        int offset = raw.indexOf(old);
        if (offset < 0 || node.getAnchor() != null) {
          throw new StorageException("请先将回库股道写成独立的完整节点名");
        }
        text.replace(start + offset, start + offset + old.length(), next);
        count++;
      }
      if (count == 0) {
        return Optional.empty();
      }
      java.util.Collections.reverse(values);
      String after = text.toString();
      if (!values.equals(trackNodes(after).stream().map(ScalarNode::getValue).toList())) {
        throw new StorageException("回库股道改码校验失败");
      }
      return Optional.of(new Tracks(file, before, after, values, count));
    } catch (IOException | org.yaml.snakeyaml.error.YAMLException ex) {
      throw new StorageException("无法读取列检回库名单", ex);
    }
  }

  private static List<ScalarNode> trackNodes(String text) {
    Optional<Node> current = Optional.ofNullable(new Yaml().compose(new StringReader(text)));
    for (String key : RETURN_TRACKS.split("[.]")) {
      if (!(current.orElse(null) instanceof MappingNode section)) {
        return List.of();
      }
      if (section.getAnchor() != null) {
        throw new StorageException("请将列检配置从 YAML 锚点中独立出来");
      }
      current =
          section.getValue().stream()
              .filter(
                  pair ->
                      pair.getKeyNode() instanceof ScalarNode name && key.equals(name.getValue()))
              .map(pair -> pair.getValueNode())
              .findFirst();
    }
    if (current.isEmpty()) {
      return List.of();
    }
    if (!(current.get() instanceof SequenceNode list)
        || list.getAnchor() != null
        || list.getValue().stream().anyMatch(n -> !(n instanceof ScalarNode))) {
      throw new StorageException("inspector.return-tracks 须为独立的股道列表");
    }
    return list.getValue().stream().map(ScalarNode.class::cast).toList();
  }
}
