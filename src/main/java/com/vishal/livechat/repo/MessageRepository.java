package com.vishal.livechat.repo;

import com.vishal.livechat.domain.ChatMessage;
import java.time.Instant;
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

    /** Unread messages per joined channel for one user: later than their read marker, from other people, not deleted. */
    @Query("""
            select new com.vishal.livechat.repo.UnreadCount(m.roomId, count(m))
            from ChatMessage m, RoomMember rm
            where rm.username = :user and rm.roomId = m.roomId and rm.lastReadMessageId is not null
              and m.id > rm.lastReadMessageId and lower(m.sender) <> :user and m.deletedAt is null
            group by m.roomId
            """)
    List<UnreadCount> countUnreadByRoom(@Param("user") String lowerCaseUser);

    /** Makes deletions final: erases the undo copy of messages deleted before the cutoff. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update ChatMessage m set m.deletedText = null where m.deletedText is not null and m.deletedAt < :cutoff")
    int eraseUndoCopiesBefore(@Param("cutoff") Instant cutoff);

    /** The newest message id in a room, or 0 if it has none. */
    @Query("select coalesce(max(m.id), 0) from ChatMessage m where m.roomId = :roomId")
    Long maxIdInRoom(@Param("roomId") Long roomId);

    /** Ids of a room's newest messages, newest first (the Pageable says how many). */
    @Query("select m.id from ChatMessage m where m.roomId = :roomId order by m.id desc")
    List<Long> findNewestIds(@Param("roomId") Long roomId, Pageable pageable);

    /** Old messages the clean-up job may delete: below a protected id and older than the cutoff, oldest first. */
    @Query("select m.id from ChatMessage m where m.roomId = :roomId and m.id < :belowId and m.sentAt < :cutoff order by m.id asc")
    List<Long> findPurgeableIds(@Param("roomId") Long roomId, @Param("belowId") Long belowId,
                                @Param("cutoff") Instant cutoff, Pageable pageable);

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
