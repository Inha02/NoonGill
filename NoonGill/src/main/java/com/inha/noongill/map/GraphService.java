package com.inha.noongill.map;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;

import static com.inha.noongill.map.MapDtos.*;

@Service
@RequiredArgsConstructor
public class GraphService {
    static final int ALTERNATIVE_LIMIT = 20;
    private static final double ELEVATOR_BOARDING_SECONDS = 30;
    private static final double STAIR_ROUTE_PENALTY_SECONDS = 45;
    private static final double MAX_VERTICAL_TRANSFER_METERS = 3;
    private static final double VERTICAL_DIRECTION_CHANGE_PENALTY = 180;

    private final RouteNodeRepository nodeRepository;
    private final RouteEdgeRepository edgeRepository;
    private final AtomicReference<Graph> graph = new AtomicReference<>(new Graph(Map.of(), Map.of(), Map.of()));

    public record Arc(RouteEdge edge, long from, long to) {}
    public record Graph(Map<Long, RouteNode> nodes, Map<Long, RouteEdge> edges, Map<Long, List<Arc>> adjacency) {}
    private enum VerticalDirection { NONE, UP, DOWN }
    private record RouteState(long nodeId, VerticalDirection lastVerticalDirection,
                              boolean ridingElevator, int verticalModes) {}
    private record QueueEntry(RouteState state, double cost) {}
    private record Previous(RouteState state, long edgeId) {}
    private record DistancePath(List<Long> nodes, List<Arc> arcs, double meters) {}
    private record DistanceEntry(long node, double meters) {}
    private static final Comparator<DistanceEntry> ALTERNATIVE_STEP_ORDER =
            Comparator.comparingDouble(DistanceEntry::meters);
    private static final Comparator<DistancePath> ALTERNATIVE_PATH_ORDER =
            Comparator.comparingDouble(DistancePath::meters);
    @PostConstruct
    public void reload() {
        Map<Long, RouteNode> nodes = new HashMap<>();
        nodeRepository.findAllActive().stream().filter(node -> !node.isVirtualNode())
                .filter(node -> node.getBuilding() == null || !node.getBuilding().hasMyeongshinFloorLayout()
                        || node.getFloor() == null
                        || (node.getFloor() >= node.getBuilding().firstAboveGroundFloor()
                            && node.getFloor() <= node.getBuilding().highestAboveGroundFloor()))
                .forEach(node -> nodes.put(node.getId(), node));
        Map<Long, RouteEdge> edges = new HashMap<>();
        Map<Long, List<Arc>> adjacency = new HashMap<>();
        edgeRepository.findAllActive().forEach(edge -> {
            if (nodes.containsKey(edge.getStartNode().getId()) && nodes.containsKey(edge.getEndNode().getId())) {
                addGraphEdge(edges, adjacency, edge);
            }
        });
        addVerticalConnections(nodes, edges, adjacency);
        graph.set(new Graph(Map.copyOf(nodes), Map.copyOf(edges),
                adjacency.entrySet().stream().collect(java.util.stream.Collectors.toUnmodifiableMap(
                        Map.Entry::getKey, entry -> List.copyOf(entry.getValue())))));
    }

