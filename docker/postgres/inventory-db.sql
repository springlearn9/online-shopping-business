SELECT format('CREATE ROLE inventory_service LOGIN PASSWORD %L', :'inventory_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'inventory_service')
\gexec

ALTER ROLE inventory_service WITH LOGIN PASSWORD :'inventory_password';

SELECT 'CREATE DATABASE inventory_service_db OWNER inventory_service'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'inventory_service_db')
\gexec

ALTER DATABASE inventory_service_db OWNER TO inventory_service;
REVOKE CONNECT ON DATABASE inventory_service_db FROM PUBLIC;
