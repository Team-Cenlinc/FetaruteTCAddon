package org.fetarute.fetaruteTCAddon.company.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.company.model.Route;

/** Route 仓库接口。 */
public interface RouteRepository {

  Optional<Route> findById(UUID id);

  Optional<Route> findByLineAndCode(UUID lineId, String code);

  /** 含一次性交路，用于全服范围的引用检查。 */
  List<Route> listAll();

  /** 交路目录只含归属和四级代码。包括未编制停靠表的正式交路，不含一次性加开单。 */
  record CatalogEntry(
      UUID companyId, UUID routeId, String company, String operator, String line, String route) {}

  /** 以同一次查询读取目录，调用方须按公司权限过滤后才可对外展示。 */
  List<CatalogEntry> listCatalog();

  List<Route> listByLine(UUID lineId);

  /** 一次性交路只在运行时预热，不加入线路的常规交路目录。 */
  default List<Route> listBookRoutes() {
    return List.of();
  }

  Route save(Route route);

  void delete(UUID id);
}