    private void addVerticalConnections(Map<Long, RouteNode> nodes, Map<Long, RouteEdge> edges,
                                        Map<Long, List<Arc>> adjacency) {
        Map<Long, List<RouteNode>> byBuilding = new TreeMap<>();
        nodes.values().stream().filter(node -> node.getBuilding() != null
                        && (node.getFloor() != null || isVerticalNode(node)))
                .sorted(Comparator.comparing(RouteNode::getId))
                .forEach(node -> byBuilding.computeIfAbsent(node.getBuilding().getId(), ignored -> new ArrayList<>()).add(node));
        long nextNodeId = -1;
        long nextEdgeId = -1;
        for (List<RouteNode> buildingNodes : byBuilding.values()) {
            Building building = buildingNodes.getFirst().getBuilding();
            SortedSet<Integer> floors = new TreeSet<>();
            for (int floor = building.lowestFloor(); floor <= building.highestAboveGroundFloor(); floor++) {
                if (floor != 0) floors.add(floor);
            }
            Map<Integer, List<RouteNode>> landings = new HashMap<>();
            for (RouteNode shaft : buildingNodes) {
                if (!isVerticalNode(shaft) || floors.isEmpty()) continue;
                Integer from = shaft.getServedFromFloor();
                Integer to = shaft.getServedToFloor();
                if (from != null && to != null && from > to) {
                    Integer lower = to;
                    to = from;
                    from = lower;
                }
                int lowerFloor = from == null ? floors.first() : from;
                int upperFloor = to == null ? floors.last() : to;
                NavigableSet<Integer> servedFloors = new TreeSet<>(floors);
                if (lowerFloor > upperFloor) continue;
                servedFloors = servedFloors.subSet(lowerFloor, true, upperFloor, true);
                if (servedFloors.isEmpty()) continue;
                Integer anchorFloor = shaft.getFloor();
                if (anchorFloor == null) {
                    anchorFloor = servedFloors.contains(1) ? 1
                            : servedFloors.first() > 0 ? servedFloors.first() : servedFloors.last();
                    // Give the graph copy a floor without changing the saved editor data.
                    RouteNode anchor = new RouteNode(shaft.getName(), shaft.getLatitude(), shaft.getLongitude(),
                            anchorFloor, shaft.getNodeType(), building);
                    anchor.setId(shaft.getId());
                    anchor.setIndoorX(shaft.getIndoorX());
                    anchor.setIndoorY(shaft.getIndoorY());
                    nodes.put(anchor.getId(), anchor);
                    shaft = anchor;
                }
                boolean elevator = shaft.getNodeType() == RouteNode.NodeType.ELEVATOR;
                RouteNode previous = null;
                for (int floor : servedFloors) {
                    RouteNode landing = shaft;
                    if (floor != anchorFloor) {
                        String name = building.getName() + " " + floorLabel(floor)
                                + (elevator ? " 엘리베이터" : " 계단");
                        landing = new RouteNode(name, shaft.getLatitude(), shaft.getLongitude(), floor,
                                shaft.getNodeType(), building);
                        landing.setId(nextNodeId--);
                        nodes.put(landing.getId(), landing);
                    }
                    landings.computeIfAbsent(floor, ignored -> new ArrayList<>()).add(landing);
                    if (previous != null) {
                        RouteEdge edge = new RouteEdge(previous, landing,
                                elevator ? RouteEdge.PathType.ELEVATOR : RouteEdge.PathType.STAIRS,
                                4, elevator ? 20 : 12, true, 0, elevator ? 0 : 16, elevator);
                        edge.setId(nextEdgeId--);
                        addGraphEdge(edges, adjacency, edge);
                    }
                    previous = landing;
                }
            }
            for (List<RouteNode> floorLandings : landings.values()) {
                for (RouteNode elevator : floorLandings) {
                    if (elevator.getNodeType() != RouteNode.NodeType.ELEVATOR) continue;
                    RouteNode stairs = nearestLanding(elevator, floorLandings, RouteNode.NodeType.STAIRS);
                    if (stairs == null || horizontalDistance(elevator, stairs) > MAX_VERTICAL_TRANSFER_METERS
                            || nearestLanding(stairs, floorLandings, RouteNode.NodeType.ELEVATOR) != elevator) continue;
                    boolean explicitlyConnected = edges.values().stream().anyMatch(edge ->
                            (edge.getStartNode().getId().equals(elevator.getId())
                                        && edge.getEndNode().getId().equals(stairs.getId()))
                                    || (edge.getStartNode().getId().equals(stairs.getId())
                                        && edge.getEndNode().getId().equals(elevator.getId())));
                    if (explicitlyConnected) continue;
                    RouteEdge transfer = new RouteEdge(elevator, stairs, RouteEdge.PathType.CORRIDOR,
                            Math.max(1, horizontalDistance(elevator, stairs)), 0, true, 0, 0, true);
                    transfer.setId(nextEdgeId--);
                    addGraphEdge(edges, adjacency, transfer);
                }
            }
            for (RouteNode node : buildingNodes) {
                if (isVerticalNode(node)) continue;
                EnumSet<RouteNode.NodeType> linkedTypes = EnumSet.noneOf(RouteNode.NodeType.class);
                List<RouteNode> nearestFirst = landings.getOrDefault(node.getFloor(), List.of()).stream()
                        .sorted(Comparator.comparingDouble(landing -> horizontalDistance(node, landing))).toList();
                for (RouteNode landing : nearestFirst) {
                    if (!linkedTypes.add(landing.getNodeType())) continue;
                    boolean explicitlyConnected = adjacency.getOrDefault(node.getId(), List.of()).stream()
                            .anyMatch(arc -> arc.to() == landing.getId());
                    if (explicitlyConnected) continue;
                    RouteEdge edge = new RouteEdge(node, landing, RouteEdge.PathType.CORRIDOR,
                            Math.max(1, horizontalDistance(node, landing)), 0, true, 0, 0, true);
                    edge.setId(nextEdgeId--);
                    addGraphEdge(edges, adjacency, edge);
                }
            }
        }
    }

    private boolean isVerticalNode(RouteNode node) {
        return node.getNodeType() == RouteNode.NodeType.STAIRS || node.getNodeType() == RouteNode.NodeType.ELEVATOR;
    }

    private RouteNode nearestLanding(RouteNode from, List<RouteNode> landings, RouteNode.NodeType type) {
        return landings.stream().filter(landing -> landing.getNodeType() == type)
                .min(Comparator.comparingDouble(landing -> horizontalDistance(from, landing)))
                .orElse(null);
    }

    private double horizontalDistance(RouteNode from, RouteNode to) {
        return haversine(from.getLatitude(), from.getLongitude(), to.getLatitude(), to.getLongitude());
    }

    private void addGraphEdge(
            Map<Long, RouteEdge> edges,
            Map<Long, List<Arc>> adjacency,
            RouteEdge edge) {
        edges.put(edge.getId(), edge);
        adjacency.computeIfAbsent(edge.getStartNode().getId(), ignored -> new ArrayList<>())
                .add(new Arc(edge, edge.getStartNode().getId(), edge.getEndNode().getId()));
        if (edge.isBidirectional()) {
            adjacency.computeIfAbsent(edge.getEndNode().getId(), ignored -> new ArrayList<>())
                    .add(new Arc(edge, edge.getEndNode().getId(), edge.getStartNode().getId()));
        }
    }

    public RouteResponse route(Set<Long> sources, Set<Long> destinations, RouteType type) {
        return route(graph.get(), sources, destinations, type);
    }

    private RouteResponse route(Graph snapshot, Set<Long> sources, Set<Long> destinations, RouteType type) {
        return route(snapshot, sources, destinations, type, ignored -> true);
    }

