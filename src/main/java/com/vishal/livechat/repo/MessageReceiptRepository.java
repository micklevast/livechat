package com.vishal.livechat.repo;

import com.vishal.livechat.domain.MessageReceipt;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MessageReceiptRepository extends JpaRepository<MessageReceipt, Long> {

    List<MessageReceipt> findByMessageIdIn(Collection<Long> messageIds);

    /** Used by the clean-up job: removes the receipts of the given messages. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from MessageReceipt r where r.messageId in :ids")
    int deleteByMessageIds(@Param("ids") Collection<Long> ids);

    /** Used when a channel is deleted: removes the receipts of every message in it. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from MessageReceipt r where r.messageId in (select m.id from ChatMessage m where m.roomId = :roomId)")
    int deleteAllByRoomId(@Param("roomId") Long roomId);
}
