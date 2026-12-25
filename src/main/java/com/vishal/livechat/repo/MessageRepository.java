package com.vishal.livechat.repo;

import com.vishal.livechat.domain.ChatMessage;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MessageRepository extends JpaRepository<ChatMessage, Long> {

    /** Newest first; the Pageable limits how many rows come back (SQL LIMIT). */
    List<ChatMessage> findByRoomIdOrderBySentAtDescIdDesc(Long roomId, Pageable pageable);
}