    private RouteResponse route(Graph snapshot, Set<Long> sources, Set<Long> destinations, RouteType type,
                                Predicate<Arc> canTraverse) {
        Map<RouteState, Double> distance = new HashMap<>();
        Map<RouteState, Previous> previous = new HashMap<>();
        PriorityQueue<QueueEntry> queue = new PriorityQueue<>(Comparator
                .<QueueEntry>comparingInt(entry -> entry.state().verticalModes() == 3 ? 1 : 0)
                .thenComparingDouble(QueueEntry::cost));
        sources.forEach(id -> {
            RouteState state = new RouteState(id, VerticalDirection.NONE, false, 0);
            distance.put(state, 0d);
            queue.add(new QueueEntry(state, 0));
        });
        RouteState reached = null;
        while (!queue.isEmpty()) {
            QueueEntry current = queue.poll();
            RouteState currentState = current.state();
            if (current.cost() > distance.getOrDefault(currentState, Double.POSITIVE_INFINITY)) continue;
            if (destinations.contains(currentState.nodeId())) { reached = currentState; break; }
            for (Arc arc : snapshot.adjacency().getOrDefault(currentState.nodeId(), List.of())) {
                if (!canTraverse.test(arc)) continue;
                boolean elevator = arc.edge().getPathType() == RouteEdge.PathType.ELEVATOR;
                VerticalDirection nextDirection = elevator
                        ? verticalDirection(snapshot, arc.from(), arc.to())
                        : currentState.lastVerticalDirection();
                double boardingSeconds = elevator && !currentState.ridingElevator()
                        ? ELEVATOR_BOARDING_SECONDS : 0;
                double directionChangePenalty = elevator
                        && nextDirection != VerticalDirection.NONE
                        && currentState.lastVerticalDirection() != VerticalDirection.NONE
                        && nextDirection != currentState.lastVerticalDirection()
                        ? VERTICAL_DIRECTION_CHANGE_PENALTY : 0;
                RouteState nextState = new RouteState(
                        arc.to(),
                        nextDirection == VerticalDirection.NONE
                                ? currentState.lastVerticalDirection() : nextDirection,
                        elevator, currentState.verticalModes() | verticalMode(arc));
                double candidate = current.cost() + weight(arc.edge(), type)
                        + boardingSeconds + directionChangePenalty;
                if (candidate < distance.getOrDefault(nextState, Double.POSITIVE_INFINITY)) {
                    distance.put(nextState, candidate);
                    previous.put(nextState,
                            new Previous(currentState, arc.edge().getId()));
                    queue.add(new QueueEntry(nextState, candidate));
                }
            }
        }
        if (reached == null) {
            throw new IllegalStateException("선택한 조건으로 이동할 수 있는 경로가 없습니다.");
        }

        LinkedList<Long> nodeIds = new LinkedList<>();
        LinkedList<Long> edgeIds = new LinkedList<>();
        for (RouteState cursor = reached;;) {
            nodeIds.addFirst(cursor.nodeId());
            Previous step = previous.get(cursor);
            if (step == null) break;
            edgeIds.addFirst(step.edgeId());
            cursor = step.state();
        }
        return describeRoute(snapshot, type, nodeIds, edgeIds);
    }

    private RouteResponse describeRoute(Graph snapshot, RouteType type, List<Long> nodeIds, List<Long> edgeIds) {
        List<RoutePointResponse> points = nodeIds.stream().map(id -> point(snapshot.nodes().get(id))).toList();
        List<RouteSegmentResponse> segments = new ArrayList<>();
        double totalDistance = 0, totalSeconds = 0, indoorDistance = 0;
        boolean ridingElevator = false;
        nodeIds = new ArrayList<>(nodeIds);
        edgeIds = new ArrayList<>(edgeIds);
        for (int i = 0; i < edgeIds.size(); i++) {
            RouteEdge edge = snapshot.edges().get(edgeIds.get(i));
            long from = nodeIds.get(i), to = nodeIds.get(i + 1);
            boolean elevator = edge.getPathType() == RouteEdge.PathType.ELEVATOR;
            double segmentSeconds = duration(edge) + (elevator && !ridingElevator ? ELEVATOR_BOARDING_SECONDS : 0);
            ridingElevator = elevator;
            totalDistance += edge.getDistanceMeters();
            totalSeconds += segmentSeconds;
            if (edge.isIndoor()) indoorDistance += edge.getDistanceMeters();
            segments.add(new RouteSegmentResponse(edge.getId(), from, to,
                    instruction(edge, snapshot.nodes().get(from), snapshot.nodes().get(to)),
                    edge.getDistanceMeters(), segmentSeconds,
                    edge.getPathType(), edge.isIndoor()));
        }
        return new RouteResponse(type, totalDistance, totalSeconds,
                totalDistance == 0 ? 0 : indoorDistance / totalDistance,
                points, collapseElevatorSegments(
                        snapshot, collapseWaypointSegments(snapshot, segments)));
    }

    public List<RouteResponse> rankedRoutes(Set<Long> sources, Set<Long> destinations,
                                            Long destinationBuildingId, Integer destinationFloor) {
        return rankedRoutes(sources, destinations, destinationBuildingId, destinationFloor, 3);
    }

