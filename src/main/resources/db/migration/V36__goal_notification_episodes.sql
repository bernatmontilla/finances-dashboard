-- Issue #321 (docs/decisions/321-fixed-cost-goal-notifications.md): notifications about fixed costs and savings goals. Additive only: one new table.
--
-- Not owner-entered, so not exported (like notification_episodes and notification_sent); it is in a backup only because a backup is the whole
-- database file. One row per savings goal that is under water now. `started_at` is the moment (UTC) the goal first went under water; the event's
-- subject is built from it, so the same episode is sent once and a later one sends again. The row is deleted when the goal is back above, reached
-- or removed (in code, so there is no foreign key).
create table notification_goal_episodes (
    goal_id integer primary key,
    started_at text not null
);
