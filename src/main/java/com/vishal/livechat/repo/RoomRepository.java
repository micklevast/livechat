package com.vishal.livechat.repo;

import com.vishal.livechat.domain.Room;
import com.vishal.livechat.domain.RoomVisibility;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Spring Data generates the implementation at startup from the method names
 * (like a DbSet<Room> plus LINQ queries, but no code to write).
 */
public interface RoomRepository extends JpaRepository<Room, Long> {

    boolean existsByNameIgnoreCase(String name);

    Optional<Room> findByNameIgnoreCase(String name);

    List<Room> findByVisibilityOrderByNameAsc(RoomVisibility visibility);

    /** Rooms a user may see: every public room, plus private rooms they are a member of. */
    @Query("""
            select r from Room r
            where r.visibility = :pub
               or r.id in (select m.roomId from RoomMember m where m.username = :user)
            order by r.name
            """)
    List<Room> findVisibleTo(@Param("user") String lowerCaseUser, @Param("pub") RoomVisibility pub);
}
