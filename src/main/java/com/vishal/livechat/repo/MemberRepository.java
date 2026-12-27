package com.vishal.livechat.repo;

import com.vishal.livechat.domain.RoomMember;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MemberRepository extends JpaRepository<RoomMember, Long> {

    boolean existsByRoomIdAndUsername(Long roomId, String username);

    Optional<RoomMember> findByRoomIdAndUsername(Long roomId, String username);

    List<RoomMember> findByRoomIdOrderByUsernameAsc(Long roomId);

    /** Every channel this user has joined or belongs to, with their role in it. */
    List<RoomMember> findByUsername(String username);

    long countByUsername(String username);

    void deleteByRoomIdAndUsername(Long roomId, String username);

    /** Lower-case usernames of everyone who has joined the channel. */
    @Query("select m.username from RoomMember m where m.roomId = :roomId")
    List<String> findUsernamesByRoomId(@Param("roomId") Long roomId);

    /** Moves the "read up to here" marker forward (never backwards). */
    @Modifying
    @Query("""
            update RoomMember m set m.lastReadMessageId = :messageId
            where m.roomId = :roomId and m.username = :user
              and (m.lastReadMessageId is null or m.lastReadMessageId < :messageId)
            """)
    int advanceLastRead(@Param("roomId") Long roomId, @Param("user") String lowerCaseUser,
                        @Param("messageId") Long messageId);

    /** Used when a channel is deleted. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from RoomMember m where m.roomId = :roomId")
    int deleteAllByRoomId(@Param("roomId") Long roomId);
}
