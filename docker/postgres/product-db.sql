SELECT format('CREATE ROLE product_service LOGIN PASSWORD %L', :'product_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'product_service')
\gexec

ALTER ROLE product_service WITH LOGIN PASSWORD :'product_password';

SELECT 'CREATE DATABASE product_service_db OWNER product_service'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'product_service_db')
\gexec

ALTER DATABASE product_service_db OWNER TO product_service;
REVOKE CONNECT ON DATABASE product_service_db FROM PUBLIC;
