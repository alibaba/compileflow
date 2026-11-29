-- Application-owned demonstration schema, separate from CompileFlow Store migrations.
-- Apply this schema before starting the publication flow.
CREATE TABLE IF NOT EXISTS cf_example_publication_result (
    effect_id UUID PRIMARY KEY,
    operation VARCHAR(16) NOT NULL CHECK (operation IN ('draft', 'publish')),
    request_payload TEXT NOT NULL,
    result_payload TEXT NOT NULL
);
