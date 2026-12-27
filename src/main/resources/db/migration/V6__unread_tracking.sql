-- V6: unread counts.
-- Each membership remembers the newest message its owner has read. Unread = messages from other people
-- after that point. Existing members start as "everything read", so nobody sees a huge count on day one.

alter table room_member add column last_read_message_id bigint;

update room_member set last_read_message_id =
    (select coalesce(max(m.id), 0) from chat_message m where m.room_id = room_member.room_id);

-- The unread query and the clean-up job both look up messages of one room by id.
create index idx_chat_message_room_id on chat_message (room_id, id);
