SELECT format('CREATE ROLE cart_service LOGIN PASSWORD %L', :'cart_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'cart_service')
\gexec

ALTER ROLE cart_service WITH LOGIN PASSWORD :'cart_password';

SELECT 'CREATE DATABASE cart_service_db OWNER cart_service'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'cart_service_db')
\gexec

ALTER DATABASE cart_service_db OWNER TO cart_service;
REVOKE CONNECT ON DATABASE cart_service_db FROM PUBLIC;
