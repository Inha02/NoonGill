package com.inha.noongill.map;

import jakarta.persistence.*;
import lombok.*;

@Entity
@Table(name = "buildings")
@Getter @Setter @NoArgsConstructor
public class Building {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(nullable = false, unique = true)
    private String name;
    private String detail;
    private double latitude;
    private double longitude;
    @Column(nullable = false, columnDefinition = "integer default 1")
    private int floorCount = 1;
    @Column(nullable = false, columnDefinition = "integer default 0")
    private int basementFloorCount = 0;

    public boolean hasMyeongshinFloorLayout() {
        return "명신관".equals(name);
    }

    public int firstAboveGroundFloor() {
        return hasMyeongshinFloorLayout() ? 2 : 1;
    }

    public int highestAboveGroundFloor() {
        return hasMyeongshinFloorLayout() ? 7 : floorCount;
    }

    public int lowestFloor() {
        return !hasMyeongshinFloorLayout() && basementFloorCount > 0
                ? -basementFloorCount : firstAboveGroundFloor();
    }

    public Building(String name, String detail, double latitude, double longitude) {
        this.name = name;
        this.detail = detail;
        this.latitude = latitude;
        this.longitude = longitude;
    }
}