    public List<RouteResponse> rankedRoutes(Set<Long> sources, Set<Long> destinations,
                                            Long destinationBuildingId, Integer destinationFloor, int alternativeLimit) {
        Graph snapshot = graph.get();
        RouteResponse fastest = route(snapshot, sources, destinations, RouteType.FASTEST);
        RouteResponse indoor = route(snapshot, sources, destinations, RouteType.RAIN_FREE);
        boolean needsTransfer = usesBothVerticalModes(fastest);
        List<RouteResponse> results = new ArrayList<>();
        if (destinationBuildingId != null) {
            Optional<RouteResponse> standard = defaultRoute(snapshot, sources, destinations, destinationBuildingId,
                    destinationFloor, arc -> verticalMode(arc) != 2);
            Optional<RouteResponse> stairs = defaultRoute(snapshot, sources, destinations, destinationBuildingId,
                    destinationFloor, arc -> verticalMode(arc) != 1);
            Optional<RouteResponse> preferred = java.util.stream.Stream.concat(standard.stream(), stairs.stream())
                    .min(Comparator.comparingDouble(this::defaultRouteCost));
            if (preferred.isEmpty() && needsTransfer) {
                preferred = defaultRoute(snapshot, sources, destinations, destinationBuildingId, destinationFloor, arc -> true);
            }
            preferred.ifPresent(results::add);
        }
        results.add(fastest);
        results.add(indoor);
        if (alternativeLimit == 0) return results;
        Set<List<Long>> shown = new HashSet<>();
        results.forEach(result -> shown.add(routeNodes(result)));
        List<DistancePath> alternatives = new ArrayList<>();
        if (needsTransfer) {
            alternatives.addAll(distanceAlternatives(snapshot, sources, destinations, shown, arc -> true, alternativeLimit));
        } else {
            alternatives.addAll(distanceAlternatives(snapshot, sources, destinations, shown, arc -> verticalMode(arc) != 2, alternativeLimit));
            alternatives.addAll(distanceAlternatives(snapshot, sources, destinations, shown, arc -> verticalMode(arc) != 1, alternativeLimit));
        }
        List<DistancePath> distanceAlternatives = alternatives.stream().sorted(ALTERNATIVE_PATH_ORDER)
                .filter(path -> shown.add(path.nodes())).limit(alternativeLimit)
                .toList();
        distanceAlternatives.forEach(path -> results.add(describeRoute(snapshot, RouteType.FASTEST, path.nodes(),
                path.arcs().stream().map(arc -> arc.edge().getId()).toList())));
        for (RouteType type : List.of(RouteType.RAIN_FREE, RouteType.DEFAULT)) {
            Set<List<Long>> categoryShown = new HashSet<>();
            results.stream().filter(result -> result.routeType() == type).map(this::routeNodes).forEach(categoryShown::add);
            List<DistancePath> categoryPaths = type == RouteType.DEFAULT
                    ? defaultAlternatives(snapshot, sources, destinations, destinationBuildingId,
                            destinationFloor, categoryShown, alternativeLimit)
                    : categoryAlternatives(snapshot, sources, destinations, categoryShown, type, alternativeLimit);
            categoryPaths.stream().sorted(ALTERNATIVE_PATH_ORDER).limit(alternativeLimit).forEach(path -> {
                if (categoryShown.add(path.nodes())) results.add(describeRoute(snapshot, type, path.nodes(),
                        path.arcs().stream().map(arc -> arc.edge().getId()).toList()));
            });
        }
        return results;
    }

    private List<DistancePath> categoryAlternatives(Graph snapshot, Set<Long> sources, Set<Long> destinations,
                                                    Set<List<Long>> existing, RouteType type, int limit) {
        RouteResponse primary = route(snapshot, sources, destinations, type);
        boolean needsTransfer = usesBothVerticalModes(primary);
        List<DistancePath> candidates = new ArrayList<>();
        List<Predicate<Arc>> verticalFilters = needsTransfer ? List.of(arc -> true)
                : List.of(arc -> verticalMode(arc) != 2, arc -> verticalMode(arc) != 1);
        for (Predicate<Arc> verticalFilter : verticalFilters) {
            Predicate<Arc> canTraverse = arc -> verticalFilter.test(arc)
                    && (type != RouteType.ACCESSIBLE
                    || (arc.edge().isWheelchairAccessible() && arc.edge().getStairCount() == 0));
            candidates.addAll(pathAlternatives(snapshot, sources, destinations, existing, canTraverse,
                    arc -> weight(arc.edge(), type), limit));
        }
        return candidates.stream().collect(java.util.stream.Collectors.toMap(DistancePath::nodes, path -> path,
                (left, right) -> left.meters() <= right.meters() ? left : right))
                .values().stream().sorted(ALTERNATIVE_PATH_ORDER).limit(limit).toList();
    }

    private List<DistancePath> defaultAlternatives(Graph snapshot, Set<Long> sources, Set<Long> destinations,
                                                   Long destinationBuildingId, Integer destinationFloor,
                                                   Set<List<Long>> existing, int limit) {
        if (destinationBuildingId == null) return List.of();
        Set<Long> buildingPoints = new HashSet<>();
        List<Long> entrances = new ArrayList<>();
        for (RouteNode node : snapshot.nodes().values()) {
            if (node.getBuilding() == null || node.getBuilding().getId() != destinationBuildingId) continue;
            buildingPoints.add(node.getId());
            if (Objects.equals(node.getFloor(), node.getBuilding().firstAboveGroundFloor())
                    && node.getNodeType() == RouteNode.NodeType.ENTRANCE) entrances.add(node.getId());
        }
        boolean startsInside = sources.stream().anyMatch(buildingPoints::contains);
        List<DistancePath> candidates = new ArrayList<>();
        for (long entrance : entrances) {
            Predicate<Arc> approachFilter = arc -> startsInside || arc.to() == entrance || !buildingPoints.contains(arc.to());
            for (DistancePath approach : pathAlternatives(snapshot, sources, Set.of(entrance), existing,
                    approachFilter, arc -> duration(arc.edge())
                            + (arc.edge().getPathType() == RouteEdge.PathType.STAIRS ? STAIR_ROUTE_PENALTY_SECONDS : 0), limit)) {
                List<Long> nodes = new ArrayList<>(approach.nodes());
                List<Arc> arcs = new ArrayList<>(approach.arcs());
                if (destinationFloor != null && !Objects.equals(destinationFloor,
                        snapshot.nodes().get(entrance).getFloor())) {
                    try {
                        RouteResponse inside = route(snapshot, Set.of(entrance), destinations, RouteType.DEFAULT,
                                arc -> buildingPoints.contains(arc.to()) && arc.edge().isIndoor());
                        List<Long> insideNodes = inside.points().stream().map(RoutePointResponse::nodeId).toList();
                        for (int index = 1; index < insideNodes.size(); index++) {
                            long from = insideNodes.get(index - 1), to = insideNodes.get(index);
                            Arc arc = snapshot.adjacency().getOrDefault(from, List.of()).stream()
                                    .filter(candidate -> candidate.to() == to).findFirst().orElse(null);
                            if (arc == null) throw new IllegalStateException("실내 기본 경로 연결을 찾을 수 없습니다.");
                            nodes.add(to);
                            arcs.add(arc);
                        }
                    } catch (IllegalStateException ignored) {
                        continue;
                    }
                }
                candidates.add(new DistancePath(List.copyOf(nodes), List.copyOf(arcs),
                        arcs.stream().mapToDouble(arc -> duration(arc.edge())
                                + (arc.edge().getPathType() == RouteEdge.PathType.STAIRS ? STAIR_ROUTE_PENALTY_SECONDS : 0)).sum()));
            }
        }
        return candidates.stream().filter(path -> !existing.contains(path.nodes()))
                .sorted(Comparator.comparingDouble(DistancePath::meters)).limit(limit).toList();
    }

