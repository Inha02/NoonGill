package com.inha.noongill.map;

import org.junit.jupiter.api.Test;

import java.util.List;

import static com.inha.noongill.map.MapDtos.RouteType.ACCESSIBLE;
import static com.inha.noongill.map.MapDtos.RouteType.FASTEST;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AutomaticVerticalConnectionsTest {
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
