package com.inha.noongill.map;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static com.inha.noongill.map.MapDtos.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RouteRecommendationTest {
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
        RouteResponse indoor = route(RouteType.RAIN_FREE, 1, 4, 2);
        RouteResponse alternative = route(RouteType.FASTEST, 1, 3, 2);
        when(graph.rankedRoutes(sources, destinations, 20L, 2, 0)).thenReturn(List.of(fastest, indoor));
        when(graph.rankedRoutes(sources, destinations, 20L, 2, 10)).thenReturn(List.of(fastest, indoor, alternative));

        assertEquals(List.of(fastest, indoor), controller.routes(search, true));
        RouteResponse candidate = controller.reviewRoutes(search).getLast();
        assertFalse(candidate.recommended());
        assertNotNull(candidate.recommendationId());
        controller.updateRecommendation(new MapController.RecommendationChange(search, candidate.recommendationId(), true));
        verify(repository).save(argThat(item -> candidate.recommendationId().equals(item.getId())));

        RouteRecommendation approved = new RouteRecommendation(candidate.recommendationId(), "10:1>20:2");
        when(repository.findByScope("10:1>20:2")).thenReturn(List.of(approved));
        assertTrue(controller.routes(search, true).getLast().recommended());
        controller.updateRecommendation(new MapController.RecommendationChange(search, candidate.recommendationId(), false));
        verify(repository).delete(approved);
    }

    private RouteResponse route(RouteType type, long... ids) {
        return new RouteResponse(type, 10, 15, 0, java.util.Arrays.stream(ids)
                .mapToObj(id -> new RoutePointResponse(id, "지점", 0, 0, 1, null,
                        RouteNode.NodeType.OUTDOOR, null, null)).toList(), List.of());
    }
}
