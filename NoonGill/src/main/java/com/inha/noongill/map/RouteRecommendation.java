package com.inha.noongill.map;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "route_recommendations")
public class RouteRecommendation {
    @Id
    @Column(length = 64)
    private String id;
    @Column(nullable = false, length = 96)
    private String scope;

    protected RouteRecommendation() {}

    public RouteRecommendation(String id, String scope) {
        this.id = id;
        this.scope = scope;
    }

    public String getId() { return id; }
}
