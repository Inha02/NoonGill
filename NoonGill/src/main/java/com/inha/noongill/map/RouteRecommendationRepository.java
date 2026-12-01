package com.inha.noongill.map;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface RouteRecommendationRepository extends JpaRepository<RouteRecommendation, String> {
    List<RouteRecommendation> findByScope(String scope);
}
