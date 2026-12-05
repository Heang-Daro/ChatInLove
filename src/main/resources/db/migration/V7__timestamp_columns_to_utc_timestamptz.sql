-- Existing timezone-free values were written as UTC by the application.
-- Convert them as UTC instants so PostgreSQL stores and compares them with zones.
DO $$
DECLARE
    timestamp_column RECORD;
BEGIN
    FOR timestamp_column IN
        SELECT table_schema, table_name, column_name
        FROM information_schema.columns
        WHERE table_schema = current_schema()
          AND data_type = 'timestamp without time zone'
    LOOP
        EXECUTE format(
            'ALTER TABLE %I.%I ALTER COLUMN %I TYPE TIMESTAMPTZ USING %I AT TIME ZONE %L',
            timestamp_column.table_schema,
            timestamp_column.table_name,
            timestamp_column.column_name,
            timestamp_column.column_name,
            'UTC'
        );
    END LOOP;
END $$;