DO $$
DECLARE
    timestamp_column RECORD;
BEGIN
    FOR timestamp_column IN
        SELECT c.table_schema, c.table_name, c.column_name
        FROM information_schema.columns c
        JOIN information_schema.tables t
          ON c.table_schema = t.table_schema
         AND c.table_name = t.table_name
        WHERE c.table_schema = current_schema()
          AND t.table_type = 'BASE TABLE'
          AND c.table_name <> 'flyway_schema_history'
          AND c.data_type = 'timestamp without time zone'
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