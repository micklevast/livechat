package com.vishal.livechat.repo;

import com.vishal.livechat.domain.Room;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Spring Data generates the implementation at startup from the method names
 * (like a DbSet<Room> plus LINQ queries, but no code to write).
 */
public interface RoomRepository extends JpaRepository<Room, Long> {

    boolean existsByNameIgnoreCase(String name);

    List<Room> findAllByOrderByNameAsc();
}