    private int verticalMode(Arc arc) {
        return switch (arc.edge().getPathType()) {
            case ELEVATOR -> 1;
            case STAIRS -> 2;
            default -> 0;
        };
    }

    private boolean usesBothVerticalModes(RouteResponse route) {
        return route.segments().stream().anyMatch(segment -> segment.pathType() == RouteEdge.PathType.ELEVATOR)
                && route.segments().stream().anyMatch(segment -> segment.pathType() == RouteEdge.PathType.STAIRS);
    }

    private List<DistancePath> distanceAlternatives(Graph snapshot, Set<Long> sources, Set<Long> destinations,
                                                    Set<List<Long>> existing, Predicate<Arc> canTraverse, int limit) {
        return pathAlternatives(snapshot, sources, destinations, existing, canTraverse,
                arc -> arc.edge().getDistanceMeters(), limit);
    }

    private List<DistancePath> pathAlternatives(Graph snapshot, Set<Long> sources, Set<Long> destinations,
                                                Set<List<Long>> existing, Predicate<Arc> canTraverse,
                                                ToDoubleFunction<Arc> edgeCost, int limit) {
        Set<List<Long>> shown = new HashSet<>(existing);
        List<DistancePath> results = new ArrayList<>();
        List<DistancePath> explored = new ArrayList<>();
        PriorityQueue<DistancePath> candidates = new PriorityQueue<>(ALTERNATIVE_PATH_ORDER);
        Set<List<Arc>> queued = new HashSet<>();
        DistancePath next = shortestDistance(snapshot, sources, destinations, Set.of(), Set.of(), canTraverse, edgeCost);
        // Yen's algorithm keeps candidates from earlier deviations and emits paths by distance.
        while (next != null && results.size() < limit) {
            explored.add(next);
            if (shown.add(next.nodes())) {
                results.add(next);
            }
            if (results.size() == limit) break;
            Set<Long> unusedSources = new HashSet<>(sources);
            explored.forEach(path -> unusedSources.remove(path.nodes().getFirst()));
            queuePath(shortestDistance(snapshot, unusedSources, destinations, Set.of(), Set.of(), canTraverse, edgeCost), candidates, queued);
            Set<Long> blocked = new HashSet<>();
            double prefixMeters = 0;
            for (int i = 0; i < next.arcs().size(); i++) {
                List<Arc> prefix = next.arcs().subList(0, i);
                long spur = next.nodes().get(i);
                Set<Arc> excluded = new HashSet<>();
                for (DistancePath path : explored) {
                    if (path.arcs().size() > i && path.nodes().getFirst().equals(next.nodes().getFirst())
                            && path.arcs().subList(0, i).equals(prefix)) excluded.add(path.arcs().get(i));
                }
                DistancePath suffix = shortestDistance(snapshot, Set.of(spur), destinations, blocked, excluded, canTraverse, edgeCost);
                if (suffix != null) {
                    List<Arc> arcs = new ArrayList<>(prefix);
                    arcs.addAll(suffix.arcs());
                    List<Long> nodes = new ArrayList<>(next.nodes().subList(0, i));
                    nodes.addAll(suffix.nodes());
                    queuePath(new DistancePath(nodes, arcs, prefixMeters + suffix.meters()), candidates, queued);
                }
                blocked.add(spur);
                prefixMeters += edgeCost.applyAsDouble(next.arcs().get(i));
            }
            next = candidates.poll();
        }
        return results;
    }

    private Optional<RouteResponse> defaultRoute(Graph snapshot, Set<Long> sources, Set<Long> destinations,
                                                  long buildingId, Integer destinationFloor, Predicate<Arc> canTraverse) {
        Set<Long> buildingPoints = new HashSet<>();
        List<Long> entrances = new ArrayList<>();
        for (RouteNode node : snapshot.nodes().values()) {
            if (node.getBuilding() == null || node.getBuilding().getId() != buildingId) continue;
            buildingPoints.add(node.getId());
            if (Objects.equals(node.getFloor(), node.getBuilding().firstAboveGroundFloor())
                    && node.getNodeType() == RouteNode.NodeType.ENTRANCE) {
                entrances.add(node.getId());
            }
        }
        boolean startsInside = sources.stream().anyMatch(buildingPoints::contains);
        RouteResponse best = null;
        for (long entrance : entrances) {
            try {
                RouteResponse approach = route(snapshot, sources, Set.of(entrance), RouteType.DEFAULT,
                        arc -> canTraverse.test(arc)
                                && (startsInside || arc.to() == entrance || !buildingPoints.contains(arc.to())));
                RouteResponse candidate = approach;
                if (destinationFloor != null && !Objects.equals(destinationFloor, snapshot.nodes().get(entrance).getFloor())) {
                    RouteResponse inside = route(snapshot, Set.of(entrance), destinations, RouteType.DEFAULT,
                            arc -> canTraverse.test(arc) && buildingPoints.contains(arc.to()) && arc.edge().isIndoor());
                    candidate = joinDefaultRoute(approach, inside);
                }
                if (best == null || defaultRouteCost(candidate) < defaultRouteCost(best)) best = candidate;
            } catch (IllegalStateException ignored) {
                // This entrance cannot serve the requested route.
            }
        }
        return Optional.ofNullable(best);
    }

