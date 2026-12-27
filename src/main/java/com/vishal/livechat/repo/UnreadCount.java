package com.vishal.livechat.repo;

/** How many unread messages one user has in one channel (a query result row). */
public record UnreadCount(Long roomId, Long count) {
}
