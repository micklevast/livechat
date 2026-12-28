-- V7: undo for deleted messages, and password recovery codes.

-- A deleted message keeps its text in deleted_text only for a short undo window (60 s by default).
-- A background job then sets it to null, which makes the deletion permanent.
alter table chat_message add column deleted_text varchar(500);

-- A recovery code lets a person who forgot their password set a new one. Only a BCrypt hash is stored.
alter table user_account add column recovery_hash varchar(100);
alter table user_account add column recovery_created_at timestamp with time zone;
alter table user_account add column password_changed_at timestamp with time zone;
