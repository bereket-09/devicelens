-- Tolerant boolean for open-data specs ("Yes", "true", "Unspecified" ...): unknown stays NULL.
CREATE OR REPLACE FUNCTION spec_bool(v text) RETURNS boolean IMMUTABLE LANGUAGE sql AS $$
  SELECT CASE WHEN lower(trim(v)) IN ('true', 'yes', 'y', '1', 'supported') THEN true
              WHEN lower(trim(v)) IN ('false', 'no', 'n', '0', 'not supported') THEN false END
$$;
