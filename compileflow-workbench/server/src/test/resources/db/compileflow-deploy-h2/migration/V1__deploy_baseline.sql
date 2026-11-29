-- H2-only adapter for Workbench composition tests.
-- Production authority remains one explicitly selected PostgreSQL or MySQL Provider.
CREATE ALIAS IF NOT EXISTS CLOCK_TIMESTAMP FOR 'java.time.OffsetDateTime.now()';
RUNSCRIPT FROM 'classpath:db/compileflow-deploy-h2/schema.sql';
