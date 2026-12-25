package com.vishal.livechat.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Room() {
        // required by JPA (it creates instances via reflection)
    }

    public Room(String name) {
        this.name = name;
        this.createdAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
