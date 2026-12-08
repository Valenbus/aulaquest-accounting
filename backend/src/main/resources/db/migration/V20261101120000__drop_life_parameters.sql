-- Courses has resolved PAR-12 per cohort since 2026-10-20 (CourseLifeParametersService). Accounting's
-- global mirror of Backoffice's PAR-12 and its audit mirror had no remaining readers. Dropping the
-- source table also removes trg_life_parameters_ai and trg_life_parameters_au.
-- ORG-PARAMS plan V4, section 1: no global mirror and no fixed fallback. IF EXISTS keeps the
-- migration idempotent; the old version never reads the tables with its flags off (default).
DROP TABLE IF EXISTS life_parameters_audit;
DROP TABLE IF EXISTS life_parameters;
