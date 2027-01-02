-- Newer apps draw notifications themselves, so the server has to know which version a phone runs. 0 is an app from before.
alter table private.app_devices
  add column if not exists build integer not null default 0;
