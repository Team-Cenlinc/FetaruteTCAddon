package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import com.bergerkiller.bukkit.tc.controller.components.RailPath;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.controller.components.RailState;
import com.bergerkiller.bukkit.tc.rails.RailLookup;
import com.bergerkiller.bukkit.tc.utils.TrackWalkingPoint;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Rail;
import org.bukkit.block.data.type.Sign;
import org.bukkit.block.data.type.WallSign;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.TrainCartsAutoBlockTrackProbe;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.TrainCartsRailBlockAccess;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailPathFootprintRasterizer;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SwitcherSignDefinitionParser;
import org.fetarute.fetaruteTCAddon.integration.tcc.TccNodePositions;
import org.fetarute.fetaruteTCAddon.integration.tcc.TccTrackAnimationSafety;

/** 按需核验选区，主线程每步只解析一个节点或走一段。保持同一 walker 穿过 PASS 和自动点， 不在中间牌子重置来向。只读 RailState 副本，拒绝跨岔、混合和不完整轨迹。 */
final class SectionSurvey {
  private static final List<BlockFace> FACES =
      List.of(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST);
  private final World world;
  private final SectionWatch watch;

  SectionWatch watch() {
    return watch;
  }

  private final RailGraph graph;
  private final SectionPlan plan;
  private final TrainCartsRailBlockAccess access;
  private final List<RailBlockPos> anchors = new ArrayList<>();
  private final Set<RailBlockPos> distinct = new HashSet<>();
  private final Map<RailBlockPos, Rail.Shape> shapes = new HashMap<>();
  private final List<RailBlockPos> checkedRails = new ArrayList<>();
  private final Optional<RailInterlockingState> cells;
  private TrackWalkingPoint walker;
  private RailState seed;
  private SectionIndex index;
  private boolean retried;
  private int target;
  private final Map<EdgeId, Double> edgeEnds = new HashMap<>();

  /** 正反向中心投影相符才可使用分边里程。缺少证据时保留既有旁路，禁止固定授权回放。 */
  Map<EdgeId, Double> measuredEnds() {
    if (!done || edgeEnds.size() != plan.edges().size()) {
      throw new IllegalArgumentException("edge-position");
    }
    return Map.copyOf(edgeEnds);
  }

  private int reverseSteps;
  private double reverseLength;
  private boolean reversing;
  private boolean done;
  private int checkCursor;
  private String firstFailure = "";
  private int firstProgress;

  SectionSurvey(World world, RailGraph graph, SectionPlan plan) {
    this.world = world;
    this.watch = new SectionWatch(world);
    this.graph = graph;
    this.plan = plan;
    this.cells = RailGraphService.cellIndexOf(graph);
    this.access = new TrainCartsRailBlockAccess(world);
  }

  /** 每 tick 最多 48 步或约 1ms，不在服务器线程同步走完整条长线。 */
  boolean tick() {
    long begin = System.nanoTime();
    for (int step = 0; step < 48 && !done; step++) {
      if (anchors.size() < plan.nodes().size()) {
        anchor(plan.nodes().get(anchors.size()));
      } else if (walker == null) {
        start();
      } else {
        try {
          advance();
        } catch (IllegalArgumentException failure) {
          if (reversing || retried) {
            if (!reversing && firstProgress > index.size()) {
              throw new IllegalArgumentException(firstFailure, failure);
            }
            throw failure;
          }
          // 起点的默认朝向可能朝站外另一侧。只有起点允许重试相反朝向。
          firstFailure = failure.getMessage();
          firstProgress = index.size();
          retried = true;
          begin(seed.cloneAndInvertMotion());
        }
      }
      if (System.nanoTime() - begin >= 1_000_000L) {
        break;
      }
    }
    return done;
  }

  private void anchor(RailNode node) {
    Vector v = node.worldPosition();
    var center = new RailBlockPos(v.getBlockX(), v.getBlockY(), v.getBlockZ());
    watch.guard(center, 2);
    guardSignColumns(center);
    var found = access.findNodeRailAnchors(center, node.type(), 0);
    if (found.size() != 1) {
      throw problem("anchor " + node.id(), center);
    }
    RailBlockPos rail = found.iterator().next();
    if (!distinct.add(rail)) {
      throw problem("ambiguous " + node.id(), rail);
    }
    anchors.add(rail);
  }

