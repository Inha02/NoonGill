package com.inha.noongill.map;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static com.inha.noongill.map.MapDtos.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RouteRecommendationTest {
    @Test
    void alternativesAreOrderedByDistanceRegardlessOfNodeCount() {
        RouteNodeRepository nodes = mock(RouteNodeRepository.class);
        RouteEdgeRepository edges = mock(RouteEdgeRepository.class);
        List<RouteNode> points = java.util.stream.LongStream.rangeClosed(1, 6).mapToObj(id -> {
            RouteNode point = new RouteNode("지점 " + id, 37.54, 126.96, null,
                    RouteNode.NodeType.OUTDOOR, null);
            point.setId(id);
            return point;
        }).toList();
        List<RouteEdge> links = new java.util.ArrayList<>();
        int[][] connections = {{1, 2, 1}, {1, 3, 12}, {3, 2, 12}, {1, 4, 10}, {4, 2, 10},
                {1, 5, 3}, {5, 6, 3}, {6, 2, 3}};
        for (int[] link : connections) {
            RouteEdge edge = new RouteEdge(points.get(link[0] - 1), points.get(link[1] - 1),
                    RouteEdge.PathType.OUTDOOR, link[2], 0, false, 1, 0, true);
            edge.setId((long) links.size() + 1);
            edge.setBidirectional(false);
            links.add(edge);
        }
        when(nodes.findAllActive()).thenReturn(points);
        when(edges.findAllActive()).thenReturn(links);
        GraphService graph = new GraphService(nodes, edges);
        graph.reload();

        var routes = graph.rankedRoutes(Set.of(1L), Set.of(2L), null, null, 10);
        assertEquals(List.of(9.0, 20.0, 24.0), routes.stream().filter(route -> route.routeType() == RouteType.FASTEST)
                .skip(1).map(RouteResponse::totalDistanceMeters).toList());
    }

    @Test
    void previewShowsCandidatesAndHomeShowsOnlyStarredAlternatives() {
        GraphService graph = mock(GraphService.class);
        RouteRecommendationRepository repository = mock(RouteRecommendationRepository.class);
        MapController controller = new MapController(mock(BuildingRepository.class), mock(RouteNodeRepository.class),
                mock(RouteEdgeRepository.class), graph, repository);
        RouteSearchRequest search = new RouteSearchRequest(
                new RouteLocationRequest(LocationType.BUILDING, null, null, 1, 10L, null),
                new RouteLocationRequest(LocationType.BUILDING, null, null, 2, 20L, null),
                List.of(RouteType.FASTEST, RouteType.RAIN_FREE));
        Set<Long> sources = Set.of(1L);
        Set<Long> destinations = Set.of(2L);
        when(graph.buildingNodes(10, 1)).thenReturn(sources);
        when(graph.buildingNodes(20, 2)).thenReturn(destinations);
        RouteResponse fastest = route(RouteType.FASTEST, 1, 2);
        RouteResponse defaultRoute = route(RouteType.DEFAULT, 1, 5, 2);
        RouteResponse indoor = route(RouteType.RAIN_FREE, 1, 4, 2);
        RouteResponse alternative = route(RouteType.FASTEST, 1, 3, 2);
        RouteResponse indoorAlternative = route(RouteType.RAIN_FREE, 1, 6, 2);
        RouteResponse defaultAlternative = route(RouteType.DEFAULT, 1, 7, 2);
        when(graph.rankedRoutes(sources, destinations, 20L, 2, 0)).thenReturn(List.of(defaultRoute, fastest, indoor));
        when(graph.rankedRoutes(sources, destinations, 20L, 2, 20)).thenReturn(
                List.of(defaultRoute, fastest, indoor, alternative, indoorAlternative, defaultAlternative));

        assertEquals(List.of(defaultRoute, fastest, indoor), controller.routes(search, true));
        var review = controller.reviewRoutes(search);
        assertEquals(List.of(RouteType.FASTEST, RouteType.RAIN_FREE, RouteType.DEFAULT),
                review.stream().filter(route -> route.recommendationId() != null)
                        .map(RouteResponse::routeType).toList());
        RouteResponse candidate = review.stream().filter(route -> route.routeType() == RouteType.FASTEST
                && route.recommendationId() != null).findFirst().orElseThrow();
        assertFalse(candidate.recommended());
        assertNotNull(candidate.recommendationId());
        controller.updateRecommendation(new MapController.RecommendationChange(search, candidate.recommendationId(), true));
        verify(repository).save(argThat(item -> candidate.recommendationId().equals(item.getId())));

        RouteRecommendation approved = new RouteRecommendation(candidate.recommendationId(), "10:1>20:2");
        when(repository.findByScope("10:1>20:2")).thenReturn(List.of(approved));
        var home = controller.routes(search, true);
        assertTrue(home.getFirst().recommended());
        assertEquals(defaultRoute, home.get(1));
        assertEquals(defaultRoute, controller.reviewRoutes(search).getFirst());
        controller.updateRecommendation(new MapController.RecommendationChange(search, candidate.recommendationId(), false));
        verify(repository).delete(approved);
    }

    private RouteResponse route(RouteType type, long... ids) {
        return new RouteResponse(type, 10, 15, 0, java.util.Arrays.stream(ids)
                .mapToObj(id -> new RoutePointResponse(id, "지점", 0, 0, 1, null,
                        RouteNode.NodeType.OUTDOOR, null, null)).toList(), List.of());
    }
}