    private double defaultRouteCost(RouteResponse route) {
        long stairs = route.segments().stream().filter(segment -> segment.pathType() == RouteEdge.PathType.STAIRS).count();
        return route.estimatedSeconds() + stairs * STAIR_ROUTE_PENALTY_SECONDS;
    }

    private RouteResponse joinDefaultRoute(RouteResponse approach, RouteResponse inside) {
        List<RoutePointResponse> points = new ArrayList<>(approach.points());
        points.addAll(inside.points().subList(1, inside.points().size()));
        List<RouteSegmentResponse> segments = new ArrayList<>(approach.segments());
        segments.addAll(inside.segments());
        double distance = approach.totalDistanceMeters() + inside.totalDistanceMeters();
        double indoorDistance = approach.totalDistanceMeters() * approach.indoorRatio()
                + inside.totalDistanceMeters() * inside.indoorRatio();
        return new RouteResponse(RouteType.DEFAULT, distance, approach.estimatedSeconds() + inside.estimatedSeconds(),
                distance == 0 ? 0 : indoorDistance / distance, List.copyOf(points), List.copyOf(segments));
    }

    private List<Long> routeNodes(RouteResponse route) {
        return route.points().stream().map(RoutePointResponse::nodeId).toList();
    }

    private void queuePath(DistancePath path, PriorityQueue<DistancePath> candidates, Set<List<Arc>> queued) {
        if (path != null && queued.add(path.arcs())) candidates.add(path);
    }

    private DistancePath shortestDistance(Graph snapshot, Set<Long> starts, Set<Long> ends,
                                          Set<Long> blocked, Set<Arc> excluded, Predicate<Arc> canTraverse) {
        return shortestDistance(snapshot, starts, ends, blocked, excluded, canTraverse,
                arc -> arc.edge().getDistanceMeters());
    }

    private DistancePath shortestDistance(Graph snapshot, Set<Long> starts, Set<Long> ends,
                                          Set<Long> blocked, Set<Arc> excluded, Predicate<Arc> canTraverse,
                                          ToDoubleFunction<Arc> edgeCost) {
        Map<Long, DistanceEntry> best = new HashMap<>();
        Map<Long, Arc> previous = new HashMap<>();
        PriorityQueue<DistanceEntry> queue = new PriorityQueue<>(ALTERNATIVE_STEP_ORDER);
        for (long start : starts) {
            DistanceEntry initial = new DistanceEntry(start, 0);
            best.put(start, initial);
            queue.add(initial);
        }
        while (!queue.isEmpty()) {
            DistanceEntry entry = queue.remove();
            if (entry != best.get(entry.node())) continue;
            if (ends.contains(entry.node())) {
                LinkedList<Arc> arcs = new LinkedList<>();
                LinkedList<Long> nodes = new LinkedList<>();
                nodes.add(entry.node());
                for (Arc arc = previous.get(entry.node()); arc != null; arc = previous.get(arc.from())) {
                    arcs.addFirst(arc);
                    nodes.addFirst(arc.from());
                }
                return new DistancePath(nodes, arcs, entry.meters());
            }
            for (Arc arc : snapshot.adjacency().getOrDefault(entry.node(), List.of())) {
                if (blocked.contains(arc.to()) || excluded.contains(arc) || !canTraverse.test(arc)) continue;
                DistanceEntry candidate = new DistanceEntry(arc.to(), entry.meters() + edgeCost.applyAsDouble(arc));
                DistanceEntry currentBest = best.get(arc.to());
                if (currentBest == null || ALTERNATIVE_STEP_ORDER.compare(candidate, currentBest) < 0) {
                    best.put(arc.to(), candidate);
                    previous.put(arc.to(), arc);
                    queue.add(candidate);
                }
            }
        }
        return null;
    }

    private List<RouteSegmentResponse> collapseWaypointSegments(
            Graph snapshot, List<RouteSegmentResponse> segments) {
        List<RouteSegmentResponse> visible = new ArrayList<>();
        RouteSegmentResponse pending = null;
        for (RouteSegmentResponse segment : segments) {
            RouteNode destination = snapshot.nodes().get(segment.toNodeId());
            boolean destinationIsWaypoint = destination != null
                    && destination.getNodeType() == RouteNode.NodeType.WAYPOINT;

            if (pending == null) {
                if (destinationIsWaypoint) pending = segment;
                else visible.add(segment);
                continue;
            }

            long originalFrom = pending.fromNodeId();
            RouteNode source = snapshot.nodes().get(originalFrom);
            RouteNode finalDestination = snapshot.nodes().get(segment.toNodeId());
            RouteEdge finalEdge = snapshot.edges().get(segment.edgeId());
            String mergedInstruction = finalEdge != null && source != null && finalDestination != null
                    ? instruction(finalEdge, source, finalDestination)
                    : segment.instruction();
            RouteSegmentResponse merged = new RouteSegmentResponse(
                    pending.edgeId(), originalFrom, segment.toNodeId(), mergedInstruction,
                    pending.distanceMeters() + segment.distanceMeters(),
                    pending.estimatedSeconds() + segment.estimatedSeconds(),
                    segment.pathType(), pending.indoor() && segment.indoor());
            if (destinationIsWaypoint) pending = merged;
            else {
                visible.add(merged);
                pending = null;
            }
        }
        return List.copyOf(visible);
    }

    private VerticalDirection verticalDirection(Graph snapshot, long fromNodeId, long toNodeId) {
        RouteNode from = snapshot.nodes().get(fromNodeId);
        RouteNode to = snapshot.nodes().get(toNodeId);
        if (from == null || to == null || from.getFloor() == null || to.getFloor() == null) {
            return VerticalDirection.NONE;
        }
        int comparison = Integer.compare(floorLevel(to.getFloor()), floorLevel(from.getFloor()));
        if (comparison > 0) return VerticalDirection.UP;
        if (comparison < 0) return VerticalDirection.DOWN;
        return VerticalDirection.NONE;
    }

