package com.vishal.livechat.repo;

import com.vishal.livechat.domain.ChatMessage;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MessageRepository extends JpaRepository<ChatMessage, Long> {

    /** Newest first; the Pageable limits how many rows come back (SQL LIMIT). */
    List<ChatMessage> findByRoomIdOrderBySentAtDescIdDesc(Long roomId, Pageable pageable);

    List<ChatMessage> findByIdInAndRoomId(Collection<Long> ids, Long roomId);

    Optional<ChatMessage> findByIdAndRoomId(Long id, Long roomId);

    /** Used when a channel is deleted. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from ChatMessage m where m.roomId = :roomId")
    int deleteAllByRoomId(@Param("roomId") Long roomId);

    /**
     * Messages in a room up to (and including) a given id that someone else sent and this user has not
     * yet seen. Newest first; the Pageable bounds the work done for one "seen" notification.
     */
    @Query("""
            select m from ChatMessage m
            where m.roomId = :roomId and m.id <= :upTo and lower(m.sender) <> :user
              and not exists (select 1 from MessageReceipt r
                              where r.messageId = m.id and r.username = :user and r.seenAt is not null)
            order by m.id desc
            """)
    List<ChatMessage> findUnseen(@Param("roomId") Long roomId, @Param("upTo") Long upTo,
                                 @Param("user") String lowerCaseUser, Pageable pageable);
}
