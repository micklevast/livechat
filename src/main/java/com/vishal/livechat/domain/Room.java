package com.vishal.livechat.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** A chat room. JPA entity = EF Core entity class mapped to the "room" table. */
@Entity
@Table(name = "room")
public class Room {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)   // database generates the id
    private Long id;

    @Column(nullable = false, unique = true, length = 30)
    private String name;

    /** Username of the creator; null for the rooms seeded by the migration. */
    @Column(length = 20)
    private String owner;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private RoomVisibility visibility = RoomVisibility.PUBLIC;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Room() {
        // required by JPA (it creates instances via reflection)
    }

    public Room(String name, String owner, RoomVisibility visibility) {
        this.name = name;
        this.owner = owner;
        this.visibility = visibility;
        this.createdAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getOwner() {
        return owner;
    }

    public RoomVisibility getVisibility() {
        return visibility;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
