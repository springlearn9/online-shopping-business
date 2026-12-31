SELECT format('CREATE ROLE payment_service LOGIN PASSWORD %L', :'payment_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'payment_service')
\gexec

ALTER ROLE payment_service WITH LOGIN PASSWORD :'payment_password';

SELECT 'CREATE DATABASE payment_service_db OWNER payment_service'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'payment_service_db')
\gexec

ALTER DATABASE payment_service_db OWNER TO payment_service;
REVOKE CONNECT ON DATABASE payment_service_db FROM PUBLIC;
