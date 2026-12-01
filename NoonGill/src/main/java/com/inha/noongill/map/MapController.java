package com.inha.noongill.map;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

import static com.inha.noongill.map.MapDtos.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api")
public class MapController {
    private final BuildingRepository buildingRepository;
    private final RouteNodeRepository nodeRepository;
    private final RouteEdgeRepository edgeRepository;
    private final GraphService graphService;
    private final RouteRecommendationRepository recommendations;

    @GetMapping("/buildings")
    public List<BuildingResponse> buildings(@RequestParam(required = false) String keyword) {
        List<Building> values = keyword == null || keyword.isBlank()
                ? buildingRepository.findAll() : buildingRepository.findByNameContainingIgnoreCase(keyword);
        return values.stream().map(this::building).toList();
    }

    @PostMapping("/routes/search")
    public List<RouteResponse> routes(@Valid @RequestBody RouteSearchRequest request,
                                      @RequestParam(defaultValue = "false") boolean ranked) {
        if (ranked) {
            if (isBuildingPair(request)) return reviewedRoutes(request, false);
            Long destinationBuildingId = request.destination().type() == LocationType.BUILDING
                    ? request.destination().buildingId() : null;
            return graphService.rankedRoutes(resolve(request.start()), resolve(request.destination()),
                    destinationBuildingId, request.destination().floor());
        }
        if (request.start().type() == LocationType.BUILDING
                && request.destination().type() == LocationType.BUILDING) {
            return request.routeTypes().stream()
                    .map(type -> graphService.routeBetweenBuildingFloors(
                            Objects.requireNonNull(request.start().buildingId()),
                            request.start().floor(),
                            Objects.requireNonNull(request.destination().buildingId()),
                            request.destination().floor(),
                            type))
                    .toList();
        }
        Set<Long> sources = resolve(request.start());
        Set<Long> destinations = resolve(request.destination());
        return request.routeTypes().stream().map(type -> graphService.route(sources, destinations, type)).toList();
    }

    @PostMapping("/admin/routes/search")
    public List<RouteResponse> reviewRoutes(@Valid @RequestBody RouteSearchRequest request) {
        return reviewedRoutes(request, true);
    }

    public record RecommendationChange(@Valid RouteSearchRequest search, String recommendationId, boolean recommended) {}

    @PutMapping("/admin/routes/recommendation")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateRecommendation(@Valid @RequestBody RecommendationChange change) {
        if (change.search() == null || change.recommendationId() == null || !isBuildingPair(change.search())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        if (!change.recommended()) {
            recommendations.findByScope(scope(change.search())).stream()
                    .filter(item -> item.getId().equals(change.recommendationId())).findFirst()
                    .ifPresent(recommendations::delete);
            return;
        }
        boolean available = reviewedRoutes(change.search(), true).stream()
                .anyMatch(route -> change.recommendationId().equals(route.recommendationId()));
        if (!available) throw new ResponseStatusException(HttpStatus.CONFLICT, "다시 검색해 주세요.");
        recommendations.save(new RouteRecommendation(change.recommendationId(), scope(change.search())));
    }

    private boolean isBuildingPair(RouteSearchRequest request) {
        return request.start().type() == LocationType.BUILDING
                && request.destination().type() == LocationType.BUILDING
                && request.start().buildingId() != null && request.destination().buildingId() != null;
    }

    private String scope(RouteSearchRequest request) {
        return request.start().buildingId() + ":" + request.start().floor() + ">"
                + request.destination().buildingId() + ":" + request.destination().floor();
    }

    private List<RouteResponse> reviewedRoutes(RouteSearchRequest request, boolean preview) {
        if (!isBuildingPair(request)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        String scope = scope(request);
        Set<String> approved = new HashSet<>();
        recommendations.findByScope(scope).forEach(item -> approved.add(item.getId()));
        int limit = preview || !approved.isEmpty() ? GraphService.ALTERNATIVE_LIMIT : 0;
        List<RouteResponse> routes = graphService.rankedRoutes(resolve(request.start()), resolve(request.destination()),
                request.destination().buildingId(), request.destination().floor(), limit);
        List<RouteResponse> result = new ArrayList<>();
        boolean fastestSeen = false;
        for (RouteResponse route : routes) {
            if (route.routeType() != RouteType.FASTEST || !fastestSeen) {
                if (route.routeType() == RouteType.FASTEST) fastestSeen = true;
                result.add(route);
                continue;
            }
            String id = recommendationId(scope, route);
            if (preview || approved.contains(id)) {
                result.add(new RouteResponse(route.routeType(), route.totalDistanceMeters(), route.estimatedSeconds(),
                        route.indoorRatio(), route.points(), route.segments(), id, approved.contains(id)));
            }
        }
        if (!preview) result.sort(Comparator.comparing(RouteResponse::recommended).reversed());
        return result;
    }

    private String recommendationId(String scope, RouteResponse route) {
        StringJoiner identity = new StringJoiner("|").add(scope);
        for (RoutePointResponse point : route.points()) {
            identity.add(point.nodeId() > 0 ? "node:" + point.nodeId()
                    : "virtual:" + point.buildingId() + ":" + point.floor() + ":" + point.nodeType()
                    + ":" + point.latitude() + ":" + point.longitude());
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(identity.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    @GetMapping({"/map/data", "/admin/map/data"})
    public MapDataResponse mapData() {
        return new MapDataResponse(
                buildingRepository.findAll().stream().map(this::building).toList(),
                nodeRepository.findAllActive().stream().map(this::node).toList(),
                edgeRepository.findAllActive().stream().map(this::edge).toList());
    }

    private Set<Long> resolve(RouteLocationRequest location) {
        return switch (location.type()) {
            case POINT -> graphService.nearest(
                    Objects.requireNonNull(location.latitude()), Objects.requireNonNull(location.longitude()), location.floor());
            case BUILDING -> graphService.buildingNodes(
                    Objects.requireNonNull(location.buildingId()), location.floor());
            case NODE -> Set.of(Objects.requireNonNull(location.nodeId()));
        };
    }
    private BuildingResponse building(Building value) {
        return new BuildingResponse(value.getId(), value.getName(), value.getDetail(),
                value.getLatitude(), value.getLongitude(), value.highestAboveGroundFloor(),
                Math.max(0, -value.lowestFloor()), value.firstAboveGroundFloor());
    }
    private NodeResponse node(RouteNode value) {
        return new NodeResponse(value.getId(), value.getName(), value.getLatitude(), value.getLongitude(), value.getFloor(),
                value.getNodeType(), value.getBuilding() == null ? null : value.getBuilding().getId(),
                value.getIndoorX(), value.getIndoorY(), value.isVirtualNode(),
                value.getServedFromFloor(), value.getServedToFloor());
    }
    private EdgeResponse edge(RouteEdge value) {
        return new EdgeResponse(value.getId(), value.getStartNode().getId(), value.getEndNode().getId(),
                value.getPathType(), value.getDistanceMeters(), value.getDurationSeconds(), value.isIndoor(),
                value.getRainExposure(), value.getStairCount(), value.isWheelchairAccessible(),
                value.isBidirectional(), parseFloors(value.getConnectionFloors()), value.isCustomDuration());
    }
    private List<Integer> parseFloors(String value) {
        if (value == null || value.isBlank()) return List.of();
        return Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(part -> !part.isEmpty())
                .map(Integer::parseInt)
                .distinct()
                .sorted()
                .toList();
    }
}
