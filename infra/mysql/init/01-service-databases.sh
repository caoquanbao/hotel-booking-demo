#!/bin/sh
# Runs once, on an empty data directory (docker-entrypoint-initdb.d).
# One database and one least-privilege user per service (database-per-service, ADR-0002):
# a service's credentials cannot read another service's tables.
set -eu

: "${AUTH_DB_PASSWORD:?AUTH_DB_PASSWORD is required}"
: "${BOOKING_DB_PASSWORD:?BOOKING_DB_PASSWORD is required}"
: "${RENTER_DB_PASSWORD:?RENTER_DB_PASSWORD is required}"

mysql --protocol=socket -uroot -p"${MYSQL_ROOT_PASSWORD}" <<SQL
CREATE DATABASE IF NOT EXISTS auth_db    CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS booking_db CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS renter_db  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

CREATE USER IF NOT EXISTS 'auth_svc'@'%'    IDENTIFIED BY '${AUTH_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'booking_svc'@'%' IDENTIFIED BY '${BOOKING_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'renter_svc'@'%'  IDENTIFIED BY '${RENTER_DB_PASSWORD}';

-- Flyway owns each schema, so the service user needs DDL on its own database and nothing else.
GRANT ALL PRIVILEGES ON auth_db.*    TO 'auth_svc'@'%';
GRANT ALL PRIVILEGES ON booking_db.* TO 'booking_svc'@'%';
GRANT ALL PRIVILEGES ON renter_db.*  TO 'renter_svc'@'%';
FLUSH PRIVILEGES;
SQL
