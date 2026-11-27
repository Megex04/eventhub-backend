-- One database per service (CLAUDE.md). Same mechanism as init-booking.sql: it only runs when the
-- data volume is created for the first time; on an existing volume create the database by hand
-- (see .env.example).
CREATE DATABASE notification;
