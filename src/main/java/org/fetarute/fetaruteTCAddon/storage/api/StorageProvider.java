package org.fetarute.fetaruteTCAddon.storage.api;

import org.fetarute.fetaruteTCAddon.call.repository.PendingCallRepository;
import org.fetarute.fetaruteTCAddon.company.repository.CompanyMemberInviteRepository;
import org.fetarute.fetaruteTCAddon.company.repository.CompanyMemberRepository;
import org.fetarute.fetaruteTCAddon.company.repository.CompanyRepository;
import org.fetarute.fetaruteTCAddon.company.repository.ControlZoneRepository;
import org.fetarute.fetaruteTCAddon.company.repository.LineRepository;
import org.fetarute.fetaruteTCAddon.company.repository.OperatorHistoryRepository;
import org.fetarute.fetaruteTCAddon.company.repository.OperatorRepository;
import org.fetarute.fetaruteTCAddon.company.repository.PlayerIdentityRepository;
import org.fetarute.fetaruteTCAddon.company.repository.RouteRepository;
import org.fetarute.fetaruteTCAddon.company.repository.RouteStopRepository;
import org.fetarute.fetaruteTCAddon.company.repository.StationGroupRepository;
import org.fetarute.fetaruteTCAddon.company.repository.StationRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistPlanRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.portal.PortalLinkRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailComponentCautionRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailEdgeOverrideRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailEdgeRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailGraphSnapshotRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailInterlockingSnapshotRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailNodeRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailPendingRebuildCellRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.plan.TimetablePlanRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.repository.TimetableRepository;
import org.fetarute.fetaruteTCAddon.display.pids.bulletin.repository.PidsBulletinRepository;
import org.fetarute.fetaruteTCAddon.display.pids.screen.repository.PidsScreenRepository;
import org.fetarute.fetaruteTCAddon.display.template.repository.HudLineBindingRepository;
import org.fetarute.fetaruteTCAddon.display.template.repository.HudTemplateRepository;
import org.fetarute.fetaruteTCAddon.drive.driver.record.DriveTaskRecordRepository;
import org.fetarute.fetaruteTCAddon.drive.license.LicenseRepository;
import org.fetarute.fetaruteTCAddon.inspector.InspectorDepotRepository;
import org.fetarute.fetaruteTCAddon.passport.PassportRepository;

/** 汇总所有仓库实例，供服务层注入。 */
public interface StorageProvider extends AutoCloseable {

  PlayerIdentityRepository playerIdentities();

  CompanyRepository companies();

  CompanyMemberRepository companyMembers();

  CompanyMemberInviteRepository companyMemberInvites();

  OperatorRepository operators();

  LineRepository lines();

  StationRepository stations();

  StationGroupRepository stationGroups();

  /** 控制区（信号员与站场图的管辖范围）。 */
  ControlZoneRepository controlZones();

  RouteRepository routes();

  RouteStopRepository routeStops();

  RailNodeRepository railNodes();

  /** 最近一次建图时的节点（与 rail_nodes 同构）：载入调度图用它，与 {@link #railNodes()} 比对得出建图后改过的牌子。 */
  RailNodeRepository railSnapshotNodes();

  /** 待重建方块：TCC 改轨与有交路在用的节点牌子变化处。 */
  RailPendingRebuildCellRepository railPendingRebuildCells();

  RailEdgeRepository railEdges();

  RailEdgeOverrideRepository railEdgeOverrides();

  RailComponentCautionRepository railComponentCautions();

  RailGraphSnapshotRepository railGraphSnapshots();

  RailInterlockingSnapshotRepository railInterlockingSnapshots();

  /** 旅行护照与成就。 */
  PassportRepository passports();

  /** 运营商改码涉及的历史记录。 */
  OperatorHistoryRepository operatorHistory();

  /** 驾驶任务记录。 */
  DriveTaskRecordRepository driveTaskRecords();

  /** 操作许可证（等级与证号）。 */
  LicenseRepository licenses();

  /** 传送门连接。 */
  PortalLinkRepository portalLinks();

  TimetableRepository timetables();

  /** 运行计划书（分时段频率与定点班次）及其与时刻表编号的绑定。 */
  TimetablePlanRepository timetablePlans();

  HudTemplateRepository hudTemplates();

  /** 编组方案。 */
  ConsistPlanRepository consistPlans();

  HudLineBindingRepository hudLineBindings();

  PidsScreenRepository pidsScreens();

  /** 站台屏公告。 */
  PidsBulletinRepository pidsBulletins();

  /** 还没派出的叫车。 */
  PendingCallRepository pendingCalls();

  StorageTransactionManager transactionManager();

  @Override
  void close();

  /** 列检车库与股道名单。 */
  InspectorDepotRepository inspectorDepots();
}