  /** 真实牌子反查会从依附方块向四周逐列查找，连续牌列结束后还会再读一格。 沿用 TC 已初始化的牌列索引预检横向读取范围，遇到过长牌列放弃预览。纵向读取不跨区块。 */
  private void guardSignColumns(RailBlockPos center) {
    var data = world.getBlockAt(center.x(), center.y(), center.z()).getBlockData();
    BlockFace attached;
    if (data instanceof WallSign sign) {
      attached = sign.getFacing().getOppositeFace();
    } else if (data instanceof Sign) {
      attached = BlockFace.DOWN;
    } else {
      return;
    }
    var lookup = RailLookup.forWorldIfInitialized(world);
    if (lookup == null || !lookup.isValidForWorld(world)) {
      throw problem("lookup", center);
    }
    var signs = lookup.getSignController();
    var base = center.offset(attached.getModX(), attached.getModY(), attached.getModZ());
    guardColumns(base, (block, face) -> signs.hasSignsAroundColumn(block, face, false));
  }

  /** 牌列的延续由 TC 索引判断，区块加载检查必须先于每一列的方块读取。 */
  void guardColumns(RailBlockPos base, java.util.function.BiPredicate<Block, BlockFace> hasSigns) {
    watch.watch(base);
    for (var face : FACES) {
      var pos = base;
      for (int step = 0; ; step++) {
        if (step >= 16) {
          throw problem("sign-column", pos);
        }
        pos = pos.offset(face.getModX(), 0, face.getModZ());
        watch.guard(pos, 1);
        var block = world.getBlockAt(pos.x(), pos.y(), pos.z());
        if (!(block.getBlockData() instanceof Sign)
            && !hasSigns.test(block, face.getOppositeFace())) {
          break;
        }
      }
    }
  }

  private void start() {
    RailBlockPos first = anchors.getFirst();
    watch.guard(first, 2);
    RailPiece piece = RailPiece.create(world.getBlockAt(first.x(), first.y(), first.z()));
    if (piece.isNone()) {
      throw problem("missing", first);
    }
    seed = RailState.getSpawnState(piece);
    if (seed == null) {
      throw problem("spawn", first);
    }
    begin(seed.clone());
  }

  private void begin(RailState state) {
    index = new SectionIndex(TrainCartsAutoBlockTrackProbe.isTcc(state.railPiece()));
    edgeEnds.clear();
    shapes.clear();
    checkedRails.clear();
    target = 1;
    walker = walker(state);
  }

  private static TrackWalkingPoint walker(RailState state) {
    // 反转 motion 不会自动更新 enterFace，必须在构造 walker 之前重算来向。
    state.initEnterDirection();
    TrackWalkingPoint result = new TrackWalkingPoint(state);
    result.skipFirst();
    result.setLoopFilter(true);
    return result;
  }

