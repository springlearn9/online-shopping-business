SELECT format('CREATE ROLE order_service LOGIN PASSWORD %L', :'order_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'order_service')
\gexec

ALTER ROLE order_service WITH LOGIN PASSWORD :'order_password';

SELECT 'CREATE DATABASE order_service_db OWNER order_service'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'order_service_db')
\gexec

ALTER DATABASE order_service_db OWNER TO order_service;
REVOKE CONNECT ON DATABASE order_service_db FROM PUBLIC;
