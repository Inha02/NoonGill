package com.inha.noongill.map;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static com.inha.noongill.map.MapDtos.RouteType.ACCESSIBLE;
import static com.inha.noongill.map.MapDtos.RouteType.FASTEST;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AutomaticVerticalConnectionsTest {
    @Test
    void nearbyElevatorAndStairsTransferDirectlyOnSharedFloor() {
        Building building = building();
        building.setFloorCount(7);
        RouteNode elevator = new RouteNode("엘리베이터", 37.54, 126.96, null,
                RouteNode.NodeType.ELEVATOR, building);
        elevator.setId(1L);
        elevator.setServedFromFloor(2);
        elevator.setServedToFloor(6);
        RouteNode stairs = new RouteNode("계단", 37.54002, 126.96, null, RouteNode.NodeType.STAIRS, building);
        stairs.setId(2L);
        stairs.setServedFromFloor(6);
        stairs.setServedToFloor(7);
        GraphService graph = graphWith(elevator, stairs);

        var route = graph.routeBetweenBuildingFloors(10, 2, 10, 7, FASTEST);
        assertEquals(List.of(RouteEdge.PathType.ELEVATOR, RouteEdge.PathType.CORRIDOR, RouteEdge.PathType.STAIRS),
                route.segments().stream().map(MapDtos.RouteSegmentResponse::pathType).toList());

        stairs.setServedFromFloor(2);
        graph.reload();
        var directRoute = graph.routeBetweenBuildingFloors(10, 2, 10, 7, FASTEST);
        assertTrue(directRoute.segments().stream().allMatch(segment -> segment.pathType() == RouteEdge.PathType.STAIRS));
    }

    @Test
    void elevatorConnectsOnlyFloorsInItsConfiguredRange() {
        RouteNode elevator = new RouteNode("엘리베이터", 37.54, 126.96, null,
                RouteNode.NodeType.ELEVATOR, building());
        elevator.setId(1L);
        elevator.setServedFromFloor(2);
        elevator.setServedToFloor(3);
        GraphService graph = graphWith(elevator);

        var route = graph.routeBetweenBuildingFloors(10, 2, 10, 3, FASTEST);
        assertEquals(List.of(2, 3), route.points().stream().map(MapDtos.RoutePointResponse::floor).toList());
        assertThrows(IllegalArgumentException.class,
                () -> graph.routeBetweenBuildingFloors(10, 1, 10, 3, FASTEST));
    }

    @Test
    void elevatorIsPreferredOverNearbyStairsWithoutInflatingDisplayedTime() {
        Building building = building();
        RouteNode stairs = new RouteNode("계단", 37.54, 126.96, 1, RouteNode.NodeType.STAIRS, building);
        RouteNode elevator = new RouteNode("엘리베이터", 37.54, 126.96, 1, RouteNode.NodeType.ELEVATOR, building);
        stairs.setId(1L);
        elevator.setId(2L);
        GraphService graph = graphWith(stairs, elevator);

        for (var type : List.of(FASTEST, MapDtos.RouteType.RAIN_FREE, MapDtos.RouteType.DEFAULT)) {
            var route = graph.routeBetweenBuildingFloors(10, 1, 10, 2, type);
            assertEquals(RouteEdge.PathType.ELEVATOR, route.segments().getFirst().pathType());
            assertEquals(50, route.estimatedSeconds());
        }
    }

    @Test
    void defaultRouteUsesFirstFloorEntranceBeforeHeadingUpstairs() {
        Building building = building();
        RouteNode start = new RouteNode("정문", 37.548, 126.96, 1, RouteNode.NodeType.OUTDOOR, null);
        RouteNode entrance = new RouteNode("1층 입구", 37.5401, 126.96, 1, RouteNode.NodeType.ENTRANCE, building);
        RouteNode topEntrance = new RouteNode("3층 입구", 37.5401, 126.96, 3, RouteNode.NodeType.ENTRANCE, building);
        RouteNode stairs = new RouteNode("계단", 37.54, 126.96, 1, RouteNode.NodeType.STAIRS, building);
        start.setId(1L);
        entrance.setId(2L);
        topEntrance.setId(3L);
        stairs.setId(4L);
        RouteEdge firstFloorApproach = new RouteEdge(start, entrance, RouteEdge.PathType.OUTDOOR,
                120, 180, false, 1, 0, true);
        RouteEdge upperFloorShortcut = new RouteEdge(start, topEntrance, RouteEdge.PathType.OUTDOOR,
                40, 60, false, 1, 0, true);
        firstFloorApproach.setId(1L);
        upperFloorShortcut.setId(2L);
        RouteNodeRepository nodes = mock(RouteNodeRepository.class);
        RouteEdgeRepository edges = mock(RouteEdgeRepository.class);
        when(nodes.findAllActive()).thenReturn(List.of(start, entrance, topEntrance, stairs));
        when(edges.findAllActive()).thenReturn(List.of(firstFloorApproach, upperFloorShortcut));
        GraphService graph = new GraphService(nodes, edges);
        graph.reload();

        var routes = graph.rankedRoutes(Set.of(1L), Set.of(3L), building.getId(), 3);
        assertEquals(MapDtos.RouteType.DEFAULT, routes.getFirst().routeType());
        assertEquals(2L, routes.getFirst().points().get(1).nodeId());
        assertEquals(3L, routes.getFirst().points().getLast().nodeId());
        assertEquals(List.of(1L, 3L), routes.get(1).points().stream().map(MapDtos.RoutePointResponse::nodeId).toList());
    }

    @Test
    void singleElevatorServesBasementAndFloorsWithoutRegisteredNodes() {
        Building building = building();
        RouteNode elevator = new RouteNode("엘리베이터", 37.54, 126.96, 1,
                RouteNode.NodeType.ELEVATOR, building);
        elevator.setId(1L);
        GraphService graph = graphWith(elevator);

        var route = graph.routeBetweenBuildingFloors(10, -1, 10, 3, ACCESSIBLE);
        assertEquals(List.of(-1, 1, 2, 3), route.points().stream().map(MapDtos.RoutePointResponse::floor).toList());
        assertEquals(90, route.estimatedSeconds());
        assertEquals(RouteEdge.PathType.ELEVATOR, route.segments().getFirst().pathType());
    }

    @Test
    void stairWithoutAFloorDefaultsToFirstFloor() {
        RouteNode stairs = new RouteNode("계단", 37.54, 126.96, null, RouteNode.NodeType.STAIRS, building());
        stairs.setId(1L);
        GraphService graph = graphWith(stairs);

        var route = graph.routeBetweenBuildingFloors(10, 1, 10, 3, FASTEST);
        assertEquals(1L, route.points().getFirst().nodeId());
        assertEquals(1, route.points().getFirst().floor());
        assertNull(stairs.getFloor());
    }

    @Test
    void stairsConnectOrdinaryFloorPointsButAreExcludedFromAccessibleRoutes() {
        Building building = building();
        RouteNode stairs = new RouteNode("계단", 37.54, 126.96, 1, RouteNode.NodeType.STAIRS, building);
        stairs.setId(1L);
        RouteNode entrance = new RouteNode("입구", 37.5401, 126.96, 1, RouteNode.NodeType.ENTRANCE, building);
        entrance.setId(2L);
        RouteNode connector = new RouteNode("연결통로", 37.5401, 126.96, 3, RouteNode.NodeType.CONNECTOR, building);
        connector.setId(3L);
        GraphService graph = graphWith(stairs, entrance, connector);

        assertEquals(2, graph.route(java.util.Set.of(2L), java.util.Set.of(3L), FASTEST)
                .segments().stream().filter(segment -> segment.pathType() == RouteEdge.PathType.STAIRS).count());
        assertThrows(IllegalStateException.class,
                () -> graph.routeBetweenBuildingFloors(10, 1, 10, 3, ACCESSIBLE));
    }

    @Test
    void ordinaryRouteToStairsNodeUsesBuildingQualifiedDirectionInstruction() {
        Building building = new Building("행파교수회관", "", 37.54, 126.96);
        building.setId(10L);
        RouteNode start = new RouteNode("복도", 37.54, 126.96, 1, RouteNode.NodeType.OUTDOOR, null);
        RouteNode stairs = new RouteNode("계단", 37.5401, 126.96, 1, RouteNode.NodeType.STAIRS, building);
        start.setId(1L);
        stairs.setId(2L);
        RouteEdge corridor = new RouteEdge(start, stairs, RouteEdge.PathType.CORRIDOR,
                8, 0, true, 0, 0, true);
        corridor.setId(1L);
        RouteNodeRepository nodes = mock(RouteNodeRepository.class);
        RouteEdgeRepository edges = mock(RouteEdgeRepository.class);
        when(nodes.findAllActive()).thenReturn(List.of(start, stairs));
        when(edges.findAllActive()).thenReturn(List.of(corridor));
        GraphService graph = new GraphService(nodes, edges);
        graph.reload();

        assertEquals("행파교수회관 계단 방향으로 이동하세요.",
                graph.route(Set.of(1L), Set.of(2L), FASTEST).segments().getFirst().instruction());
    }

    private Building building() {
        Building building = new Building("테스트 건물", "", 37.54, 126.96);
        building.setId(10L);
        building.setFloorCount(3);
        building.setBasementFloorCount(1);
        return building;
    }

    private GraphService graphWith(RouteNode... nodes) {
        RouteNodeRepository nodeRepository = mock(RouteNodeRepository.class);
        RouteEdgeRepository edgeRepository = mock(RouteEdgeRepository.class);
        when(nodeRepository.findAllActive()).thenReturn(List.of(nodes));
        when(edgeRepository.findAllActive()).thenReturn(List.of());
        GraphService graph = new GraphService(nodeRepository, edgeRepository);
        graph.reload();
        return graph;
    }
}