  /** 逐段与图上的物理足迹求交。即便两个端点相同，也不接受换到平行股道的捷径。 */
  private void advance() {
    RailState state = walker.state;
    Block block = state.railBlock();
    if (block == null || block.getWorld() != world) {
      throw new IllegalArgumentException("missing rail");
    }
    RailBlockPos rail = pos(block);
    watch.guard(rail, 2);
    RailPiece piece = state.railPiece();
    RailPath path = walker.currentRailPath;
    if (path == null || path.isEmpty() || path.getSegments().length > 2048) {
      throw problem("path", rail);
    }
    checkPiece(piece, rail);
    boolean first = reversing ? reverseSteps == 0 : index.size() == 0;
    if (first && !rail.equals(reversing ? anchors.getLast() : anchors.getFirst())) {
      throw problem("start", rail);
    }
    boolean atAnchor = rail.equals(anchors.get(target));
    if (!first && !atAnchor && distinct.contains(rail)) {
      throw problem("order", rail);
    }
    boolean last = atAnchor && target == (reversing ? 0 : anchors.size() - 1);
    EdgeId edge = plan.edges().get(reversing ? target : target - 1);
    Set<EdgeId> edges =
        atAnchor && !last
            ? Set.of(edge, plan.edges().get(reversing ? target - 1 : target))
            : Set.of(edge);

    RailState exit = state.clone();
    double total = path.getTotalDistance();
    if (!Double.isFinite(total) || total <= 0 || total > 2048) {
      throw problem("length", rail);
    }
    double moved = path.move(exit, total + 1);
    var point =
        exit.positionLocation().toVector().subtract(new Vector(rail.x(), rail.y(), rail.z()));
    // 终点恰在曲线边界时，投影比例可能略大于 1。直接核对两端，闭环不猜方向。
    var segments = path.getSegments();
    boolean forward = segments[segments.length - 1].calcDistanceSquared(point, 1.0) < 1e-10;
    boolean backward = segments[0].calcDistanceSquared(point, 0.0) < 1e-10;
    if (forward == backward) {
      throw problem("projection", rail);
    }
    double from = forward ? 0 : total;
    double to = forward ? total : 0;
    if (first || last) {
      double center = total / 2;
      var node =
          index.tcc()
              ? TccNodePositions.unique(piece).orElseThrow(() -> problem("tcc-node", rail))
              : new Vector(rail.x() + 0.5, rail.y() + 0.5, rail.z() + 0.5);
      if (!reversing) {
        index.endpoint(node);
      }
      if (index.tcc()) {
        center =
            RailPathFootprintRasterizer.locate(
                    path, node.subtract(new Vector(rail.x(), rail.y(), rail.z())))
                .orElseThrow(() -> problem("tcc-position", rail))
                .distanceFromStart();
      }
      if (first) {
        from = center;
      }
      if (last) {
        to = center;
      }
    }
    if (!first && (!Double.isFinite(moved) || Math.abs(moved - total) > 0.001)) {
      throw problem("jump", rail);
    }
    if (atAnchor && !last) {
      // 普通轨取当前段中心，TCC 按唯一 TrackNode 在 RailPath 上的投影，不能平分整条图边。
      double center = total / 2;
      if (index.tcc()) {
        center =
            TccNodePositions.unique(piece)
                .flatMap(
                    node ->
                        RailPathFootprintRasterizer.locate(
                            path, node.clone().subtract(new Vector(rail.x(), rail.y(), rail.z()))))
                .map(pointOnPath -> pointOnPath.distanceFromStart())
                .orElse(Double.NaN);
      }
      var incoming = plan.edges().get(target - 1);
      double distance = Math.abs(center - from);
      if (!reversing && Double.isFinite(distance)) {
        edgeEnds.put(incoming, index.length() + distance);
      } else if (reversing
          && (!Double.isFinite(distance)
              || Math.abs(
                      edgeEnds.getOrDefault(incoming, -1.0)
                          + reverseLength
                          + distance
                          - index.length())
                  > 0.001)) {
        edgeEnds.remove(incoming);
      }
    }
    verifyFootprint(path, rail, edges, first || last, from, to);
    if (reversing) {
      index.verifyReverse(reverseSteps++, rail, path, forward);
      reverseLength += Math.abs(to - from);
    } else {
      index.add(rail, path, forward, from, to, edges);
      if (index.length() > 8192) {
        throw problem("limit", rail);
      }
    }
    if (last) {
      if (reversing) {
        if (reverseSteps != index.size() || Math.abs(reverseLength - index.length()) > 0.001) {
          throw problem("reverse", rail);
        }
        done = true;
      } else {
        edgeEnds.put(edge, index.length());
        RailState back = state.clone();
        path.move(back, Math.abs(to - from));
        walker = walker(back.cloneAndInvertMotion());
        reversing = true;
        target = anchors.size() - 2;
      }
      return;
    }
    if (atAnchor) {
      target += reversing ? -1 : 1;
    }
    RailPath.Position next = exit.position().clone();
    next.smallAdvance();
    watch.guard(
        new RailBlockPos(
            (int) Math.floor(next.posX), (int) Math.floor(next.posY), (int) Math.floor(next.posZ)),
        2);
    if (!walker.moveFull()
        || walker
                .state
                .positionLocation()
                .toVector()
                .distanceSquared(exit.positionLocation().toVector())
            > 0.0001) {
      throw problem("discontinuous", rail);
    }
  }

  private Set<RailFootprintCell> footprint(EdgeId edge) {
    var evidence = graph.trackGeometry().get(edge);
    return evidence != null && !evidence.cells().isEmpty()
        ? evidence.cells().keySet()
        : cells.map(i -> i.footprintCellsByEdge().getOrDefault(edge, Set.of())).orElse(Set.of());
  }