    public RouteResponse routeBetweenBuildingFloors(
            long startBuildingId, Integer startFloor,
            long destinationBuildingId, Integer destinationFloor,
            RouteType type) {
        return route(buildingNodes(startBuildingId, startFloor),
                buildingNodes(destinationBuildingId, destinationFloor), type);
    }

    private List<RouteSegmentResponse> collapseElevatorSegments(
            Graph snapshot, List<RouteSegmentResponse> segments) {
        List<RouteSegmentResponse> collapsed = new ArrayList<>();
        for (RouteSegmentResponse segment : segments) {
            RouteNode segmentSource = snapshot.nodes().get(segment.fromNodeId());
            RouteNode segmentDestination = snapshot.nodes().get(segment.toNodeId());
            boolean connectsDifferentBuildings = segmentSource != null
                    && segmentDestination != null
                    && segmentSource.getBuilding() != null
                    && segmentDestination.getBuilding() != null
                    && !segmentSource.getBuilding().getId()
                    .equals(segmentDestination.getBuilding().getId())
                    && (segmentSource.getName().contains("연결통로")
                    || segmentDestination.getName().contains("연결통로"));
            if (connectsDifferentBuildings
                    && !collapsed.isEmpty()
                    && collapsed.getLast().edgeId() < 0
                    && collapsed.getLast().pathType() == RouteEdge.PathType.CORRIDOR
                    && collapsed.getLast().toNodeId() == segment.fromNodeId()) {
                RouteSegmentResponse approach = collapsed.removeLast();
                collapsed.add(new RouteSegmentResponse(
                        segment.edgeId(),
                        approach.fromNodeId(),
                        segment.toNodeId(),
                        segmentSource.getBuilding().getName() + "에서 "
                                + segmentDestination.getBuilding().getName()
                                + " 방향 연결통로를 이용하세요.",
                        approach.distanceMeters() + segment.distanceMeters(),
                        approach.estimatedSeconds() + segment.estimatedSeconds(),
                        RouteEdge.PathType.BUILDING_CONNECTION,
                        approach.indoor() && segment.indoor()));
                continue;
            }

            boolean leavesConnectionNode = segment.edgeId() < 0
                    && segment.pathType() == RouteEdge.PathType.CORRIDOR
                    && segmentSource != null
                    && segmentSource.getName().contains("연결통로");
            if (leavesConnectionNode
                    && !collapsed.isEmpty()
                    && collapsed.getLast().pathType() == RouteEdge.PathType.BUILDING_CONNECTION
                    && collapsed.getLast().toNodeId() == segment.fromNodeId()) {
                RouteSegmentResponse connection = collapsed.removeLast();
                collapsed.add(new RouteSegmentResponse(
                        connection.edgeId(),
                        connection.fromNodeId(),
                        segment.toNodeId(),
                        connection.instruction(),
                        connection.distanceMeters() + segment.distanceMeters(),
                        connection.estimatedSeconds() + segment.estimatedSeconds(),
                        RouteEdge.PathType.BUILDING_CONNECTION,
                        connection.indoor() && segment.indoor()));
                continue;
            }

            RouteNode entranceNode = snapshot.nodes().get(segment.fromNodeId());
            RouteNode floorNode = snapshot.nodes().get(segment.toNodeId());
            boolean entersThroughEntrance = segment.edgeId() < 0
                    && segment.pathType() == RouteEdge.PathType.CORRIDOR
                    && entranceNode != null
                    && floorNode != null
                    && !entranceNode.isVirtualNode()
                    && floorNode.isVirtualNode()
                    && isEntranceName(entranceNode.getName());
            if (entersThroughEntrance
                    && !collapsed.isEmpty()
                    && collapsed.getLast().toNodeId() == segment.fromNodeId()) {
                RouteSegmentResponse approach = collapsed.removeLast();
                collapsed.add(new RouteSegmentResponse(
                        approach.edgeId(),
                        approach.fromNodeId(),
                        segment.toNodeId(),
                        qualifiedNodeName(entranceNode) + "를 통해 들어가세요.",
                        approach.distanceMeters() + segment.distanceMeters(),
                        approach.estimatedSeconds() + segment.estimatedSeconds(),
                        approach.pathType(),
                        approach.indoor()));
                continue;
            }
            if (!collapsed.isEmpty()
                    && segment.pathType() == RouteEdge.PathType.ELEVATOR
                    && collapsed.getLast().pathType() == RouteEdge.PathType.ELEVATOR
                    && collapsed.getLast().toNodeId() == segment.fromNodeId()
                    && sameBuilding(snapshot, collapsed.getLast().fromNodeId(), segment.toNodeId())) {
                RouteSegmentResponse previous = collapsed.removeLast();
                collapsed.add(new RouteSegmentResponse(
                        previous.edgeId(),
                        previous.fromNodeId(),
                        segment.toNodeId(),
                        segment.instruction(),
                        previous.distanceMeters() + segment.distanceMeters(),
                        previous.estimatedSeconds() + segment.estimatedSeconds(),
                        RouteEdge.PathType.ELEVATOR,
                        previous.indoor() && segment.indoor()));
            } else {
                collapsed.add(segment);
            }
        }
        return List.copyOf(collapsed);
    }

    private boolean isEntranceName(String name) {
        return name != null && (name.contains("입구")
                || name.contains("정문")
                || name.contains("후문"));
    }

    private boolean sameBuilding(Graph snapshot, long firstNodeId, long secondNodeId) {
        RouteNode first = snapshot.nodes().get(firstNodeId);
        RouteNode second = snapshot.nodes().get(secondNodeId);
        if (first == null || second == null
                || first.getBuilding() == null || second.getBuilding() == null) {
            return false;
        }
        return first.getBuilding().getId().equals(second.getBuilding().getId());
    }

