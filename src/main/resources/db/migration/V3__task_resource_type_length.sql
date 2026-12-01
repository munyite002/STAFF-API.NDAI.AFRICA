-- Per-person acknowledgement tasks use resource types like "policy_ack:<employee uuid>" (47 characters).
alter table tasks alter column resource_type type varchar(80);