  /** 节点段可同时属于前后两条边。区间两端只查实际经过的一侧，避免把站外轨道算进选区。 */
  private void verifyFootprint(
      RailPath path, RailBlockPos rail, Set<EdgeId> edges, boolean end, double from, double to) {
    var it = edges.iterator();
    var first = footprint(it.next());
    var second = it.hasNext() ? footprint(it.next()) : Set.<RailFootprintCell>of();
    if (first.isEmpty() || edges.size() == 2 && second.isEmpty()) {
      throw problem("no-evidence", rail);
    }
    Set<RailFootprintCell> covered =
        end && index.tcc()
            ? RailPathFootprintRasterizer.rasterize(
                    path, rail, Math.min(from, to), Math.max(from, to))
                .orElseThrow(() -> problem("projection", rail))
            : RailPathFootprintRasterizer.rasterize(path, rail);
    if (covered.isEmpty()) {
      throw problem("no-evidence", rail);
    }
    for (var cell : covered) {
      watch.guard(new RailBlockPos(cell.x(), cell.y(), cell.z()), 0);
      index.cover(cell);
      if (!first.contains(cell) && !second.contains(cell)) {
        throw problem("off-path", rail);
      }
      if (!end && cells.isPresent()) {
        var owners = cells.get().edgesForCell(cell);
        if (!edges.containsAll(owners) && !sharedBend(rail, cell, edges, owners, cells.get())) {
          throw problem("overlap", rail);
        }
      }
    }
  }

  /** 重新查询关联关系和牌面，轨形没有变化也可能刚出现道岔。 */
  private static void checkSigns(RailPiece piece, RailBlockPos rail) {
    if (piece == null || piece.isNone()) {
      throw problem("signs", rail);
    }
    var signs = RailLookup.discoverSignsAtRailPiece(piece);
    if (signs == null) {
      throw problem("signs", rail);
    }
    for (var sign : signs) {
      var usage =
          SwitcherSignDefinitionParser.currentSectionSign(sign)
              .orElseThrow(() -> problem("signs", rail));
      if (usage.portal()) {
        throw problem("portal", rail);
      }
      if (usage.kind() != SwitcherSignDefinitionParser.Kind.NONE) {
        throw problem("switcher", rail);
      }
    }
  }

  /** 斜向普通轨在牌下转弯时，前后两边的足迹可能共用连续三个轨道格。正走先核对归属，反走时用完整 的正向轨迹核对顺序，不能按空间距离把平行线、隔空交叉或第三条边解释为同一中间牌。 */
  private boolean sharedBend(
      RailBlockPos rail,
      RailFootprintCell cell,
      Set<EdgeId> edges,
      Set<EdgeId> owners,
      RailInterlockingState state) {
    if (index.tcc() || edges.size() != 1 || !railCell(rail).equals(cell)) {
      return false;
    }
    int current = reversing ? target : target - 1;
    for (int i = Math.max(1, current); i <= Math.min(current + 1, plan.edges().size() - 1); i++) {
      if (!sharedBy(owners, plan.edges().get(i - 1), plan.edges().get(i))) {
        continue;
      }
      var anchor = anchors.get(i);
      if (!owners.equals(state.edgesForCell(railCell(anchor)))) {
        return false;
      }
      if (!reversing) {
        return true;
      }
      int pos = index.size() - 1 - reverseSteps;
      int step = i == current ? -1 : 1;
      if (pos < 0 || pos >= index.size() || pos + step < 0 || pos + step >= index.size()) {
        return false;
      }
      var next = index.at(pos + step).rail();
      if (next.equals(anchor)) {
        return connectedBend(rail, shapes.get(rail), anchor)
            || connectedBend(anchor, shapes.get(anchor), rail);
      }
      int second = pos + 2 * step;
      return second >= 0
          && second < index.size()
          && index.at(second).rail().equals(anchor)
          && owners.equals(state.edgesForCell(railCell(next)))
          && connectedBend(next, shapes.get(next), rail)
          && connectedBend(next, shapes.get(next), anchor);
    }
    return false;
  }

  private static RailFootprintCell railCell(RailBlockPos rail) {
    return new RailFootprintCell(rail.x(), rail.y(), rail.z());
  }

  static boolean sharedBy(Set<EdgeId> owners, EdgeId before, EdgeId after) {
    return owners.size() == 2 && owners.contains(before) && owners.contains(after);
  }

  /** 只认同高且沿弯轨出口一步可达的轨道格。 */
  static boolean connectedBend(RailBlockPos rail, Rail.Shape shape, RailBlockPos anchor) {
    return switch (shape) {
      case SOUTH_EAST, SOUTH_WEST, NORTH_EAST, NORTH_WEST -> FACES.stream()
          .anyMatch(
              face ->
                  connects(shape, face)
                      && rail.offset(face.getModX(), 0, face.getModZ()).equals(anchor));
      default -> false;
    };
  }