    private int floorLevel(int floor) {
        return floor > 0 ? floor - 1 : floor;
    }

    public Set<Long> nearest(double latitude, double longitude, Integer floor) {
        return graph.get().nodes().values().stream()
                .filter(node -> node.getId() > 0)
                .filter(node -> floor == null || node.getFloor() == null || floor.equals(node.getFloor()))
                .min(Comparator.comparingDouble(node -> haversine(latitude, longitude, node.getLatitude(), node.getLongitude())))
                .map(node -> Set.of(node.getId()))
                .orElseThrow(() -> new IllegalStateException("경로 노드가 없습니다."));
    }

    public Set<Long> buildingNodes(long buildingId, Integer floor) {
        Set<Long> ids = new HashSet<>();
        for (RouteNode node : graph.get().nodes().values()) {
            boolean sameBuilding = node.getBuilding() != null
                    && node.getBuilding().getId().equals(buildingId);
            boolean requestedFloor = floor == null
                    ? node.getNodeType() == RouteNode.NodeType.ENTRANCE
                        || node.getNodeType() == RouteNode.NodeType.DOOR
                        || node.getNodeType() == RouteNode.NodeType.CONNECTOR
                    : floor.equals(node.getFloor());
            if (sameBuilding && requestedFloor) {
                ids.add(node.getId());
            }
        }
        if (ids.isEmpty()) {
            throw new IllegalArgumentException(floor == null
                    ? "건물과 연결된 경로 노드가 없습니다."
                    : "선택한 건물 층에 경로 노드가 없습니다.");
        }
        return ids;
    }

    private double weight(RouteEdge edge, RouteType type) {
        double duration = duration(edge);
        if (type == RouteType.ACCESSIBLE && (!edge.isWheelchairAccessible() || edge.getStairCount() > 0))
            return Double.POSITIVE_INFINITY;
        double rainPenalty = type == RouteType.RAIN_FREE ? duration * edge.getRainExposure() * 5 : 0;
        double stairPenalty = edge.getPathType() == RouteEdge.PathType.STAIRS ? STAIR_ROUTE_PENALTY_SECONDS : 0;
        return duration + rainPenalty + stairPenalty;
    }
    private double duration(RouteEdge edge) {
        if (edge.isCustomDuration()) return edge.getDurationSeconds();
        if (edge.getPathType() == RouteEdge.PathType.ELEVATOR
                || edge.getPathType() == RouteEdge.PathType.STAIRS) {
            return edge.getDurationSeconds() > 0
                    ? edge.getDurationSeconds()
                    : edge.getDistanceMeters() * 1.5;
        }
        return edge.getDistanceMeters() * 1.5;
    }
    private RoutePointResponse point(RouteNode node) {
        return new RoutePointResponse(node.getId(), node.getName(), node.getLatitude(), node.getLongitude(),
                node.getFloor(), node.getBuilding() == null ? null : node.getBuilding().getId(),
                node.getNodeType(), node.getIndoorX(), node.getIndoorY());
    }
    private String instruction(RouteEdge edge, RouteNode source, RouteNode destination) {
        if (destination.getNodeType() == RouteNode.NodeType.STAIRS
                && edge.getPathType() != RouteEdge.PathType.STAIRS) {
            return qualifiedNodeName(destination) + " 방향으로 이동하세요.";
        }
        if (edge.getId() < 0 && edge.getPathType() == RouteEdge.PathType.CORRIDOR) {
            if (!source.isVirtualNode() && destination.isVirtualNode()) {
                return qualifiedNodeName(source) + "(으)로 들어가세요.";
            }
            if (source.isVirtualNode() && !destination.isVirtualNode()) {
                return qualifiedNodeName(destination) + " 방향으로 이동하세요.";
            }
        }
        return switch (edge.getPathType()) {
            case STAIRS -> floorLabel(destination.getFloor()) + "으로 계단을 이용하세요.";
            case ELEVATOR -> floorLabel(destination.getFloor()) + "으로 엘리베이터를 이용하세요.";
            case BUILDING_CONNECTION -> buildingConnectionInstruction(source, destination);
            case CORRIDOR -> qualifiedNodeName(source) + " → " + qualifiedNodeName(destination);
            case COVERED_PATH -> "지붕이 있는 통로를 따라 이동하세요.";
            case ENTRANCE -> qualifiedNodeName(destination) + "(으)로 들어가세요.";
            default -> qualifiedNodeName(destination) + " 방향으로 이동하세요.";
        };
    }

    private String qualifiedNodeName(RouteNode node) {
        String name = node.getName();
        if (node.getBuilding() == null) return name;
        String buildingName = node.getBuilding().getName();
        return name.equals(buildingName) || name.startsWith(buildingName + " ")
                ? name : buildingName + " " + name;
    }
    private String buildingConnectionInstruction(RouteNode source, RouteNode destination) {
        if (source.getBuilding() == null || destination.getBuilding() == null) {
            return "건물 연결통로를 이용하세요.";
        }
        return source.getBuilding().getName() + "에서 "
                + destination.getBuilding().getName()
                + " 방향 연결통로를 이용하세요.";
    }
    private String floorLabel(Integer floor) {
        if (floor == null) return "해당 층";
        return floor < 0 ? "B" + Math.abs(floor) : floor + "층";
    }
    public static double haversine(double lat1, double lon1, double lat2, double lon2) {
        double p = Math.PI / 180, a = 0.5 - Math.cos((lat2-lat1)*p)/2
                + Math.cos(lat1*p)*Math.cos(lat2*p)*(1-Math.cos((lon2-lon1)*p))/2;
        return 12_742_000 * Math.asin(Math.sqrt(a));
    }
}
