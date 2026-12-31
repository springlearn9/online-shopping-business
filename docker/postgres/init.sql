\getenv user_password USER_DB_PASSWORD
\getenv token_password TOKEN_DB_PASSWORD
\getenv product_password PRODUCT_DB_PASSWORD
\getenv inventory_password INVENTORY_DB_PASSWORD
\getenv cart_password CART_DB_PASSWORD
\getenv order_password ORDER_DB_PASSWORD
\getenv payment_password PAYMENT_DB_PASSWORD

CREATE ROLE user_service LOGIN PASSWORD :'user_password';
CREATE DATABASE user_service_db OWNER user_service;
REVOKE CONNECT ON DATABASE user_service_db FROM PUBLIC;

CREATE ROLE token_service LOGIN PASSWORD :'token_password';
CREATE DATABASE token_service_db OWNER token_service;
REVOKE CONNECT ON DATABASE token_service_db FROM PUBLIC;

CREATE ROLE product_service LOGIN PASSWORD :'product_password';
CREATE DATABASE product_service_db OWNER product_service;
REVOKE CONNECT ON DATABASE product_service_db FROM PUBLIC;

CREATE ROLE inventory_service LOGIN PASSWORD :'inventory_password';
CREATE DATABASE inventory_service_db OWNER inventory_service;
REVOKE CONNECT ON DATABASE inventory_service_db FROM PUBLIC;

CREATE ROLE cart_service LOGIN PASSWORD :'cart_password';
CREATE DATABASE cart_service_db OWNER cart_service;
REVOKE CONNECT ON DATABASE cart_service_db FROM PUBLIC;

CREATE ROLE order_service LOGIN PASSWORD :'order_password';
CREATE DATABASE order_service_db OWNER order_service;
REVOKE CONNECT ON DATABASE order_service_db FROM PUBLIC;

CREATE ROLE payment_service LOGIN PASSWORD :'payment_password';
CREATE DATABASE payment_service_db OWNER payment_service;
REVOKE CONNECT ON DATABASE payment_service_db FROM PUBLIC;
