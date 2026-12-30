INSERT INTO roles (name) VALUES ('CUSTOMER'), ('ADMIN');

INSERT INTO authorities (name)
VALUES ('profile:read'), ('profile:write'), ('user:read'), ('role:manage');

INSERT INTO role_authorities (role_id, authority_id)
SELECT r.id, a.id
FROM roles r
JOIN authorities a ON (r.name = 'CUSTOMER' AND a.name IN ('profile:read', 'profile:write'))
    OR r.name = 'ADMIN';
