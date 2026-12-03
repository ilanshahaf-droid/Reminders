-- Place + travel time for reminders and diary events (run once in the "my budget" project, SQL Editor)
alter table public.rem_tasks  add column if not exists location text default '';
alter table public.rem_tasks  add column if not exists travel_min int default 0;
alter table public.rem_events add column if not exists travel_min int default 0;
