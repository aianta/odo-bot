-- Runs once, when the postgres image initializes an empty data volume, in the POSTGRES_DB database (odobot).
-- OdoBot's VectorService needs pgvector; OdoBot checks for it at startup and stops without it.
CREATE EXTENSION IF NOT EXISTS vector;