  private void checkPiece(RailPiece piece, RailBlockPos rail) {
    if (TrainCartsAutoBlockTrackProbe.isTcc(piece) != index.tcc()) {
      throw problem("mixed", rail);
    }
    checkSigns(piece, rail);
    if (index.tcc()) {
      watch.signColumns(rail);
      if (piece.getJunctions().size() > 2
          || TccNodePositions.unique(piece).isEmpty()
          || !TccTrackAnimationSafety.isStable(piece)) {
        throw problem("tcc-unstable", rail);
      }
    } else {
      if (!(piece.block().getBlockData() instanceof Rail data)) {
        throw problem("unsupported", rail);
      }
      if (access.uniqueRailAtPosition(rail).filter(rail::equals).isEmpty()) {
        throw problem("ambiguous", rail);
      }
      watch.track(rail, data.getShape());
      checkSides(rail, data.getShape());
      Rail.Shape old = shapes.putIfAbsent(rail, data.getShape());
      if (old == null) {
        checkedRails.add(rail);
      } else if (old != data.getShape()) {
        throw problem("changed", rail);
      }
    }
  }

  /** 只排除能接入本段的侧线。平行直轨不因隔一格就算道岔，下层上坡也可能接入。 */
  private void checkSides(RailBlockPos rail, Rail.Shape shape) {
    for (BlockFace face : FACES) {
      if (connects(shape, face)) {
        continue;
      }
      var side = rail.offset(face.getModX(), 0, face.getModZ());
      // 踏勘和轮检均已先检查半径两格内的区块，同一主线程步骤内不再逐列查询。
      for (int dy = -1; dy <= 1; dy++) {
        if (side.y() + dy < world.getMinHeight() || side.y() + dy >= world.getMaxHeight()) {
          continue;
        }
        var pos = side.offset(0, dy, 0);
        var block = world.getBlockAt(pos.x(), pos.y(), pos.z());
        if (done) {
          // 已完整踏勘的侧线只比对原始轨形。增拆或改向立即失效，不能用新轨形覆盖旧证据。
          if (watch.shapeChanged(pos, block)) {
            throw problem("changed", pos);
          }
        } else if (block.getBlockData() instanceof Rail other) {
          if (feeds(shape, face, other.getShape(), dy)) {
            throw problem("branch", rail);
          }
          watch.track(pos, other.getShape());
        } else {
          watch.watch(pos);
        }
      }
    }
  }

  static boolean feeds(Rail.Shape main, BlockFace side, Rail.Shape other, int dy) {
    if (connects(main, side) || !connects(other, side.getOppositeFace())) {
      return false;
    }
    int height = dy + (other.name().equals("ASCENDING_" + side.getOppositeFace().name()) ? 1 : 0);
    return height == 0 || height == 1 && main.name().startsWith("ASCENDING_");
  }

  private static boolean connects(Rail.Shape shape, BlockFace face) {
    if (!shape.name().startsWith("ASCENDING_")) {
      return shape.name().contains(face.name());
    }
    return shape.name().endsWith(face.name())
        || shape.name().endsWith(face.getOppositeFace().name());
  }

  /** 旁路期间分摊普通轨形状复查。TCC 编辑由图源版本阻断。 */
  void recheck(TrainObservations.Budget budget) {
    for (int i = 0; i < Math.min(4, checkedRails.size()); i++) {
      budget.check();
      RailBlockPos rail = checkedRails.get(checkCursor % checkedRails.size());
      watch.checkChunks(rail, 2, false);
      Block block = world.getBlockAt(rail.x(), rail.y(), rail.z());
      if (!(block.getBlockData() instanceof Rail data) || data.getShape() != shapes.get(rail)) {
        throw problem("changed", rail);
      }
      budget.check();
      checkSigns(RailPiece.create(block), rail);
      budget.check();
      checkSides(rail, data.getShape());
      checkCursor++;
      budget.check();
    }
  }

  SectionIndex result() {
    if (!done) {
      throw new IllegalStateException("incomplete");
    }
    return index;
  }

  private static IllegalArgumentException problem(String reason, RailBlockPos pos) {
    return new IllegalArgumentException(reason + " @ " + pos.x() + "," + pos.y() + "," + pos.z());
  }

  static RailBlockPos pos(Block b) {
    return new RailBlockPos(b.getX(), b.getY(), b.getZ());
  }
}
