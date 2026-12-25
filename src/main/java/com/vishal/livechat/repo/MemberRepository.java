package com.vishal.livechat.repo;

import com.vishal.livechat.domain.RoomMember;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MemberRepository extends JpaRepository<RoomMember, Long> {

    boolean existsByRoomIdAndUsername(Long roomId, String username);

    List<RoomMember> findByRoomIdOrderByUsernameAsc(Long roomId);

    long countByUsername(String username);

    void deleteByRoomIdAndUsername(Long roomId, String username);

    /** Ids of every room this user has joined (public) or belongs to (private). */
    @Query("select m.roomId from RoomMember m where m.username = :user")
    List<Long> findRoomIdsByUsername(@Param("user") String lowerCaseUser);
}
