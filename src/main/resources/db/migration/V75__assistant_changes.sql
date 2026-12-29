-- What an AI assistant changed with the owner's key (docs/decisions/ai-assistant.md), so the owner can see it and put it back. The app notes it, the owner
-- does not enter it, so it is not in the data export. detail is JSON: what was set, and what was there before.
create table assistant_change (
    id integer primary key autoincrement,
    changed_at text not null,
    tool text not null,
    detail text not null check (json_valid(detail)),
    undone_at text
);
