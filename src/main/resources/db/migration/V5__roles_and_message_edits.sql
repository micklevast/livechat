-- V5: channel admins, editable and deletable messages.

-- A member is either a normal MEMBER or an ADMIN. The channel owner is stored on the room itself.
alter table room_member add column member_role varchar(10) default 'MEMBER' not null;

-- Existing owners become admins of their own channels.
update room_member set member_role = 'ADMIN'
where exists (select 1 from room r
              where r.id = room_member.room_id and lower(r.owner) = room_member.username);

-- Messages are edited in place (edited_at) and deleted softly: the row stays so receipts and
-- ordering keep working, but the text is blanked and we remember who removed it.
alter table chat_message add column edited_at  timestamp with time zone;
alter table chat_message add column deleted_at timestamp with time zone;
alter table chat_message add column deleted_by varchar(20);
